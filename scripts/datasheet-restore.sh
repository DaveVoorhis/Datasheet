#!/usr/bin/env bash
# Inspects or restores a .dsbackup.zip Datasheet backup archive.
# Supports both online mode (via running Site API) and offline mode (via Datasheet CLI).
# Compatible with macOS Bash 3.2 and Linux Bash 4+/5+.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
URL="${DATASHEET_URL:-http://127.0.0.1:8080}"
OFFLINE="false"
DATA_DIR="${DATASHEET_DATA_DIR:-}"
JAR_PATH="${DATASHEET_JAR:-}"
SITE_ID="${DATASHEET_SITE_ID:-${DATASHEET_CELL_ID:-local-site}}"
TOKEN="${DATASHEET_AUTH_TOKEN:-}"
TOKEN_FILE=""
CA_CERT=""
INSECURE="false"
TIMEOUT="600"

ARCHIVE=""
INSPECT_ONLY="false"
TARGET_ID=""
OVERWRITE="false"
ACTIVATE="false"
RESTORE_DBS="true"
EXT_DB_STRATEGY="CONVERT_TO_SQLITE"
OVERRIDES_RAW=""
OVERRIDES_FILE=""
PRESERVE_SECRETS="true"
RESTORE_UI_STATE="true"
REWRITE_SITE_REFS="true"
VERIFY="true"

err() {
  printf 'ERROR: %s\n' "$*" >&2
}

usage() {
  cat <<EOF
Usage: $(basename "$0") <backup.dsbackup.zip> [options]

Options:
  --url <url>                      Site base URL (default: \$DATASHEET_URL or http://127.0.0.1:8080)
  --offline                        Run offline directly against --data-dir
  --data-dir <path>                Datasheet data directory (for --offline)
  --jar <path>                     Path to datasheet-*-all.jar (optional, for --offline)
  --site-id <id>                   Destination Site ID (for --offline, default: local-site; alias: --cell-id)
  --token <tok>                    Bearer JWT or API token (env: DATASHEET_AUTH_TOKEN)
  --token-file <path>              Read Bearer token from file
  --ca-cert <path>                 Custom CA certificate bundle for HTTPS
  --insecure                       Skip TLS certificate verification (-k)
  --timeout <sec>                  HTTP transfer timeout in seconds (default: 600)

Restore Behavior:
  --inspect-only                   Inspect and verify archive without restoring
  --target-id <id>                 Restore under a different Datasheet ID
  --overwrite                      Overwrite if target Datasheet ID already exists
  --activate                       Mark the restored Datasheet as the Site default
  --no-databases                   Skip restoring SQL databases
  --external-db-strategy <mode>    CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA
  --datasource-override <id=url>   Override JDBC URL for an external DB (repeatable)
  --overrides-file <json>          JSON file with full datasourceOverrides map
  --no-preserve-existing-secrets   Do not merge existing secrets when overwriting redacted backup
  --no-restore-ui-state            Skip restoring ui-state.json
  --no-rewrite-site-refs           Keep original sourceSiteId ds:// URIs verbatim (alias: --no-rewrite-cell-refs)
  --no-verify                      Skip SHA-256 sidecar and entry checksum checks
  -h, --help                       Show this help message
EOF
}

require_arg() {
  if [ "$2" -lt 2 ]; then
    err "$1 requires a value"
    exit 2
  fi
}

while [ $# -gt 0 ]; do
  case "$1" in
    --url) require_arg "$1" $#; URL="$2"; shift 2 ;;
    --offline) OFFLINE="true"; shift ;;
    --data-dir) require_arg "$1" $#; DATA_DIR="$2"; shift 2 ;;
    --jar) require_arg "$1" $#; JAR_PATH="$2"; shift 2 ;;
    --site-id|--cell-id) require_arg "$1" $#; SITE_ID="$2"; shift 2 ;;
    --token) require_arg "$1" $#; TOKEN="$2"; shift 2 ;;
    --token-file) require_arg "$1" $#; TOKEN_FILE="$2"; shift 2 ;;
    --ca-cert) require_arg "$1" $#; CA_CERT="$2"; shift 2 ;;
    --insecure) INSECURE="true"; shift ;;
    --timeout) require_arg "$1" $#; TIMEOUT="$2"; shift 2 ;;
    --inspect-only) INSPECT_ONLY="true"; shift ;;
    --target-id) require_arg "$1" $#; TARGET_ID="$2"; shift 2 ;;
    --overwrite) OVERWRITE="true"; shift ;;
    --activate) ACTIVATE="true"; shift ;;
    --no-databases) RESTORE_DBS="false"; shift ;;
    --external-db-strategy) require_arg "$1" $#; EXT_DB_STRATEGY="$2"; shift 2 ;;
    --datasource-override) require_arg "$1" $#; OVERRIDES_RAW="${OVERRIDES_RAW}${OVERRIDES_RAW:+$'\n'}$2"; shift 2 ;;
    --overrides-file) require_arg "$1" $#; OVERRIDES_FILE="$2"; shift 2 ;;
    --no-preserve-existing-secrets) PRESERVE_SECRETS="false"; shift ;;
    --no-restore-ui-state) RESTORE_UI_STATE="false"; shift ;;
    --no-rewrite-site-refs|--no-rewrite-cell-refs) REWRITE_SITE_REFS="false"; shift ;;
    --no-verify) VERIFY="false"; shift ;;
    -h|--help) usage; exit 0 ;;
    -*) err "Unknown option: $1"; usage >&2; exit 2 ;;
    *)
      if [ -z "$ARCHIVE" ]; then
        ARCHIVE="$1"
        shift
      else
        err "Unexpected extra argument: $1"
        exit 2
      fi
      ;;
  esac
