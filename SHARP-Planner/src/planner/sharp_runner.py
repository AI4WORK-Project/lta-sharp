__author__ = "Alexandros Evangelidis"

import os
import json
import re
import shlex
import subprocess
import importlib
import sys
from datetime import datetime
from typing import Dict, Any, Optional, List

import jsonschema

from planner.sharp_config import PROBLEM_OUTPUT_DIR

_VALIDATOR_MODULE = None
_INPUT_SCHEMA_CACHE = None

def _abs_path(*parts):
    return os.path.abspath(os.path.join(*parts))

def _project_root_from_here():
    return _abs_path(_planner_root_from_here(), "..", "..")

def _planner_root_from_here():
    return _abs_path(os.path.dirname(__file__), "..")

def _runtime_bin_dir():
    env_bin = (os.environ.get("SHARP_BIN_DIR") or "").strip()
    if env_bin:
        return os.path.abspath(env_bin)
    return _abs_path(_planner_root_from_here(), "bin")

def _candidate_source_dirs() -> List[str]:
    local_dir = os.path.dirname(__file__)
    source_root = _planner_root_from_here()
    tools_dir = os.path.join(source_root, "tools")
    root = _project_root_from_here()
    pipeline_dir = _abs_path(root, "tts_to_prism_pipeline")
    candidates = [local_dir, tools_dir, source_root]
    if pipeline_dir not in candidates:
        candidates.append(pipeline_dir)
    return candidates

def _source_pythonpath() -> str:
    entries = [_planner_root_from_here()]
    existing = os.environ.get("PYTHONPATH")
    if existing:
        entries.extend(part for part in existing.split(os.pathsep) if part)
    seen = set()
    unique_entries = []
    for entry in entries:
        resolved = os.path.abspath(entry)
        if resolved in seen:
            continue
        seen.add(resolved)
        unique_entries.append(resolved)
    return os.pathsep.join(unique_entries)

def _resolve_cli_tool(executable_name: str, source_name: str) -> List[str]:
    seen = set()
    for candidate in [os.path.join(_runtime_bin_dir(), executable_name)]:
        candidate = os.path.abspath(candidate)
        if candidate in seen:
            continue
        seen.add(candidate)
        if os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return [candidate]

    python_cmd = sys.executable or "python3"
    for source_dir in _candidate_source_dirs():
        candidate = os.path.abspath(os.path.join(source_dir, source_name))
        if candidate in seen:
            continue
        seen.add(candidate)
        if os.path.isfile(candidate):
            try:
                rel = os.path.relpath(candidate, _planner_root_from_here())
            except ValueError:
                rel = candidate
            if not rel.startswith("..") and rel.endswith(".py"):
                module_name = rel[:-3].replace(os.sep, ".")
                return [python_cmd, "-m", module_name]
            return [python_cmd, candidate]

    raise FileNotFoundError(
        f"Unable to locate helper tool '{executable_name}' or source fallback '{source_name}'."
    )

def _resolve_prism_bin() -> str:
    prism_bin = os.environ.get("PRISM_BIN")
    if prism_bin and os.path.isfile(prism_bin) and os.access(prism_bin, os.X_OK):
        return prism_bin

    prism_home = os.environ.get("PRISM_HOME")
    if prism_home:
        candidate = os.path.join(prism_home, "bin", "prism")
        if os.path.isfile(candidate) and os.access(candidate, os.X_OK):
            return candidate

    raise FileNotFoundError(
        "PRISM binary not found. Set PRISM_BIN or PRISM_HOME to a valid PRISM installation."
    )

def _prism_java_maxmem() -> str:
    value = (os.environ.get("PRISM_JAVAMAXMEM") or "8g").strip()
    if re.fullmatch(r"[0-9]+[kKmMgG]?", value):
        return value
    return "8g"

def _run(cmd: Any, cwd: str = None, extra_env: Optional[Dict[str, str]] = None):
    env = os.environ.copy()
    env["PYTHONPATH"] = _source_pythonpath()
    if extra_env:
        env.update({key: str(value) for key, value in extra_env.items() if value is not None})
    if isinstance(cmd, (list, tuple)):
        cmd_list = [str(part) for part in cmd]
        display = shlex.join(cmd_list)
        proc = subprocess.run(
            cmd_list,
            cwd=cwd,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )
    else:
        display = str(cmd)
        proc = subprocess.run(
            display,
            shell=True,
            cwd=cwd,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )
    if proc.returncode != 0:
        raise RuntimeError(f"Command failed: {display}\n{proc.stdout}")
    return proc.stdout

def _load_validator_module():
    global _VALIDATOR_MODULE
    if _VALIDATOR_MODULE is not None:
        return _VALIDATOR_MODULE
    try:
        _VALIDATOR_MODULE = importlib.import_module("tools.validate_json")
    except Exception as exc:
        raise RuntimeError(f"Failed to import validator module: {exc}") from exc
    return _VALIDATOR_MODULE

def _read_json_file(json_path: str, label: str) -> Dict[str, Any]:
    try:
        with open(json_path) as handle:
            data = json.load(handle)
    except Exception as exc:
        raise RuntimeError(f"Failed to read {label} JSON: {exc}") from exc
    if not isinstance(data, dict):
        raise RuntimeError(f"Expected {label} JSON to be an object at the top level.")
    return data

