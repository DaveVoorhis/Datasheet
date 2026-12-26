#!/usr/bin/env bash
# Copies or migrates one or all Datasheets (including databases, files, and code/) from one Site to another.
# Supports direct server-to-server transfer and --relay mode (through this machine).
# Compatible with macOS Bash 3.2 and Linux Bash 4+/5+.

set -euo pipefail

SOURCE_URL=""
TARGET_URL=""
SOURCE_TOKEN="${DATASHEET_SOURCE_TOKEN:-}"
SOURCE_TOKEN_FILE=""
TARGET_TOKEN="${DATASHEET_TARGET_TOKEN:-}"
TARGET_TOKEN_FILE=""
DATASHEET_ID="active"
MODE_ALL="false"
TARGET_ID=""
MODE="COPY"
RELAY="false"
OVERWRITE="false"
ACTIVATE="false"
INCLUDE_SECRETS="false"
INCLUDE_DBS="true"
INCLUDE_EXT_DBS="true"
EXT_DB_STRATEGY="CONVERT_TO_SQLITE"
REWRITE_REFS="true"
DRY_RUN="false"
CA_CERT=""
INSECURE="false"
TIMEOUT="600"

err() {
  printf 'ERROR: %s\n' "$*" >&2
}

usage() {
  cat <<EOF
Usage: $(basename "$0") --source-url <url> --target-url <url> [options]

Options:
  --source-url <url>             Source Site base URL (required)
  --target-url <url>             Target Site base URL (required)
  --source-token <tok>           Bearer token for source Site
  --source-token-file <path>     Read source Bearer token from file
  --target-token <tok>           Bearer token for target Site
  --target-token-file <path>     Read target Bearer token from file
  --datasheet <id>               Source datasheet ID (default: Site default)
  --all                          Copy/migrate all datasheets on the source Site
  --target-id <id>               Override destination datasheet ID (single datasheet only)
  --mode <copy|migrate>          copy (default) or migrate (deletes source after verified transfer)
  --relay                        Download locally, verify SHA-256, then upload to target (firewall-safe)
  --overwrite                    Overwrite destination datasheet if ID already exists
  --activate                     Mark destination datasheet as the target Site default
  --include-secrets              Include unredacted credentials in transfer
  --no-databases                 Exclude SQL databases
  --no-external-dbs              Exclude external JDBC database snapshots
  --external-db-strategy <mode>  CONVERT_TO_SQLITE (default), RESTORE_TO_TARGET, or SKIP_DATA
  --no-rewrite-site-refs         Keep original sourceSiteId ds:// URIs verbatim (alias: --no-rewrite-cell-refs)
  --dry-run                      Print planned actions without transferring
  --ca-cert <path>               Custom CA certificate bundle for HTTPS
  --insecure                     Skip TLS certificate verification (-k)
  --timeout <sec>                HTTP transfer timeout in seconds (default: 600)
  -h, --help                     Show this help message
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
    --source-url) require_arg "$1" $#; SOURCE_URL="$2"; shift 2 ;;
    --target-url) require_arg "$1" $#; TARGET_URL="$2"; shift 2 ;;
    --source-token) require_arg "$1" $#; SOURCE_TOKEN="$2"; shift 2 ;;
    --source-token-file) require_arg "$1" $#; SOURCE_TOKEN_FILE="$2"; shift 2 ;;
    --target-token) require_arg "$1" $#; TARGET_TOKEN="$2"; shift 2 ;;
    --target-token-file) require_arg "$1" $#; TARGET_TOKEN_FILE="$2"; shift 2 ;;
    --datasheet) require_arg "$1" $#; DATASHEET_ID="$2"; shift 2 ;;
    --all) MODE_ALL="true"; shift ;;
    --target-id) require_arg "$1" $#; TARGET_ID="$2"; shift 2 ;;
    --mode) require_arg "$1" $#; MODE="$(printf '%s' "$2" | tr '[:lower:]' '[:upper:]')"; shift 2 ;;
    --relay) RELAY="true"; shift ;;
    --overwrite) OVERWRITE="true"; shift ;;
    --activate) ACTIVATE="true"; shift ;;
    --include-secrets) INCLUDE_SECRETS="true"; shift ;;
    --no-databases) INCLUDE_DBS="false"; shift ;;
    --no-external-dbs) INCLUDE_EXT_DBS="false"; shift ;;
    --external-db-strategy) require_arg "$1" $#; EXT_DB_STRATEGY="$2"; shift 2 ;;
    --no-rewrite-site-refs|--no-rewrite-cell-refs) REWRITE_REFS="false"; shift ;;
    --dry-run) DRY_RUN="true"; shift ;;
    --ca-cert) require_arg "$1" $#; CA_CERT="$2"; shift 2 ;;
    --insecure) INSECURE="true"; shift ;;
    --timeout) require_arg "$1" $#; TIMEOUT="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) err "Unknown option: $1"; usage >&2; exit 2 ;;
  esac