done

if [ -z "$ARCHIVE" ]; then
  err "Missing path to .dsbackup.zip archive"
  usage >&2
  exit 2
fi
if [ ! -f "$ARCHIVE" ]; then
  err "Backup archive not found: $ARCHIVE"
  exit 1
fi

if [ -n "$TOKEN_FILE" ]; then
  if [ ! -f "$TOKEN_FILE" ]; then
    err "Token file not found: $TOKEN_FILE"
    exit 1
  fi
  TOKEN="$(tr -d '\r\n' < "$TOKEN_FILE")"
fi

sha256_file() {
  local f="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$f" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$f" | awk '{print $1}'
  else
    err "Neither sha256sum nor shasum is installed"
    exit 1
  fi
}

SIDECAR_SHA=""
if [ "$VERIFY" = "true" ] && [ -f "${ARCHIVE}.sha256" ]; then
  EXPECTED_SHA="$(awk '{print $1}' "${ARCHIVE}.sha256" | head -n 1 | tr -d ' \r\n')"
  ACTUAL_SHA="$(sha256_file "$ARCHIVE")"
  E_LOW="$(printf '%s' "$EXPECTED_SHA" | tr '[:upper:]' '[:lower:]')"
  A_LOW="$(printf '%s' "$ACTUAL_SHA" | tr '[:upper:]' '[:lower:]')"
  if [ "$E_LOW" != "$A_LOW" ]; then
    err "Sidecar SHA-256 mismatch: expected=${EXPECTED_SHA}, actual=${ACTUAL_SHA}"
    exit 1
  fi
  SIDECAR_SHA="$ACTUAL_SHA"
  printf 'Verified sidecar SHA-256: %s\n' "$ACTUAL_SHA"
fi

run_java_cli() {
  local java_bin="java"
  local cp_arg=""
  if [ -x "$SCRIPT_DIR/../jre/bin/java" ] && [ -d "$SCRIPT_DIR/../lib" ]; then
    java_bin="$SCRIPT_DIR/../jre/bin/java"
    cp_arg="$SCRIPT_DIR/../lib/*"
  elif [ -n "$JAR_PATH" ]; then
    cp_arg="$JAR_PATH"
  else
    local found_jar=""
    for cand in "$SCRIPT_DIR"/../datasheet/target/datasheet-*-all.jar "$SCRIPT_DIR"/../lib/datasheet*.jar "$SCRIPT_DIR"/datasheet-*-all.jar; do
      if [ -f "$cand" ]; then
        found_jar="$cand"
        break
      fi
    done
    if [ -z "$found_jar" ]; then
      err "Could not locate Datasheet JAR. Pass --jar <path> or set DATASHEET_JAR."
      exit 1
    fi
    cp_arg="$found_jar"
  fi
  "$java_bin" --enable-native-access=ALL-UNNAMED -cp "$cp_arg" org.reldb.datasheet.Datasheet "$@"
}

