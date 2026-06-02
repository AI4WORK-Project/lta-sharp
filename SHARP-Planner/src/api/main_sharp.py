__author__ = "Alexandros Evangelidis"

import uuid
from datetime import datetime
from typing import Dict, List, Any
import os
import shutil
import tempfile
import shlex
import urllib.parse
import math
import re
from fastapi import FastAPI, HTTPException, status, BackgroundTasks, APIRouter, Query, Request, UploadFile
from fastapi.responses import JSONResponse, PlainTextResponse
import json
from fastapi.staticfiles import StaticFiles
from fastapi.middleware.cors import CORSMiddleware

from planner.sharp_runner import run_sharp_planner
from planner.sharp_runner import run_pareto_sweep
from planner.sharp_runner import validate_inputs
from restapi.model import Scenario, ScenarioCreate
import planner.sharp_config as config

PROBLEM_DATABASE: Dict[str, Scenario] = {}

app = FastAPI(
    title="LTA Main App",
    description="Serves the planning scenario frontend application and backend API.",
    version="1.2.0"
)

api_router = APIRouter(prefix="/api")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

def _scenario_dir(problem_id: str) -> str:
    return os.path.join(config.UPLOAD_ROOT, problem_id)

def _scenario_output_dir(problem_id: str) -> str:
    return os.path.join(_scenario_dir(problem_id), f"sharp_{problem_id}")

def _scenario_metadata_path(problem_id: str) -> str:
    return os.path.join(_scenario_dir(problem_id), "scenario.json")

def _scenario_deleted_marker_path(problem_id: str) -> str:
    return os.path.join(_scenario_dir(problem_id), ".deleted")

def _scenario_to_json(problem: Scenario) -> Dict[str, Any]:
    if hasattr(problem, "model_dump"):
        return problem.model_dump(mode="json")
    return json.loads(problem.json())

def _persist_problem(problem: Scenario) -> None:
    plan_dir = _scenario_dir(problem.id)
    os.makedirs(plan_dir, exist_ok=True)
    deleted_marker = _scenario_deleted_marker_path(problem.id)
    if os.path.exists(deleted_marker):
        try:
            os.remove(deleted_marker)
        except Exception:
            pass
    with open(_scenario_metadata_path(problem.id), "w") as f:
        json.dump(_scenario_to_json(problem), f, indent=2)
    config.PROBLEM_OUTPUT_DIR[problem.id] = _scenario_output_dir(problem.id)

def _update_problem_status(problem_id: str, status_value: str, error_message: str = None) -> None:
    problem = PROBLEM_DATABASE.get(problem_id)
    if not problem:
        return
    problem.status = status_value
    problem.error_message = error_message
    _persist_problem(problem)

def _infer_json_file_string(plan_dir: str) -> str:
    try:
        names = [name for name in os.listdir(plan_dir) if name.endswith(".json")]
    except Exception:
        return ""
    lowered = {name.lower(): name for name in names}
    building_name = None
    for candidate in names:
        lc = candidate.lower()
        if lc.startswith("building") and lc.endswith(".json"):
            building_name = candidate
            break
    tasks_name = None
    for candidate in names:
        lc = candidate.lower()
        if lc == "scenario.json":
            continue
        if "task" in lc and lc.endswith(".json"):
            tasks_name = candidate
            break
    if not building_name:
        building_name = lowered.get("building.json")
    if not tasks_name:
        tasks_name = lowered.get("tasks.json") or lowered.get("tasklist_lta.json")
    if not building_name or not tasks_name:
        return ""
    return f"{os.path.join(plan_dir, building_name)} {os.path.join(plan_dir, tasks_name)}"

def _infer_metric_objective(output_dir: str) -> tuple[str, str]:
    metric = "time"
    objective = "min"
    results_path = os.path.join(output_dir, "results.json")
    if not os.path.exists(results_path):
        return metric, objective
    try:
        with open(results_path) as f:
            result_data = json.load(f)
        raw_metric = str(result_data.get("result", {}).get("metric") or "")
        match = re.search(r'R\{"([^"]+)"\}(min|max)', raw_metric)
        if match:
            metric = match.group(1).strip().lower() or metric
            objective = match.group(2).strip().lower() or objective
    except Exception:
        pass
    return metric, objective

