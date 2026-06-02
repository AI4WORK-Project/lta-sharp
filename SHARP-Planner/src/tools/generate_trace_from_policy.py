__author__ = "Alexandros Evangelidis"

import csv
import os
import sys

def main():
    if len(sys.argv) != 3:
        print("Usage: generate_trace_from_policy <policy_csv> <output_trace_csv>")
        sys.exit(1)

    policy_file = sys.argv[1]
    output_file = sys.argv[2]

    if not os.path.exists(policy_file):
        print(f"Policy file not found: {policy_file}")
        sys.exit(1)

    policy = {}
    try:
        with open(policy_file, "r") as f:
            reader = csv.DictReader(f)
            headers = reader.fieldnames
            required = [f"T{i:03d}" for i in range(1, 11)] + ["agent1_x", "agent1_y", "agent2_x", "agent2_y", "OptimalActionLabel"]
            for item in required:
                if item not in headers:
                    print(f"Missing column in CSV: {item}")
                    sys.exit(1)
            for row in reader:
                try:
                    key = tuple(
                        int(row[c])
                        for c in [f"T{i:03d}" for i in range(1, 11)] + ["agent1_x", "agent1_y", "agent2_x", "agent2_y"]
                    )
                    policy[key] = row["OptimalActionLabel"]
                except ValueError:
                    continue
    except Exception as exc:
        print(f"Error reading policy: {exc}")
        sys.exit(1)

    current_state = [0] * 10 + [4, 7, 19, 7]
    trace = []
    step = 0
    max_steps = 2000

    while step < max_steps:
        key = tuple(current_state)
        if all(t == 2 for t in current_state[:10]):
            row = {"Step": step, "StateID": step, "ActionLabel": ""}
            for i in range(10):
                row[f"T{i+1:03d}"] = current_state[i]
            row["agent1_x"] = current_state[10]
            row["agent1_y"] = current_state[11]
            row["agent2_x"] = current_state[12]
            row["agent2_y"] = current_state[13]
            trace.append(row)
            break

        if key not in policy:
            break

        action = policy[key]
        row = {"Step": step, "StateID": step, "ActionLabel": action}
        for i in range(10):
            row[f"T{i+1:03d}"] = current_state[i]
        row["agent1_x"] = current_state[10]
        row["agent1_y"] = current_state[11]
        row["agent2_x"] = current_state[12]
        row["agent2_y"] = current_state[13]
        trace.append(row)

        next_state = list(current_state)
        if action.startswith("move_"):
            parts = action.split("_")
            direction = parts[1]
            agent = parts[2]
            idx_x = 10 if agent == "a1" else 12
            idx_y = 11 if agent == "a1" else 13
            if direction == "up":
                next_state[idx_y] += 1
            elif direction == "down":
                next_state[idx_y] -= 1
            elif direction == "left":
                next_state[idx_x] -= 1
            elif direction == "right":
                next_state[idx_x] += 1
        elif action.startswith("start_task_"):
            parts = action.split("_")
            task_id = parts[3]
            task_idx = int(task_id[4:]) - 1
            next_state[task_idx] = 2

        current_state = next_state
        step += 1

    fieldnames = ["Step", "StateID"] + [f"T{i:03d}" for i in range(1, 11)] + ["agent1_x", "agent1_y", "agent2_x", "agent2_y", "ActionLabel"]
    with open(output_file, "w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=fieldnames)
        writer.writeheader()
        writer.writerows(trace)

if __name__ == "__main__":
    main()
