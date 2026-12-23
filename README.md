# LTA (SHARP) – Construction Pilot

## Introduction

The Long-Term Adaptation (LTA) component generates and adapts verified plans for teams of humans and robots operating under uncertainty.

In the AI4Work construction pilot, LTA (SHARP) assigns construction tasks to the robot and the worker, determines their execution order and chooses the working positions of the robot. LTA (SHARP) takes as inputs a building model, which describes the layout of the room, and a task list, which specifies where each task takes place, who can perform it and which other tasks must be completed first.

To compute a schedule for the specified planning objective, we use partition-guided value iteration (PGVI), an algorithm we developed and implemented in PRISM. The Human Digital Twin (HDT) component can then simulate the schedule and record the outcome of each task. LTA uses this feedback to revise the schedule.

## Architecture

![Plan generation and adaptation with LTA (SHARP)](docs/assets/lta-architecture.png)

The above figure shows how LTA (SHARP) generates a schedule for the robot and the worker in the construction pilot and how the results of a simulation in HDT can be used to revise that schedule.

- **LTA listener (SHARP REST API).** A request to generate a schedule includes two JSON files, one describing the room and the other the tasks to be performed. The listener stores the files, starts the planner and returns a unique plan ID which can be used to check the status of the request and retrieve the schedule once it is available.

- **Model updater, specification and task encoder.** Once the inputs have been checked, we construct a Markov decision process (MDP). We use the room coordinates in the building model to define a grid of rectangular cells. Each state specifies the cells occupied by the worker and the robot, the direction the robot is facing and which tasks have been completed. For example, if an installation depends on a milling task, the worker can perform the installation only if the milling task is complete and the worker is at one of the allowed working positions.

- **Uncertainty-aware planner.** In order to compute a policy for the MDP, we use PGVI. This allows us to accelerate the computation by grouping together states in which the same tasks have been completed. For example, when the robot moves to another cell, the states before and after the movement belong to the same group. If the value estimates in one group change, PGVI uses the dependencies between groups to decide which ones to update next. The resulting policy determines which action to take in each state according to the specified planning objective.

- **Solution decoder.** Once the policy has been computed, we generate a schedule in the format required by the HDT. We do this by following the actions selected by the policy from the initial state and converting the cells visited by the robot and the worker to coordinates in the room. The resulting JSON file specifies, for each step, the position of each actor and whether it is to move, perform a task or wait.

We have tested two ways of refining this schedule using feedback from HDT. In the first, LTA (SHARP) uses the times measured in HDT to update its estimates of how long movements and tasks take. In the second, HDT reports that the robot could not perform a task from its assigned working position. LTA (SHARP) then excludes that position for the task when generating the revised schedule.

## Prerequisites

- Python 3.10+
- PRISM installed and reachable via either:
  - `PRISM_BIN=/absolute/path/to/prism` or
  - `PRISM_HOME=/absolute/path/to/prism-<ver>` (will use `$PRISM_HOME/bin/prism`)

## Source layout

- `SHARP-Planner/src/api/` - FastAPI application entry point
- `SHARP-Planner/src/planner/` - SHARP orchestration and runtime configuration
- `SHARP-Planner/src/tools/` - TTS/PRISM conversion, trace, and simulator export tools
- `SHARP-Planner/src/restapi/` - API data models
- `SHARP-Planner/src/static/` - dashboard assets
- `SHARP-Planner/src/schemas/` - input JSON schemas

## Run

```
cd SHARP-Planner/src
./run.sh
```

Then open the UI at http://127.0.0.1:8001 and/or the API docs at http://127.0.0.1:8001/docs.

## Docker

This repository includes a self-contained Docker build for the LTA-SHARP planner API.
The image compiles PRISM from the included `prism/` and `cudd/` source trees, then
serves the FastAPI app from `SHARP-Planner/src`.

Build from the repository root:

```bash
docker build -t sharp-planner .
```

Run it:

```bash
docker run --rm -p 8001:8001 -v sharp_uploads:/var/lib/sharp/uploads sharp-planner
```

Useful environment variables:

- `SHARP_PORT` to change the container port (default `8001`)
- `SHARP_UPLOAD_ROOT` to override artifact storage inside the container
- `PRISM_JAVAMAXMEM` to change PRISM Java heap (default `8g`)