def _candidate_schema_dirs(*input_paths: str) -> List[str]:
    seen = set()
    candidates: List[str] = []

    def add(path: Optional[str]) -> None:
        if not path:
            return
        candidate = os.path.abspath(path)
        if candidate in seen:
            return
        seen.add(candidate)
        candidates.append(candidate)

    env_dir = (os.environ.get("SHARP_SCHEMA_DIR") or "").strip()
    if env_dir:
        add(env_dir)

    add(os.path.join(os.path.dirname(__file__), "schemas"))
    add(os.path.join(_planner_root_from_here(), "schemas"))

    for input_path in input_paths:
        current = os.path.abspath(input_path)
        if os.path.isfile(current):
            current = os.path.dirname(current)
        while True:
            add(current)
            add(os.path.join(current, "schemas"))
            parent = os.path.dirname(current)
            if parent == current:
                break
            current = parent

    return candidates

def _load_input_schema_cache(building_json_path: str, tasks_json_path: str) -> Dict[str, Any]:
    global _INPUT_SCHEMA_CACHE

    required = {
        "building": "sharp_building.schema.json",
        "tasks": "sharp_tasklist.schema.json",
    }

    for candidate_dir in _candidate_schema_dirs(building_json_path, tasks_json_path):
        if _INPUT_SCHEMA_CACHE is not None and candidate_dir == _INPUT_SCHEMA_CACHE.get("schema_dir"):
            schema_dir = _INPUT_SCHEMA_CACHE.get("schema_dir")
            if schema_dir and all(os.path.isfile(os.path.join(schema_dir, name)) for name in required.values()):
                return _INPUT_SCHEMA_CACHE
        schema_paths = {key: os.path.join(candidate_dir, filename) for key, filename in required.items()}
        if not all(os.path.isfile(path) for path in schema_paths.values()):
            continue
        try:
            schema_cache = {
                "schema_dir": candidate_dir,
                "paths": schema_paths,
                "schemas": {key: _read_json_file(path, f"{key} schema") for key, path in schema_paths.items()},
            }
        except Exception as exc:
            raise RuntimeError(f"Failed to load input schemas from {candidate_dir}: {exc}") from exc
        _INPUT_SCHEMA_CACHE = schema_cache
        return schema_cache

    raise RuntimeError("Unable to locate SHARP input schemas. Set SHARP_SCHEMA_DIR or keep schemas near the input JSON files.")

def _format_json_path(path_parts: Any) -> str:
    if not path_parts:
        return "$"
    parts: List[str] = []
    for item in path_parts:
        if isinstance(item, int):
            parts.append(f"[{item}]")
        else:
            if parts:
                parts.append(".")
            parts.append(str(item))
    return "$" + "".join(parts)

def _validate_against_schema(instance: Dict[str, Any], schema: Dict[str, Any], label: str) -> Dict[str, Any]:
    validator_cls = jsonschema.validators.validator_for(schema)
    validator = validator_cls(schema)
    raw_errors = sorted(validator.iter_errors(instance), key=lambda err: (list(err.absolute_path), err.message))
    issues = []
    for err in raw_errors:
        where = _format_json_path(err.absolute_path)
        issues.append(f"{label} schema error at {where}: {err.message}")
    return {"ok": not issues, "issues": issues}

def validate_inputs(building_json_path: str, tasks_json_path: str) -> Dict[str, Any]:
    response: Dict[str, Any] = {
        "ok": False,
        "schema_ok": False,
        "semantic_ok": False,
        "building": {
            "schema_ok": False,
            "semantic_ok": False,
            "schema_issues": [],
            "issues": [],
        },
        "tasks": {
            "schema_ok": False,
            "semantic_ok": False,
            "schema_issues": [],
            "issues": [],
        },
        "schema": {},
        "issues": [],
        "warnings": [],
    }

    try:
        building_data = _read_json_file(building_json_path, "building")
        tasks_data = _read_json_file(tasks_json_path, "tasks")
    except Exception as exc:
        response["error"] = str(exc)
        return response

    try:
        schema_cache = _load_input_schema_cache(building_json_path, tasks_json_path)
    except Exception as exc:
        response["error"] = str(exc)
        return response

    building_schema_report = _validate_against_schema(building_data, schema_cache["schemas"]["building"], "building")
    tasks_schema_report = _validate_against_schema(tasks_data, schema_cache["schemas"]["tasks"], "tasks")

    response["schema"] = {
        "schema_dir": schema_cache["schema_dir"],
        "building": {
            "ok": building_schema_report["ok"],
            "path": schema_cache["paths"]["building"],
            "issues": list(building_schema_report["issues"]),
        },
        "tasks": {
            "ok": tasks_schema_report["ok"],
            "path": schema_cache["paths"]["tasks"],
            "issues": list(tasks_schema_report["issues"]),
        },
    }

    response["building"]["schema_ok"] = building_schema_report["ok"]
    response["building"]["schema_issues"] = list(building_schema_report["issues"])
    response["tasks"]["schema_ok"] = tasks_schema_report["ok"]
    response["tasks"]["schema_issues"] = list(tasks_schema_report["issues"])

    schema_ok = building_schema_report["ok"] and tasks_schema_report["ok"]
    response["schema_ok"] = schema_ok

    if not schema_ok:
        response["warnings"].append("Semantic validation was skipped because schema validation failed.")
    else:
        try:
            validator = _load_validator_module()
            building_semantic = validator.validate_building(building_data) or {}
            tasks_semantic = validator.validate_tasks(building_data, tasks_data) or {}
        except Exception as exc:
            response["error"] = f"Semantic validation failed: {exc}"
            response["warnings"].append("Schema validation completed, but semantic validation did not run successfully.")
        else:
            response["building"].update(building_semantic)
            response["tasks"].update(tasks_semantic)

            building_issues = response["building"].get("issues") or []
            tasks_issues = response["tasks"].get("issues") or []
            bad_tasks = int(response["tasks"].get("bad_tasks") or 0)

            response["building"]["semantic_ok"] = not building_issues
            response["tasks"]["semantic_ok"] = (not tasks_issues) and (bad_tasks == 0)
            response["semantic_ok"] = response["building"]["semantic_ok"] and response["tasks"]["semantic_ok"]

    combined_issues: List[str] = []
    for key in ("building", "tasks"):
        combined_issues.extend(response[key].get("schema_issues") or [])
        combined_issues.extend(response[key].get("issues") or [])
    response["issues"] = combined_issues
    response["ok"] = response["schema_ok"] and response["semantic_ok"] and not response.get("error")
    return response

