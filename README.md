# LTA - SHARP Planner

SHARP is the FSE-published planning framework on which this LTA prototype is based. This repository contains an AI4Work/LTA integration
that transforms TTS building and task JSON files into PRISM probabilistic models for human-robot task planning, and uses a newer planning
method for policy synthesis in large stochastic models. The FastAPI application provides a web dashboard for submitting planning scenarios
and obtaining optimal plans.

![LTA-SHARP dashboard showing planning scenario submission](docs/assets/lta-dashboard.png)

![LTA-SHARP planning results showing dependencies, expected time, and human/robot task allocation](docs/assets/lta-results.png)

## Prerequisites

- Python 3.10+
- PRISM installed and reachable via either:
  - `PRISM_BIN=/absolute/path/to/prism` or
  - `PRISM_HOME=/absolute/path/to/prism-<ver>` (will use `$PRISM_HOME/bin/prism`)

## Background

This repository contains the AI4Work/LTA planner integration built on SHARP. The
published FSE SHARP artifact is maintained separately at
`https://github.com/alexEvangelidis/sharp`.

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
