#!/bin/bash

# Runs the full Datasheet release workflow in sequence:
#   1. clearProduct.sh
#   2. buildProduct.sh
#   3. uploadRelease.sh
#   4. incrementVersion.sh
#
# Stops immediately if any script fails.
# Usage: ./release.sh [--dry-run]

set -euo pipefail

DRY_RUN="false"

usage() {
    cat <<EOF
Usage: $(basename "$0") [--dry-run]

Runs the full Datasheet release workflow in order, stopping immediately if any
step fails:
  1. clearProduct.sh      Clear previously generated archives in deploy/product/
  2. buildProduct.sh      Build all modules and package desktop + server archives
  3. uploadRelease.sh     Generate SHA256SUMS.txt and publish GitHub Release
  4. incrementVersion.sh  Increment the minor version in pom.xml for next cycle

Options:
  --dry-run   Print the release steps without executing them
  -h, --help  Show this help message
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --dry-run) DRY_RUN="true"; shift ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "Error: Unknown option '$1'" >&2
            usage >&2
            exit 2
            ;;
    esac
done

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROD_DIR="${PROD_DIR:-$SCRIPT_DIR/product}"

CLEAR_SCRIPT="$SCRIPT_DIR/clearProduct.sh"
BUILD_SCRIPT="$SCRIPT_DIR/buildProduct.sh"
UPLOAD_SCRIPT="$SCRIPT_DIR/uploadRelease.sh"
INCREMENT_SCRIPT="$SCRIPT_DIR/incrementVersion.sh"

for script in "$CLEAR_SCRIPT" "$BUILD_SCRIPT" "$UPLOAD_SCRIPT" "$INCREMENT_SCRIPT"; do
    if [ ! -x "$script" ]; then
        echo "Error: Required release script not found or not executable: $script" >&2
        exit 1
    fi
done

run_step() {
    local step_num="$1"
    local label="$2"
    shift 2
    echo "==> [$step_num/4] $label"
    if [ "$DRY_RUN" = "true" ]; then
        echo "[dry-run] Would run: $*"
        return 0
    fi
    "$@" || {
        local rc=$?
        echo "Error: Release aborted at step $step_num/4 ($label) with exit code $rc." >&2
        exit "$rc"
    }
}

if [ "$DRY_RUN" != "true" ]; then
    mkdir -p "$PROD_DIR"
fi

run_step 1 "Clearing previous product artifacts" "$CLEAR_SCRIPT" "$PROD_DIR"
run_step 2 "Building Datasheet packages" "$BUILD_SCRIPT"
run_step 3 "Uploading GitHub release" "$UPLOAD_SCRIPT"
run_step 4 "Incrementing version for next release cycle" "$INCREMENT_SCRIPT"

echo "Release workflow complete."
