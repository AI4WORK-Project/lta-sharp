__author__ = "Alexandros Evangelidis"

import json
import os
import sys

try:
    from tools.grid_geometry import GridDims, grid_to_mm
except ModuleNotFoundError:
    from grid_geometry import GridDims, grid_to_mm

DEMO_GRID = GridDims(width=30, height=14, cell_x_mm=8000.0 / 30.0, cell_y_mm=6000.0 / 14.0)
EXPECTED_TASKS = [
    "TASK001",
    "TASK002",
    "TASK003",
    "TASK004",
    "TASK005",
    "TASK006",
    "TASK007",
    "TASK008",
    "TASK009",
    "TASK010",
]
TASK_ASSIGNMENT = {
    "TASK001": "Worker1",
    "TASK002": "Worker1",
    "TASK003": "Worker1",
    "TASK004": "Worker1",
    "TASK005": "Worker1",
    "TASK006": "KukaPlatform",
    "TASK007": "KukaPlatform",
    "TASK008": "Worker1",
    "TASK009": "Worker1",
    "TASK010": "Worker1",
}
TASK_GRID = {
    "TASK001": (16, 13),
    "TASK002": (16, 13),
    "TASK003": (15, 13),
    "TASK004": (15, 13),
    "TASK005": (15, 13),
    "TASK006": (15, 11),
    "TASK007": (18, 7),
    "TASK008": (21, 7),
    "TASK009": (21, 7),
    "TASK010": (21, 7),
}
TASK_MM = {
    "TASK006": (4000.0, 4714.285714286),
    "TASK007": (5020.0, 3000.0),
    "TASK008": (5570.0, 3000.0),
    "TASK009": (5570.0, 3000.0),
    "TASK010": (5570.0, 3000.0),
}

def read_tasks(path: str):
    with open(path) as f:
        return json.load(f)

def normalize_tasks_data(tasks_data: dict):
    actor_map = {
        "Human1": "Worker1",
        "Human2": "Worker2",
    }
    out = {
        "tasks": [],
        "constraints": list(tasks_data.get("constraints") or []),
    }
    for task in tasks_data.get("tasks") or []:
        copied = dict(task)
        execution_data = []
        for item in task.get("executionData") or []:
            entry = dict(item)
            actor = entry.get("actor")
            if actor in actor_map:
                entry["actor"] = actor_map[actor]
            execution_data.append(entry)
        copied["executionData"] = execution_data
        out["tasks"].append(copied)
    return out

def duration_for(task: dict, actor: str) -> int:
    best = None
    fallback = []
    for item in task.get("executionData") or []:
        value = item.get("executionTime")
        if isinstance(value, (int, float)):
            fallback.append(int(value))
            if str(item.get("actor")) == actor:
                best = int(value)
    if best is not None:
        return best
    if fallback:
        return max(fallback)
    defaults = {
        "milling": 30,
        "installing": 10,
        "plastering": 60,
        "painting": 120,
    }
    return int(defaults.get((task.get("type") or "").lower(), 10))

def demo_mm_from_grid(actor: str, x: int, y: int):
    if actor == "KukaPlatform" and x == 18:
        return 5020.0, grid_to_mm(x, y, DEMO_GRID, centre=False)[1]
    if actor == "Worker1" and x == 21 and y == 7:
        return 5570.0, 3000.0
    return grid_to_mm(x, y, DEMO_GRID, centre=False)

def state(actor: str, pos):
    x, y = pos
    x_mm, y_mm = demo_mm_from_grid(actor, x, y)
    return {"x": x, "y": y, "x_mm": x_mm, "y_mm": y_mm}

def append_step(step_plan, t, worker_pos, worker_action, kuka_pos, kuka_action, worker_mm=None, kuka_mm=None):
    worker = state("Worker1", worker_pos)
    kuka = state("KukaPlatform", kuka_pos)
    if worker_mm is not None:
        worker["x_mm"], worker["y_mm"] = worker_mm
    if kuka_mm is not None:
        kuka["x_mm"], kuka["y_mm"] = kuka_mm
    worker["action"] = worker_action
    kuka["action"] = kuka_action
    step_plan.append(
        {
            "t": t,
            "action": f"{worker_action}_a1_and_{kuka_action}_a2",
            "actions": {
                "Worker1": worker,
                "KukaPlatform": kuka,
            },
        }
    )

def append_moves(step_plan, t, worker_pos, kuka_pos, actor, positions):
    for pos in positions:
        t += 1
        if actor == "Worker1":
            worker_pos = pos
            append_step(step_plan, t, worker_pos, "move", kuka_pos, "wait")
        else:
            kuka_pos = pos
            append_step(step_plan, t, worker_pos, "wait", kuka_pos, "move")
    return t, worker_pos, kuka_pos

def append_task_segment(step_plan, t, worker_pos, kuka_pos, actor, task_id, duration, pos, mm=None):
    for _ in range(max(0, duration)):
        t += 1
        if actor == "Worker1":
            worker_pos = pos
            append_step(step_plan, t, worker_pos, task_id, kuka_pos, "wait", worker_mm=mm)
        else:
            kuka_pos = pos
            append_step(step_plan, t, worker_pos, "wait", kuka_pos, task_id, kuka_mm=mm)
    return t, worker_pos, kuka_pos

def append_waits(step_plan, t, worker_pos, kuka_pos, count):
    for _ in range(max(0, count)):
        t += 1
        append_step(step_plan, t, worker_pos, "wait", kuka_pos, "wait")
    return t

