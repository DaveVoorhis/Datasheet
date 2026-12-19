#!/bin/sh
set -eu
RAW_DIR="${1:-$(cd "$(dirname "$0")" && pwd)/product}"
if [ -z "$RAW_DIR" ] || [ ! -d "$RAW_DIR" ]; then
    echo "Error: Target directory does not exist: ${RAW_DIR:-<empty>}" >&2
    exit 1
fi
DIR="$(cd "$RAW_DIR" && pwd -P)"
HOME_REAL=""
if [ -n "${HOME:-}" ] && [ -d "$HOME" ]; then
    HOME_REAL="$(cd "$HOME" && pwd -P)"
fi
if [ -z "$DIR" ] || [ "$DIR" = "/" ] || { [ -n "$HOME_REAL" ] && [ "$DIR" = "$HOME_REAL" ]; }; then
    echo "Error: Refusing to clear unsafe directory: ${DIR:-<empty>}" >&2
    exit 1
fi
find "$DIR" -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +
