#!/bin/bash

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

cd "$SCRIPT_DIR" || {
  echo "Failed to cd to $SCRIPT_DIR" >&2
  exit 1
}

echo "Running SHARP planner..."

SHARP_VENV="$SCRIPT_DIR/sharp-venv"
REQS_FILE="$SCRIPT_DIR/sharp-requirements.txt"

REBUILD_VENV=false
if [ ! -d "$SHARP_VENV" ]; then
    REBUILD_VENV=true
elif [ -f "$SHARP_VENV/bin/activate" ] && ! grep -q "$SHARP_VENV" "$SHARP_VENV/bin/activate"; then
    echo "[LTA/SHARP] Detected moved/renamed project (venv path mismatch). Rebuilding SHARP venv..."
    REBUILD_VENV=true
fi

if [ "$REBUILD_VENV" = true ]; then
    rm -rf "$SHARP_VENV"
    echo "[LTA/SHARP] Creating SHARP virtual environment..."
    python3 -m venv "$SHARP_VENV"
    source "$SHARP_VENV/bin/activate"
    if [ -f "$REQS_FILE" ]; then
        pip install -r "$REQS_FILE"
    else
        pip install fastapi==0.116.1 fastapi-cli==0.0.8
    fi
else
    source "$SHARP_VENV/bin/activate"
    if ! python -c "import fastapi, jsonschema, multipart" >/dev/null 2>&1; then
        echo "[LTA/SHARP] Installing SHARP dependencies..."
        if [ -f "$REQS_FILE" ]; then
            pip install -r "$REQS_FILE"
        else
            pip install fastapi==0.116.1 fastapi-cli==0.0.8 'jsonschema>=3.2.0' python-multipart==0.0.9
        fi
    fi
fi

echo "[LTA/SHARP] Starting server on port 8001..."
echo "[LTA/SHARP] Open browser at: http://127.0.0.1:8001"
echo ""

export PYTHONPATH="$SCRIPT_DIR${PYTHONPATH:+:$PYTHONPATH}"
fastapi dev api/main_sharp.py --port 8001