if [ "$OFFLINE" = "true" ]; then
  if [ -z "$DATA_DIR" ]; then
    err "--offline requires --data-dir <path>"
    exit 2
  fi
  if [ "$INSPECT_ONLY" = "true" ]; then
    CLI_ARGS=("--data-dir" "$DATA_DIR" "--inspect-backup" "$ARCHIVE")
    [ "$VERIFY" = "false" ] && CLI_ARGS+=("--restore-no-verify")
    run_java_cli "${CLI_ARGS[@]}"
    exit 0
  fi
  CLI_ARGS=("--data-dir" "$DATA_DIR" "--site-id" "$SITE_ID" "--restore-datasheet" "$ARCHIVE" "--external-db-strategy" "$EXT_DB_STRATEGY")
  [ -n "$TARGET_ID" ] && CLI_ARGS+=("--target-datasheet-id" "$TARGET_ID")
  [ "$OVERWRITE" = "true" ] && CLI_ARGS+=("--restore-overwrite")
  [ "$ACTIVATE" = "true" ] && CLI_ARGS+=("--restore-activate")
  [ "$RESTORE_DBS" = "false" ] && CLI_ARGS+=("--restore-no-databases")
  [ "$VERIFY" = "false" ] && CLI_ARGS+=("--restore-no-verify")
  run_java_cli "${CLI_ARGS[@]}"
  exit 0
fi

# Online mode
URL="${URL%/}"
CURL_OPTS=(-sS --max-time "$TIMEOUT")
if [ -n "$TOKEN" ]; then
  CURL_OPTS+=(-H "Authorization: Bearer $TOKEN")
fi
if [ -n "$CA_CERT" ]; then
  CURL_OPTS+=(--cacert "$CA_CERT")
fi
if [ "$INSECURE" = "true" ]; then
  CURL_OPTS+=(-k)
fi

RESP_FILE="$(mktemp)"
trap 'rm -f "$RESP_FILE"' EXIT

if [ "$INSPECT_ONLY" = "true" ]; then
  CODE="$(curl "${CURL_OPTS[@]}" -o "$RESP_FILE" -w "%{http_code}" \
    -X POST -H "Content-Type: application/zip" \
    --data-binary "@${ARCHIVE}" \
    "${URL}/api/v1/datasheets/backup/inspect?verify=${VERIFY}")"
  cat "$RESP_FILE"
  printf '\n'
  if [ "$CODE" -lt 200 ] || [ "$CODE" -ge 300 ]; then
    exit 1
  fi
  exit 0
fi

if ! command -v python3 >/dev/null 2>&1; then
  err "python3 is required to encode restore options header"
  exit 1
fi

OPTS_B64="$(python3 - "$TARGET_ID" "$OVERWRITE" "$ACTIVATE" "$RESTORE_DBS" "$EXT_DB_STRATEGY" "$PRESERVE_SECRETS" "$RESTORE_UI_STATE" "$REWRITE_SITE_REFS" "$VERIFY" "$OVERRIDES_RAW" "$OVERRIDES_FILE" <<'PY'
import base64, json, sys

target_id, overwrite, activate, restore_dbs, strategy, preserve_secrets, restore_ui, rewrite_refs, verify, overrides_raw, overrides_file = sys.argv[1:12]
def to_bool(v): return v.lower() == "true"

overrides = {}
if overrides_file:
    with open(overrides_file, "r", encoding="utf-8") as f:
        overrides.update(json.load(f))
for line in overrides_raw.splitlines():
    if "=" in line:
        k, v = line.split("=", 1)
        k, v = k.strip(), v.strip()
        if k:
            overrides[k] = {"jdbcUrl": v}

payload = {
    "targetDatasheetId": target_id or None,
    "overwrite": to_bool(overwrite),
    "activate": to_bool(activate),
    "restoreDatabases": to_bool(restore_dbs),
    "externalDbStrategy": strategy,
    "datasourceOverrides": overrides,
    "preserveExistingSecrets": to_bool(preserve_secrets),
    "restoreUiState": to_bool(restore_ui),
    "rewriteSiteReferences": to_bool(rewrite_refs),
    "verifyChecksums": to_bool(verify),
}
print(base64.b64encode(json.dumps(payload).encode("utf-8")).decode("ascii"))
PY
)"

EXTRA_HEADERS=(-H "X-Datasheet-Restore-Options: ${OPTS_B64}")
if [ -n "$SIDECAR_SHA" ]; then
  EXTRA_HEADERS+=(-H "X-Backup-Sha256: ${SIDECAR_SHA}")
fi

CODE="$(curl "${CURL_OPTS[@]}" -o "$RESP_FILE" -w "%{http_code}" \
  -X POST -H "Content-Type: application/zip" \
  "${EXTRA_HEADERS[@]}" \
  --data-binary "@${ARCHIVE}" \
  "${URL}/api/v1/datasheets/restore")"

cat "$RESP_FILE"
printf '\n'
if [ "$CODE" -lt 200 ] || [ "$CODE" -ge 300 ]; then
  err "Restore failed (HTTP ${CODE})"
  exit 1
fi