done

if [ -z "$SOURCE_URL" ] || [ -z "$TARGET_URL" ]; then
  err "Both --source-url and --target-url are required"
  usage >&2
  exit 2
fi
if [ "$MODE" != "COPY" ] && [ "$MODE" != "MIGRATE" ]; then
  err "--mode must be 'copy' or 'migrate'"
  exit 2
fi
if [ -n "$SOURCE_TOKEN_FILE" ]; then
  SOURCE_TOKEN="$(tr -d '\r\n' < "$SOURCE_TOKEN_FILE")"
fi
if [ -n "$TARGET_TOKEN_FILE" ]; then
  TARGET_TOKEN="$(tr -d '\r\n' < "$TARGET_TOKEN_FILE")"
fi

SOURCE_URL="${SOURCE_URL%/}"
TARGET_URL="${TARGET_URL%/}"

SRC_CURL=(-sS --max-time "$TIMEOUT")
TGT_CURL=(-sS --max-time "$TIMEOUT")
[ -n "$SOURCE_TOKEN" ] && SRC_CURL+=(-H "Authorization: Bearer $SOURCE_TOKEN")
[ -n "$TARGET_TOKEN" ] && TGT_CURL+=(-H "Authorization: Bearer $TARGET_TOKEN")
if [ -n "$CA_CERT" ]; then
  SRC_CURL+=(--cacert "$CA_CERT")
  TGT_CURL+=(--cacert "$CA_CERT")
fi
if [ "$INSECURE" = "true" ]; then
  SRC_CURL+=(-k)
  TGT_CURL+=(-k)
fi

if [ "$MODE_ALL" = "true" ]; then
  if [ -n "$TARGET_ID" ]; then
    err "--target-id cannot be combined with --all"
    exit 2
  fi
  LIST_JSON="$(curl "${SRC_CURL[@]}" -f "${SOURCE_URL}/api/v1/datasheets")"
  if command -v jq >/dev/null 2>&1; then
    IDS="$(printf '%s' "$LIST_JSON" | jq -r '.datasheets[].id')"
  else
    IDS="$(printf '%s' "$LIST_JSON" | python3 -c 'import json,sys; d=json.load(sys.stdin); print("\n".join(x["id"] for x in d.get("datasheets",[])))')"
  fi
else
  IDS="$DATASHEET_ID"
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

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

IFS=$'\n'
for id in $IDS; do
  [ -z "$id" ] && continue
  DEST_ID="${TARGET_ID:-$id}"
  if [ "$DRY_RUN" = "true" ]; then
    printf '[dry-run] %s (%s) %s:%s -> %s:%s\n' "$MODE" "$( [ "$RELAY" = "true" ] && echo relay || echo direct )" "$SOURCE_URL" "$id" "$TARGET_URL" "$DEST_ID"
    continue
  fi

  if [ "$RELAY" = "true" ]; then
    HDR_FILE="$TMP_DIR/hdr.txt"
    ZIP_FILE="$TMP_DIR/relay.dsbackup.zip"
    RESP_FILE="$TMP_DIR/resp.json"
    QUERY="includeDatabases=${INCLUDE_DBS}&includeExternalDatabases=${INCLUDE_EXT_DBS}&includeSecrets=${INCLUDE_SECRETS}"
    SCODE="$(curl "${SRC_CURL[@]}" -D "$HDR_FILE" -o "$ZIP_FILE" -w "%{http_code}" "${SOURCE_URL}/api/v1/datasheets/${id}/backup?${QUERY}")"
    if [ "$SCODE" -lt 200 ] || [ "$SCODE" -ge 300 ]; then
      err "Relay download failed for '${id}' (HTTP ${SCODE}): $(cat "$ZIP_FILE")"
      exit 1
    fi
    RESOLVED_SRC="$(grep -i '^X-Datasheet-Id:' "$HDR_FILE" | head -n 1 | cut -d':' -f2- | tr -d ' \r\n' || true)"
    [ -z "$RESOLVED_SRC" ] && RESOLVED_SRC="$id"
    HDR_SHA="$(grep -i '^X-Backup-Sha256:' "$HDR_FILE" | head -n 1 | cut -d':' -f2- | tr -d ' \r\n' || true)"
    ACTUAL_SHA="$(sha256_file "$ZIP_FILE")"
    if [ -n "$HDR_SHA" ]; then
      H_LOW="$(printf '%s' "$HDR_SHA" | tr '[:upper:]' '[:lower:]')"
      A_LOW="$(printf '%s' "$ACTUAL_SHA" | tr '[:upper:]' '[:lower:]')"
      if [ "$H_LOW" != "$A_LOW" ]; then
        err "Relay SHA-256 mismatch for '${RESOLVED_SRC}': expected=${HDR_SHA}, actual=${ACTUAL_SHA}"
        exit 1
      fi
    fi

    EFFECTIVE_TARGET_ID="$TARGET_ID"
    [ -z "$EFFECTIVE_TARGET_ID" ] && EFFECTIVE_TARGET_ID="$RESOLVED_SRC"
    OPTS_B64="$(python3 - "$EFFECTIVE_TARGET_ID" "$OVERWRITE" "$ACTIVATE" "$INCLUDE_DBS" "$EXT_DB_STRATEGY" "$REWRITE_REFS" <<'PY'