def _recover_problem(problem_id: str) -> Scenario | None:
    metadata_path = _scenario_metadata_path(problem_id)
    output_dir = _scenario_output_dir(problem_id)
    if os.path.exists(metadata_path):
        try:
            with open(metadata_path) as f:
                metadata = json.load(f)
            problem = Scenario(**metadata)
        except Exception as exc:
            print(f"[LTA] Failed to load persisted scenario {problem_id}: {exc}")
            return None
    else:
        plan_dir = _scenario_dir(problem_id)
        if not os.path.isdir(plan_dir):
            return None
        json_file = _infer_json_file_string(plan_dir)
        metric, objective = _infer_metric_objective(output_dir)
        status_value = "completed" if os.path.exists(os.path.join(output_dir, "results.json")) else "failed"
        try:
            created_at = datetime.fromtimestamp(os.path.getmtime(plan_dir))
        except Exception:
            created_at = datetime.now()
        problem = Scenario(
            id=problem_id,
            description=f"Recovered plan {problem_id}",
            json_file=json_file,
            metric=metric,
            objective=objective,
            date_creation=created_at,
            status=status_value,
            error_message=None,
        )
    PROBLEM_DATABASE[problem_id] = problem
    config.PROBLEM_OUTPUT_DIR[problem_id] = output_dir
    return problem

def _reload_persisted_problems() -> None:
    PROBLEM_DATABASE.clear()
    config.PROBLEM_OUTPUT_DIR.clear()
    if not os.path.isdir(config.UPLOAD_ROOT):
        return
    for problem_id in sorted(os.listdir(config.UPLOAD_ROOT)):
        plan_dir = _scenario_dir(problem_id)
        if not os.path.isdir(plan_dir):
            continue
        if os.path.exists(_scenario_deleted_marker_path(problem_id)):
            continue
        if not os.path.exists(_scenario_metadata_path(problem_id)) and not os.path.isdir(_scenario_output_dir(problem_id)):
            continue
        _recover_problem(problem_id)

@app.on_event("startup")
def _startup_load_persisted_problems() -> None:
    _reload_persisted_problems()

def _safe_filename(name: str, fallback: str) -> str:
    candidate = os.path.basename(name or "") or fallback
    candidate = candidate.replace("..", "")
    candidate = candidate.replace("/", "_").replace("\\", "_")
    return candidate or fallback

def _store_uploaded_file(problem_id: str, upload: UploadFile, fallback: str) -> str:
    uploads_dir = os.path.join(config.UPLOAD_ROOT, problem_id)
    os.makedirs(uploads_dir, exist_ok=True)
    target_name = _safe_filename(upload.filename or "", fallback)
    target_path = os.path.join(uploads_dir, target_name)
    with open(target_path, "wb") as out_file:
        shutil.copyfileobj(upload.file, out_file)
    upload.file.close()
    return target_path

def _write_temp_upload(upload: UploadFile, directory: str, fallback: str) -> str:
    os.makedirs(directory, exist_ok=True)
    target_name = _safe_filename(upload.filename or "", fallback)
    target_path = os.path.join(directory, target_name)
    upload.file.seek(0)
    with open(target_path, "wb") as out_file:
        shutil.copyfileobj(upload.file, out_file)
    try:
        upload.file.seek(0)
    except Exception:
        pass
    return target_path

