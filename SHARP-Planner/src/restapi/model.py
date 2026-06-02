__author__ = "Alexandros Evangelidis"

from datetime import datetime
from typing import Literal
from pydantic import BaseModel, Field

class ScenarioCreate(BaseModel):
    description: str = Field(..., example="My Planning Scenario", description="The description of the planning scenario.")
    json_file: str = Field(
        ...,
        example="../assets/planningScenario/building.json ../assets/planningScenario/tasks.json",
        description="A single string containing two filesystem paths: '<building.json> <tasks.json>'.",
    )
    metric: str = Field("time", description="Reward metric to optimize: 'time' or 'energy'.")
    objective: str = Field("min", description="Optimization objective: 'min' or 'max'.")

    class Config:
        title = "ScenarioCreate"

class Scenario(ScenarioCreate):
    id: str = Field(..., example="a1b2c3d4e5f67890a1b2c3d4e5f67890", description="Unique identifier for the planning scenario.")
    date_creation: datetime = Field(..., description="The date and time the scenario was created.")
    status: str = Field("created", description="The current processing status of the scenario. Possible values: 'created', 'processing', 'completed', 'failed'.")
    error_message: str | None = Field(None, description="Error message if scenario processing failed.")

    class Config:
        title = "Scenario"

class ScenarioStatusUpdate(BaseModel):
    status: Literal["created", "processing", "completed", "failed"]

    class Config:
        title = "ScenarioStatusUpdate"