def _parse_trace_action(action: str) -> tuple[Optional[str], str, Optional[str]]:
    m = re.match(r"^(?:move_[A-Za-z]+|wait)_(a[0-9]+)$", action)
    if m:
        return m.group(1), "move", None
    m = re.match(r"^start_task_(a[0-9]+)_([A-Za-z0-9_]+)$", action)
    if m:
        return m.group(1), "start_task", m.group(2)
    return None, "unknown", None

def _default_task_duration(task_type: str) -> int:
    defaults = {
        "milling": 30,
        "installing": 10,
        "plastering": 60,
        "painting": 6,
    }
    return int(defaults.get((task_type or "").lower(), 10))

def _task_duration_for_agent(task: Dict[str, Any], agent: str) -> int:
    exec_data = task.get("executionData") or []
    task_type = task.get("type", "")
    durations: list[int] = []
    for item in exec_data:
        if not isinstance(item, dict):
            continue
        actor = str(item.get("actor", "")).lower()
        value = item.get("executionTime")
        if not isinstance(value, (int, float)):
            continue
        if agent == "a2":
            if ("kuka" in actor) or ("robot" in actor):
                durations.append(int(value))
        else:
            if ("kuka" in actor) or ("robot" in actor):
                continue
            durations.append(int(value))
    if durations:
        return max(durations)
    return _default_task_duration(task_type)

def _export_tts_simulator_input_from_trace(
    trace_json_path: str,
    tasks_json: str,
    out_json: str,
    base_dir: str,
) -> None:
    with open(trace_json_path) as f:
        trace_data = json.load(f)
    with open(tasks_json) as f:
        tasks_data = json.load(f)

    tasks = tasks_data.get("tasks") or []
    constraints = tasks_data.get("constraints") or []
    task_by_id = {t.get("id"): t for t in tasks if isinstance(t, dict) and t.get("id")}
    steps = trace_data.get("steps") or []
    if not steps:
        return

    grid_meta = (trace_data.get("meta") or {}).get("grid") or {}
    building_mm = (trace_data.get("meta") or {}).get("building_mm") or {}
    grid_w = int(grid_meta.get("width") or 30)
    grid_h = int(grid_meta.get("height") or 14)
    bw_mm = float(building_mm.get("width") or 8000.0)
    bh_mm = float(building_mm.get("height") or 6000.0)
    cell_w = bw_mm / max(grid_w, 1)
    cell_h = bh_mm / max(grid_h, 1)

    kuka_grid_x = int(os.environ.get("SHARP_TTS_KUKA_GRID_X", "18"))
    kuka_x_mm = float(os.environ.get("SHARP_TTS_KUKA_X_MM", "5020"))

    def actor_state(step: Dict[str, Any], key: str, force_kuka: bool = False) -> Dict[str, Any]:
        actor = step.get(key) or {}
        gx = int(actor.get("x", 0))
        gy = int(actor.get("y", 0))
        sim_gy = grid_h - gy
        x_mm = gx * cell_w
        y_mm = sim_gy * cell_h
        if force_kuka:
            gx = kuka_grid_x
            x_mm = kuka_x_mm
        return {
            "x": gx,
            "y": sim_gy,
            "x_mm": float(x_mm),
            "y_mm": float(y_mm),
        }

    def build_step(t: int, a1: Dict[str, Any], a2: Dict[str, Any], a1_action: str, a2_action: str) -> Dict[str, Any]:
        return {
            "t": t,
            "action": f"{a1_action}_a1_and_{a2_action}_a2",
            "actions": {
                "Worker1": {**a1, "action": a1_action},
                "KukaPlatform": {**a2, "action": a2_action},
            },
        }

    def pos_key(state: Dict[str, Any]) -> tuple[float, float, float]:
        return (
            float(state.get("x_mm", 0.0)),
            float(state.get("y_mm", 0.0)),
            float(state.get("z_mm", 0.0)),
        )

    step_plan = []
    current_t = 0
    initial = steps[0]
    step_plan.append(
        build_step(
            current_t,
            actor_state(initial, "a1", force_kuka=False),
            actor_state(initial, "a2", force_kuka=True),
            "wait",
            "wait",
        )
    )
    last_a1_pos = pos_key(step_plan[-1]["actions"]["Worker1"])
    last_a2_pos = pos_key(step_plan[-1]["actions"]["KukaPlatform"])
    current_t += 1

    for index, step in enumerate(steps):
        action = step.get("action")
        if not action:
            continue
        agent, kind, task_id = _parse_trace_action(action)
        current_step = step
        next_step = steps[index + 1] if index + 1 < len(steps) and isinstance(steps[index + 1], dict) else step
        step_for_move = next_step
        a1 = actor_state(current_step, "a1", force_kuka=False)
        a2 = actor_state(current_step, "a2", force_kuka=True)

        if kind == "move":
            if agent == "a2":
                moved_a1 = actor_state(step_for_move, "a1", force_kuka=False)
                moved_a2 = actor_state(step_for_move, "a2", force_kuka=True)
                a2_action = "move"
                if pos_key(moved_a2) == last_a2_pos:
                    a2_action = "wait"
                step_plan.append(build_step(current_t, moved_a1, moved_a2, "wait", a2_action))
                last_a1_pos = pos_key(moved_a1)
                last_a2_pos = pos_key(moved_a2)
            else:
                moved_a1 = actor_state(step_for_move, "a1", force_kuka=False)
                moved_a2 = actor_state(step_for_move, "a2", force_kuka=True)
                a1_action = "move"
                if pos_key(moved_a1) == last_a1_pos:
                    a1_action = "wait"
                step_plan.append(build_step(current_t, moved_a1, moved_a2, a1_action, "wait"))
                last_a1_pos = pos_key(moved_a1)
                last_a2_pos = pos_key(moved_a2)
            current_t += 1
            continue

        if kind == "start_task" and task_id:
            task = task_by_id.get(task_id)
            duration = _task_duration_for_agent(task or {}, agent or "a1")
            if duration <= 0:
                duration = 1
            for _ in range(duration):
                if agent == "a2":
                    step_plan.append(build_step(current_t, a1, a2, "wait", task_id))
                else:
                    step_plan.append(build_step(current_t, a1, a2, task_id, "wait"))
                last_a1_pos = pos_key(a1)
                last_a2_pos = pos_key(a2)
                current_t += 1
            continue

        step_plan.append(build_step(current_t, a1, a2, "wait", "wait"))
        last_a1_pos = pos_key(a1)
        last_a2_pos = pos_key(a2)
        current_t += 1

    if not step_plan:
        return

    simulator_input = {
        "tasks": tasks,
        "constraints": constraints,
        "stepPlan": step_plan,
    }
    with open(out_json, "w") as f:
        json.dump(simulator_input, f, indent=2)

def _try_generate_corrected_demo_simulator_input(tasks_json: str, out_json: str) -> bool:
    try:
        cmd = _resolve_cli_tool("generate_corrected_demo_plan", "generate_corrected_demo_plan.py")
        _run(cmd + [tasks_json, out_json], cwd=os.path.dirname(out_json) or None)
    except Exception:
        return False
    return os.path.exists(out_json)

def _append_existing_path(candidates: List[str], seen: set[str], path: Optional[str], base_dir: Optional[str] = None) -> None:
    if not path:
        return
    raw = str(path).strip()
    if not raw:
        return
    expanded = os.path.expanduser(raw)
    resolved = expanded
    if not os.path.isabs(resolved) and base_dir:
        resolved = os.path.join(base_dir, resolved)
    resolved = os.path.abspath(resolved)
    if resolved in seen:
        return
    seen.add(resolved)
    if os.path.exists(resolved):
        candidates.append(resolved)

def _trace_csv_candidates(problem_dir: str, base_dir: str, csv_from_log: Optional[str]) -> List[str]:
    candidates: List[str] = []
    seen: set[str] = set()

    _append_existing_path(candidates, seen, csv_from_log)
    _append_existing_path(candidates, seen, csv_from_log, problem_dir)
    _append_existing_path(candidates, seen, csv_from_log, base_dir)
    _append_existing_path(candidates, seen, os.path.join(problem_dir, "trace.csv"))
    _append_existing_path(candidates, seen, os.path.join(problem_dir, "simulated_trace.csv"))
    _append_existing_path(candidates, seen, os.path.join(base_dir, "trace.csv"))
    _append_existing_path(candidates, seen, os.path.join(base_dir, "simulated_trace.csv"))

    return candidates

def _policy_csv_candidates(problem_dir: str, base_dir: str) -> List[str]:
    candidates: List[str] = []
    seen: set[str] = set()

    _append_existing_path(candidates, seen, os.path.join(problem_dir, "optimal_policy_output.csv"))
    _append_existing_path(candidates, seen, os.path.join(base_dir, "optimal_policy_output.csv"))

    return candidates

