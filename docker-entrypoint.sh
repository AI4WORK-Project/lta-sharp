#!/bin/sh
set -eu

APP_ROOT="${SHARP_APP_ROOT:-/app}"
BIN_DIR="${SHARP_BIN_DIR:-${APP_ROOT}/bin}"

mkdir -p "${SHARP_UPLOAD_ROOT:-/var/lib/sharp/uploads}"
mkdir -p "$APP_ROOT"

cd "$APP_ROOT"

if [ -x "${BIN_DIR}/serve_sharp" ]; then
    exec "${BIN_DIR}/serve_sharp" "$@"
fi

exec uvicorn main_sharp:app --host 0.0.0.0 --port "${SHARP_PORT:-8001}"
