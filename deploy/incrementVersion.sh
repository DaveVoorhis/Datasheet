#!/bin/bash

# Increments the minor component of the current deployment version in pom.xml
# (resetting patch to 0 and stripping any pre-release/build suffix per SemVer 2.0.0)
# and delegates to updateVersion.sh to update all Maven modules.
# Usage: ./incrementVersion.sh [--dry-run]

set -euo pipefail

DRY_RUN="false"

usage() {
    cat <<EOF
Usage: $(basename "$0") [--dry-run]

Reads the current datasheet-parent version from pom.xml, increments its minor
version by 1 (e.g. 0.6.0 -> 0.7.0), and invokes updateVersion.sh.

Options:
  --dry-run   Print the current and incremented versions without modifying files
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
            exit 1
            ;;
    esac
done

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
POM_FILE="$REPO_ROOT/pom.xml"
UPDATE_SCRIPT="$SCRIPT_DIR/updateVersion.sh"

if [ ! -f "$POM_FILE" ]; then
    echo "Error: Could not find $POM_FILE" >&2
    exit 1
fi

if [ ! -x "$UPDATE_SCRIPT" ]; then
    echo "Error: updateVersion.sh not found or not executable at $UPDATE_SCRIPT" >&2
    exit 1
fi

read_pom_version() {
    awk '
        /<artifactId>datasheet-parent<\/artifactId>/ { found=1; next }
        found && /<version>/ {
            gsub(/.*<version>|<\/version>.*/, "")
            gsub(/^[ \t]+|[ \t]+$/, "")
            print
            exit
        }
    ' "$POM_FILE"
}

CURRENT_VERSION="$(read_pom_version)"
if [ -z "$CURRENT_VERSION" ]; then
    echo "Error: Could not read datasheet-parent version from $POM_FILE" >&2
    exit 1
fi

SEMVER_REGEX='^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-((0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(\.(0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*))?(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$'
if ! printf '%s\n' "$CURRENT_VERSION" | grep -Eq "$SEMVER_REGEX"; then
    echo "Error: Current version '$CURRENT_VERSION' in $POM_FILE is not a valid SemVer 2.0.0 version" >&2
    exit 2
fi

CORE_VERSION="${CURRENT_VERSION%%[-+]*}"
IFS='.' read -r MAJOR MINOR PATCH <<< "$CORE_VERSION"
NEXT_MINOR=$((10#$MINOR + 1))
NEW_VERSION="${MAJOR}.${NEXT_MINOR}.0"

if [ "$DRY_RUN" = "true" ]; then
    echo "Current version: $CURRENT_VERSION"
    echo "Next version:    $NEW_VERSION"
    echo "Would run: $UPDATE_SCRIPT $NEW_VERSION"
    exit 0
fi

echo "Incrementing Datasheet version from $CURRENT_VERSION to $NEW_VERSION..."
exec "$UPDATE_SCRIPT" "$NEW_VERSION"