def run_sharp_planner(problem_id: str, json_file_path: str, use_adaptive: bool = True, metric: str = 'time', objective: str = 'min') -> None:

    parts = shlex.split(json_file_path.strip())
    if len(parts) != 2:
        raise ValueError("Expected two JSON paths: '<building.json> <tasks.json>'")
    building_json, tasks_json = parts
    if not os.path.isfile(building_json):
        raise FileNotFoundError(f"Building JSON not found: {building_json}")
    if not os.path.isfile(tasks_json):
        raise FileNotFoundError(f"Tasks JSON not found: {tasks_json}")

    base_dir = os.path.dirname(os.path.abspath(tasks_json)) or "."
    problem_dir = os.path.join(base_dir, f"sharp_{problem_id}")
    os.makedirs(problem_dir, exist_ok=True)
    PROBLEM_OUTPUT_DIR[problem_id] = problem_dir

    transform_cmd = _resolve_cli_tool("transform_tts_to_prism", "transform_tts_to_prism.py")
    cmd_transform = transform_cmd + [
        building_json,
        tasks_json,
        "--grid-width",
        "30",
        "--grid-height",
        "14",
        "--robot-success",
        "0.95",
        "--full-prism",
    ]
    if os.environ.get("SHARP_SPLIT_HUMANS", "0") in ("1", "true", "True"):
        cmd_transform.append("--split-humans")
    cmd_transform += ["-o", problem_dir]
    _run(cmd_transform)

    prism_model = os.path.join(problem_dir, "model_generated.prism")

    prism_bin = _resolve_prism_bin()
    metric = (metric or os.environ.get("SHARP_METRIC", "time")).strip().lower()
    if metric not in ("time", "energy"):
        metric = "time"
    objective = (objective or os.environ.get("SHARP_OBJECTIVE", "min")).strip().lower()
    if objective not in ("min", "max"):
        objective = "min"
    pf = f'R{{"{metric}"}}{objective}=? [ F "goal" ]'
    java_maxmem = shlex.quote(_prism_java_maxmem())
    flags = f"-explicit -nopre -javamaxmem {java_maxmem}"
    if use_adaptive:
        flags = f"-explicit -adaptiveRefinement -nopre -javamaxmem {java_maxmem}"
    trace_grid_path = os.path.join(problem_dir, "trace_grid.json")
    cmd_prism = f"{shlex.quote(prism_bin)} {shlex.quote(prism_model)} -pf {shlex.quote(pf)} {flags}"
    out = _run(cmd_prism, cwd=problem_dir, extra_env={"SHARP_EXPORT_DIR": problem_dir})
    csv_from_log = None
    for line in out.splitlines():
        if "Wrote simulated trace to" in line:
            try:
                csv_from_log = line.split("Wrote simulated trace to", 1)[1].strip()
            except Exception:
                pass
            break

    result_value = None
    for line in out.splitlines()[::-1]:
        if line.startswith("Result:"):
            try:
                result_value = float(line.split()[1])
            except Exception:
                pass
            break

    results = {
        "problem_id": problem_id,
        "timestamp": datetime.now().isoformat(),
        "grid": [30, 14],
        "model": prism_model,
        "adaptive_refinement": use_adaptive,
        "result": {
            "metric": f'R{{"{metric}"}}{objective}',
            "value": result_value,
        },
        "raw": out,
    }

    with open(os.path.join(problem_dir, "results.json"), "w") as f:
        json.dump(results, f, indent=2)

    if os.path.exists(trace_grid_path):
        try:
            trace_full = _postprocess_trace(trace_grid_path, problem_dir, building_json)
            trace_json_path = os.path.join(problem_dir, "trace.json")
            with open(trace_json_path, "w") as f:
                json.dump(trace_full, f, indent=2)
            _try_fill_tts_plan(tasks_json, problem_dir, trace_json_path)
            _export_tts_simulator_input_from_trace(
                trace_json_path,
                tasks_json,
                os.path.join(problem_dir, "tts_simulator_input.json"),
                base_dir,
            )
        except Exception:
            pass
    else:
        found_csv = next(iter(_trace_csv_candidates(problem_dir, base_dir, csv_from_log)), None)
        if not found_csv:
            for policy_csv in _policy_csv_candidates(problem_dir, base_dir):
                try:
                    gen_cmd = _resolve_cli_tool("generate_trace_from_policy", "generate_trace_from_policy.py")
                    generated_csv = os.path.join(problem_dir, "trace.csv")
                    _run(gen_cmd + [policy_csv, generated_csv], cwd=problem_dir)
                    if os.path.exists(generated_csv):
                        found_csv = generated_csv
                        break
                except Exception:
                    continue
        if found_csv:
            try:
                csv_copy = os.path.join(problem_dir, "trace.csv")
                if os.path.abspath(found_csv) != os.path.abspath(csv_copy):
                    with open(found_csv, "r") as src, open(csv_copy, "w") as dst:
                        dst.write(src.read())
                grid_json_path = _csv_trace_to_grid_json(csv_copy, problem_dir)
                trace_full = _postprocess_trace(grid_json_path, problem_dir, building_json)
                trace_json_path = os.path.join(problem_dir, "trace.json")
                with open(trace_json_path, "w") as f:
                    json.dump(trace_full, f, indent=2)
                _try_fill_tts_plan(tasks_json, problem_dir, trace_json_path)
                _export_tts_simulator_input_from_trace(
                    trace_json_path,
                    tasks_json,
                    os.path.join(problem_dir, "tts_simulator_input.json"),
                    base_dir,
                )
            except Exception:
                pass

    try:
        csv_for_export = None
        candidate_local_csv = os.path.join(problem_dir, "trace.csv")
        if os.path.exists(candidate_local_csv):
            csv_for_export = candidate_local_csv
        if csv_for_export:
            _export_tts_plan_from_csv(
                csv_for_export,
                tasks_json,
                building_json,
                os.path.join(problem_dir, "grid_building.json"),
                os.path.join(problem_dir, "tts_plan_from_trace.json"),
                problem_dir,
            )
    except Exception:
        pass

    try:
        corrected_out = os.path.join(problem_dir, "tts_simulator_input.corrected.json")
        main_out = os.path.join(problem_dir, "tts_simulator_input.json")
        if _try_generate_corrected_demo_simulator_input(tasks_json, corrected_out):
            if os.path.exists(main_out):
                with open(main_out, "r") as src, open(os.path.join(problem_dir, "tts_simulator_input.raw.json"), "w") as dst:
                    dst.write(src.read())
            with open(corrected_out, "r") as src, open(main_out, "w") as dst:
                dst.write(src.read())
    except Exception:
        pass