def _json_safe(value: Any) -> Any:
    if isinstance(value, float):
        return value if math.isfinite(value) else None
    if isinstance(value, dict):
        return {key: _json_safe(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_json_safe(item) for item in value]
    return value

def _sharp_background_run(problem_id: str, json_file: str, metric: str = 'time', objective: str = 'min'):

    try:
        run_sharp_planner(problem_id, json_file, metric=metric, objective=objective)
        _update_problem_status(problem_id, "completed")
    except Exception as e:
        _update_problem_status(problem_id, "failed", str(e))

def _pareto_background_run(problem_id: str, json_file: str, points: int = 5):

    try:
        if points < 2:
            points = 2
        step = 1.0 / (points - 1)
        alphas = [round(i * step, 6) for i in range(points)]
        run_pareto_sweep(problem_id, json_file, alphas=alphas)
    except Exception as e:
        print(f"[LTA] Pareto sweep failed for problem {problem_id}: {e}")

@api_router.post(
    "/validate",
    tags=["LTA"],
    summary="Validate Scenario Input",
    description="Validate uploaded or referenced building and task files before creating a planning scenario.",
)
async def validate_scenario(request: Request):
    content_type = (request.headers.get("content-type") or "").lower()
    building_path = None
    tasks_path = None
    temp_dir = None

    try:
        if "multipart/form-data" in content_type:
            try:
                form = await request.form()
            except AssertionError:
                raise HTTPException(status_code=415, detail="Install python-multipart or send JSON body with 'json_file' or 'building'/'tasks' fields.")
            except Exception as exc:
                raise HTTPException(status_code=400, detail=f"Failed to parse multipart form: {exc}")

            bf = form.get("building_file") or form.get("building_json") or form.get("building")
            tf = form.get("tasks_file") or form.get("tasks_json") or form.get("tasks")
            if isinstance(bf, list):
                bf = bf[0]
            if isinstance(tf, list):
                tf = tf[0]

            if not (getattr(bf, "file", None) and getattr(tf, "file", None)):
                try:
                    files = []
                    if hasattr(form, "multi_items"):
                        for _, value in form.multi_items():
                            if getattr(value, "file", None):
                                files.append(value)
                    else:
                        for key in form.keys() if hasattr(form, "keys") else []:
                            try:
                                values = form.getlist(key) if hasattr(form, "getlist") else [form.get(key)]
                            except Exception:
                                values = [form.get(key)]
                            for value in values:
                                if getattr(value, "file", None):
                                    files.append(value)
                    if files:
                        if not getattr(bf, "file", None) and len(files) >= 1:
                            bf = files[0]
                        if not getattr(tf, "file", None) and len(files) >= 2:
                            tf = files[1]
                except Exception:
                    pass

            if getattr(bf, "file", None) and getattr(tf, "file", None):
                temp_dir = tempfile.mkdtemp(prefix="sharp_validate_")
                building_path = _write_temp_upload(bf, temp_dir, "building.json")
                tasks_path = _write_temp_upload(tf, temp_dir, "tasks.json")
            else:
                building = form.get("building") or form.get("building_path")
                tasks = form.get("tasks") or form.get("tasks_path")
                if building and tasks:
                    building_path = str(building).strip()
                    tasks_path = str(tasks).strip()
                elif form.get("json_file"):
                    json_pair = str(form.get("json_file")).strip()
                    try:
                        parts = shlex.split(json_pair)
                    except Exception:
                        parts = [part for part in json_pair.split() if part]
                    if len(parts) == 2:
                        building_path, tasks_path = parts

        elif "application/x-www-form-urlencoded" in content_type:
            raw = (await request.body()).decode("utf-8", "ignore")
            query = urllib.parse.parse_qs(raw, keep_blank_values=True)
            building = (query.get("building", [""])[0] or "").strip()
            tasks = (query.get("tasks", [""])[0] or "").strip()
            if building and tasks:
                building_path, tasks_path = building, tasks
            else:
                json_pair = (query.get("json_file", [""])[0] or "").strip()
                if json_pair:
                    try:
                        parts = shlex.split(json_pair)
                    except Exception:
                        parts = [part for part in json_pair.split() if part]
                    if len(parts) == 2:
                        building_path, tasks_path = parts
        else:
            try:
                body = await request.json()
            except Exception:
                body = None
            if isinstance(body, dict):
                json_pair = (body.get("json_file") or "").strip()
                if json_pair:
                    try:
                        parts = shlex.split(json_pair)
                    except Exception:
                        parts = [part for part in json_pair.split() if part]
                    if len(parts) == 2:
                        building_path, tasks_path = parts
                if (not building_path or not tasks_path) and body.get("building") and body.get("tasks"):
                    building_path = str(body.get("building")).strip()
                    tasks_path = str(body.get("tasks")).strip()

        if not building_path or not tasks_path:
            raise HTTPException(status_code=400, detail="Provide json_file (two paths) or building/tasks fields.")

        report = validate_inputs(building_path, tasks_path)
        if not isinstance(report.get("issues"), list):
            report["issues"] = []
        if not isinstance(report.get("warnings"), list):
            report["warnings"] = []
        if report.get("error"):
            report["ok"] = False
        return report
    finally:
        if temp_dir:
            shutil.rmtree(temp_dir, ignore_errors=True)

@api_router.post(
    "/plans/",
    response_model=Scenario,
    status_code=status.HTTP_201_CREATED,
    tags=["LTA"],
    summary="Create Scenario",
    description="Create a planning scenario and start the planner in the background.",
)
async def add_scenario(background_tasks: BackgroundTasks, request: Request):
    scenario_request: ScenarioCreate
    problem_id = uuid.uuid4().hex
    content_type = (request.headers.get("content-type") or "").lower()

    if "application/json" in content_type:
        body = await request.json()
        scenario_request = ScenarioCreate(**body)
    else:
        try:
            form = await request.form()
        except AssertionError:
            raise HTTPException(status_code=415, detail="Install python-multipart or send JSON instead.")
        except Exception as exc:
            raise HTTPException(status_code=400, detail=f"Failed to parse form: {exc}")

        description = form.get("description")
        if not description:
            raise HTTPException(status_code=400, detail="Description is required.")

        metric = str(form.get("metric", "time") or "time")
        objective = str(form.get("objective", "min") or "min")
        json_file_form = form.get("json_file")
        upload_paths: List[str] = []

        bf = form.get("building_file") or form.get("building_json") or form.get("building")
        tf = form.get("tasks_file") or form.get("tasks_json") or form.get("tasks")
        if isinstance(bf, list):
            bf = bf[0]
        if isinstance(tf, list):
            tf = tf[0]

        def _is_upload(obj: Any) -> bool:
            return bool(getattr(obj, "filename", None) and getattr(obj, "file", None))

        if not (_is_upload(bf) and _is_upload(tf)):
            try:
                files = []
                if hasattr(form, "multi_items"):
                    for _, value in form.multi_items():
                        if _is_upload(value):
                            files.append(value)
                else:
                    for key in form.keys() if hasattr(form, "keys") else []:
                        values = form.getlist(key) if hasattr(form, "getlist") else [form.get(key)]
                        for value in values:
                            if _is_upload(value):
                                files.append(value)
                if files:
                    if not _is_upload(bf) and len(files) >= 1:
                        bf = files[0]
                    if not _is_upload(tf) and len(files) >= 2:
                        tf = files[1]
            except Exception:
                pass

        if _is_upload(bf) and _is_upload(tf):
            building_path = _store_uploaded_file(problem_id, bf, "building.json")
            tasks_path = _store_uploaded_file(problem_id, tf, "tasks.json")
            upload_paths = [building_path, tasks_path]
        elif json_file_form:
            try:
                parts = shlex.split(str(json_file_form))
            except Exception:
                parts = [part for part in str(json_file_form).split() if part]
            if len(parts) == 2:
                upload_paths = parts

        if len(upload_paths) != 2:
            raise HTTPException(status_code=400, detail="Provide both building and tasks JSON files.")

        scenario_request = ScenarioCreate(
            description=str(description),
            json_file=" ".join(upload_paths),
            metric=metric,
            objective=objective,
        )

    print(f"[LTA] Received {scenario_request.description} with ID: {problem_id}")
    new_problem = Scenario(
        id=problem_id,
        description=scenario_request.description,
        json_file=scenario_request.json_file,
        metric=scenario_request.metric,
        objective=scenario_request.objective,
        date_creation=datetime.now(),
        status="created"
    )
    print(f"[LTA] Adding new problem with ID: {problem_id}")
    PROBLEM_DATABASE[problem_id] = new_problem
    PROBLEM_DATABASE[problem_id].status = "processing"
    config.PROBLEM_OUTPUT_DIR[problem_id] = _scenario_output_dir(problem_id)
    _persist_problem(PROBLEM_DATABASE[problem_id])

    background_tasks.add_task(_sharp_background_run, new_problem.id, new_problem.json_file, scenario_request.metric, scenario_request.objective)
    return new_problem

@api_router.get(
    "/plans/",
    response_model=List[Scenario],
    tags=["LTA"],
    summary="List Scenarios",
    description="Return all planning scenarios currently tracked by the service.",
)
def get_all_planning_scenarios():

    print("[LTA] Retrieving all scenarios.")
    return list(PROBLEM_DATABASE.values())

@api_router.get(
    "/plans/{problem_id}",
    response_model=Scenario,
    tags=["LTA"],
    summary="Get Scenario",
    description="Return the metadata and current status for a planning scenario.",
)
def get_scenario_by_id(problem_id: str):

    problem = PROBLEM_DATABASE.get(problem_id)
    if not problem:
        raise HTTPException(status_code=404, detail=f"Scenario with ID '{problem_id}' not found.")
    return problem



@api_router.get(
    "/plans/{problem_id}/results",
    tags=["LTA"],
    summary="Get Scenario Results",
    description="Return the planner results artifact for a completed scenario.",
)
def get_scenario_results(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    results_path = os.path.join(output_dir, "results.json")
    if not os.path.exists(results_path):
        raise HTTPException(status_code=404, detail="Results not ready")
    try:
        with open(results_path) as f:
            results = json.load(f)
        results = _json_safe(results)
        value = results.get("result", {}).get("value")
        metric_label = results.get("result", {}).get("metric") or "R{time}min"
        return {
            "x_label": metric_label,
            "y_label": "count",
            "x_values": [value] if value is not None else [],
            "y_values": [0] if value is not None else [],
            "series_label": "Result",
            "series_type": "single",
            "meta": results,
        }
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load results: {e}")

@api_router.post(
    "/plans/{problem_id}/pareto",
    tags=["LTA"],
    summary="Start Scenario Pareto Sweep",
    description="Start a Pareto sweep for an existing planning scenario.",
)
def start_pareto(problem_id: str, background_tasks: BackgroundTasks, points: int = Query(5, description="Number of Pareto points to compute.")):

    problem = PROBLEM_DATABASE.get(problem_id)
    if not problem:
        raise HTTPException(status_code=404, detail=f"Scenario with ID '{problem_id}' not found.")
    background_tasks.add_task(_pareto_background_run, problem_id, problem.json_file, points)
    return {"status": "started", "points": points}

@api_router.get(
    "/plans/{problem_id}/pareto",
    tags=["LTA"],
    summary="Get Scenario Pareto Frontier",
    description="Return Pareto frontier artifacts for a planning scenario.",
)
def get_pareto_frontier(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    frontier_path = os.path.join(output_dir, "pareto", "frontier.json")
    if not os.path.exists(frontier_path):
        raise HTTPException(status_code=404, detail="Pareto frontier not available (start it first or still running)")
    try:
        with open(frontier_path) as f:
            return json.load(f)
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load frontier: {e}")

@api_router.get(
    "/plans/{problem_id}/trace",
    tags=["LTA"],
    summary="Get Scenario Trace",
    description="Return the JSON execution trace for a planning scenario, when available.",
)
def get_scenario_trace(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    trace_path = os.path.join(output_dir, "trace.json")
    fallback_path = os.path.join(output_dir, "trace_grid.json")
    path = trace_path if os.path.exists(trace_path) else fallback_path
    if not os.path.exists(path):
        raise HTTPException(status_code=404, detail="Trace not available for this scenario.")
    try:
        with open(path) as f:
            trace = json.load(f)

        try:
            tasks_path = os.path.join(output_dir, "tasks_mdp_ready.json")
            with open(tasks_path) as tf:
                mdp = json.load(tf)
            dur_map = {}
            for t in mdp.get("tasks", []):
                tid = t.get("id")
                costs = t.get("costs", {}) or {}
                if tid and isinstance(costs, dict):
                    for agent_key, cost in costs.items():
                        try:
                            dur_map.setdefault(agent_key, {})[tid] = float(cost)
                        except Exception:
                            pass

            elapsed = 0.0
            steps_aug = []
            for s in trace.get("steps", []):
                action = s.get("action")
                if isinstance(action, str):
                    if action.startswith("move_"):
                        elapsed += 1.0
                    elif action.startswith("start_task_"):
                        parts = action.split("_")
                        if len(parts) >= 4:
                            agent = parts[2]
                            tid = parts[3]
                            elapsed += float(dur_map.get(agent, {}).get(tid, 0.0))
                s2 = dict(s)
                s2["time_units"] = elapsed
                steps_aug.append(s2)
            trace["steps"] = steps_aug
        except Exception:
            pass
        trace = _json_safe(trace)
        return JSONResponse(
            content=trace,
            headers={
                "Content-Disposition": f'attachment; filename="trace_{problem_id}.json"'
            },
        )
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load trace: {e}")

@api_router.get(
    "/plans/{problem_id}/trace_csv",
    response_class=PlainTextResponse,
    tags=["LTA"],
    summary="Get Scenario Trace CSV",
    description="Return the CSV execution trace for a planning scenario, when available.",
)
def get_scenario_trace_csv(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    csv_path = os.path.join(output_dir, "trace.csv")
    if not os.path.exists(csv_path):
        raise HTTPException(status_code=404, detail="CSV trace not available for this scenario.")
    try:
        with open(csv_path) as f:
            return PlainTextResponse(
                content=f.read(),
                media_type="text/csv",
                headers={
                    "Content-Disposition": f'attachment; filename="trace_{problem_id}.csv"'
                },
            )
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load CSV trace: {e}")

@api_router.get(
    "/plans/{problem_id}/simulator_input",
    tags=["LTA"],
    summary="Get Scenario Simulator Input",
    description="Return the JSON artifact produced for the DDD simulator, when available.",
)
def get_scenario_simulator_input(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    path = os.path.join(output_dir, "tts_simulator_input.json")
    if not os.path.exists(path):
        raise HTTPException(status_code=404, detail="Simulator input not available for this scenario.")
    try:
        with open(path) as f:
            simulator_input = json.load(f)
        simulator_input = _json_safe(simulator_input)
        return JSONResponse(
            content=simulator_input,
            headers={
                "Content-Disposition": f'attachment; filename="tts_simulator_input_{problem_id}.json"'
            },
        )
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load simulator input: {e}")

@api_router.get(
    "/plans/{problem_id}/deps",
    tags=["LTA"],
    summary="Get Scenario Dependencies",
    description="Return dependency information for a planning scenario.",
)
def get_scenario_dependencies(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")
    tasks_path = os.path.join(output_dir, "tasks_mdp_ready.json")
    if not os.path.exists(tasks_path):
        raise HTTPException(status_code=404, detail="tasks_mdp_ready.json not found")
    try:
        import json
        with open(tasks_path) as f:
            mdp = json.load(f)
        items = []
        for t in mdp.get("tasks", []):
            costs = t.get("costs", {}) or {}
            items.append({
                "id": t.get("id"),
                "deps": t.get("deps", []) or [],
                "duration": costs
            })
        return {"tasks": items, "total": len(items)}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to load dependencies: {e}")

@api_router.get("/plans/{problem_id}/allocation", tags=["LTA"])
def get_problem_allocation(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for problem {problem_id}")

    import json, os
    grid_path = os.path.join(output_dir, "grid_building.json")
    tasks_path = os.path.join(output_dir, "tasks_mdp_ready.json")
    if not os.path.exists(grid_path) or not os.path.exists(tasks_path):
        raise HTTPException(status_code=404, detail="Missing grid or tasks file for allocation plot")
    with open(grid_path) as f:
        grid = json.load(f)
    with open(tasks_path) as f:
        tasks_mdp = json.load(f)

    pos_map = {}
    for t in tasks_mdp.get("tasks", []):
        tid = t.get("id")
        pos = t.get("pos")
        if tid and isinstance(pos, list) and len(pos) == 2:
            pos_map[tid] = pos

    plan_json = None
    for candidate in ("tts_plan_from_trace.json", "taskList.with_plan.json"):
        p = os.path.join(output_dir, candidate)
        if os.path.exists(p):
            try:
                with open(p) as f:
                    plan_json = json.load(f)
                break
            except Exception:
                continue
    if not plan_json:
        raise HTTPException(status_code=404, detail="Allocation plan not found (tts_plan_from_trace.json)")

    points = []
    counts = {"human": 0, "robot": 0}
    for entry in plan_json.get("plan", []):
        actor = (entry.get("actor") or "").lower()
        agent = "robot" if "kuka" in actor or "robot" in actor else "human"
        for tid in entry.get("tasks", []):
            pos = pos_map.get(tid)
            if not pos:
                continue
            points.append({"task": tid, "x": pos[0], "y": pos[1], "agent": agent})
            counts[agent] = counts.get(agent, 0) + 1

    return {
        "grid": grid.get("gridSize", {}),
        "points": points,
        "counts": counts,
    }

@api_router.get(
    "/plans/{problem_id}/timeline",
    tags=["LTA"],
    summary="Get Scenario Timeline",
    description="Return timeline data for a planning scenario.",
)
def get_scenario_timeline(problem_id: str):

    output_dir = config.PROBLEM_OUTPUT_DIR.get(problem_id)
    if not output_dir:
        raise HTTPException(status_code=404, detail=f"No output dir registered for scenario {problem_id}")

    import json, os
    trace_path = os.path.join(output_dir, "trace.json")
    trace = None
    if os.path.exists(trace_path):
        try:
            with open(trace_path) as f:
                trace = json.load(f)
        except Exception:
            trace = None

    tasks_path = os.path.join(output_dir, "tasks_mdp_ready.json")
    if not os.path.exists(tasks_path):
        raise HTTPException(status_code=404, detail="Missing tasks_mdp_ready.json for timeline")
    with open(tasks_path) as f:
        mdp = json.load(f)

    durations = {"a1": {}, "a2": {}}
    dependencies = {}
    for t in mdp.get("tasks", []):
        tid = t.get("id")
        costs = t.get("costs", {})
        deps = t.get("deps", [])
        if tid:
            dependencies[tid] = deps
        if not tid or not isinstance(costs, dict):
            continue
        if "a1" in costs:
            durations["a1"][tid] = costs["a1"]
        if "a2" in costs:
            durations["a2"][tid] = costs["a2"]

    starts = {"a1": {}, "a2": {}}
    if trace and isinstance(trace.get("steps"), list):
        dur_map = {"a1": {}, "a2": {}}
        for t in mdp.get("tasks", []):
            tid = t.get("id")
            costs = t.get("costs", {}) or {}
            if tid:
                if "a1" in costs:
                    try:
                        dur_map["a1"][tid] = float(costs["a1"])
                    except Exception:
                        pass
                if "a2" in costs:
                    try:
                        dur_map["a2"][tid] = float(costs["a2"])
                    except Exception:
                        pass
        elapsed = 0.0
        seen = set()
        for s in trace.get("steps", []):
            action = s.get("action")
            if not isinstance(action, str):
                continue
            if action.startswith("move_"):
                elapsed += 1.0
            elif action.startswith("start_task_"):
                parts = action.split("_")
                if len(parts) >= 4:
                    agent = parts[2]
                    tid = parts[3]
                    key = (agent, tid)
                    if agent in ("a1", "a2") and tid and key not in seen:
                        starts[agent][tid] = elapsed
                        elapsed += float(dur_map.get(agent, {}).get(tid, 0.0))
                        seen.add(key)

    series = []
    lanes = [("a1", "Human"), ("a2", "Robot")]
    plan_json = None
    for candidate in ("tts_plan_from_trace.json", "taskList.with_plan.json"):
        p = os.path.join(output_dir, candidate)
        if os.path.exists(p):
            try:
                with open(p) as f:
                    plan_json = json.load(f)
                break
            except Exception:
                continue
    for agent_key, agent_label in lanes:
        lane_tasks = []
        ordered = []
        if plan_json:
            for entry in plan_json.get("plan", []):
                actor = (entry.get("actor") or "").lower()
                is_robot = ("kuka" in actor) or ("robot" in actor)
                key = "a2" if is_robot else "a1"
                if key == agent_key:
                    ordered.extend(entry.get("tasks", []))
        else:
            ordered = list(durations.get(agent_key, {}).keys())

        t_cursor = 0.0
        seen_tids = set()
        for tid in ordered:
            if tid in seen_tids:
                continue
            seen_tids.add(tid)
            dur = float(durations.get(agent_key, {}).get(tid, 1.0))
            start = starts.get(agent_key, {}).get(tid)
            if start is None:
                start = t_cursor
            end = start + dur

            t_cursor = max(t_cursor, end)
            deps = dependencies.get(tid, [])
            lane_tasks.append({"id": tid, "start": start, "end": end, "duration": dur, "dependencies": deps})
        series.append({"agent": agent_label, "tasks": lane_tasks})



    return {"series": series, "units": "time units"}

@api_router.delete(
    "/plans/{problem_id}",
    status_code=status.HTTP_204_NO_CONTENT,
    tags=["LTA"],
    summary="Delete Scenario",
    description="Delete a planning scenario from the in-memory registry.",
)
def delete_scenario(problem_id: str):

    if problem_id not in PROBLEM_DATABASE:
        raise HTTPException(status_code=404, detail=f"Scenario with ID '{problem_id}' not found.")
    metadata_path = _scenario_metadata_path(problem_id)
    deleted_marker = _scenario_deleted_marker_path(problem_id)
    del PROBLEM_DATABASE[problem_id]
    config.PROBLEM_OUTPUT_DIR.pop(problem_id, None)
    try:
        if os.path.exists(metadata_path):
            os.remove(metadata_path)
    except Exception:
        pass
    try:
        os.makedirs(_scenario_dir(problem_id), exist_ok=True)
        with open(deleted_marker, "w") as f:
            f.write("deleted\n")
    except Exception:
        pass
    return

app.include_router(api_router)

app.mount("/", StaticFiles(directory="static", html=True), name="static")
