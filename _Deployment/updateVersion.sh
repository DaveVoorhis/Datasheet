#!/bin/bash

# Updates the Maven project version across all modules.
# Usage: ./updateVersion.sh <new-version>

set -euo pipefail

if [ $# -lt 1 ]; then
    echo "Usage: $(basename "$0") <new-version>" >&2
    exit 1
fi

NEW_VERSION="$1"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

echo "Updating Datasheet version to $NEW_VERSION..."
(
    cd "$REPO_ROOT"
    mvn versions:set -DnewVersion="$NEW_VERSION"
    mvn versions:commit
)