def run_pareto_sweep(problem_id: str, json_file_path: str, alphas: list[float] | None = None, use_adaptive: bool = True) -> None:

    parts = shlex.split(json_file_path.strip())
    if len(parts) != 2:
        raise ValueError("Expected two JSON paths: '<building.json> <tasks.json>'")
    building_json, tasks_json = parts
    if not os.path.isfile(building_json):
        raise FileNotFoundError(f"Building JSON not found: {building_json}")
    if not os.path.isfile(tasks_json):
        raise FileNotFoundError(f"Tasks JSON not found: {tasks_json}")

    base_dir = os.path.dirname(os.path.abspath(tasks_json)) or "."
    problem_dir = os.path.join(base_dir, f"sharp_{problem_id}")
    os.makedirs(problem_dir, exist_ok=True)
    PROBLEM_OUTPUT_DIR[problem_id] = problem_dir

    pareto_dir = os.path.join(problem_dir, "pareto")
    os.makedirs(pareto_dir, exist_ok=True)

    transform_cmd = _resolve_cli_tool("transform_tts_to_prism", "transform_tts_to_prism.py")
    cmd_transform = transform_cmd + [
        building_json,
        tasks_json,
        "--grid-width",
        "30",
        "--grid-height",
        "14",
        "--robot-success",
        "0.95",
        "--full-prism",
    ]
    if os.environ.get("SHARP_SPLIT_HUMANS", "0") in ("1", "true", "True"):
        cmd_transform.append("--split-humans")
    cmd_transform += ["-o", problem_dir]
    _run(cmd_transform)

    prism_model = os.path.join(problem_dir, "model_generated.prism")
    prism_bin = _resolve_prism_bin()
    java_maxmem = shlex.quote(_prism_java_maxmem())
    flags = f"-explicit -nopre -javamaxmem {java_maxmem}"
    if use_adaptive:
        flags = f"-explicit -adaptiveRefinement -nopre -javamaxmem {java_maxmem}"

    if not alphas:
        alphas = [0.0, 0.25, 0.5, 0.75, 1.0]
    alphas = sorted(set(max(0.0, min(1.0, float(a))) for a in alphas))
    if 0.0 not in alphas:
        alphas.insert(0, 0.0)
    if 1.0 not in alphas:
        alphas.append(1.0)

    mdp_tasks_path = os.path.join(problem_dir, "tasks_mdp_ready.json")
    with open(mdp_tasks_path) as f:
        mdp_tasks = json.load(f)

    results = []
    for alpha in alphas:
        beta = round(1.0 - alpha, 6)
        alpha_dir = os.path.join(pareto_dir, f"alpha_{alpha:.2f}")
        os.makedirs(alpha_dir, exist_ok=True)
        entry = {"alpha": alpha, "beta": beta, "combo_value": None, "time": None, "energy": None, "trace": None}
        try:
            model_alpha = os.path.join(alpha_dir, "model_alpha.prism")
            try:
                with open(prism_model, "r") as src, open(model_alpha, "w") as dst:
                    for line in src:
                        if line.strip().startswith("const double ALPHA "):
                            dst.write(f"const double ALPHA = {alpha};\n")
                        elif line.strip().startswith("const double BETA "):
                            dst.write(f"const double BETA = {beta};\n")
                        else:
                            dst.write(line)
            except Exception as e:
                raise RuntimeError(f"Failed to write per-alpha model: {e}")

            pf = 'R{"combo"}min=? [ F "goal" ]'
            cmd = f"{shlex.quote(prism_bin)} {shlex.quote(model_alpha)} -pf {shlex.quote(pf)} {flags}"
            out = _run(cmd, extra_env={"SHARP_EXPORT_DIR": alpha_dir})

            for line in out.splitlines()[::-1]:
                if line.startswith("Result:"):
                    try:
                        entry["combo_value"] = float(line.split()[1])
                    except Exception:
                        pass
                    break

            csv_from_log = None
            for line in out.splitlines():
                if "Wrote simulated trace to" in line:
                    try:
                        csv_from_log = line.split("Wrote simulated trace to", 1)[1].strip().split()[-1]
                    except Exception:
                        pass
                    break

            found_csv = None
            candidates = []
            seen = set()
            _append_existing_path(candidates, seen, csv_from_log)
            _append_existing_path(candidates, seen, csv_from_log, alpha_dir)
            _append_existing_path(candidates, seen, os.path.join(alpha_dir, "simulated_trace.csv"))
            _append_existing_path(candidates, seen, os.path.join(problem_dir, "simulated_trace.csv"))
            for p in candidates:
                if p and os.path.exists(p):
                    found_csv = p
                    break

            trace_json_path = None
            if found_csv:
                csv_copy = os.path.join(alpha_dir, "trace.csv")
                try:
                    with open(found_csv, "r") as src, open(csv_copy, "w") as dst:
                        dst.write(src.read())
                    grid_json = _csv_trace_to_grid_json(csv_copy, alpha_dir)
                    trace_full = _postprocess_trace(grid_json, alpha_dir, building_json)
                    trace_json_path = os.path.join(alpha_dir, "trace.json")
                    with open(trace_json_path, "w") as f:
                        json.dump(trace_full, f, indent=2)
                except Exception as e:
                    pass

            if trace_json_path and os.path.exists(trace_json_path):
                try:
                    entry["time"], entry["energy"] = _summarize_trace_metrics(trace_json_path, mdp_tasks)
                    entry["trace"] = os.path.relpath(trace_json_path, problem_dir)
                except Exception:
                    pass
        except Exception as e:
            entry["error"] = str(e)
        results.append(entry)

        try:
            frontier_path = os.path.join(pareto_dir, "frontier.json")
            with open(frontier_path, "w") as f:
                json.dump({
                    "problem_id": problem_id,
                    "alphas": alphas,
                    "points": results,
                }, f, indent=2)
        except Exception:
            pass

    frontier_path = os.path.join(pareto_dir, "frontier.json")
    with open(frontier_path, "w") as f:
        json.dump({
            "problem_id": problem_id,
            "alphas": alphas,
            "points": results,
        }, f, indent=2)

