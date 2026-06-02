__author__ = "Alexandros Evangelidis"

import json
import sys
import math
import os
from pathlib import Path
from typing import Dict, List, Set, Tuple

class PRISMModelGenerator:
    def __init__(self, building: Dict, tasks: Dict):
        self.building = building
        self.tasks = tasks
        self.agents = tasks["agents"]
        self.task_list = tasks["tasks"]

        self.grid_width = building["gridSize"]["width"]
        self.grid_height = building["gridSize"]["height"]

        self.rooms = building["rooms"]
        self.doors = building["doors"]
        self.footprints = building.get("footprints") or []
        self.mm_extents = building.get("mmExtents") or {}

        try:
            min_x = float(self.mm_extents.get("min_x", 0.0))
            min_y = float(self.mm_extents.get("min_y", 0.0))
            max_x = float(self.mm_extents.get("max_x", 0.0))
            max_y = float(self.mm_extents.get("max_y", 0.0))
            if max_x > min_x and max_y > min_y and self.grid_width > 0 and self.grid_height > 0:
                self.cell_x_mm = (max_x - min_x) / float(self.grid_width)
                self.cell_y_mm = (max_y - min_y) / float(self.grid_height)
            else:
                self.cell_x_mm = None
                self.cell_y_mm = None
        except Exception:
            self.cell_x_mm = None
            self.cell_y_mm = None

        try:
            self.robot_radius_mm = float(os.environ.get("ROBOT_RADIUS_MM", "875"))
        except Exception:
            self.robot_radius_mm = 875.0
        try:
            self.human_radius_mm = float(os.environ.get("HUMAN_RADIUS_MM", "300"))
        except Exception:
            self.human_radius_mm = 300.0
        try:
            self.min_sep_mm = float(os.environ.get("MIN_SEP_MM", str(self.robot_radius_mm + self.human_radius_mm)))
        except Exception:
            self.min_sep_mm = self.robot_radius_mm + self.human_radius_mm

        def _ceil_div(a, b):
            try:
                return int(math.ceil(a / b))
            except Exception:
                return 1
        cx = self.cell_x_mm if self.cell_x_mm else 1.0
        cy = self.cell_y_mm if self.cell_y_mm else 1.0
        self.robot_buffer_cells_x = max(1, _ceil_div(self.min_sep_mm, cx))
        self.robot_buffer_cells_y = max(1, _ceil_div(self.min_sep_mm, cy))

        min_x = float(self.mm_extents.get("min_x", 0.0))
        min_y = float(self.mm_extents.get("min_y", 0.0))
        max_x = float(self.mm_extents.get("max_x", 0.0))
        max_y = float(self.mm_extents.get("max_y", 0.0))
        x_min_allowed_mm = min_x + self.robot_radius_mm
        x_max_allowed_mm = max_x - self.robot_radius_mm
        y_min_allowed_mm = min_y + self.robot_radius_mm
        y_max_allowed_mm = max_y - self.robot_radius_mm
        main_room_face_mm = None
        try:
            for fp in (self.footprints or []):
                ang = float(fp.get("angle", 0.0)) % 180.0
                if abs(ang - 90.0) > 1e-3:
                    continue
                ox = float(fp.get("origin", {}).get("x", 0.0))
                sy = float(fp.get("size", {}).get("y", 0.0))
                x0 = min(ox, ox + sy)
                x1 = max(ox, ox + sy)
                if (min_x + 0.45*(max_x-min_x)) <= x0 <= (min_x + 0.9*(max_x-min_x)) and sy >= 100.0:
                    main_room_face_mm = x0
                    break
        except Exception:
            main_room_face_mm = None
        if main_room_face_mm is not None:
            x_max_allowed_mm = min(x_max_allowed_mm, main_room_face_mm - self.robot_radius_mm)

        def _ceil_idx(v_mm: float, axis_min: float, cell_mm: float) -> int:
            return max(0, int(math.ceil((v_mm - axis_min) / cell_mm)))
        def _floor_idx(v_mm: float, axis_min: float, cell_mm: float, max_idx: int) -> int:
            return min(max_idx, int(math.floor((v_mm - axis_min) / cell_mm)))
        cx = self.cell_x_mm if self.cell_x_mm else 1.0
        cy = self.cell_y_mm if self.cell_y_mm else 1.0
        self.robot_x_min_idx = _ceil_idx(x_min_allowed_mm, min_x, cx)
        self.robot_x_max_idx = _floor_idx(x_max_allowed_mm, min_x, cx, self.grid_width - 1)
        self.robot_y_min_idx = _ceil_idx(y_min_allowed_mm, min_y, cy)
        self.robot_y_max_idx = _floor_idx(y_max_allowed_mm, min_y, cy, self.grid_height - 1)

        self.block_left: Set[Tuple[int, int]] = set()
        self.block_right: Set[Tuple[int, int]] = set()
        self.block_up: Set[Tuple[int, int]] = set()
        self.block_down: Set[Tuple[int, int]] = set()
        try:
            self._compute_blocked_edges_from_footprints()
        except Exception:
            pass

    def generate_constants(self) -> List[str]:
        lines = []

        lines.append(f"const int MAXX = {self.grid_width - 1};")
        lines.append(f"const int MAXY = {self.grid_height - 1};")
        lines.append("")

        for room in self.rooms:
            rid = room["id"]
            bounds = room["bounds"]
            lines.append(f"const int {rid}_X_MIN = {bounds[0]};")
            lines.append(f"const int {rid}_X_MAX = {bounds[2]};")
        lines.append("")

        for door in self.doors:
            did = door["id"]
            lines.append(f"const int {did}_X = {door['at_x']};")
            lines.append(f"const int {did}_Y_MIN = {door['y_range'][0]};")
            lines.append(f"const int {did}_Y_MAX = {door['y_range'][1]};")
        lines.append("")

        for task in self.task_list:
            tid = task["id"]
            pos = task["pos"]
            lines.append(f"const int {tid}_LOC_X = {pos[0]};")
            lines.append(f"const int {tid}_LOC_Y = {pos[1]};")
        lines.append("")

        lines.append("const int PENDING = 0;")
        lines.append("const int COMPLETE = 2;")
        lines.append("")

        lines.append("const double ALPHA = 0.5;")
        lines.append("const double BETA = 0.5;")
        lines.append("")

        for i, agent in enumerate(self.agents, 1):
            ix, iy = agent["init"]
            if agent.get("type") == "robot":
                ix = max(getattr(self, 'robot_x_min_idx', 0), min(ix, getattr(self, 'robot_x_max_idx', ix)))
                iy = max(getattr(self, 'robot_y_min_idx', 0), min(iy, getattr(self, 'robot_y_max_idx', iy)))
            lines.append(f"const int INIT_X{i} = {ix};")
            lines.append(f"const int INIT_Y{i} = {iy};")
        lines.append("")

        for i, agent in enumerate(self.agents, 1):
            if agent["type"] == "robot":
                lines.append(f"const double P_SUCCESS_A{i} = {agent['move_success']};")
        lines.append("")

        lines.append("const bool ROBOT_SAFETY_BUFFER = true;")
        lines.append(f"const int ROBOT_BUFFER_CELLS_X = {self.robot_buffer_cells_x};")
        lines.append(f"const int ROBOT_BUFFER_CELLS_Y = {self.robot_buffer_cells_y};")
        lines.append("")

        for task in self.task_list:
            tid = task["id"]
            probs = task.get("probs", {})
            for i, agent in enumerate(self.agents, 1):
                aid = f"a{i}"
                if agent["type"] == "robot" and aid in probs and probs[aid] > 0:
                    lines.append(f"const double P_SUCCESS_{tid}_A{i} = {probs[aid]};")
        lines.append("")

        lines.append(f"const int ROBOT_X_MIN = {self.robot_x_min_idx};")
        lines.append(f"const int ROBOT_X_MAX = {self.robot_x_max_idx};")
        lines.append(f"const int ROBOT_Y_MIN = {self.robot_y_min_idx};")
        lines.append(f"const int ROBOT_Y_MAX = {self.robot_y_max_idx};")
        lines.append("")

        return lines

    def generate_tasks_module(self) -> List[str]:
        lines = []
        lines.append("module tasks")

        for task in self.task_list:
            tid = task["id"].lower()
            lines.append(f"    {tid}_status : [0..2] init PENDING;")
        lines.append("")

        for task in self.task_list:
            tid = task["id"]
            tid_var = task["id"].lower()
            deps = task.get("deps", [])
            probs = task.get("probs", {})

            dep_cond = ""
            if deps:
                dep_conditions = []
                for dep in deps:
                    dep_var = dep.lower()
                    dep_conditions.append(f"{dep_var}_status=COMPLETE")
                dep_cond = " & ".join(dep_conditions) + " & "

            for i, agent in enumerate(self.agents, 1):
                aid = f"a{i}"
                if aid not in probs or probs.get(aid, 0) <= 0:
                    continue
                if agent["type"] == "robot":
                    prob_const = f"P_SUCCESS_{tid}_A{i}"
                    lines.append(f"    [start_task_{aid}_{tid}] {dep_cond}{tid_var}_status=PENDING -> " +
                                 f"{prob_const} : ({tid_var}_status'=COMPLETE) + (1-{prob_const}) : ({tid_var}_status'=PENDING);")
                else:
                    lines.append(f"    [start_task_{aid}_{tid}] {dep_cond}{tid_var}_status=PENDING -> ({tid_var}_status'=COMPLETE);")

            lines.append("")

        lines.append("endmodule")
        lines.append("")

        return lines

    def generate_agent_module(self, agent_idx: int) -> List[str]:
        lines = []
        agent = self.agents[agent_idx - 1]
        agent_id = f"a{agent_idx}"
        other_indices = [i for i in range(1, len(self.agents)+1) if i != agent_idx]

        lines.append(f"module agent{agent_idx}")

        init_pos = agent["init"]
        lines.append(f"    x{agent_idx} : [0..MAXX] init INIT_X{agent_idx};")
        lines.append(f"    y{agent_idx} : [0..MAXY] init INIT_Y{agent_idx};")
        lines.append("")

        is_robot = agent["type"] == "robot"
        prob_success = f"P_SUCCESS_A{agent_idx}" if is_robot else "1.0"

        def near_expr(direction: str) -> str:
            parts: List[str] = []
            for j in other_indices:
                if direction == "right":
                    kx = self.robot_buffer_cells_x
                    ky = self.robot_buffer_cells_y
                    parts.append(
                        f"(x{j} >= x{agent_idx}+1-{kx} & x{j} <= x{agent_idx}+1+{kx} & y{j} >= y{agent_idx}-{ky} & y{j} <= y{agent_idx}+{ky})"
                    )
                elif direction == "left":
                    kx = self.robot_buffer_cells_x
                    ky = self.robot_buffer_cells_y
                    parts.append(
                        f"(x{j} >= x{agent_idx}-1-{kx} & x{j} <= x{agent_idx}-1+{kx} & y{j} >= y{agent_idx}-{ky} & y{j} <= y{agent_idx}+{ky})"
                    )
                elif direction == "up":
                    kx = self.robot_buffer_cells_x
                    ky = self.robot_buffer_cells_y
                    parts.append(
                        f"(x{j} >= x{agent_idx}-{kx} & x{j} <= x{agent_idx}+{kx} & y{j} >= y{agent_idx}+1-{ky} & y{j} <= y{agent_idx}+1+{ky})"
                    )
                elif direction == "down":
                    kx = self.robot_buffer_cells_x
                    ky = self.robot_buffer_cells_y
                    parts.append(
                        f"(x{j} >= x{agent_idx}-{kx} & x{j} <= x{agent_idx}+{kx} & y{j} >= y{agent_idx}-1-{ky} & y{j} <= y{agent_idx}-1+{ky})"
                    )
            if not parts:
                return "false"
            return " | ".join(parts)

        near_right_any = near_expr("right")
        near_left_any = near_expr("left")
        near_up_any = near_expr("up")
        near_down_any = near_expr("down")
        near_right_gate = f"({near_right_any})"
        near_left_gate = f"({near_left_any})"
        near_up_gate = f"({near_up_any})"
        near_down_gate = f"({near_down_any})"

        if is_robot:
            dom_up = f" & (y{agent_idx}+1 <= ROBOT_Y_MAX) & (y{agent_idx}+1 >= ROBOT_Y_MIN)"
            dom_down = f" & (y{agent_idx}-1 >= ROBOT_Y_MIN) & (y{agent_idx}-1 <= ROBOT_Y_MAX)"
            dom_left = f" & (x{agent_idx}-1 >= ROBOT_X_MIN) & (y{agent_idx} >= ROBOT_Y_MIN) & (y{agent_idx} <= ROBOT_Y_MAX)"
            dom_right = f" & (x{agent_idx}+1 <= ROBOT_X_MAX) & (y{agent_idx} >= ROBOT_Y_MIN) & (y{agent_idx} <= ROBOT_Y_MAX)"
        else:
            dom_up = dom_down = dom_left = dom_right = ""


        col_checks_up = [f"(x{agent_idx} = x{j} & y{agent_idx}+1 = y{j})" for j in other_indices]
        collision_check = " | ".join(col_checks_up) if col_checks_up else "false"
        lines.append(f"    [move_up_{agent_id}] y{agent_idx} < MAXY{dom_up} & {collision_check} -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")
        if self.block_up:
            pairs_up_all = sorted(self.block_up)
            pairs_up = [
                (x, y) for (x, y) in pairs_up_all
                if (not is_robot) or (
                    getattr(self, 'robot_x_min_idx', 0) <= x <= getattr(self, 'robot_x_max_idx', self.grid_width - 1)
                    and getattr(self, 'robot_y_min_idx', 0) <= y <= getattr(self, 'robot_y_max_idx', self.grid_height - 1)
                )
            ]
            block_up_expr = " | ".join([f"(x{agent_idx}={x} & y{agent_idx}={y})" for (x,y) in pairs_up]) if pairs_up else "false"
        else:
            block_up_expr = "false"

        if is_robot:
            lines.append(
                f"    [move_up_{agent_id}] y{agent_idx} < MAXY{dom_up} & !({collision_check}) & !({block_up_expr}) & ({near_up_gate}) -> "
                f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
            )

        lines.append(
            f"    [move_up_{agent_id}] y{agent_idx} < MAXY{dom_up} & !({collision_check}) & !({block_up_expr}) & ({near_up_gate}) -> "
            f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
        )
        if is_robot:
            lines.append(
                f"    [move_up_{agent_id}] y{agent_idx} < MAXY{dom_up} & !({collision_check}) & !({block_up_expr}) & !({near_up_gate}) -> "
                f"{prob_success} : (y{agent_idx}'=y{agent_idx}+1) + (1-{prob_success}) : (x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
            )
        else:
            lines.append(
                f"    [move_up_{agent_id}] y{agent_idx} < MAXY{dom_up} & !({collision_check}) & !({block_up_expr}) & !({near_up_gate}) -> "
                f"(y{agent_idx}'=y{agent_idx}+1);"
            )
        lines.append("")

        col_checks_down = [f"(x{agent_idx} = x{j} & y{agent_idx}-1 = y{j})" for j in other_indices]
        collision_check = " | ".join(col_checks_down) if col_checks_down else "false"
        lines.append(f"    [move_down_{agent_id}] y{agent_idx} > 0{dom_down} & {collision_check} -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")
        if self.block_down:
            pairs_dn_all = sorted(self.block_down)
            pairs_dn = [
                (x, y) for (x, y) in pairs_dn_all
                if (not is_robot) or (
                    getattr(self, 'robot_x_min_idx', 0) <= x <= getattr(self, 'robot_x_max_idx', self.grid_width - 1)
                    and getattr(self, 'robot_y_min_idx', 0) <= y <= getattr(self, 'robot_y_max_idx', self.grid_height - 1)
                )
            ]
            block_dn_expr = " | ".join([f"(x{agent_idx}={x} & y{agent_idx}={y})" for (x,y) in pairs_dn]) if pairs_dn else "false"
        else:
            block_dn_expr = "false"

        lines.append(
            f"    [move_down_{agent_id}] y{agent_idx} > 0{dom_down} & !({collision_check}) & !({block_dn_expr}) & ({near_down_gate}) -> "
            f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
        )
        if is_robot:
            lines.append(
                f"    [move_down_{agent_id}] y{agent_idx} > 0{dom_down} & !({collision_check}) & !({block_dn_expr}) & !({near_down_gate}) -> "
                f"{prob_success} : (y{agent_idx}'=y{agent_idx}-1) + (1-{prob_success}) : (x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
            )
        else:
            lines.append(
                f"    [move_down_{agent_id}] y{agent_idx} > 0{dom_down} & !({collision_check}) & !({block_dn_expr}) & !({near_down_gate}) -> "
                f"(y{agent_idx}'=y{agent_idx}-1);"
            )
        lines.append("")

        col_checks_left = [f"(x{agent_idx}-1 = x{j} & y{agent_idx} = y{j})" for j in other_indices]
        collision_check = " | ".join(col_checks_left) if col_checks_left else "false"
        if self.block_left:
            pairs_all = sorted(self.block_left)
            pairs = [
                (x, y) for (x, y) in pairs_all
                if (not is_robot) or (
                    getattr(self, 'robot_x_min_idx', 0) <= x <= getattr(self, 'robot_x_max_idx', self.grid_width - 1)
                    and getattr(self, 'robot_y_min_idx', 0) <= y <= getattr(self, 'robot_y_max_idx', self.grid_height - 1)
                )
            ]
            block_expr = " | ".join([f"(x{agent_idx}={x} & y{agent_idx}={y})" for (x,y) in pairs]) if pairs else "false"
        else:
            block_expr = "false"

        lines.append(f"    [move_left_{agent_id}] x{agent_idx} > 0{dom_left} & {collision_check} -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")
        lines.append(f"    [move_left_{agent_id}] x{agent_idx} > 0{dom_left} & !({collision_check}) & ({block_expr}) -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")

        lines.append(
            f"    [move_left_{agent_id}] x{agent_idx} > 0{dom_left} & !({collision_check}) & !({block_expr}) & ({near_left_gate}) -> "
            f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
        )
        if is_robot:
            lines.append(
                f"    [move_left_{agent_id}] x{agent_idx} > 0{dom_left} & !({collision_check}) & !({block_expr}) & !({near_left_gate}) -> "
                f"{prob_success} : (x{agent_idx}'=x{agent_idx}-1) + (1-{prob_success}) : (x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
            )
        else:
            lines.append(
                f"    [move_left_{agent_id}] x{agent_idx} > 0{dom_left} & !({collision_check}) & !({block_expr}) & !({near_left_gate}) -> "
                f"(x{agent_idx}'=x{agent_idx}-1);"
            )
        lines.append("")

        col_checks_right = [f"(x{agent_idx}+1 = x{j} & y{agent_idx} = y{j})" for j in other_indices]
        collision_check = " | ".join(col_checks_right) if col_checks_right else "false"
        if self.block_right:
            pairs_all = sorted(self.block_right)
            pairs = [
                (x, y) for (x, y) in pairs_all
                if (not is_robot) or (
                    getattr(self, 'robot_x_min_idx', 0) <= x <= getattr(self, 'robot_x_max_idx', self.grid_width - 1)
                    and getattr(self, 'robot_y_min_idx', 0) <= y <= getattr(self, 'robot_y_max_idx', self.grid_height - 1)
                )
            ]
            block_expr = " | ".join([f"(x{agent_idx}={x} & y{agent_idx}={y})" for (x,y) in pairs]) if pairs else "false"
        else:
            block_expr = "false"

        lines.append(f"    [move_right_{agent_id}] x{agent_idx} < MAXX{dom_right} & {collision_check} -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")
        lines.append(f"    [move_right_{agent_id}] x{agent_idx} < MAXX{dom_right} & !({collision_check}) & ({block_expr}) -> " +
                    f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});")

        lines.append(
            f"    [move_right_{agent_id}] x{agent_idx} < MAXX{dom_right} & !({collision_check}) & !({block_expr}) & ({near_right_gate}) -> "
            f"(x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
        )
        if is_robot:
            lines.append(
                f"    [move_right_{agent_id}] x{agent_idx} < MAXX{dom_right} & !({collision_check}) & !({block_expr}) & !({near_right_gate}) -> "
                f"{prob_success} : (x{agent_idx}'=x{agent_idx}+1) + (1-{prob_success}) : (x{agent_idx}'=x{agent_idx}) & (y{agent_idx}'=y{agent_idx});"
            )
        else:
            lines.append(
                f"    [move_right_{agent_id}] x{agent_idx} < MAXX{dom_right} & !({collision_check}) & !({block_expr}) & !({near_right_gate}) -> "
                f"(x{agent_idx}'=x{agent_idx}+1);"
            )
        lines.append("")


        kx = self.robot_buffer_cells_x
        ky = self.robot_buffer_cells_y
        near_here_parts = [
            f"(x{j} >= x{agent_idx}-{kx} & x{j} <= x{agent_idx}+{kx} & y{j} >= y{agent_idx}-{ky} & y{j} <= y{agent_idx}+{ky})"
            for j in other_indices
        ]
        near_here_any = " | ".join(near_here_parts) if near_here_parts else "false"
        near_here_gate = f"({near_here_any})"
        for task in self.task_list:
            tid = task["id"]
            tid_var = task["id"].lower()
            pos = task["pos"]
            deps = task.get("deps", [])
            probs = task.get("probs", {})

            if agent_id in probs and probs[agent_id] > 0:
                dep_cond = ""
                if deps:
                    dep_conditions = []
                    for dep in deps:
                        dep_var = dep.lower()
                        dep_conditions.append(f"({dep_var}_status=COMPLETE)")
                    dep_cond = " & ".join(dep_conditions) + " & "

                guard_safety = f" & !({near_here_gate})"
                dom_here = ""
                base_cond = f"(x{agent_idx}={tid}_LOC_X & y{agent_idx}={tid}_LOC_Y)"
                if is_robot:
                    dom_here = f" & (x{agent_idx}>=ROBOT_X_MIN & x{agent_idx}<=ROBOT_X_MAX & y{agent_idx}>=ROBOT_Y_MIN & y{agent_idx}<=ROBOT_Y_MAX)"
                    try:
                        tx, ty = int(pos[0]), int(pos[1])
                    except Exception:
                        tx = ty = None
                    if tx is not None and ty is not None:
                        alt = []
                        if 'ROBOT_X_MAX' in locals() or True:
                            alt.append(f"(x{agent_idx}=ROBOT_X_MAX & y{agent_idx}={ty})")
                            alt.append(f"(x{agent_idx}=ROBOT_X_MIN & y{agent_idx}={ty})")
                        alt.append(f"(x{agent_idx}={tx} & y{agent_idx}=ROBOT_Y_MAX)")
                        alt.append(f"(x{agent_idx}={tx} & y{agent_idx}=ROBOT_Y_MIN)")
                        base_cond = f"({base_cond} | ({' | '.join(alt)}))"
                lines.append(f"    [start_task_{agent_id}_{tid}] " +
                           f"{base_cond}{dom_here}{guard_safety} & " +
                           f"({tid_var}_status=PENDING) & {dep_cond[:-3] if dep_cond else 'true'} -> true;")

        lines.append("endmodule")
        lines.append("")

        return lines

    def _compute_blocked_edges_from_footprints(self) -> None:
        if not self.footprints or not self.mm_extents:
            return
        min_x = float(self.mm_extents.get("min_x", 0.0))
        min_y = float(self.mm_extents.get("min_y", 0.0))
        max_x = float(self.mm_extents.get("max_x", 0.0))
        max_y = float(self.mm_extents.get("max_y", 0.0))
        if max_x <= min_x or max_y <= min_y:
            return
        cell_x = (max_x - min_x) / float(self.grid_width)
        cell_y = (max_y - min_y) / float(self.grid_height)

        walls_vert = []
        walls_horiz = []

        for fp in self.footprints:
            try:
                angle = float(fp.get("angle", 0.0)) % 180.0
                ox = float(fp.get("origin", {}).get("x", 0.0))
                oy = float(fp.get("origin", {}).get("y", 0.0))
                sx = float(fp.get("size", {}).get("x", 0.0))
                sy = float(fp.get("size", {}).get("y", 0.0))
                openings = fp.get("openings") or []
                if abs(angle - 90.0) < 1e-3:
                    x_min = min(ox, ox + sy)
                    x_max = max(ox, ox + sy)
                    y_min = oy
                    y_max = oy + sx
                    y_open = []
                    for op in openings:
                        u0 = float(op.get("local_origin_x", 0.0))
                        u1 = u0 + float(op.get("size_x", 0.0))
                        y_open.append((y_min + u0, y_min + u1))
                    walls_vert.append({
                        "x_min": x_min, "x_max": x_max,
                        "y_min": y_min, "y_max": y_max,
                        "open": y_open
                    })
                elif abs(angle - 0.0) < 1e-3:
                    y_min = min(oy, oy + sy)
                    y_max = max(oy, oy + sy)
                    x_min = ox
                    x_max = ox + sx
                    x_open = []
                    for op in openings:
                        u0 = float(op.get("local_origin_x", 0.0))
                        u1 = u0 + float(op.get("size_x", 0.0))
                        x_open.append((x_min + u0, x_min + u1))
                    walls_horiz.append({
                        "y_min": y_min, "y_max": y_max,
                        "x_min": x_min, "x_max": x_max,
                        "open": x_open
                    })
                else:
                    continue
            except Exception:
                continue

        def allowed_by_openings(val: float, opens: List[Tuple[float,float]]) -> bool:
            if not opens:
                return False
            for a,b in opens:
                if a <= val <= b:
                    return True
            return False

        for y in range(self.grid_height):
            y_mid = min_y + (y + 0.5) * cell_y
            for x in range(1, self.grid_width):
                x_line = min_x + x * cell_x
                block = False
                for w in walls_vert:
                    if w["x_min"] - 1e-6 <= x_line <= w["x_max"] + 1e-6 and w["y_min"] - 1e-6 <= y_mid <= w["y_max"] + 1e-6:
                        if not allowed_by_openings(y_mid, w["open"]):
                            block = True
                            break
                if block:
                    self.block_left.add((x, y))
                    self.block_right.add((x-1, y))

        for x in range(self.grid_width):
            x_mid = min_x + (x + 0.5) * cell_x
            for y in range(1, self.grid_height):
                y_line = min_y + y * cell_y
                block = False
                for w in walls_horiz:
                    if w["y_min"] - 1e-6 <= y_line <= w["y_max"] + 1e-6 and w["x_min"] - 1e-6 <= x_mid <= w["x_max"] + 1e-6:
                        if not allowed_by_openings(x_mid, w["open"]):
                            block = True
                            break
                if block:
                    self.block_down.add((x, y))
                    self.block_up.add((x, y-1))

    def generate_rewards(self) -> List[str]:
        lines = []

        lines.append('rewards "time"')

        for agent in self.agents:
            aid = agent["id"]
            lines.append(f"    [move_up_{aid}] true : 1;")
            lines.append(f"    [move_down_{aid}] true : 1;")
            lines.append(f"    [move_left_{aid}] true : 1;")
            lines.append(f"    [move_right_{aid}] true : 1;")

        lines.append("    ")

        for task in self.task_list:
            tid = task["id"]
            costs = task.get("costs", {})

            for agent_id, cost in costs.items():
                lines.append(f"    [start_task_{agent_id}_{tid}] true : {cost};")

        lines.append("endrewards")
        lines.append("")

        lines.append('rewards "energy"')

        for agent in self.agents:
            aid = agent["id"]
            energy = agent.get("move_energy", 1)
            lines.append(f"    [move_up_{aid}] true : {energy};")
            lines.append(f"    [move_down_{aid}] true : {energy};")
            lines.append(f"    [move_left_{aid}] true : {energy};")
            lines.append(f"    [move_right_{aid}] true : {energy};")

        lines.append("    ")

        for task in self.task_list:
            tid = task["id"]
            energy_costs = task.get("energy", {})

            for agent_id, energy in energy_costs.items():
                lines.append(f"    [start_task_{agent_id}_{tid}] true : {energy};")

        lines.append("endrewards")
        lines.append("")

        lines.append('rewards "combo"')

        for agent in self.agents:
            aid = agent["id"]
            mv_energy = agent.get("move_energy", 1)
            lines.append(f"    [move_up_{aid}] true : ALPHA*1 + BETA*{mv_energy};")
            lines.append(f"    [move_down_{aid}] true : ALPHA*1 + BETA*{mv_energy};")
            lines.append(f"    [move_left_{aid}] true : ALPHA*1 + BETA*{mv_energy};")
            lines.append(f"    [move_right_{aid}] true : ALPHA*1 + BETA*{mv_energy};")

        lines.append("    ")
        for task in self.task_list:
            tid = task["id"]
            costs = task.get("costs", {})
            energy_costs = task.get("energy", {})
            keys = set(costs.keys()) | set(energy_costs.keys())
            for agent_id in sorted(keys):
                c = int(costs.get(agent_id, 0))
                e = int(energy_costs.get(agent_id, 0))
                lines.append(f"    [start_task_{agent_id}_{tid}] true : ALPHA*{c} + BETA*{e};")

        lines.append("endrewards")
        lines.append("")

        return lines

    def generate_labels(self) -> List[str]:
        lines = []

        goal_conditions = []
        for task in self.task_list:
            tid_var = task["id"].lower()
            goal_conditions.append(f"{tid_var}_status=COMPLETE")

        lines.append(f'label "goal" = {" & ".join(goal_conditions)};')

        for task in self.task_list:
            tid = task["id"].lower()
            lines.append(f'label "{tid}_complete" = {tid}_status=COMPLETE;')

        def compute_path_length(task_id, task_map, memo=None):
            if memo is None:
                memo = {}
            if task_id in memo:
                return memo[task_id]

            task = task_map[task_id]
            deps = task.get("deps", [])
            if not deps:
                memo[task_id] = 1
                return 1

            max_dep_length = max(compute_path_length(dep, task_map, memo) for dep in deps)
            memo[task_id] = max_dep_length + 1
            return max_dep_length + 1

        task_map = {t["id"]: t for t in self.task_list}
        path_lengths = {}

        max_length = 0
        critical_task = None
        for task in self.task_list:
            length = compute_path_length(task["id"], task_map, path_lengths)
            if length > max_length:
                max_length = length
                critical_task = task["id"]

        if critical_task:
            tid_var = critical_task.lower()
            lines.append(f'label "critical_path_done" = {tid_var}_status=COMPLETE;')

        robot_ids = {f"a{i}" for i, a in enumerate(self.agents, 1) if a.get("type") == "robot"}
        human_only = []
        if robot_ids:
            for task in self.task_list:
                probs = task.get("probs", {})
                can_robot = any((rid in probs and probs.get(rid, 0) > 0) for rid in robot_ids)
                can_human = any(((f"a{i}") in probs and probs.get(f"a{i}", 0) > 0 and self.agents[i-1].get("type") == "human")
                                 for i in range(1, len(self.agents)+1))
                if can_human and not can_robot:
                    tid_var = task["id"].lower()
                    human_only.append(f"{tid_var}_status=COMPLETE")
        if human_only:
            lines.append(f'label "human_only_done" = {" & ".join(human_only)};')

        lines.append("")

        return lines

    def generate_model(self) -> str:
        lines = ["mdp", ""]

        lines.extend(self.generate_constants())
        lines.extend(self.generate_tasks_module())
        for i in range(1, len(self.agents)+1):
            lines.extend(self.generate_agent_module(i))
        lines.extend(self.generate_rewards())
        lines.extend(self.generate_labels())

        cleaned_lines = []
        for line in lines:
            if "//" in line:
                line = line.split("//", 1)[0].rstrip()
            if line.strip():
                cleaned_lines.append(line)
            elif not line:
                cleaned_lines.append(line)

        return "\n".join(cleaned_lines)

def main():
    import argparse

    parser = argparse.ArgumentParser(description='Generate complete PRISM model from JSON files')
    parser.add_argument('building_file', help='Grid building JSON file')
    parser.add_argument('tasks_file', help='MDP tasks JSON file')
    parser.add_argument('-o', '--output', default='model_complete.prism',
                       help='Output PRISM file (default: model_complete.prism)')

    args = parser.parse_args()

    with open(args.building_file) as f:
        building = json.load(f)

    with open(args.tasks_file) as f:
        tasks = json.load(f)

    generator = PRISMModelGenerator(building, tasks)
    prism_model = generator.generate_model()

    with open(args.output, 'w') as f:
        f.write(prism_model)

    print(f"Generated complete PRISM model: {args.output}")
    print(f"Model has {len(prism_model.splitlines())} lines")

if __name__ == "__main__":
    main()
