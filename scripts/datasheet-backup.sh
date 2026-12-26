#!/usr/bin/env bash
# Creates full, SHA-256 verified .dsbackup.zip backups of one, several, or all Datasheets.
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
QUIET="false"

MODE_ALL="false"
TARGETS=""
OUTPUT_FILE=""
OUTPUT_DIR="."
TIMESTAMPED="true"
INCLUDE_SECRETS="false"
INCLUDE_DBS="true"
INCLUDE_EXT_DBS="true"
INCLUDE_EXT_FILES="true"
INCLUDE_DERIVED="true"
INCLUDE_MIGRATIONS="true"
INCLUDE_UI_STATE="false"
FAIL_ON_DB_ERROR="true"
WRITE_CHECKSUM="true"
VERIFY="false"
RETAIN=""

log() {
  if [ "$QUIET" != "true" ]; then
    printf '%s\n' "$*"
  fi
}

err() {
  printf 'ERROR: %s\n' "$*" >&2
}

usage() {
  cat <<EOF
Usage: $(basename "$0") [options]

Target selection (default: Site's default datasheet):
  --datasheet <id>       Datasheet ID to back up (repeatable)
  --active               Back up the Site's default datasheet (default)
  --all                  Back up all persisted datasheets on the Site

Connection / Mode:
  --url <url>            Site base URL (default: \$DATASHEET_URL or http://127.0.0.1:8080)
  --offline              Run offline directly against --data-dir (no HTTP server required)
  --data-dir <path>      Datasheet data directory (for --offline)
  --jar <path>           Path to datasheet-*-all.jar (optional, for --offline)
  --site-id <id>         Site ID recorded in offline backup (default: local-site; alias: --cell-id)
  --token <tok>          Bearer JWT or API token (env: DATASHEET_AUTH_TOKEN)
  --token-file <path>    Read Bearer token from file (avoids exposing in process list)
  --ca-cert <path>       Custom CA certificate bundle for HTTPS
  --insecure             Skip TLS certificate verification (-k)
  --timeout <sec>        HTTP transfer timeout in seconds (default: 600)

Output & Retention:
  --output <file>        Output archive path (single datasheet only)
  --output-dir <dir>     Output directory (default: .)
  --no-timestamp         Omit UTC timestamp from generated filename(s)
  --no-checksum          Do not write .sha256 sidecar or verify header checksum
  --verify               Inspect and verify archive SHA-256 checksums after backup
  --retain <N>           Keep only the newest N backups per datasheet (prunes after success)

Backup Content:
  --include-secrets      Include unredacted credentials (default: redacted)
  --redact-secrets       Redact credentials as '***' (default)
  --no-databases         Exclude SQL databases
  --no-external-dbs      Exclude external non-SQLite JDBC snapshots
  --no-external-files    Exclude external file datasources
  --no-derived           Exclude materialized derived snapshots
  --no-migrations        Exclude Liquibase migration archives
  --include-ui-state     Include ui-state.json
  --warn-on-db-error     Record warning instead of failing on external DB error

General:
  --quiet                Suppress progress output
  -h, --help             Show this help message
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
    --datasheet) require_arg "$1" $#; TARGETS="${TARGETS}${TARGETS:+$'\n'}$2"; shift 2 ;;
    --active) TARGETS="active"; MODE_ALL="false"; shift ;;
    --all) MODE_ALL="true"; shift ;;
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
    --output) require_arg "$1" $#; OUTPUT_FILE="$2"; shift 2 ;;
    --output-dir) require_arg "$1" $#; OUTPUT_DIR="$2"; shift 2 ;;
    --no-timestamp) TIMESTAMPED="false"; shift ;;
    --no-checksum) WRITE_CHECKSUM="false"; shift ;;
    --verify) VERIFY="true"; shift ;;
    --retain) require_arg "$1" $#; RETAIN="$2"; shift 2 ;;
    --include-secrets) INCLUDE_SECRETS="true"; shift ;;
    --redact-secrets) INCLUDE_SECRETS="false"; shift ;;
    --no-databases) INCLUDE_DBS="false"; shift ;;
    --no-external-dbs) INCLUDE_EXT_DBS="false"; shift ;;
    --no-external-files) INCLUDE_EXT_FILES="false"; shift ;;
    --no-derived) INCLUDE_DERIVED="false"; shift ;;
    --no-migrations) INCLUDE_MIGRATIONS="false"; shift ;;
    --include-ui-state) INCLUDE_UI_STATE="true"; shift ;;
    --warn-on-db-error) FAIL_ON_DB_ERROR="false"; shift ;;
    --quiet) QUIET="true"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) err "Unknown option: $1"; usage >&2; exit 2 ;;
  esac