def _summarize_trace_metrics(trace_json_path: str, mdp_tasks: Dict) -> tuple[float, float]:

    with open(trace_json_path) as f:
        trace = json.load(f)
    steps = trace.get("steps", [])

    agents = mdp_tasks.get("agents", [])
    move_energy = {a.get("id"): float(a.get("move_energy", 1)) for a in agents}
    costs_map = {}
    energy_map = {}
    for t in mdp_tasks.get("tasks", []):
        tid = t.get("id")
        costs_map[tid] = t.get("costs", {})
        energy_map[tid] = t.get("energy", {})

    total_time = 0.0
    total_energy = 0.0
    seen_task_action = set()
    for s in steps:
        action = s.get("action")
        if not isinstance(action, str):
            continue
        if action.startswith("move_"):
            parts = action.split("_")
            agent = parts[-1] if parts else None
            if agent in move_energy:
                total_time += 1.0
                total_energy += move_energy.get(agent, 1.0)
        elif action.startswith("start_task_"):
            parts = action.split("_")
            if len(parts) >= 4:
                agent = parts[2]
                tid = parts[3]
                key = (agent, tid)
                if key in seen_task_action:
                    continue
                seen_task_action.add(key)
                c = float(costs_map.get(tid, {}).get(agent, 0))
                e = float(energy_map.get(tid, {}).get(agent, 0))
                total_time += c
                total_energy += e

    return total_time, total_energy

def _csv_trace_to_grid_json(csv_path: str, problem_dir: str) -> str:

    import csv, re

    steps = []
    with open(csv_path, newline="") as f:
        reader = csv.DictReader(f)
        cols = reader.fieldnames or []
        c_step = next((c for c in cols if c.lower() == "step"), None)
        c_action = next((c for c in cols if c.lower() == "actionlabel"), None)

        idx_cols: dict[int, tuple[str | None, str | None]] = {}
        for c in cols:
            m = re.match(r"agent(\d+)_([xy])", c.lower())
            if m:
                idx = int(m.group(1))
                axis = m.group(2)
                pair = list(idx_cols.get(idx, (None, None)))
                if axis == "x":
                    pair[0] = c
                else:
                    pair[1] = c
                idx_cols[idx] = tuple(pair)
        for c in cols:
            m = re.match(r"([xy])(\d+)$", c.lower())
            if m:
                axis = m.group(1)
                idx = int(m.group(2))
                pair = list(idx_cols.get(idx, (None, None)))
                if axis == "x":
                    pair[0] = c
                else:
                    pair[1] = c
                idx_cols[idx] = tuple(pair)

        for row in reader:
            try:
                t = int(row.get(c_step, len(steps))) if c_step else len(steps)
                step = {"t": t}
                for idx in sorted(idx_cols.keys()):
                    x_col, y_col = idx_cols[idx]
                    if not x_col or not y_col:
                        continue
                    xv = row.get(x_col)
                    yv = row.get(y_col)
                    try:
                        xi = int(float(xv)) if xv not in (None, "") else None
                        yi = int(float(yv)) if yv not in (None, "") else None
                    except Exception:
                        xi = yi = None
                    if xi is not None and yi is not None:
                        step[f"a{idx}"] = {"x": xi, "y": yi}
                if c_action and row.get(c_action):
                    step["action"] = row.get(c_action)
                steps.append(step)
            except Exception:
                continue

    trace_grid_path = os.path.join(problem_dir, "trace_grid.json")
    with open(trace_grid_path, "w") as f:
        json.dump({"steps": steps}, f, indent=2)
    return trace_grid_path

def _export_tts_plan_from_csv(csv_path: str, tasks_json: str, building_json: str, grid_json: str, out_json: str, problem_dir: str) -> None:
    try:
        exporter_cmd = _resolve_cli_tool("export_prism_trace_to_tts_plan", "export_prism_trace_to_tts_plan.py")
    except FileNotFoundError:
        return
    cmd = exporter_cmd + [
        "--trace-csv",
        csv_path,
        "--tasklist-json",
        tasks_json,
        "--building-json",
        building_json,
        "--grid-json",
        grid_json,
        "-o",
        out_json,
    ]
    try:
        _run(cmd)
    except Exception:
        pass

def _postprocess_trace(trace_grid_path: str, problem_dir: str, building_json_path: str) -> Dict:
    with open(trace_grid_path) as f:
        grid_trace = json.load(f)
    grid_meta = _load_grid_meta(os.path.join(problem_dir, "grid_building.json"))
    bw_mm, bh_mm = _detect_building_mm(building_json_path)

    def to_mm(step: Dict) -> Dict:
        step_mm = {"t": step.get("t")}
        for k, v in step.items():
            if isinstance(k, str) and k.startswith("a") and isinstance(v, dict):
                x = v.get("x")
                y = v.get("y")
                if isinstance(x, int) and isinstance(y, int) and grid_meta["width"] and grid_meta["height"]:
                    x_mm = (x + 0.5) * (bw_mm / grid_meta["width"]) if bw_mm else 0
                    y_mm = (y + 0.5) * (bh_mm / grid_meta["height"]) if bh_mm else 0
                    step_mm[k] = {"x": x, "y": y, "x_mm": x_mm, "y_mm": y_mm}
        if "tasks" in step:
            step_mm["tasks"] = step["tasks"]
        if "action" in step:
            step_mm["action"] = step["action"]
        return step_mm

    steps = grid_trace.get("steps") or grid_trace.get("trace") or []
    mm_steps = [to_mm(s) for s in steps if isinstance(s, dict)]
    return {
        "meta": {
            "grid": grid_meta,
            "building_mm": {"width": bw_mm, "height": bh_mm},
            "source": "prism_mc",
        },
        "steps": mm_steps,
    }

