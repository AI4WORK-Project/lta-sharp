__author__ = "Alexandros Evangelidis"

from typing import Any, Dict, List, Tuple
import math

from tools.transform_tts_to_prism import TTStoPRISMTransformer

_ZW_CHARS = "\u200b\u200c\u200d\ufeff"

def _strip_zw(value: Any) -> str:
    try:
        text = str(value)
    except Exception:
        return ""
    return "".join(ch for ch in text if ch not in _ZW_CHARS)

def _is_finite_number(value: Any) -> bool:
    try:
        return math.isfinite(float(value))
    except Exception:
        return False

def validate_building(tts_building: Dict[str, Any]) -> Dict[str, Any]:
    issues: List[str] = []
    rooms = 0
    walls = 0
    openings = 0

    for storey in tts_building.get("storeys", []):
        for room in storey.get("rooms", []):
            pts = room.get("points") or []
            if not isinstance(pts, list) or len(pts) < 3:
                issues.append(f"Room {room.get('roomID', '<unnamed>')} has <3 points")
            else:
                for point in pts:
                    if not (_is_finite_number(point.get("x")) and _is_finite_number(point.get("y"))):
                        issues.append(f"Room {room.get('roomID', '<unnamed>')} has non-finite coords")
                        break
            rooms += 1

        for wall in storey.get("walls", []):
            wall_id = wall.get("wallID", "<id>")
            footprint = wall.get("footprint") or {}
            if footprint:
                try:
                    angle = float(footprint.get("angleZ", 0.0)) % 180.0
                    size_x = float(footprint.get("size_X", 0.0))
                    size_y = float(footprint.get("size_Y", 0.0))
                    if size_x <= 0 or size_y <= 0:
                        issues.append(f"Wall {wall_id} has non-positive size")
                    if not (abs(angle) < 1e-3 or abs(angle - 90.0) < 1e-3):
                        issues.append(f"Wall {wall_id} angle not ~0/90 (angleZ={angle})")
                    for opening in (footprint.get("openings") or []):
                        u0 = float(opening.get("local_origin_X", 0.0))
                        ux = float(opening.get("size_X", 0.0))
                        if u0 < -1e-6 or (u0 + ux) - size_x > 1e-6:
                            issues.append(f"Wall {wall_id} opening out of span (u0={u0}, ux={ux}, len={size_x})")
                        openings += 1
                except Exception:
                    issues.append(f"Wall {wall_id} footprint malformed")
            elif not wall.get("map"):
                issues.append(f"Wall {wall_id} is missing footprint/map geometry")
            walls += 1

    if walls == 0:
        issues.append("No walls defined in building.")
    if rooms > 1 and openings == 0:
        issues.append("No wall openings declared; rooms may be disconnected.")

    return {
        "rooms": rooms,
        "walls": walls,
        "openings": openings,
        "issues": issues,
    }

def validate_tasks(tts_building: Dict[str, Any], tts_tasks: Dict[str, Any]) -> Dict[str, Any]:
    issues: List[str] = []
    transformer = TTStoPRISMTransformer()
    try:
        grid_building = transformer.transform_building(tts_building)
    except Exception as exc:
        return {"issues": [f"Building transform failed: {exc}"]}

    ok_tasks = 0
    bad_tasks = 0

    known_walls = set()
    for storey in tts_building.get("storeys", []):
        for wall in storey.get("walls", []):
            wall_id = wall.get("wallID")
            if wall_id:
                known_walls.add(str(wall_id))
    known_walls_sanitized = {_strip_zw(wall_id) for wall_id in known_walls}

    room_bounds = {}
    for room in grid_building.get("rooms", []):
        room_id = room.get("id")
        bounds = room.get("bounds")
        if room_id and isinstance(bounds, list) and len(bounds) == 4:
            room_bounds[str(room_id)] = tuple(bounds)

    width = int((grid_building.get("gridSize") or {}).get("width") or transformer.grid_width)
    height = int((grid_building.get("gridSize") or {}).get("height") or transformer.grid_height)

    for task in tts_tasks.get("tasks", []):
        task_id = task.get("id", "<unknown>")
        task_data = task.get("taskData", {}) or {}
        wall_face = task_data.get("wallFace", {}) or {}
        grid_x = None
        grid_y = None
        local_messages: List[str] = []

        if isinstance(wall_face, dict) and wall_face:
            try:
                global_position = wall_face.get("globalPosition", {}) or {}
                wall_x = float(global_position.get("x"))
                wall_y = float(global_position.get("y"))
                wall_angle = float(wall_face.get("angleZ"))
                wall_id = wall_face.get("wallID")
                if known_walls and (not wall_id or _strip_zw(wall_id) not in known_walls_sanitized):
                    local_messages.append(f"{task_id}: unknown wallID '{wall_id}', using face geometry")
                task_pos = task_data.get("position", task_data.get("socket", {}).get("position", {}))
                grid_x, grid_y = transformer.project_wall_to_floor(wall_x, wall_y, wall_angle, task_pos)
            except Exception as exc:
                local_messages.append(f"{task_id}: wall-face mapping failed: {exc}")
                grid_x = None
                grid_y = None

        if grid_x is None or grid_y is None:
            position_floor = task_data.get("positionFloor")
            if isinstance(position_floor, dict) and ("x" in position_floor and "y" in position_floor):
                try:
                    grid_x, grid_y = transformer.mm_to_grid(float(position_floor.get("x")), float(position_floor.get("y")))
                except Exception:
                    grid_x = None
                    grid_y = None

        if grid_x is None or grid_y is None:
            direct = task.get("gridPos") or task.get("grid") or task.get("pos")
            if isinstance(direct, (list, tuple)) and len(direct) >= 2:
                try:
                    grid_x = int(direct[0])
                    grid_y = int(direct[1])
                except Exception:
                    grid_x = None
                    grid_y = None

        if grid_x is None or grid_y is None:
            room_id = task.get("roomId") or task_data.get("roomId") or task.get("room") or task_data.get("room")
            if room_id is not None and str(room_id) in room_bounds:
                x0, y0, x1, y1 = room_bounds[str(room_id)]
                grid_x = int((x0 + x1) / 2)
                grid_y = int((y0 + y1) / 2)

        if grid_x is None or grid_y is None:
            issues.extend(local_messages)
            issues.append(f"{task_id}: no usable placement (need wallFace, positionFloor, gridPos, or roomId)")
            bad_tasks += 1
            continue

        if not (0 <= grid_x < width and 0 <= grid_y < height):
            issues.extend(local_messages)
            issues.append(f"{task_id}: mapped cell out of bounds ({grid_x},{grid_y})")
            bad_tasks += 1
        else:
            issues.extend(local_messages)
            ok_tasks += 1

    return {
        "ok_tasks": ok_tasks,
        "bad_tasks": bad_tasks,
        "issues": issues,
    }
