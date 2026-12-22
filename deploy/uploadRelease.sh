#!/bin/bash

# Generates SHA256SUMS.txt for built release archives in deploy/product/
# (matching the version in pom.xml by default) and uploads them to a GitHub
# Release using the GitHub CLI (gh).
#
# Run `./uploadRelease.sh --help` for options.

set -euo pipefail

ORIG_PWD="$PWD"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

read_pom_version() {
    awk '
        /<artifactId>datasheet-parent<\/artifactId>/ { found=1; next }
        found && /<version>/ {
            gsub(/.*<version>|<\/version>.*/, "")
            gsub(/^[ \t]+|[ \t]+$/, "")
            print
            exit
        }
    ' "$REPO_ROOT/pom.xml"
}

resolve_caller_path() {
    local p="$1"
    if [ -z "$p" ]; then
        return 0
    fi
    case "$p" in
        /*) printf '%s\n' "$p" ;;
        *) printf '%s/%s\n' "$ORIG_PWD" "$p" ;;
    esac
}

require_opt_arg() {
    if [ "$2" -lt 2 ]; then
        echo "Error: $1 requires a value" >&2
        exit 2
    fi
}

quote_cmd() {
    local out=""
    local arg
    for arg in "$@"; do
        if [ -n "$out" ]; then
            out="$out "
        fi
        out="$out$(printf '%q' "$arg")"
    done
    printf '%s\n' "$out"
}

POM_VERSION="$(read_pom_version)"
if [ -z "$POM_VERSION" ]; then
    echo "Error: Could not read datasheet-parent version from $REPO_ROOT/pom.xml" >&2
    exit 1
fi

APP_NAME="${APP_NAME:-Datasheet}"
VERSION="$POM_VERSION"
TAG=""
TITLE=""
PROD_DIR="${PROD_DIR:-$SCRIPT_DIR/product}"
NOTES_FILE="$SCRIPT_DIR/RELEASE_NOTES.md"
REPO=""
TARGET=""
DRAFT="false"
PRERELEASE_MODE="auto"
ALLOW_SNAPSHOT="false"
GENERATE_NOTES="true"
CLOBBER="false"
DRY_RUN="false"

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Generates SHA256SUMS.txt for matching release archives in deploy/product/ and
creates (or updates, with --clobber) a GitHub Release via the gh CLI.

Options:
  --version <ver>        Release version to match (default: $POM_VERSION from pom.xml)
  --tag <tag>            Git tag for the release (default: v<version>)
  --title <title>        Release title (default: "The Datasheet <tag>" or "<app-name> <tag>")
  --app-name <name>      Archive filename prefix (default: Datasheet)
  --product-dir <path>   Directory containing built archives (default: deploy/product)
  --notes-file <path>    Release notes Markdown template (default: deploy/RELEASE_NOTES.md)
  --repo <owner/repo>    Target GitHub repository (passed as gh -R <owner/repo>)
  --target <ref>         Target branch or commit SHA for tag creation
  --draft                Create or keep the release as a draft
  --prerelease           Mark the release as a pre-release
  --no-prerelease        Force pre-release off (default auto-enables when version contains '-')
  --allow-snapshot       Allow uploading a -SNAPSHOT version
  --no-generate-notes    Do not append GitHub's auto-generated release notes
  --clobber              Replace assets and update notes if the release already exists
  --dry-run              Generate SHA256SUMS.txt, render notes, and print gh commands without uploading
  -h, --help             Show this help message

Notes template placeholders expanded automatically:
  {{APP_NAME}}, {{VERSION}}, {{TAG}}
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --version) require_opt_arg "$1" $#; VERSION="$2"; shift 2 ;;
        --tag) require_opt_arg "$1" $#; TAG="$2"; shift 2 ;;
        --title) require_opt_arg "$1" $#; TITLE="$2"; shift 2 ;;
        --app-name) require_opt_arg "$1" $#; APP_NAME="$2"; shift 2 ;;
        --product-dir) require_opt_arg "$1" $#; PROD_DIR="$(resolve_caller_path "$2")"; shift 2 ;;
        --notes-file) require_opt_arg "$1" $#; NOTES_FILE="$(resolve_caller_path "$2")"; shift 2 ;;
        --repo) require_opt_arg "$1" $#; REPO="$2"; shift 2 ;;
        --target) require_opt_arg "$1" $#; TARGET="$2"; shift 2 ;;
        --draft) DRAFT="true"; shift ;;
        --prerelease) PRERELEASE_MODE="true"; shift ;;
        --no-prerelease) PRERELEASE_MODE="false"; shift ;;
        --allow-snapshot) ALLOW_SNAPSHOT="true"; shift ;;
        --no-generate-notes) GENERATE_NOTES="false"; shift ;;
        --clobber) CLOBBER="true"; shift ;;
        --dry-run) DRY_RUN="true"; shift ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "Error: Unknown option '$1'. Run with --help for usage." >&2
            exit 2
            ;;
    esac
done

case "$VERSION" in
    *-SNAPSHOT)
        if [ "$ALLOW_SNAPSHOT" != "true" ]; then
            echo "Error: Version '$VERSION' is a SNAPSHOT." >&2
            echo "Run './updateVersion.sh <release-version>' and './buildProduct.sh' first," >&2
            echo "or pass --allow-snapshot (optionally with --draft) to override." >&2
            exit 1
        fi
        ;;
esac

if [ -z "$TAG" ]; then
    TAG="v$VERSION"
fi

if [ -z "$TITLE" ]; then
    if [ "$APP_NAME" = "Datasheet" ]; then
        TITLE="The Datasheet $TAG"
    else
        TITLE="$APP_NAME $TAG"
    fi
fi

if [ "$PRERELEASE_MODE" = "auto" ]; then
    case "$VERSION" in
        *-*) PRERELEASE="true" ;;
        *) PRERELEASE="false" ;;
    esac
else
    PRERELEASE="$PRERELEASE_MODE"
fi

if [ ! -d "$PROD_DIR" ]; then
    echo "Error: Product directory does not exist: $PROD_DIR" >&2
    echo "Run './buildProduct.sh' first." >&2
    exit 1
fi

if [ ! -f "$NOTES_FILE" ]; then
    echo "Error: Release notes file does not exist: $NOTES_FILE" >&2
    exit 1
fi

TEMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/datasheet-release.XXXXXX")"
cleanup() {
    if [ -n "${TEMP_DIR:-}" ] && [ -d "$TEMP_DIR" ]; then
        rm -rf "$TEMP_DIR"
    fi
}
trap cleanup EXIT

RAW_FILES_LIST="$TEMP_DIR/files.txt"
SEEN_NAMES_LIST="$TEMP_DIR/seen.txt"
: > "$SEEN_NAMES_LIST"

shopt -s nullglob
for f in \
    "$PROD_DIR/${APP_NAME}-${VERSION}-"*.dmg \
    "$PROD_DIR/${APP_NAME}-${VERSION}-"*.tar.gz \
    "$PROD_DIR/${APP_NAME}-${VERSION}-"*.zip \
    "$PROD_DIR/StandAloneServer/${APP_NAME}-${VERSION}-"*.tar.gz \
    "$PROD_DIR/StandAloneServer/${APP_NAME}-${VERSION}-"*.zip; do
    [ -f "$f" ] || continue
    printf '%s\n' "$f"
done | LC_ALL=C sort > "$RAW_FILES_LIST"
shopt -u nullglob

ARCHIVES=()
while IFS= read -r archive_path; do
    [ -n "$archive_path" ] || continue
    base="$(basename "$archive_path")"
    if grep -Fqx -- "$base" "$SEEN_NAMES_LIST"; then
        echo "Error: Duplicate archive basename '$base' detected ($archive_path)." >&2
        echo "GitHub Releases stores all assets flat in one list, so filenames must be unique." >&2
        exit 1
    fi
    printf '%s\n' "$base" >> "$SEEN_NAMES_LIST"
    ARCHIVES[${#ARCHIVES[@]}]="$archive_path"
done < "$RAW_FILES_LIST"

if [ "${#ARCHIVES[@]}" -eq 0 ]; then
    echo "Error: No archives matching '${APP_NAME}-${VERSION}-*.{dmg,tar.gz,zip}' found under $PROD_DIR" >&2
    echo "Run './buildProduct.sh' to build packages for version $VERSION." >&2
    exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
    HASH_TOOL="sha256sum"
elif command -v shasum >/dev/null 2>&1; then
    HASH_TOOL="shasum"
else
    echo "Error: Neither 'sha256sum' nor 'shasum' is available on PATH." >&2
    exit 1
fi

compute_sha256() {
    local file="$1"
    if [ "$HASH_TOOL" = "sha256sum" ]; then
        sha256sum "$file" | awk '{print $1}'
    else
        shasum -a 256 "$file" | awk '{print $1}'
    fi
}

CHECKSUMS_FILE="$PROD_DIR/SHA256SUMS.txt"
TEMP_SUMS="$TEMP_DIR/SHA256SUMS.txt"
: > "$TEMP_SUMS"

echo "Generating $CHECKSUMS_FILE for ${#ARCHIVES[@]} archive(s)..."
for archive in "${ARCHIVES[@]}"; do
    base="$(basename "$archive")"
    hash="$(compute_sha256 "$archive")"
    printf '%s  %s\n' "$hash" "$base" >> "$TEMP_SUMS"
done
mv "$TEMP_SUMS" "$CHECKSUMS_FILE"

ASSETS=("${ARCHIVES[@]}" "$CHECKSUMS_FILE")

RENDERED_NOTES="$TEMP_DIR/release-notes.md"
TMPL_APP_NAME="$APP_NAME" TMPL_VERSION="$VERSION" TMPL_TAG="$TAG" \
    awk '
        function replace_all(str, needle, repl,    pos, out, nlen) {
            nlen = length(needle)
            out = ""
            while ((pos = index(str, needle)) > 0) {
                out = out substr(str, 1, pos - 1) repl
                str = substr(str, pos + nlen)
            }
            return out str
        }
        {
            line = $0
            line = replace_all(line, "{{APP_NAME}}", ENVIRON["TMPL_APP_NAME"])
            line = replace_all(line, "{{VERSION}}", ENVIRON["TMPL_VERSION"])
            line = replace_all(line, "{{TAG}}", ENVIRON["TMPL_TAG"])
            print line
        }
    ' "$NOTES_FILE" > "$RENDERED_NOTES"

echo "Release version : $VERSION"
echo "Tag             : $TAG"
echo "Title           : $TITLE"
echo "Draft           : $DRAFT"
echo "Pre-release     : $PRERELEASE"
echo "Generate notes  : $GENERATE_NOTES"
echo "Checksums file  : $CHECKSUMS_FILE"
echo "Assets (${#ASSETS[@]}):"
for asset in "${ASSETS[@]}"; do
    echo "  - $asset"
done

REPO_ARGS=()
if [ -n "$REPO" ]; then
    REPO_ARGS=(-R "$REPO")
fi

CREATE_CMD=(gh release create "$TAG" "${ASSETS[@]}" --title "$TITLE")
if [ -n "$REPO" ]; then
    CREATE_CMD+=(-R "$REPO")
fi
if [ -n "$TARGET" ]; then
    CREATE_CMD+=(--target "$TARGET")
fi
if [ "$DRAFT" = "true" ]; then
    CREATE_CMD+=(--draft)
fi
if [ "$PRERELEASE" = "true" ]; then
    CREATE_CMD+=(--prerelease)
fi
if [ "$GENERATE_NOTES" = "true" ]; then
    CREATE_CMD+=(--notes "$(cat "$RENDERED_NOTES")" --generate-notes)
else
    CREATE_CMD+=(--notes-file "$RENDERED_NOTES")
fi

UPLOAD_CMD=(gh release upload "$TAG" "${ASSETS[@]}" --clobber)
EDIT_CMD=(gh release edit "$TAG" --title "$TITLE" --notes-file "$RENDERED_NOTES")
if [ -n "$REPO" ]; then
    UPLOAD_CMD+=(-R "$REPO")
    EDIT_CMD+=(-R "$REPO")
fi
if [ "$DRAFT" = "true" ]; then
    EDIT_CMD+=(--draft)
fi
if [ "$PRERELEASE" = "true" ]; then
    EDIT_CMD+=(--prerelease=true)
else
    EDIT_CMD+=(--prerelease=false)
fi

if [ "$DRY_RUN" = "true" ]; then
    echo ""
    echo "[dry-run] Would run (if release does not exist):"
    quote_cmd "${CREATE_CMD[@]}"
    if [ "$CLOBBER" = "true" ]; then
        echo ""
        echo "[dry-run] Would run (if release already exists):"
        quote_cmd "${UPLOAD_CMD[@]}"
        quote_cmd "${EDIT_CMD[@]}"
    fi
    echo ""
    echo "[dry-run] Rendered release notes:"
    echo "----------------------------------------"
    cat "$RENDERED_NOTES"
    echo "----------------------------------------"
    exit 0
fi

if ! command -v gh >/dev/null 2>&1; then
    echo "Error: GitHub CLI ('gh') is not installed. Install it from https://cli.github.com/" >&2
    exit 1
fi

if ! gh auth status >/dev/null 2>&1; then
    echo "Error: GitHub CLI is not authenticated. Run 'gh auth login' first." >&2
    exit 1
fi

if gh release view "$TAG" ${REPO_ARGS[@]+"${REPO_ARGS[@]}"} >/dev/null 2>&1; then
    if [ "$CLOBBER" != "true" ]; then
        echo "Error: Release '$TAG' already exists. Re-run with --clobber to replace assets and update notes." >&2
        exit 1
    fi
    echo "Release '$TAG' already exists; uploading assets with --clobber and updating release notes..."
    "${UPLOAD_CMD[@]}"
    "${EDIT_CMD[@]}"
else
    echo "Creating GitHub release '$TAG'..."
    "${CREATE_CMD[@]}"
fi

echo "Done."
gh release view "$TAG" ${REPO_ARGS[@]+"${REPO_ARGS[@]}"} --json url -q .url