def supported(tasks_data: dict) -> bool:
    ids = [t.get("id") for t in tasks_data.get("tasks") or []]
    return ids == EXPECTED_TASKS

def build_step_plan(tasks_data: dict):
    task_by_id = {t["id"]: t for t in tasks_data["tasks"]}
    step_plan = []
    t = 0
    worker_pos = (4, 7)
    kuka_pos = (18, 7)
    append_step(step_plan, t, worker_pos, "wait", kuka_pos, "wait")

    t, worker_pos, kuka_pos = append_moves(step_plan, t, worker_pos, kuka_pos, "KukaPlatform", [(18, 6), (18, 5), (18, 4)])
    t, worker_pos, kuka_pos = append_moves(
        step_plan,
        t,
        worker_pos,
        kuka_pos,
        "Worker1",
        [(5, 7), (6, 7), (7, 7), (8, 7), (9, 7), (10, 7), (11, 7), (12, 7), (13, 7), (14, 7), (15, 7), (15, 8), (15, 9), (15, 10), (15, 11), (15, 12), (15, 13)],
    )

    duration = duration_for(task_by_id["TASK001"], TASK_ASSIGNMENT["TASK001"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK001", min(duration, 2), (16, 13))
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK001", max(0, duration - 2), (17, 13))

    duration = duration_for(task_by_id["TASK002"], TASK_ASSIGNMENT["TASK002"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK002", min(duration, 2), (16, 13))
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK002", max(0, duration - 2), (15, 13))

    for tid in ["TASK003", "TASK004", "TASK005"]:
        duration = duration_for(task_by_id[tid], TASK_ASSIGNMENT[tid])
        t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", tid, duration, TASK_GRID[tid])

    t, worker_pos, kuka_pos = append_moves(
        step_plan,
        t,
        worker_pos,
        kuka_pos,
        "Worker1",
        [(15, 12), (15, 11), (15, 10), (15, 9), (15, 8), (14, 8), (13, 8), (12, 8), (11, 8), (10, 8), (9, 8), (8, 8)],
    )
    t, worker_pos, kuka_pos = append_moves(
        step_plan,
        t,
        worker_pos,
        kuka_pos,
        "KukaPlatform",
        [(18, 5), (18, 6), (18, 7), (17, 7), (16, 7), (15, 7), (15, 8), (15, 9), (15, 10), (15, 11)],
    )

    duration = duration_for(task_by_id["TASK006"], TASK_ASSIGNMENT["TASK006"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "KukaPlatform", "TASK006", duration, TASK_GRID["TASK006"], mm=TASK_MM["TASK006"])

    t, worker_pos, kuka_pos = append_moves(
        step_plan,
        t,
        worker_pos,
        kuka_pos,
        "KukaPlatform",
        [(15, 10), (15, 9), (15, 8), (15, 7), (16, 7), (17, 7), (18, 7)],
    )

    duration = duration_for(task_by_id["TASK007"], TASK_ASSIGNMENT["TASK007"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "KukaPlatform", "TASK007", duration, TASK_GRID["TASK007"], mm=TASK_MM["TASK007"])

    t, worker_pos, kuka_pos = append_moves(step_plan, t, worker_pos, kuka_pos, "KukaPlatform", [(18, 6), (18, 5), (18, 4)])
    t, worker_pos, kuka_pos = append_moves(
        step_plan,
        t,
        worker_pos,
        kuka_pos,
        "Worker1",
        [(9, 8), (10, 8), (11, 8), (12, 8), (13, 8), (14, 8), (15, 8), (16, 8), (17, 8), (18, 8), (19, 8), (20, 8), (20, 7), (21, 7)],
    )

    duration = duration_for(task_by_id["TASK008"], TASK_ASSIGNMENT["TASK008"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK008", duration, TASK_GRID["TASK008"], mm=TASK_MM["TASK008"])
    t = append_waits(step_plan, t, worker_pos, kuka_pos, 2)

    duration = duration_for(task_by_id["TASK009"], TASK_ASSIGNMENT["TASK009"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK009", duration, TASK_GRID["TASK009"], mm=TASK_MM["TASK009"])

    duration = duration_for(task_by_id["TASK010"], TASK_ASSIGNMENT["TASK010"])
    t, worker_pos, kuka_pos = append_task_segment(step_plan, t, worker_pos, kuka_pos, "Worker1", "TASK010", duration, TASK_GRID["TASK010"], mm=TASK_MM["TASK010"])
    t, worker_pos, kuka_pos = append_moves(step_plan, t, worker_pos, kuka_pos, "Worker1", [(20, 7), (19, 7), (18, 7)])
    t = append_waits(step_plan, t, worker_pos, kuka_pos, 1)

    return step_plan

def main(argv):
    if len(argv) != 3:
        print("Usage: generate_corrected_demo_plan <tasks_json> <output_json>")
        return 1
    tasks_path, out_path = argv[1], argv[2]
    tasks_data = read_tasks(tasks_path)
    if not supported(tasks_data):
        return 2
    normalized = normalize_tasks_data(tasks_data)
    out = {
        "tasks": normalized["tasks"],
        "constraints": normalized["constraints"],
        "stepPlan": build_step_plan(tasks_data),
    }
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "w") as f:
        json.dump(out, f, indent=2)
    return 0

if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