Then open:

- UI: `http://127.0.0.1:8001`
- OpenAPI docs: `http://127.0.0.1:8001/docs`

For the 10-task LTA demonstration, use a larger PRISM heap:

```bash
docker run --rm -p 8001:8001 \
  -e PRISM_JAVAMAXMEM=32g \
  -v sharp_uploads:/var/lib/sharp/uploads \
  sharp-planner
```

Note: PRISM is not packaged here as a lone jar. The container builds and ships the
full PRISM runtime under `/opt/sharp/prism`, including launcher scripts, classes, jars,
and native libraries.

## Submit a planning scenario

In the UI, provide:
- Description
- Either upload `building.json` and `tasks.json`, or provide two file paths
- Optimization objective selector: Minimize time or Minimize energy

![LTA (SHARP) Dashboard confirming successful validation of building.json and tasklist.json for nine construction tasks](docs/assets/lta-dashboard.jpg)

![LTA (SHARP) predicts 309.98 seconds for the revised plan in Building B, with seven tasks allocated to Worker1 and TASK001 and TASK007 allocated to KukaPlatform](docs/assets/lta-results.jpg)

### Simple construction example

The [building layout](examples/building.json) describes one room and its north wall. The [task list](examples/tasklist.json) contains one milling task that either the worker or the robot can perform.

With the planner running, upload these two files using the dashboard.

Example curl:
```
curl -X POST http://127.0.0.1:8001/api/plans/ \
  -H 'Content-Type: application/json' \
  -d '{
    "description": "Demo",
    "json_file": "/abs/path/building.json /abs/path/tasks.json",
    "metric": "time",
    "objective": "min"
  }'
```

Example multipart upload:
```
curl -X POST http://127.0.0.1:8001/api/plans/ \
  -F "description=Demo" \
  -F "metric=time" \
  -F "objective=min" \
  -F "building_file=@/abs/path/building.json" \
  -F "tasks_file=@/abs/path/tasks.json"
```

## Outputs

For each planning scenario, SHARP creates a folder next to the tasks JSON: `<tasks_dir>/sharp_<scenario_id>/` containing:
- `model_generated.prism` - full PRISM MDP
- `results.json` - evaluated property result and raw PRISM output
- `grid_building.json`, `tasks_mdp_ready.json` - transformed inputs
- `trace.csv` (if found) and `trace.json` (converted grid/mm trace)
- `taskList.with_plan.json` and/or `tts_plan_from_trace.json` (allocation/paths)
- `tts_simulator_input.json` - simulator-facing task list
- `pareto/frontier.json` (if Pareto sweep was invoked)

## TTS simulator interaction

The TTS/DDD simulator is a separate licensed distribution and is not included in
this repository. SHARP exposes the simulator-facing task list through:

```text
GET /api/plans/{id}/simulator_input
```

That endpoint downloads the final `tts_simulator_input.json` file for a
completed planning scenario. The current LTA demo-specific correction step is
only intended for the 10-task demonstration scenario.

## Endpoints (OpenAPI tag: LTA)

- `POST /api/validate` - validate building and task files
- `POST /api/plans/` - create a planning scenario
- `GET /api/plans/` - list planning scenarios
- `GET /api/plans/{id}` - get a planning scenario
- `GET /api/plans/{id}/results` - planning results
- `GET /api/plans/{id}/trace` - JSON execution trace
- `GET /api/plans/{id}/trace_csv` - CSV execution trace
- `GET /api/plans/{id}/simulator_input` - JSON input for the TTS simulator
- `GET /api/plans/{id}/deps` - task dependencies and durations
- `GET /api/plans/{id}/allocation` - task allocation per agent
- `GET /api/plans/{id}/timeline` - human/robot task timeline

## Notes

- Ensure `PRISM_BIN` or `PRISM_HOME` is set and executable before running.

## Troubleshooting

- Missing PRISM: set `PRISM_BIN` or `PRISM_HOME` to a valid PRISM installation.
- No outputs: confirm building/tasks JSON paths are absolute and readable by the server.
- Docker build issues: ensure the provided `prism/` and `cudd/` directories are present in the build context.