import base64, json, sys
tid, ow, act, dbs, strat, rw = sys.argv[1:7]
def tb(v): return v.lower() == "true"
payload = {
    "targetDatasheetId": tid or None,
    "overwrite": tb(ow),
    "activate": tb(act),
    "restoreDatabases": tb(dbs),
    "externalDbStrategy": strat,
    "preserveExistingSecrets": True,
    "restoreUiState": False,
    "rewriteSiteReferences": tb(rw),
    "verifyChecksums": True,
}
print(base64.b64encode(json.dumps(payload).encode("utf-8")).decode("ascii"))
PY
)"
    TCODE="$(curl "${TGT_CURL[@]}" -o "$RESP_FILE" -w "%{http_code}" \
      -X POST -H "Content-Type: application/zip" \
      -H "X-Backup-Sha256: ${ACTUAL_SHA}" \
      -H "X-Datasheet-Restore-Options: ${OPTS_B64}" \
      --data-binary "@${ZIP_FILE}" \
      "${TARGET_URL}/api/v1/datasheets/restore")"
    if [ "$TCODE" -lt 200 ] || [ "$TCODE" -ge 300 ]; then
      err "Relay upload failed for '${RESOLVED_SRC}' (HTTP ${TCODE}): $(cat "$RESP_FILE")"
      exit 1
    fi
    if [ "$MODE" = "MIGRATE" ]; then
      DCODE="$(curl "${SRC_CURL[@]}" -o "$TMP_DIR/del.json" -w "%{http_code}" -X DELETE "${SOURCE_URL}/api/v1/datasheets/${RESOLVED_SRC}")"
      if [ "$DCODE" -lt 200 ] || [ "$DCODE" -ge 300 ]; then
        printf 'WARNING: Migrated %s to %s, but deleting source returned HTTP %s: %s\n' "$RESOLVED_SRC" "$TARGET_URL" "$DCODE" "$(cat "$TMP_DIR/del.json")" >&2
      fi
    fi
    cat "$RESP_FILE"
    printf '\n'
    continue
  fi

  # Direct server-to-server push via /api/v1/datasheets/:id/transfer
  PAYLOAD="$(python3 - "$TARGET_URL" "$TARGET_TOKEN" "$TARGET_ID" "$MODE" "$OVERWRITE" "$ACTIVATE" "$INCLUDE_SECRETS" "$INCLUDE_DBS" "$INCLUDE_EXT_DBS" "$EXT_DB_STRATEGY" "$REWRITE_REFS" <<'PY'
import json, sys
turl, ttok, tid, mode, ow, act, inc_sec, inc_dbs, inc_ext, strat, rw = sys.argv[1:12]
def tb(v): return v.lower() == "true"
print(json.dumps({
    "targetSiteUrl": turl,
    "bearerToken": ttok or None,
    "targetDatasheetId": tid or None,
    "mode": mode,
    "deleteSource": mode == "MIGRATE",
    "overwrite": tb(ow),
    "activate": tb(act),
    "includeSecrets": tb(inc_sec),
    "includeDatabases": tb(inc_dbs),
    "includeExternalDatabases": tb(inc_ext),
    "externalDbStrategy": strat,
    "rewriteSiteReferences": tb(rw),
}))
PY
)"
  RESP_FILE="$TMP_DIR/xfer.json"
  CODE="$(curl "${SRC_CURL[@]}" -o "$RESP_FILE" -w "%{http_code}" \
    -X POST -H "Content-Type: application/json" \
    -d "$PAYLOAD" \
    "${SOURCE_URL}/api/v1/datasheets/${id}/transfer")"
  cat "$RESP_FILE"
  printf '\n'
  if [ "$CODE" -lt 200 ] || [ "$CODE" -ge 300 ]; then
    err "Transfer failed for '${id}' (HTTP ${CODE})"
    exit 1
  fi
done