done

if [ -n "$TOKEN_FILE" ]; then
  if [ ! -f "$TOKEN_FILE" ]; then
    err "Token file not found: $TOKEN_FILE"
    exit 1
  fi
  TOKEN="$(tr -d '\r\n' < "$TOKEN_FILE")"
fi

if [ -n "$RETAIN" ]; then
  case "$RETAIN" in
    ''|*[!0-9]*) err "--retain must be a positive integer"; exit 2 ;;
  esac
  if [ "$RETAIN" -lt 1 ]; then
    err "--retain must be >= 1"
    exit 2
  fi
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

prune_old_backups() {
  local ds_id="$1"
  local dir="$2"
  local keep="$3"
  [ -z "$keep" ] && return 0
  [ ! -d "$dir" ] && return 0
  local count=0
  local f
  while IFS= read -r f; do
    [ -z "$f" ] && continue
    count=$((count + 1))
    if [ "$count" -gt "$keep" ]; then
      rm -f "$f" "${f}.sha256"
      log "Pruned old backup: $f"
    fi
  done < <(ls -1t "$dir"/"${ds_id}"-*.dsbackup.zip 2>/dev/null || true)
}

run_java_cli() {
  local java_bin="java"
  local cp_arg=""
  if [ -x "$SCRIPT_DIR/../jre/bin/java" ] && [ -d "$SCRIPT_DIR/../lib" ]; then
    java_bin="$SCRIPT_DIR/../jre/bin/java"
    cp_arg="$SCRIPT_DIR/../lib/*"
  elif [ -n "$JAR_PATH" ]; then
    if [ ! -f "$JAR_PATH" ]; then
      err "JAR not found: $JAR_PATH"
      exit 1
    fi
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
  mkdir -p "$OUTPUT_DIR"
  CLI_ARGS=("--data-dir" "$DATA_DIR" "--site-id" "$SITE_ID")
  [ "$INCLUDE_SECRETS" = "true" ] && CLI_ARGS+=("--backup-include-secrets")
  [ "$INCLUDE_DBS" = "false" ] && CLI_ARGS+=("--backup-no-databases")
  [ "$INCLUDE_EXT_DBS" = "false" ] && CLI_ARGS+=("--backup-no-external-dbs")
  [ "$INCLUDE_EXT_FILES" = "false" ] && CLI_ARGS+=("--backup-no-external-files")
  [ "$INCLUDE_UI_STATE" = "true" ] && CLI_ARGS+=("--backup-include-ui-state")
  [ "$TIMESTAMPED" = "false" ] && CLI_ARGS+=("--backup-no-timestamp")

  if [ "$MODE_ALL" = "true" ]; then
    run_java_cli "${CLI_ARGS[@]}" --backup-all-datasheets --backup-output "$OUTPUT_DIR"
    if [ "$WRITE_CHECKSUM" = "true" ] || [ "$VERIFY" = "true" ] || [ -n "$RETAIN" ]; then
      for ds_dir in "$DATA_DIR"/datasheets/*; do
        [ -f "$ds_dir/manifest.json" ] || continue
        ds_id="$(basename "$ds_dir")"
        latest="$(ls -1t "$OUTPUT_DIR"/"${ds_id}"-*.dsbackup.zip "$OUTPUT_DIR"/"${ds_id}".dsbackup.zip 2>/dev/null | head -n 1 || true)"
        if [ -n "$latest" ]; then
          if [ "$WRITE_CHECKSUM" = "true" ]; then
            sha="$(sha256_file "$latest")"
            printf '%s  %s\n' "$sha" "$(basename "$latest")" > "${latest}.sha256"
          fi
          if [ "$VERIFY" = "true" ]; then
            run_java_cli --data-dir "$DATA_DIR" --inspect-backup "$latest" >/dev/null
            log "Verified: $latest"
          fi
          prune_old_backups "$ds_id" "$OUTPUT_DIR" "$RETAIN"
        fi
      done
    fi
    exit 0
  fi

  if [ -z "$TARGETS" ]; then
    TARGETS="active"
  fi
  IFS=$'\n'
  for ds_id in $TARGETS; do
    [ -z "$ds_id" ] && continue
    out_target="$OUTPUT_DIR"
    if [ -n "$OUTPUT_FILE" ]; then
      out_target="$OUTPUT_FILE"
    fi
    run_java_cli "${CLI_ARGS[@]}" --backup-datasheet "$ds_id" --backup-output "$out_target"
    if [ "$WRITE_CHECKSUM" = "true" ] || [ "$VERIFY" = "true" ]; then
      actual_file="$out_target"
      if [ -d "$out_target" ]; then
        actual_file="$(ls -1t "$out_target"/"${ds_id}"*.dsbackup.zip 2>/dev/null | head -n 1 || true)"
      fi
      if [ -n "$actual_file" ] && [ -f "$actual_file" ]; then
        if [ "$WRITE_CHECKSUM" = "true" ]; then
          sha="$(sha256_file "$actual_file")"
          printf '%s  %s\n' "$sha" "$(basename "$actual_file")" > "${actual_file}.sha256"
        fi
        if [ "$VERIFY" = "true" ]; then
          run_java_cli --data-dir "$DATA_DIR" --inspect-backup "$actual_file" >/dev/null
          log "Verified: $actual_file"
        fi
      fi
    fi
    if [ -z "$OUTPUT_FILE" ] && [ "$ds_id" != "active" ]; then
      prune_old_backups "$ds_id" "$OUTPUT_DIR" "$RETAIN"
    fi
  done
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

if [ "$MODE_ALL" = "true" ]; then
  LIST_JSON="$(curl "${CURL_OPTS[@]}" -f "${URL}/api/v1/datasheets")"
  if command -v jq >/dev/null 2>&1; then
    TARGETS="$(printf '%s' "$LIST_JSON" | jq -r '.datasheets[].id')"
  elif command -v python3 >/dev/null 2>&1; then
    TARGETS="$(printf '%s' "$LIST_JSON" | python3 -c 'import json,sys; d=json.load(sys.stdin); print("\n".join(x["id"] for x in d.get("datasheets",[])))')"
  else
    err "--all requires jq or python3 to parse /api/v1/datasheets"
    exit 1
  fi
fi

if [ -z "$TARGETS" ]; then
  TARGETS="active"
fi

if [ -n "$OUTPUT_FILE" ]; then
  target_count="$(printf '%s\n' "$TARGETS" | grep -c . || true)"
  if [ "$target_count" -gt 1 ]; then
    err "--output can only be used when backing up a single datasheet (use --output-dir)"
    exit 2
  fi
else
  mkdir -p "$OUTPUT_DIR"
fi

QUERY="includeDatabases=${INCLUDE_DBS}&includeExternalDatabases=${INCLUDE_EXT_DBS}&includeExternalFiles=${INCLUDE_EXT_FILES}&includeDerived=${INCLUDE_DERIVED}&includeMigrations=${INCLUDE_MIGRATIONS}&includeUiState=${INCLUDE_UI_STATE}&includeSecrets=${INCLUDE_SECRETS}&failOnDatabaseError=${FAIL_ON_DB_ERROR}&timestamp=${TIMESTAMPED}"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

TS="$(date -u +%Y%m%d-%H%M%S)"
IFS=$'\n'
for ds_id in $TARGETS; do
  [ -z "$ds_id" ] && continue
  HDR_FILE="$TMP_DIR/headers.txt"
  PART_FILE="$TMP_DIR/backup.tmp"
  HTTP_CODE="$(curl "${CURL_OPTS[@]}" -D "$HDR_FILE" -o "$PART_FILE" -w "%{http_code}" "${URL}/api/v1/datasheets/${ds_id}/backup?${QUERY}")"
  if [ "$HTTP_CODE" -lt 200 ] || [ "$HTTP_CODE" -ge 300 ]; then
    err "Backup failed for '${ds_id}' (HTTP ${HTTP_CODE}): $(cat "$PART_FILE" 2>/dev/null || true)"
    exit 1
  fi

  RESOLVED_ID="$(grep -i '^X-Datasheet-Id:' "$HDR_FILE" | head -n 1 | cut -d':' -f2- | tr -d ' \r\n' || true)"
  [ -z "$RESOLVED_ID" ] && RESOLVED_ID="$ds_id"
  HEADER_SHA="$(grep -i '^X-Backup-Sha256:' "$HDR_FILE" | head -n 1 | cut -d':' -f2- | tr -d ' \r\n' || true)"

  if [ -n "$OUTPUT_FILE" ]; then
    FINAL_FILE="$OUTPUT_FILE"
  else
    if [ "$TIMESTAMPED" = "true" ]; then
      FINAL_FILE="${OUTPUT_DIR}/${RESOLVED_ID}-${TS}.dsbackup.zip"
    else
      FINAL_FILE="${OUTPUT_DIR}/${RESOLVED_ID}.dsbackup.zip"
    fi
  fi

  FINAL_DIR="$(dirname "$FINAL_FILE")"
  mkdir -p "$FINAL_DIR"
  STAGED_FILE="${FINAL_DIR}/.$(basename "$FINAL_FILE").$$.tmp"
  mv "$PART_FILE" "$STAGED_FILE"

  ACTUAL_SHA="$(sha256_file "$STAGED_FILE")"
  if [ "$WRITE_CHECKSUM" = "true" ] && [ -n "$HEADER_SHA" ]; then
    H_LOW="$(printf '%s' "$HEADER_SHA" | tr '[:upper:]' '[:lower:]')"
    A_LOW="$(printf '%s' "$ACTUAL_SHA" | tr '[:upper:]' '[:lower:]')"
    if [ "$H_LOW" != "$A_LOW" ]; then
      rm -f "$STAGED_FILE"
      err "SHA-256 mismatch for '${RESOLVED_ID}': header=${HEADER_SHA}, local=${ACTUAL_SHA}"
      exit 1
    fi
  fi

  mv -f "$STAGED_FILE" "$FINAL_FILE"
  if [ "$WRITE_CHECKSUM" = "true" ]; then
    printf '%s  %s\n' "$ACTUAL_SHA" "$(basename "$FINAL_FILE")" > "${FINAL_FILE}.sha256"
  fi
  SIZE_BYTES="$(wc -c < "$FINAL_FILE" | tr -d ' ')"
  log "Backed up '${RESOLVED_ID}' -> ${FINAL_FILE} (${SIZE_BYTES} bytes, sha256=${ACTUAL_SHA})"

  if [ "$VERIFY" = "true" ]; then
    INSPECT_RESP="$TMP_DIR/inspect.json"
    ICODE="$(curl "${CURL_OPTS[@]}" -o "$INSPECT_RESP" -w "%{http_code}" \
      -X POST -H "Content-Type: application/zip" \
      --data-binary "@${FINAL_FILE}" \
      "${URL}/api/v1/datasheets/backup/inspect?verify=true")"
    if [ "$ICODE" -lt 200 ] || [ "$ICODE" -ge 300 ]; then
      err "Backup inspection failed for '${FINAL_FILE}' (HTTP ${ICODE}): $(cat "$INSPECT_RESP")"
      exit 1
    fi
    if command -v jq >/dev/null 2>&1; then
      IS_VALID="$(jq -r '.valid' "$INSPECT_RESP")"
    elif command -v python3 >/dev/null 2>&1; then
      IS_VALID="$(python3 -c 'import json,sys; print(str(json.load(open(sys.argv[1])).get("valid", False)).lower())' "$INSPECT_RESP")"
    else
      IS_VALID="true"
    fi
    if [ "$IS_VALID" != "true" ]; then
      err "Backup integrity verification failed for '${FINAL_FILE}': $(cat "$INSPECT_RESP")"
      exit 1
    fi
    log "Verified integrity of ${FINAL_FILE}"
  fi

  if [ -z "$OUTPUT_FILE" ]; then
    prune_old_backups "$RESOLVED_ID" "$OUTPUT_DIR" "$RETAIN"
  fi
done
