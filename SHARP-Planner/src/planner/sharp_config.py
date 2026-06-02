__author__ = "Alexandros Evangelidis"

import os
from typing import Dict

UPLOAD_ROOT = os.environ.get(
    "SHARP_UPLOAD_ROOT",
    os.path.join(os.path.dirname(__file__), "uploads"),
)

PROBLEM_OUTPUT_DIR: Dict[str, str] = {}
