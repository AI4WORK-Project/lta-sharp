__author__ = "Alexandros Evangelidis"

import json
import sys
from pathlib import Path
from typing import Dict, List, Tuple, Any

class TTStoPRISMTransformer:
    def __init__(self):
        self.grid_width = 40
        self.grid_height = 14
        self.cell_size_x = 200
        self.cell_size_y = 428.57

        self.building_width = 8000
        self.building_height = 6000
        self.mm_origin_x = 0.0
        self.mm_origin_y = 0.0
        self.footprints = {}
        self.room_id_to_bounds: Dict[str, Tuple[int, int, int, int]] = {}

        self.skill_to_prob = {
            "HIGH": 0.95,
            "MEDIUM": 0.85,
            "LOW": 0.70
        }

        self.task_energy_multiplier = {
            "milling": {"human": 30, "robot": 50},
            "installing": {"human": 20, "robot": 40},
            "plastering": {"human": 25, "robot": 60},
            "painting": {"human": 35, "robot": 70}
        }

    def mm_to_grid(self, x_mm: float, y_mm: float) -> Tuple[int, int]:
        x_rel = float(x_mm) - float(self.mm_origin_x)
        y_rel = float(y_mm) - float(self.mm_origin_y)
        grid_x = int(x_rel / self.cell_size_x)
        grid_y = int(y_rel / self.cell_size_y)
        grid_x = max(0, min(grid_x, self.grid_width-1))
        grid_y = max(0, min(grid_y, self.grid_height-1))
        return grid_x, grid_y

    def project_wall_to_floor(self, wall_x: float, wall_y: float, wall_angle: float, task_pos: Dict) -> Tuple[int, int]:

        room_bounds = getattr(self, "room_bounds_grid", [])
        grid_x = self.grid_width // 2
        grid_y = self.grid_height // 2

        if room_bounds:
            bw = max(self.building_width, 1)
            wx = max(0.0, min(float(wall_x), bw))
            idx = int((wx / bw) * len(room_bounds))
            if idx >= len(room_bounds):
                idx = len(room_bounds) - 1
            rx0, rx1 = room_bounds[idx]
            room_width = max(0, rx1 - rx0)
            local_x_mm = float(task_pos.get("x", 0))
            offset = 0
            if room_width > 2:
                norm = max(0.0, min(local_x_mm / 2000.0, 1.0))
                offset = int((room_width - 2) * (norm - 0.5))
            grid_x = max(rx0, min((rx0 + rx1) // 2 + offset, rx1))

        bh = max(self.building_height, 1)
        frac_y = max(0.0, min(float(wall_y) / bh, 1.0))
        base = int(self.grid_height * 0.5)
        span = max(1, int(self.grid_height * 0.2))
        grid_y = max(0, min(base + int((frac_y - 0.5) * span), self.grid_height - 1))

        return grid_x, grid_y

    def transform_building(self, tts_building: Dict) -> Dict:
        rooms = []
        doors = []
        footprints_out = []

        min_x = float("inf")
        min_y = float("inf")
        max_x = 0.0
        max_y = 0.0
        for storey in tts_building.get("storeys", []):
            for room in storey.get("rooms", []):
                for point in room.get("points", []):
                    x = float(point.get("x", 0))
                    y = float(point.get("y", 0))
                    min_x = min(min_x, x)
                    min_y = min(min_y, y)
                    max_x = max(max_x, x)
                    max_y = max(max_y, y)

        if min_x != float("inf"):
            self.mm_origin_x = float(min_x)
        if min_y != float("inf"):
            self.mm_origin_y = float(min_y)
        width_mm = float(max_x - min_x) if max_x > min_x else float(max_x)
        height_mm = float(max_y - min_y) if max_y > min_y else float(max_y)

        if width_mm > 0:
            self.building_width = width_mm
        if height_mm > 0:
            self.building_height = height_mm

        if self.cell_size_x == 200 and self.building_width > 0:
            self.cell_size_x = self.building_width / self.grid_width
        if self.cell_size_y is None and self.building_height > 0:
            self.cell_size_y = self.building_height / self.grid_height
        elif self.cell_size_y is None:
            self.cell_size_y = 428.57

        for storey in tts_building.get("storeys", []):
            for idx, room in enumerate(storey.get("rooms", [])):
                room_id = room.get("roomID", f"R{idx+1:02d}")
                points = room.get("points", [])

                if points:
                    x_coords = [p["x"] for p in points]
                    y_coords = [p["y"] for p in points]

                    min_x_grid, min_y_grid = self.mm_to_grid(min(x_coords), min(y_coords))
                    max_x_grid, max_y_grid = self.mm_to_grid(max(x_coords), max(y_coords))

                    rooms.append({
                        "id": room_id,
                        "bounds": [min_x_grid, min_y_grid, max_x_grid, max_y_grid]
                    })
                    self.room_id_to_bounds[str(room_id)] = (min_x_grid, min_y_grid, max_x_grid, max_y_grid)

            for wall in storey.get("walls", []):
                wall_id = wall.get("wallID")
                fp = wall.get("footprint") or {}
                if wall_id and fp:
                    self.footprints[wall_id] = fp
                    try:
                        angle = float(fp.get("angleZ", 0))
                        footprints_out.append({
                            "wallID": wall_id,
                            "origin": {"x": float(fp.get("origin_X", 0)), "y": float(fp.get("origin_Y", 0))},
                            "size": {"x": float(fp.get("size_X", 0)), "y": float(fp.get("size_Y", 0))},
                            "angle": angle,
                            "openings": [
                                {
                                    "local_origin_x": float(op.get("local_origin_X", 0)),
                                    "size_x": float(op.get("size_X", 0))
                                }
                                for op in (fp.get("openings") or [])
                                if isinstance(op, dict)
                            ],
                        })
                    except Exception:
                        pass
                openings = (fp.get("openings") or []) if isinstance(fp, dict) else []
                if openings:
                    try:
                        angle = float(fp.get("angleZ", 0)) % 180.0
                    except Exception:
                        angle = 0.0
                    for op in openings:
                        try:
                            local_x = float(op.get("local_origin_X", 0))
                            size_x = float(op.get("size_X", 0))
                            if abs(angle - 90.0) < 1e-6:
                                x_mm = float(fp.get("origin_X", 0))
                                y0_mm = float(fp.get("origin_Y", 0)) + local_x
                                y1_mm = y0_mm + size_x
                                at_x, _ = self.mm_to_grid(x_mm, y0_mm)
                                _, y0 = self.mm_to_grid(x_mm, y0_mm)
                                _, y1 = self.mm_to_grid(x_mm, y1_mm)
                                y_min = max(0, min(y0, y1))
                                y_max = min(self.grid_height - 1, max(y0, y1))
                                doors.append({
                                    "id": f"D{len(doors)+1:02d}",
                                    "at_x": max(0, min(at_x, self.grid_width - 1)),
                                    "y_range": [y_min, y_max],
                                })
                            else:
                                y_mm = float(fp.get("origin_Y", 0))
                                x0_mm = float(fp.get("origin_X", 0)) + local_x
                                x1_mm = x0_mm + size_x
                                x0, _ = self.mm_to_grid(x0_mm, y_mm)
                                x1, _ = self.mm_to_grid(x1_mm, y_mm)
                                at_x = max(0, min(int((x0 + x1) / 2), self.grid_width - 1))
                                _, y = self.mm_to_grid(x0_mm, y_mm)
                                y0 = max(0, min(y - 1, self.grid_height - 1))
                                y1 = max(0, min(y + 1, self.grid_height - 1))
                                doors.append({
                                    "id": f"D{len(doors)+1:02d}",
                                    "at_x": at_x,
                                    "y_range": [min(y0, y1), max(y0, y1)],
                                })
                        except Exception:
                            continue
                for map_item in wall.get("map", []):
                    if map_item.get("type") == "allowed":
                        start = map_item.get("start", {})
                        door_x, _ = self.mm_to_grid(start.get("x", 0), start.get("y", 0))
                        doors.append({
                            "id": f"D{len(doors)+1:02d}",
                            "at_x": max(0, min(door_x, self.grid_width - 1)),
                            "y_range": [5, 8]
                        })

        if rooms and len(rooms) > 1:
            door_y_min = max(0, int(self.grid_height * 0.35))
            door_y_max = min(int(self.grid_height * 0.65), self.grid_height - 1)
            def has_door_at(x_pos: int) -> bool:
                for door in doors:
                    try:
                        if abs(int(door.get("at_x", -999)) - int(x_pos)) <= 1:
                            return True
                    except Exception:
                        continue
                return False

            next_id = 1 if not doors else (
                max([int(str(door.get("id", "D0")).lstrip("D") or 0) for door in doors] + [0]) + 1
            )
            for i in range(len(rooms) - 1):
                wall_x = max(0, min(int(rooms[i]["bounds"][2]), self.grid_width - 1))
                if not has_door_at(wall_x):
                    doors.append({
                        "id": f"D{next_id:02d}",
                        "at_x": wall_x,
                        "y_range": [door_y_min, door_y_max]
                    })
                    next_id += 1

        self.room_bounds_grid = [(r["bounds"][0], r["bounds"][2]) for r in rooms]

        return {
            "gridSize": {"width": self.grid_width, "height": self.grid_height},
            "rooms": rooms,
            "doors": doors,
            "footprints": footprints_out,
            "mmExtents": {
                "min_x": 0.0 if min_x == float("inf") else float(min_x),
                "min_y": 0.0 if min_y == float("inf") else float(min_y),
                "max_x": float(max_x),
                "max_y": float(max_y),
            },
        }

    def transform_tasks(self, tts_tasks: Dict, robot_success: float = 0.85,
                       human_energy: int = 2, robot_energy: int = 5,
                       split_humans: bool = False,
                       robot_task_cost: int | None = 10) -> Dict:

        mv = tts_tasks.get("moveEnergy") or {}
        if isinstance(mv, dict):
            try:
                human_energy = int(mv.get("human", human_energy))
                robot_energy = int(mv.get("robot", robot_energy))
            except Exception:
                pass
        amv = tts_tasks.get("agentMoveEnergy") or {}
        if isinstance(amv, dict):
            try:
                human_energy = int(amv.get("a1", human_energy))
                robot_energy = int(amv.get("a2", robot_energy))
            except Exception:
                pass
        mid_y = max(1, min(int(self.grid_height * 0.5), self.grid_height - 2))
        human1_init_x = max(1, int(self.grid_width * 0.15))
        human2_init_x = max(1, int(self.grid_width * 0.25))
        robot_init_x = min(self.grid_width - 2, int(self.grid_width * 0.85))
        human1_init_y = mid_y
        human2_init_y = max(1, min(mid_y + 1, self.grid_height - 2))
        robot_init_y = mid_y

        if split_humans:
            agents = [
                {
                    "id": "a1",
                    "type": "human",
                    "init": [human1_init_x, human1_init_y],
                    "move_success": 1.0,
                    "move_energy": human_energy
                },
                {
                    "id": "a2",
                    "type": "human",
                    "init": [human2_init_x, human2_init_y],
                    "move_success": 1.0,
                    "move_energy": human_energy
                },
                {
                    "id": "a3",
                    "type": "robot",
                    "init": [robot_init_x, robot_init_y],
                    "move_success": robot_success,
                    "move_energy": robot_energy
                }
            ]
        else:
            agents = [
                {
                    "id": "a1",
                    "type": "human",
                    "init": [human1_init_x, human1_init_y],
                    "move_success": 1.0,
                    "move_energy": human_energy
                },
                {
                    "id": "a2",
                    "type": "robot",
                    "init": [robot_init_x, robot_init_y],
                    "move_success": robot_success,
                    "move_energy": robot_energy
                }
            ]

        tasks = []
        task_deps = {}

        for constraint in tts_tasks.get("constraints", []):
            if constraint.get("type") == "follows":
                task_id = constraint.get("taskId")
                requires = constraint.get("requires", [])
                task_deps[task_id] = requires

        for tts_task in tts_tasks.get("tasks", []):
            task_id = tts_task.get("id", "")
            task_type = tts_task.get("type", "")
            task_data = tts_task.get("taskData", {})
            exec_data = tts_task.get("executionData", [])

            wall_face = task_data.get("wallFace", {})
            wall_pos = wall_face.get("globalPosition", {})
            wall_x = wall_pos.get("x", 4000)
            wall_y = wall_pos.get("y", 6000)
            wall_angle = wall_face.get("angleZ", 0)

            task_pos = task_data.get("position", task_data.get("socket", {}).get("position", {}))

            grid_x, grid_y = self.project_wall_to_floor(wall_x, wall_y, wall_angle, task_pos)

            costs: Dict[str, int] = {}
            energy: Dict[str, int] = {}
            probs: Dict[str, float] = {}

            agg = {
                "human1": {"p": None, "t": None, "e": None},
                "human2": {"p": None, "t": None, "e": None},
                "human": {"p": None, "t": None, "e": None},
                "robot": {"p": None, "t": None, "e": None},
            }

            def upd(slot: str, p_val, t_val, e_val):
                rec = agg[slot]
                if p_val is not None:
                    rec["p"] = p_val if rec["p"] is None else max(rec["p"], p_val)
                if isinstance(t_val, (int, float)):
                    rec["t"] = int(t_val) if rec["t"] is None else min(rec["t"], int(t_val))
                if isinstance(e_val, (int, float)):
                    rec["e"] = int(e_val) if rec["e"] is None else min(rec["e"], int(e_val))

            for exec_item in exec_data:
                actor = (exec_item.get("actor", "") or "").lower()
                skill = exec_item.get("skillLevel")
                exec_time = exec_item.get("executionTime")
                e_item = exec_item.get("energy") if isinstance(exec_item.get("energy"), int) else exec_item.get("energyCost")
                try:
                    e_val = int(e_item) if isinstance(e_item, (int, float)) else None
                except Exception:
                    e_val = None
                p_val = self.skill_to_prob.get(skill, 0.85)

                if "kuka" in actor or "robot" in actor:
                    upd("robot", p_val, exec_time, e_val)
                elif "human1" in actor:
                    upd("human1", p_val, exec_time, e_val)
                elif "human2" in actor:
                    upd("human2", p_val, exec_time, e_val)
                elif "human" in actor:
                    if split_humans:
                        upd("human1", p_val, exec_time, e_val)
                        upd("human2", p_val, exec_time, e_val)
                    else:
                        upd("human", p_val, exec_time, e_val)
                elif "worker1" in actor:
                    upd("human1", p_val, exec_time, e_val)
                elif "worker2" in actor:
                    upd("human2", p_val, exec_time, e_val)
                elif "worker" in actor:
                    if split_humans:
                        upd("human1", p_val, exec_time, e_val)
                        upd("human2", p_val, exec_time, e_val)
                    else:
                        upd("human", p_val, exec_time, e_val)

            if split_humans:
                if agg["human1"]["p"] is not None:
                    probs["a1"] = agg["human1"]["p"]
                    energy["a1"] = agg["human1"]["e"] if agg["human1"]["e"] is not None else self.task_energy_multiplier.get(task_type, {}).get("human", 30)
                    if agg["human1"]["t"] is not None:
                        costs["a1"] = agg["human1"]["t"]
                if agg["human2"]["p"] is not None:
                    probs["a2"] = agg["human2"]["p"]
                    energy["a2"] = agg["human2"]["e"] if agg["human2"]["e"] is not None else self.task_energy_multiplier.get(task_type, {}).get("human", 30)
                    if agg["human2"]["t"] is not None:
                        costs["a2"] = agg["human2"]["t"]
                if agg["robot"]["p"] is not None:
                    probs["a3"] = agg["robot"]["p"]
                    energy["a3"] = agg["robot"]["e"] if agg["robot"]["e"] is not None else self.task_energy_multiplier.get(task_type, {}).get("robot", 50)
                    if agg["robot"]["t"] is not None:
                        costs["a3"] = agg["robot"]["t"]
                    if robot_task_cost is not None and probs.get("a3", 0) > 0 and "a3" not in costs:
                        try:
                            costs["a3"] = int(robot_task_cost)
                        except Exception:
                            pass
            else:
                def merge_human_slot():
                    p_vals = [v for v in (agg["human"]["p"], agg["human1"]["p"], agg["human2"]["p"]) if v is not None]
                    t_vals = [v for v in (agg["human"]["t"], agg["human1"]["t"], agg["human2"]["t"]) if v is not None]
                    e_vals = [v for v in (agg["human"]["e"], agg["human1"]["e"], agg["human2"]["e"]) if v is not None]
                    p = max(p_vals) if p_vals else None
                    t = min(t_vals) if t_vals else None
                    e = min(e_vals) if e_vals else None
                    return p, t, e

                hp, ht, he = merge_human_slot()
                if hp is not None:
                    probs["a1"] = hp
                    energy["a1"] = he if he is not None else self.task_energy_multiplier.get(task_type, {}).get("human", 30)
                    if ht is not None:
                        costs["a1"] = ht
                if agg["robot"]["p"] is not None:
                    probs["a2"] = agg["robot"]["p"]
                    energy["a2"] = agg["robot"]["e"] if agg["robot"]["e"] is not None else self.task_energy_multiplier.get(task_type, {}).get("robot", 50)
                    if agg["robot"]["t"] is not None:
                        costs["a2"] = agg["robot"]["t"]
                    if robot_task_cost is not None and probs.get("a2", 0) > 0 and "a2" not in costs:
                        try:
                            costs["a2"] = int(robot_task_cost)
                        except Exception:
                            pass

            tasks.append({
                "id": task_id,
                "name": f"{task_type.capitalize()} task",
                "pos": [grid_x, grid_y],
                "deps": task_deps.get(task_id, []),
                "costs": costs,
                "energy": energy,
                "probs": probs
            })

        return {
            "agents": agents,
            "tasks": tasks,
            "optimization": {
                "time_weight": 0.7,
                "energy_weight": 0.3
            }
        }

    def generate_prism_model(self, building: Dict, tasks: Dict, full_model: bool = False) -> str:

        if full_model:
            from tools.generate_full_prism_model import PRISMModelGenerator
            generator = PRISMModelGenerator(building, tasks)
            return generator.generate_model()

        lines = ["mdp", ""]

        grid = building["gridSize"]
        lines.append(f"const int MAXX = {grid['width'] - 1};")
        lines.append(f"const int MAXY = {grid['height'] - 1};")
        lines.append("")

        for room in building["rooms"]:
            rid = room["id"]
            bounds = room["bounds"]
            lines.append(f"const int {rid}_X_MIN = {bounds[0]};")
            lines.append(f"const int {rid}_X_MAX = {bounds[2]};")
        lines.append("")

        for door in building["doors"]:
            did = door["id"]
            lines.append(f"const int {did}_X = {door['at_x']};")
            lines.append(f"const int {did}_Y_MIN = {door['y_range'][0]};")
            lines.append(f"const int {did}_Y_MAX = {door['y_range'][1]};")
        lines.append("")

        for task in tasks["tasks"]:
            tid = task["id"]
            pos = task["pos"]
            lines.append(f"const int TASK_{tid}_LOC_X = {pos[0]};")
            lines.append(f"const int TASK_{tid}_LOC_Y = {pos[1]};")
        lines.append("")

        return "\n".join(lines)

def main():
    import argparse

    parser = argparse.ArgumentParser(description='Transform TTS JSON files to PRISM model format')

    parser.add_argument('building_file', type=str,
                       help='Path to TTS building JSON file')
    parser.add_argument('tasks_file', type=str,
                       help='Path to TTS tasks JSON file')

    parser.add_argument('-o', '--output-dir', type=str, default='.',
                       help='Output directory (default: current dir)')
    parser.add_argument('--grid-width', type=int, default=40,
                       help='Grid width in cells (default: 40)')
    parser.add_argument('--grid-height', type=int, default=14,
                       help='Grid height in cells (default: 14)')

    parser.add_argument('--cell-size', type=float, default=200,
                       help='Cell size in mm (default: 200)')

    parser.add_argument('--robot-success', type=float, default=0.85,
                       help='Robot movement success probability (default: 0.85)')
    parser.add_argument('--human-energy', type=int, default=2,
                       help='Human movement energy cost (default: 2)')
    parser.add_argument('--robot-energy', type=int, default=5,
                       help='Robot movement energy cost (default: 5)')

    parser.add_argument('--config', type=str,
                       help='Optional config JSON file for skill/energy mappings')

    parser.add_argument('--full-prism', action='store_true',
                       help='Generate complete PRISM model with modules and rewards')
    parser.add_argument('--split-humans', action='store_true',
                       help='Use 3 agents: a1=Worker1, a2=Worker2, a3=Robot')

    args = parser.parse_args()

    tts_building_path = Path(args.building_file)
    tts_tasks_path = Path(args.tasks_file)

    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    grid_building_path = output_dir / "grid_building.json"
    mdp_tasks_path = output_dir / "tasks_mdp_ready.json"
    prism_model_path = output_dir / "model_generated.prism"

    transformer = TTStoPRISMTransformer()

    transformer.grid_width = args.grid_width
    transformer.grid_height = args.grid_height
    transformer.cell_size_x = args.cell_size
    transformer.cell_size_y = None

    if args.config:
        with open(args.config) as f:
            config = json.load(f)
            transformer.skill_to_prob = config.get("skill_to_success", transformer.skill_to_prob)
            transformer.task_energy_multiplier = config.get("task_type_energy", transformer.task_energy_multiplier)

    with open(tts_building_path) as f:
        tts_building = json.load(f)

    with open(tts_tasks_path) as f:
        lines = f.readlines()
        clean_lines = []
        for line in lines:
            if '#' in line:
                line = line[:line.index('#')]
            if '//' in line:
                line = line[:line.index('//')]
            clean_lines.append(line.rstrip() + '\n')
        content = ''.join(clean_lines)
        import re
        content = re.sub(r',(\s*[}\]])', r'\1', content)
        tts_tasks = json.loads(content)

    print("Transforming building...")
    grid_building = transformer.transform_building(tts_building)
    with open(grid_building_path, 'w') as f:
        json.dump(grid_building, f, indent=2)
    print(f"Saved grid building to {grid_building_path}")

    print("Transforming tasks...")
    mdp_tasks = transformer.transform_tasks(tts_tasks,
                                           robot_success=args.robot_success,
                                           human_energy=args.human_energy,
                                           robot_energy=args.robot_energy,
                                           split_humans=args.split_humans)
    with open(mdp_tasks_path, 'w') as f:
        json.dump(mdp_tasks, f, indent=2)
    print(f"Saved MDP tasks to {mdp_tasks_path}")

    print(f"Generating {'complete' if args.full_prism else 'partial'} PRISM model...")
    prism_model = transformer.generate_prism_model(grid_building, mdp_tasks, full_model=args.full_prism)
    with open(prism_model_path, 'w') as f:
        f.write(prism_model)

    if args.full_prism:
        print(f"Saved COMPLETE PRISM model to {prism_model_path}")
        print(f"Model has {len(prism_model.splitlines())} lines with full modules, rewards, and labels")
    else:
        print(f"Saved partial PRISM model to {prism_model_path} (constants only)")
        print("Use --full-prism flag to generate complete model with modules and rewards")

if __name__ == "__main__":
    main()
