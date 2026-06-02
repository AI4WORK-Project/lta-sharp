from __future__ import annotations

__author__ = "Alexandros Evangelidis"

import argparse
import csv
import json
from pathlib import Path
from typing import Dict, List, Tuple, Optional

try:
    from tools.grid_geometry import grid_to_mm, load_grid_dims
except ModuleNotFoundError:
    from grid_geometry import grid_to_mm, load_grid_dims

def discover_actor_names(tasklist_json: Path) -> Tuple[str, List[str]]:

    with open(tasklist_json, 'r') as f:
        tl = json.load(f)
    robot_name = 'KukaPlatform'
    human_names: List[str] = []
    for task in tl.get('tasks', []):
        for ed in task.get('executionData', []):
            actor = ed.get('actor')
            if not actor:
                continue
            if 'kuka' in actor.lower():
                robot_name = actor
            else:
                if actor not in human_names:
                    human_names.append(actor)
    if not human_names:
        human_names = ['Human1']
    return robot_name, human_names

def export_trace(
        trace_csv: Path,
        tasklist_json: Path,
        building_json: Path,
        grid_json: Path,
        output_json: Path,
        omit_empty_actors: bool = False,
        use_cell_centres: bool = True,
        include_human_paths: bool = True,
        robot_name_override: Optional[str] = None,
        human_name_override: Optional[str] = None,
    ):
    grid = load_grid_dims(building_json, grid_json)
    robot_name, human_names = discover_actor_names(tasklist_json)

    if robot_name_override:
        robot_name = robot_name_override
    if human_name_override:
        if human_names:
            human_names[0] = human_name_override
        else:
            human_names = [human_name_override]

    agent_to_actor: Dict[str, str] = {
        'a2': robot_name,
        'a1': human_names[0],
    }

    tasks_seq: Dict[str, List[str]] = {agent_to_actor['a1']: [], agent_to_actor['a2']: []}
    if len(human_names) > 1 and not omit_empty_actors:
        for extra in human_names[1:]:
            tasks_seq.setdefault(extra, [])

    kuka_segments: List[Dict] = []
    human_segments: List[Dict] = []

    with open(trace_csv, 'r', newline='') as f:
        reader = csv.DictReader(f)

        curr_seg_points_a2: List[Tuple[int, int, int]] = []
        seg_start_step_a2: Optional[int] = None
        last_x2: Optional[int] = None
        last_y2: Optional[int] = None

        curr_seg_points_a1: List[Tuple[int, int, int]] = []
        seg_start_step_a1: Optional[int] = None
        last_x1: Optional[int] = None
        last_y1: Optional[int] = None

        for raw in reader:

            if raw.get('Step', '').startswith('Step'):
                continue

            try:
                step = int(raw['Step'])
                x1 = int(raw['agent1_x'])
                y1 = int(raw['agent1_y'])
                x2 = int(raw['agent2_x'])
                y2 = int(raw['agent2_y'])
                action = (raw.get('ActionLabel') or '').strip()
            except Exception:
                continue

            if seg_start_step_a2 is None:
                seg_start_step_a2 = step
                curr_seg_points_a2.append((step, x2, y2))
                last_x2, last_y2 = x2, y2
            else:
                if x2 != last_x2 or y2 != last_y2:
                    curr_seg_points_a2.append((step, x2, y2))
                    last_x2, last_y2 = x2, y2

            if include_human_paths:
                if seg_start_step_a1 is None:
                    seg_start_step_a1 = step
                    curr_seg_points_a1.append((step, x1, y1))
                    last_x1, last_y1 = x1, y1
                else:
                    if x1 != last_x1 or y1 != last_y1:
                        curr_seg_points_a1.append((step, x1, y1))
                        last_x1, last_y1 = x1, y1

            if action.startswith('start_task_'):
                parts = action.split('_')
                if len(parts) >= 4:
                    agent = parts[2]
                    task_id = parts[3]
                    actor_name = agent_to_actor.get(agent)
                    if actor_name:
                        tasks_seq.setdefault(actor_name, []).append(task_id)

                    if agent == 'a2':
                        if curr_seg_points_a2:
                            points_json: List[Dict] = []
                            base_step = curr_seg_points_a2[0][0]
                            for s, gx, gy in curr_seg_points_a2:
                                mmx, mmy = grid_to_mm(gx, gy, grid, centre=use_cell_centres)
                                points_json.append({'t': int(s - base_step), 'x': round(mmx, 1), 'y': round(mmy, 1)})
                            kuka_segments.append({
                                'before': task_id,
                                'points': points_json,
                            })
                        curr_seg_points_a2 = [(step, x2, y2)]
                        seg_start_step_a2 = step

                    if include_human_paths and agent == 'a1':
                        if curr_seg_points_a1:
                            points_json_h: List[Dict] = []
                            base_step_h = curr_seg_points_a1[0][0]
                            for s, gx, gy in curr_seg_points_a1:
                                mmx, mmy = grid_to_mm(gx, gy, grid, centre=use_cell_centres)
                                points_json_h.append({'t': int(s - base_step_h), 'x': round(mmx, 1), 'y': round(mmy, 1)})
                            human_segments.append({
                                'before': task_id,
                                'points': points_json_h,
                            })
                        curr_seg_points_a1 = [(step, x1, y1)]
                        seg_start_step_a1 = step

    plan: List[Dict] = []

    plan.append({
        'actor': robot_name,
        'tasks': tasks_seq.get(robot_name, []),
        'path': kuka_segments,
    })

    for idx, h in enumerate(human_names):
        if omit_empty_actors and not tasks_seq.get(h):
            continue
        entry = {
            'actor': h,
            'tasks': tasks_seq.get(h, []),
        }
        if include_human_paths and idx == 0:
            entry['path'] = human_segments
        plan.append(entry)

    out = {'plan': plan}
    with open(output_json, 'w') as f:
        json.dump(out, f, indent=2)

    print(f"Wrote TTS plan JSON to {output_json}")
    print("Summary:")
    for entry in plan:
        print(f"- {entry['actor']}: {len(entry.get('tasks', []))} tasks" + (f", {len(entry.get('path', []))} path segments" if 'path' in entry else ''))