def _load_grid_meta(grid_building_path: str) -> Dict:
    try:
        with open(grid_building_path) as f:
            gb = json.load(f)
        w = int(gb.get("gridSize", {}).get("width", 0))
        h = int(gb.get("gridSize", {}).get("height", 0))
        return {"width": w, "height": h}
    except Exception:
        return {"width": 0, "height": 0}

def _detect_building_mm(tts_building_path: str) -> (float, float):
    try:
        with open(tts_building_path) as f:
            data = json.load(f)
        max_x = 0.0
        max_y = 0.0
        for storey in data.get("storeys", []):
            for room in storey.get("rooms", []):
                for p in room.get("points", []):
                    max_x = max(max_x, float(p.get("x", 0)))
                    max_y = max(max_y, float(p.get("y", 0)))
        return max_x, max_y
    except Exception:
        return 8000.0, 6000.0

def _try_fill_tts_plan(tasks_src_path: str, problem_dir: str, trace_json_path: str) -> None:
    try:
        with open(trace_json_path) as f:
            trace = json.load(f)
        with open(tasks_src_path) as f:
            tasks_src = json.load(f)
        mdp_tasks_path = os.path.join(problem_dir, "tasks_mdp_ready.json")
        with open(mdp_tasks_path) as f:
            mdp = json.load(f)
    except Exception:
        return

    steps = trace.get("steps", [])
    grid_width = trace.get("meta", {}).get("grid", {}).get("width") or 0
    grid_height = trace.get("meta", {}).get("grid", {}).get("height") or 0

    task_pos = {}
    deps_map = {}
    for t in mdp.get("tasks", []):
        tid = t.get("id")
        pos = t.get("pos")
        if tid and isinstance(pos, list) and len(pos) == 2:
            task_pos[tid] = tuple(pos)
        deps_map[tid] = t.get("deps", [])

    a1_tasks: list[str] = []
    a2_tasks: list[str] = []
    a3_tasks: list[str] = []
    seen: set[str] = set()
    for s in steps:
        action = s.get("action")
        if isinstance(action, str) and action.startswith("start_task_"):
            parts = action.split("_")
            if len(parts) >= 4:
                agent = parts[2]
                tid = parts[3]
                if tid not in seen:
                    if agent == "a2":
                        a2_tasks.append(tid)
                    elif agent == "a3":
                        a3_tasks.append(tid)
                    else:
                        a1_tasks.append(tid)
                    seen.add(tid)

    if not (a1_tasks or a2_tasks or a3_tasks):
        order = _topo_order(list(task_pos.keys()), deps_map)
        a1_tasks = order[:]

    def build_segments(agent_key: str, assigned: list[str]) -> list[dict]:
        segments = []
        if not assigned:
            return segments
        assigned_iter = iter(assigned)
        current_target = next(assigned_iter, None)
        if not current_target:
            return segments
        buf = []
        last_xy = None
        for step_idx, s in enumerate(steps):
            a = s.get(agent_key)
            if not isinstance(a, dict):
                continue
            x_mm = a.get("x_mm")
            y_mm = a.get("y_mm")
            t_val = s.get("t", step_idx)
            if isinstance(x_mm, (int, float)) and isinstance(y_mm, (int, float)):
                pt = {"t": t_val, "x": x_mm, "y": y_mm}
                xy_pair = (a.get("x"), a.get("y"))
                if xy_pair != last_xy:
                    buf.append(pt)
                    last_xy = xy_pair
            tgt = task_pos.get(current_target)
            if tgt and (a.get("x"), a.get("y")) == tuple(tgt):
                if buf:
                    segments.append({"before": current_target, "points": buf})
                else:
                    if isinstance(x_mm, (int, float)) and isinstance(y_mm, (int, float)):
                        segments.append({
                            "before": current_target,
                            "points": [{"t": 0, "x": x_mm, "y": y_mm}],
                        })
                buf = []
                current_target = next(assigned_iter, None)
                if not current_target:
                    break
        return segments

    a1_segments = build_segments("a1", a1_tasks)
    a2_segments = build_segments("a2", a2_tasks)
    a3_segments = build_segments("a3", a3_tasks)

    plan = []
    if a3_tasks:
        plan.append({"actor": "KukaPlatform", "tasks": a3_tasks, "path": a3_segments})
    elif a2_tasks:
        plan.append({"actor": "KukaPlatform", "tasks": a2_tasks, "path": a2_segments})
    if a1_tasks:
        plan.append({"actor": "Human1", "tasks": a1_tasks, "path": a1_segments})
    if a2_tasks and a3_tasks:
        plan.append({"actor": "Human2", "tasks": a2_tasks, "path": a2_segments})

    tasks_out = tasks_src.copy()
    tasks_out["plan"] = plan
    out_path = os.path.join(problem_dir, "taskList.with_plan.json")
    try:
        with open(out_path, "w") as f:
            json.dump(tasks_out, f, indent=2)
    except Exception:
        pass

def _topo_order(task_ids: list[str], deps_map: Dict[str, list]) -> list[str]:
    indeg = {t: 0 for t in task_ids}
    for t, deps in deps_map.items():
        for d in deps:
            if d in indeg:
                indeg[t] += 1
    queue = [t for t, d in indeg.items() if d == 0]
    order = []
    adj = {t: [] for t in task_ids}
    for t, deps in deps_map.items():
        for d in deps:
            if d in adj:
                adj[d].append(t)
    while queue:
        u = queue.pop(0)
        order.append(u)
        for v in adj.get(u, []):
            indeg[v] -= 1
            if indeg[v] == 0:
                queue.append(v)
    if len(order) < len(task_ids):
        for t in task_ids:
            if t not in order:
                order.append(t)
    return order
