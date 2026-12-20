#!/bin/bash

# Updates the Maven project version across all modules.
# Usage: ./updateVersion.sh <new-version>

set -euo pipefail

if [ $# -lt 1 ]; then
    echo "Usage: $(basename "$0") <new-version>" >&2
    exit 1
fi

NEW_VERSION="$1"
SEMVER_REGEX='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-((0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(\.(0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*))?(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$'
if ! printf '%s\n' "$NEW_VERSION" | grep -Eq "$SEMVER_REGEX"; then
    echo "Error: '$NEW_VERSION' is not a valid SemVer 2.0.0 version (e.g. 1.2.3 or 1.2.3-SNAPSHOT)" >&2
    exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

echo "Updating Datasheet version to $NEW_VERSION..."
(
    cd "$REPO_ROOT"
    mvn versions:set -DnewVersion="$NEW_VERSION"
    mvn versions:commit
)