def main():
    ap = argparse.ArgumentParser(description='Export PRISM simulated trace to TTS plan JSON')
    ap.add_argument('--trace-csv', required=True, type=Path, help='Simulated trace CSV path')
    ap.add_argument('--tasklist-json', required=True, type=Path, help='Reduced TTS task list JSON (e.g., taskList.reduced.json)')
    ap.add_argument('--building-json', required=True, type=Path, help='Building JSON (for mm dimensions)')
    ap.add_argument('--grid-json', required=True, type=Path, help='Grid building JSON (for grid size)')
    ap.add_argument('-o', '--output', default='trace_plan.json', type=Path, help='Output JSON path')
    ap.add_argument('--omit-empty-actors', action='store_true', help='Omit actors with no tasks')
    ap.add_argument('--use-cell-corners', action='store_true', help='Use cell corner (lower-left) instead of centre for mm conversion')
    ap.add_argument('--no-human-paths', action='store_true', help='Do not include human path segments')
    ap.add_argument('--robot-name', type=str, help='Override robot actor name (e.g., "robot")')
    ap.add_argument('--human-name', type=str, help='Override first human actor name (e.g., "human")')
    args = ap.parse_args()

    export_trace(
        trace_csv=args.trace_csv,
        tasklist_json=args.tasklist_json,
        building_json=args.building_json,
        grid_json=args.grid_json,
        output_json=args.output,
        omit_empty_actors=args.omit_empty_actors,
        use_cell_centres=not args.use_cell_corners,
        include_human_paths=not args.no_human_paths,
        robot_name_override=args.robot_name,
        human_name_override=args.human_name,
    )

if __name__ == '__main__':
    main()
