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

## Getting Started

### Prerequisites

- Docker

The Docker image includes all the dependencies required to run LTA (SHARP), including a modified version of PRISM 4.10.1 supporting PGVI.

### Installation

Download [sharp-planner.tar.gz](https://github.com/AI4WORK-Project/lta-sharp/releases/download/v1.0/sharp-planner.tar.gz), open a terminal in the directory containing the downloaded file and run the following command.

```bash
docker load -i sharp-planner.tar.gz
```

The source code of the modified version of PRISM, including the implementation of PGVI, is available in [prism-pgvi-source.tar.gz](https://github.com/AI4WORK-Project/lta-sharp/releases/download/v1.0/prism-pgvi-source.tar.gz).

### Running LTA (SHARP)

Run the following command to start LTA (SHARP).

```bash
docker run --rm --platform linux/amd64 -p 8001:8001 \
  --memory=32g \
  -e PRISM_JAVAMAXMEM=22g \
  -v sharp_uploads:/var/lib/sharp/uploads \
  sharp-planner:1.0
```

Once the application has started, the dashboard and the REST API documentation are available at the following addresses.

- [LTA (SHARP) Dashboard](http://127.0.0.1:8001)
- [REST API documentation](http://127.0.0.1:8001/docs)

## Submit a planning scenario

In order to generate a plan using LTA (SHARP), open the [dashboard](http://127.0.0.1:8001) and complete the following steps.

1. Enter a description of the planning scenario.
2. Upload the building layout ([building.json](examples/nine-tasks/building.json)) and the construction task list ([tasklist.json](examples/nine-tasks/tasklist.json)).
3. Select **Validate JSON & Create Plan**.

LTA (SHARP) validates the two JSON files and checks their consistency. If the validation is successful, LTA generates a plan that minimises the estimated time required to complete the construction tasks.

![LTA (SHARP) Dashboard](docs/assets/lta-dashboard.jpg)

The user can monitor the progress of each planning request in the **All Plans** section. Once the plan has been generated, select it to view the predicted completion time and the tasks allocated to the worker and the robot.

## Example Application

In this example, we consider a building consisting of three rooms and nine construction tasks to be performed by a human worker (`Worker1`) and a robot (`KukaPlatform`).

Consider, for instance, the two milling tasks (`TASK001` and `TASK007`), which can be performed by either the worker or the robot. The capabilities of the worker and the robot are specified in the `executionData` field of each construction task in `tasklist.json`.

Furthermore, as construction tasks can be dependent upon others, we specify their dependencies in `tasklist.json`. For example, the electrical installation (`TASK002`) can only be performed once the milling task (`TASK001`) has been completed.

LTA (SHARP) initially allocates the two milling tasks to the robot and the remaining seven tasks to the worker. The predicted completion time is 306.14 seconds.

## Outputs

The generated schedule is stored in `tts_simulator_input.json`. This file specifies the tasks allocated to the worker and the robot, their working positions and the sequence of actions to be performed by each of them.

The generated schedule can be downloaded by selecting **Download simulator input** on the dashboard.

## Interaction with the Human Digital Twin

The Human Digital Twin (HDT) developed by TTS is distributed separately.

In order to evaluate the feasibility of the generated schedule, we use the TTS simulator (DDD). In this example, the robot cannot perform `TASK001` from the working position selected by LTA.

The following steps describe how simulation feedback can be used to revise the schedule.

1. Download the generated schedule and execute it in the simulator with sensor noise disabled.
2. Open the corresponding plan in the LTA (SHARP) dashboard.
3. In the **Execution feedback** section, select **Exclude a working position**.
4. Enter an execution ID and upload `trace.json` and `DDDSimulator.log` from the same simulation.
5. Select **Apply feedback and replan**.

Following the feedback received from the simulator, LTA excludes the working position (12, 3) for `TASK001` and generates a revised schedule. In this case, LTA allocates `TASK001` to the robot again, this time at working position (12, 2).

As shown below, the predicted completion time for the revised schedule is 309.98 seconds.

![LTA (SHARP) revised task allocation](docs/assets/lta-results.jpg)

When we executed the revised schedule in the simulator, all nine construction tasks were completed successfully.

LTA also provides the means to update the estimated durations of actions using the times measured during simulation. To do so, select **Update action durations** and submit the trace and log from the successful simulation with a new execution ID.

## Q&A

### How can I submit a planning scenario through the REST API?

From the directory containing `building.json` and `tasklist.json`, run the following command.

```bash
curl -X POST http://127.0.0.1:8001/api/plans/ \
  -F "description=Nine construction tasks" \
  -F "metric=time" \
  -F "objective=min" \
  -F "building_file=@building.json" \
  -F "tasks_file=@tasklist.json"
```

The response includes a unique plan ID, which can be used to check the status of the planning request and retrieve the generated schedule.

The complete REST API documentation is available [here](http://127.0.0.1:8001/docs).

### How can I resolve JSON validation errors?

The dashboard displays the errors identified during validation. For instance, if a construction task refers to a wall identifier that cannot be found in `building.json`, LTA reports the corresponding task and wall identifier.

Correct the errors and upload the files again.

### How can I check the status of a planning request?

Run the following command, replacing `<plan_id>` with the ID returned when submitting the planning scenario.

```bash
curl "http://127.0.0.1:8001/api/plans/<plan_id>"
```

The `status` field indicates whether the planning request is `created`, `processing`, `completed` or `failed`.

### How can I retrieve the generated schedule through the REST API?

Once the plan has been generated, run the following command, replacing `<plan_id>` with the ID returned when submitting the planning scenario.

```bash
curl "http://127.0.0.1:8001/api/plans/<plan_id>/simulator_input" \
  -o tts_simulator_input.json
```

### How can I revise a plan using simulation feedback?

In the **Execution feedback** section of the dashboard, two options are available.

- **Update action durations** - LTA uses the times measured during simulation to update the estimated durations of actions.
- **Exclude a working position** - LTA excludes a working position from which the robot could not perform a construction task.

In each case, upload the trace and log files generated during the same simulation and select **Apply feedback and replan**.
