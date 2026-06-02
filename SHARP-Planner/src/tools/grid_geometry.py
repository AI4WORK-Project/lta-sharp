from __future__ import annotations

__author__ = "Alexandros Evangelidis"

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Tuple


@dataclass
class GridDims:
    width: int
    height: int
    cell_x_mm: float
    cell_y_mm: float


def load_building_dims(building_json: Path) -> Tuple[float, float]:
    with open(building_json, "r") as f:
        data = json.load(f)
    max_x = 0.0
    max_y = 0.0
    for storey in data.get("storeys", []):
        for room in storey.get("rooms", []):
            for point in room.get("points", []):
                max_x = max(max_x, float(point.get("x", 0)))
                max_y = max(max_y, float(point.get("y", 0)))
    if max_x <= 0 or max_y <= 0:
        raise ValueError("Could not determine building dimensions from rooms")
    return max_x, max_y


def load_grid_dims(building_json: Path, grid_json: Path) -> GridDims:
    with open(grid_json, "r") as f:
        grid = json.load(f)
    grid_width = int(grid["gridSize"]["width"])
    grid_height = int(grid["gridSize"]["height"])
    building_width, building_height = load_building_dims(building_json)
    return GridDims(
        width=grid_width,
        height=grid_height,
        cell_x_mm=building_width / grid_width,
        cell_y_mm=building_height / grid_height,
    )


def grid_to_mm(x: int, y: int, grid: GridDims, centre: bool = True) -> Tuple[float, float]:
    if centre:
        return (x + 0.5) * grid.cell_x_mm, (y + 0.5) * grid.cell_y_mm
    return x * grid.cell_x_mm, y * grid.cell_y_mm
