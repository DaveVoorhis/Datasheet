---
layout: default
title: Reference
nav_order: 6
---

# Reference: CLI, Config, URIs and Shortcuts

Quick reference for command-line flags, environment variables, `ds://` URI patterns, grid filter syntax, keyboard shortcuts, `site:system` tables, and common troubleshooting steps.

---

## CLI Options

All options accepted by `Datasheet` (and the `StandAloneServer` launcher scripts):

| Option | Description |
| --- | --- |
| `--data-dir <path>` | Root Datasheet data directory (`DATASHEET_DATA_DIR`). |
| `--seed-dir <path>` | Seed datasheet/app directory or `.dsapp.zip` copied when `--data-dir` is empty (`DATASHEET_SEED_DIR`). |
| `--app, --standalone-app <id>` | Lock the server into form-only standalone application mode at `/` (`DATASHEET_STANDALONE_APP`). |
| `--datasheet, --standalone-datasheet <id>` | Target datasheet for standalone app mode or `--deploy-app` (`DATASHEET_STANDALONE_DATASHEET`). |
| `--deploy-app <path>` | Deploy a `.dsapp.zip` bundle on startup (`DATASHEET_DEPLOY_APP`). |
| `--host <addr>` | HTTP bind address (default: `127.0.0.1`; `DATASHEET_HOST`). |
| `--port <port>` | HTTP listen port (default: `8080`; `DATASHEET_PORT`). |
| `--site-id <id>` | Unique Site identifier (default: `local-site`; `DATASHEET_SITE_ID`; legacy alias: `--cell-id`). |
| `--cors-origins <list>` | Comma-separated allowed CORS and MCP HTTP origins (`DATASHEET_CORS_ORIGINS`). |
| `--bootstrap` / `--no-bootstrap` | Enable or disable seeding the instructional demo datasheet (a sample workspace provided for demonstration only — not a core product) when empty (default: enabled). |
| `--noopen, --no-open` / `--open` | Disable or force opening the default browser on startup. |
| `--no-splash, --nosplash` | Disable the native JVM splash screen and early startup progress page. |
| `--daemon` / `--no-daemon` | Keep the backend running after the frontend closes (or shut down automatically). |
| `--mcp-stdio` | Run the MCP JSON-RPC 2.0 server over `stdin`/`stdout` (logs routed to `stderr`; defaults unauthenticated sessions to `operator`). |
| `--mcp-profile <name>` | Cap the active MCP tool profile: `readonly`, `analyst`, `operator`, or `admin` (`DATASHEET_MCP_PROFILE`). |
| `--mcp-tools-allow <csv>` | Comma-separated MCP tool allowlist layered onto the active profile (action/argument guards remain active below `admin`; `DATASHEET_MCP_TOOLS_ALLOW`). |
| `--mcp-tools-deny <csv>` | Comma-separated MCP tool denylist (`DATASHEET_MCP_TOOLS_DENY`). |
| `--core-only` | Run headless Tier 1 + Tier 2 mode, disabling Tier 3 Forms, Reports, Applications, and QBE/Graph builders (`DATASHEET_CORE_ONLY`). Cannot be combined with `--app`. |
| `--iam-db-url <jdbcUrl>` | External IAM database JDBC URL (default: SQLite `<dataDir>/iam.db`). |
| `--iam-db-user <user>` | IAM database username. |
| `--iam-db-password <pass>` | IAM database password. |
| `--iam-db-driver <class>` | IAM database JDBC driver class name. |
| `--bootstrap-admin <id>` | Bootstrap `site-admin` email or `provider:sub`. |
| `--public-base-url <url>` | External base URL for OAuth/OIDC callbacks. |
| `--migrate-iam-db` | Migrate the current IAM DB into `--iam-target-url` and exit. |
| `--iam-target-url <url>` | Target JDBC URL for `--migrate-iam-db`. |
| `--iam-target-user <user>` | Target JDBC username for `--migrate-iam-db`. |
| `--iam-target-password <pass>` | Target JDBC password for `--migrate-iam-db`. |
| `--iam-target-driver <class>` | Target JDBC driver class name for `--migrate-iam-db`. |
| `--iam-include-sessions` | Copy active `iam_sessions` rows during `--migrate-iam-db`. |
| `--iam-include-audit` | Copy IAM audit events during `--migrate-iam-db` (default: enabled). |
| `--iam-replace` | Overwrite a non-empty target IAM DB during `--migrate-iam-db`. |
| `--backup-datasheet <id>` | Create a full offline `.dsbackup.zip` for `<id>` (or `active`) and exit. |
| `--backup-all-datasheets` | Create offline `.dsbackup.zip` backups for all datasheets into `--backup-output`. |
| `--backup-output <path>` | Output archive file or directory for offline backups. |
| `--backup-include-secrets` | Include unredacted credentials in offline backups (default: redacted). |
| `--backup-no-databases` | Exclude SQL database files/snapshots from offline backup. |
| `--backup-no-external-dbs` | Exclude external non-SQLite JDBC snapshots from offline backup. |
| `--backup-no-external-files` | Exclude external file datasources from offline backup. |
| `--backup-include-ui-state` | Include per-user `ui-state.json` in offline backup. |
| `--backup-no-timestamp` | Omit UTC timestamp from generated backup filename(s). |
| `--inspect-backup <zip>` | Inspect and verify SHA-256 checksums of a `.dsbackup.zip` archive and exit. |
| `--restore-datasheet <zip>` | Restore a `.dsbackup.zip` archive offline into `--data-dir` and exit. |
| `--target-datasheet-id <id>` | Override destination datasheet ID on offline restore. |
| `--external-db-strategy <s>` | `CONVERT_TO_SQLITE` (default), `RESTORE_TO_TARGET`, or `SKIP_DATA`. |
| `--restore-overwrite` | Overwrite an existing datasheet ID during offline restore. |
| `--restore-activate` | Mark the restored datasheet as default in `default.txt`. |
| `--restore-no-databases` | Skip database restoration during offline restore. |
| `--restore-no-verify` | Skip SHA-256 checksum checks during inspect/restore. |
| `--version, -V` | Print Engine and SDK semantic versions and exit. |
| `-h, --help, -?` | Show CLI usage help and exit. |

---

## Environment Variables

### Core Site Engine

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_SITE_ID` | `local-site` | Unique Site identifier (legacy fallback: `DATASHEET_CELL_ID`). |
| `DATASHEET_HOST` | `127.0.0.1` | HTTP bind address (`0.0.0.0` for remote access). |
| `DATASHEET_PORT` | `8080` | HTTP listen port (`0` ephemeral in `--mcp-stdio` when unset). |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Root data directory (`~/.datasheet-data` for packaged desktop apps). |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed the instructional demo datasheet (a sample workspace provided for demonstration only — not a core product) when empty. |
| `DATASHEET_SEED_DIR` | *(empty)* | Seed directory or `.dsapp.zip` copied when `--data-dir` is empty. |
| `DATASHEET_STANDALONE_APP` | *(empty)* | Form-only standalone application ID served at `/`. |
| `DATASHEET_STANDALONE_DATASHEET` | *(empty)* | Target datasheet for standalone app mode or `--deploy-app`. |
| `DATASHEET_DEPLOY_APP` | *(empty)* | `.dsapp.zip` bundle or directory deployed on startup. |
| `DATASHEET_SPLASH` | `true` | Enable native splash screen and early startup progress page. |
| `DATASHEET_OPEN_BROWSER` | `true` | Open the UI URL in the default browser on startup. |
| `DATASHEET_DAEMON` | `false` | Keep the backend running after the frontend closes. |
| `DATASHEET_MCP_STDIO` | `false` | Run MCP JSON-RPC 2.0 over `stdin`/`stdout`. |
| `DATASHEET_MCP_PROFILE` | *(auto)* | Scoped MCP tool profile (`readonly`, `analyst`, `operator`, `admin`). Unauthenticated `--mcp-stdio` defaults to `operator`; authenticated sessions default to the RBAC-derived cap (max `operator` unless explicitly set to `admin`). |
| `DATASHEET_MCP_TOOLS_ALLOW` | *(empty)* | Comma-separated MCP tool allowlist override. |
| `DATASHEET_MCP_TOOLS_DENY` | *(empty)* | Comma-separated MCP tool denylist override. |
| `DATASHEET_CORE_ONLY` | `false` | Disable Tier 3 presentation routes, MCP tools, and UI sections (`CORE_ONLY_MODE`). |
| `DATASHEET_CORS_ORIGINS` | *(empty — same-origin)* | Comma-separated allowed CORS and MCP HTTP `Origin` values. |
| `DATASHEET_DISABLE_IDE_LAUNCH` | `false` | Disable loopback **Open in IDE** launching from the Code Workbench. |
| `DATASHEET_ALLOW_REMOTE_DEBUG` | `false` | Permit Code Workbench live debugging from non-loopback connections. |
| `DATASHEET_BLOCK_PRIVATE_NETWORKS` | `false` | Block outbound Site requests to private/loopback network targets when `true`. |
| `DATASHEET_LOCAL_WORKERS` | `true` | Auto-spawn loopback Python and Node.js workers when available. |
| `DATASHEET_MAX_BACKUP_BYTES` | `2147483648` (2 GiB) | Maximum upload and uncompressed size for `.dsbackup.zip` inspect/restore operations. |

### IAM, Sessions and JWT Verification

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_AUTH_ENABLED` | `false` | Require authentication and enforce RBAC policies. |
| `DATASHEET_BOOTSTRAP_ADMIN` | *(empty)* | Email or `provider:sub` automatically granted `site-admin`. |
| `DATASHEET_PUBLIC_BASE_URL` | *(empty)* | Public origin used to construct OAuth/OIDC callback URLs. |
| `DATASHEET_IAM_SESSION_SECRET` | *(empty)* | Signing secret for browser login sessions. |
| `DATASHEET_IAM_ENCRYPTION_KEY` | *(empty)* | Reserved IAM secret encryption key blocked from `${ENV_VAR}` datasource/REST placeholder expansion by `EnvPlaceholderResolver`. |
| `DATASHEET_IAM_SESSION_TTL` | `28800` | Maximum session lifetime in seconds (8 hours). |
| `DATASHEET_IAM_SESSION_IDLE_TTL` | `3600` | Session idle timeout in seconds (1 hour). |
| `DATASHEET_IAM_DB_URL` | *(SQLite `<dataDir>/iam.db`)* | External JDBC URL for portable IAM storage. |
| `DATASHEET_IAM_DB_USER` | *(empty)* | IAM database username. |
| `DATASHEET_IAM_DB_PASSWORD` | *(empty)* | IAM database password. |
| `DATASHEET_IAM_DB_DRIVER` | *(empty)* | IAM database JDBC driver class name. |
| `DATASHEET_IAM_DB_POOL_SIZE` | *(auto)* | Optional positive connection pool size for IAM storage. |
| `DATASHEET_IAM_ALLOW_PRIVATE_IDP` | `true` | Allow OIDC/OAuth discovery URLs on private/loopback networks. |
| `DATASHEET_IAM_TARGET_URL` | *(empty)* | Target JDBC URL for `--migrate-iam-db`. |
| `DATASHEET_IAM_TARGET_USER` | *(empty)* | Target JDBC username for `--migrate-iam-db`. |
| `DATASHEET_IAM_TARGET_PASSWORD` | *(empty)* | Target JDBC password for `--migrate-iam-db`. |
| `DATASHEET_IAM_TARGET_DRIVER` | *(empty)* | Target JDBC driver class name for `--migrate-iam-db`. |
| `DATASHEET_JWT_SECRET` | *(empty)* | Shared HMAC secret for `HS256`/`HS384`/`HS512` JWTs. |
| `DATASHEET_JWT_PUBLIC_KEY` / `_FILE` | *(empty)* | PEM public key (inline or file) for `RS*`/`ES*` JWTs. |
| `DATASHEET_JWKS_JSON` / `_FILE` | *(empty)* | Offline JWKS JSON (inline or path; also auto-loads `<dataDir>/jwks.json`). |
| `DATASHEET_JWT_ISSUER` / `_AUDIENCE` | *(empty)* | Optional expected `iss` / `aud` claim checks. |

### Worker Connections (Site Engine and Worker Processes)

| Variable | Scope | Default | Description |
| --- | --- | --- | --- |
| `DATASHEET_WORKER_URL` | Engine | *(in-process)* | Comma-separated `ds-runtime-jvm` worker base URL(s). |
| `DATASHEET_PYTHON_WORKER_URL` | Engine | *(empty)* | Comma-separated `ds-runtime-python` worker base URL(s). |
| `DATASHEET_JS_WORKER_URL` | Engine | *(empty)* | Comma-separated `ds-runtime-js` worker base URL(s). |
| `DATASHEET_WORKER_SECRET` | Both | *(empty)* | Optional shared secret sent/verified via `X-Worker-Secret`. |
| `DATASHEET_WORKER_DEBUG_ALLOWED` | Python / JS | *(empty / `false`)* | Enable loopback `/_debug/*` live debugger control endpoints (auto-set by `LocalWorkerManager`). |
| `DATASHEET_WORKER_PLATFORM_THREADS` | JVM Worker | `false` | Use cached platform threads instead of virtual threads for Java JDI debugging. |
| `DATASHEET_WORKER_HOST` | Worker | `127.0.0.1` (`0.0.0.0` in Docker) | Worker HTTP bind address. |
| `DATASHEET_WORKER_PORT` | Worker | `9090` / `9091` / `9092` | Worker HTTP listen port (JVM / Python / Node.js). |
| `DATASHEET_PLUGIN_DIR` | Worker | `./plugins` (`/plugins` in Docker) | Directory for plugin artifacts and modules. |
| `DATASHEET_BUILTIN_PLUGIN_DIR` | Python / JS | `./plugins` | Built-in sample plugin scan directory. |
| `DATASHEET_SDK_PYTHON_DIR` / `_JS_DIR` | Python / JS | *(empty)* | Optional SDK module root for workspace plugins. |
| `DATASHEET_SITE_API_URL` | Worker | `http://host.docker.internal:8080` | Fallback Site API URL when `X-Site-Api-Url` is omitted (legacy fallbacks: `DATASHEET_CELL_API_URL`, `X-Cell-Api-Url`). |
| `DATASHEET_AUTH_TOKEN` | Worker | *(empty)* | Optional fallback Bearer token for Site API callbacks. |

---

## `ds://` URI Reference

Paste any `ds://` URI directly into the workbench location bar (or pass it to `SiteUri` / `SiteContext` / MCP tools). The examples below reference resources from the built-in instructional demo datasheet:

| Resource | Pattern / Example |
| --- | --- |
| Datasheet workspace | `ds://local-site/datasheets/default` |
| SQL table grid | `ds://local-site/datasheets/default/inventory/Inventory` |
| SQL view grid | `ds://local-site/datasheets/default/fulfillment/ActiveShipments` |
| SQL stored procedure / function | `ds://local-site/datasheets/default/fulfillment/procedures/CalculateFreightQuote` |
| Interactive SQL session | `ds://local-site/datasheets/default/inventory/sql` |
| Database ERD (editable when writable) | `ds://local-site/datasheets/default/inventory/erd` |
| External REST table | `ds://local-site/datasheets/default/rest:inventory-api/Items` |
| Linked `ds://` feed | `ds://local-site/datasheets/default/ds:shared-finance/Budgets` |
| Programmatic datasource | `ds://local-site/datasheets/default/prog:fx-rates/ExchangeRates` |
| File datasource | `ds://local-site/datasheets/default/file:regional-sales/regional-sales` |
| Git repository | `ds://local-site/datasheets/default/git:code/Source_Files` |
| View (and parameterized View) | `ds://local-site/datasheets/default/views/low-stock-alerts` · `ds://local-site/datasheets/default/views/inventory-stock-search?min_stock=50` |
| Update definition | `ds://local-site/datasheets/default/updates/log-low-stock-work-notes` |
| Form | `ds://local-site/datasheets/default/forms/order-entry-master-detail` |
| Application (and metadata grids) | `ds://local-site/datasheets/default/apps/operations-portal` · `ds://local-site/datasheets/default/applications/Applications` · `ds://local-site/datasheets/default/app:operations-portal/Forms` |
| Summary Report (and metadata grids) | `ds://local-site/datasheets/default/reports/inventory-executive-summary` · `ds://local-site/datasheets/default/report:inventory-executive-summary/Charts` |
| Custom column type | `ds://local-site/datasheets/default/types/EMAIL` |
| Exposed shared resource | `ds://local-site/datasheets/default/resources/inventory-feed` |
| Hosted REST endpoint | `ds://local-site/datasheets/default/endpoints/quotes/SKU-1001?qty=4` |
| System registry table | `ds://local-site/datasheets/default/site:system/Endpoints` |

---

## Grid Filter Expressions and Keyboard Shortcuts

### Per-Column Filter Expressions

| Syntax | Meaning | Example |
| --- | --- | --- |
| `term` | Case-insensitive substring match | `sensor` |
| `!term` | Exclude rows containing `term` | `!discontinued` |
| `=null`, `=empty`, `is:null` | Match null or empty cells | `=null` |
| `!null`, `!empty`, `not:null` | Match non-empty cells | `!null` |
| `=`, `!=`, `>`, `>=`, `<`, `<=` | Exact, numeric, or lexical comparison | `<=50`, `>=19.99`, `!=Review` |
| `min..max` | Inclusive range (numbers or dates) | `10..100` |
| `true` / `false` | Boolean column match | `true` |

### Keyboard Shortcuts and Navigation

| Action | Shortcut / Control |
| --- | --- |
| Focus global grid search | `/` |
| Multi-column sort | `Shift+Click` column headers (then **Arrange sorted**) |
| Open popup text editor on a string cell | `F2` or `Alt+Enter` |
| Apply edit in popup text editor | `Cmd/Ctrl+S` |
| Find / close Find in text editor | `Cmd/Ctrl+F` / `Esc` |
| Find across Code Workbench files | `Cmd/Ctrl+Shift+F` |
| Execute query / script in SQL Session | `Cmd/Ctrl+Enter` |
| Navigate location history | `Alt+Left` / `Alt+Right` |
| Toggle **Connect FK** mode in Editable ERD | `C` |
| Clear sidebar search / cancel **Connect FK** mode | `Esc` |

---

## `site:system` Virtual Tables

Expand **Datasources → System** (or query `/datasheets/<dsId>/api/v1/system/tables`) to inspect internal Site registries as standard grids:

- `Endpoints`
- `Hooks`
- `Plugins`
- `Types`
- `Datasources`
- `Datasheets`
- `Rest_Operations`
- `Exposed_Resources`
- `Peers`
- `Transactions`
- `Mcp_Audit` *(read-only persistent MCP invocation audit trail with secret redaction; when auth is enabled, non-admins require explicit `TABLE:site:system:Mcp_Audit:read` and see only rows scoped to the active Datasheet, while `site-admin` sees site-wide audit records across all Datasheets)*
- `Pending_Changes` *(read-only staged changeset queue awaiting human review/approval)*

---

## Troubleshooting

| Symptom | Cause and Fix |
| --- | --- |
| **Port 8080 already in use** | Pass `--port 8081` (or set `DATASHEET_PORT=8081`), or stop the other process listening on port 8080. |
| **External JDBC driver class not found** | On packaged/`StandAloneServer` installs, drop the driver JAR into `lib/`. When running the shaded fat JAR directly, launch with `-cp "datasheet-<version>-all.jar:/path/to/drivers/*" org.reldb.datasheet.Datasheet` instead of `-jar`. |
| **Live grid sync disconnects or SSE stalls behind Nginx** | Ensure `/datasheets/*/ws/grid` sends `Upgrade` / `Connection "upgrade"` headers, and `/datasheets/*/stream/events`, `/mcp`, and `/datasheets/*/mcp` set `proxy_buffering off;` and `proxy_cache off;` (or `flush_interval -1` in Caddy). |
| **OIDC / OAuth redirect URI mismatch** | Set `DATASHEET_PUBLIC_BASE_URL` to your exact external HTTPS URL (no trailing slash) and register `<public-base-url>/api/v1/auth/callback/<providerId>` in your identity provider. |
| **HTTP `410 Gone` (`DATASOURCE_RENAMED`)** | A datasource was renamed atomically; read the response body for the replacement datasource ID and update any external clients or bookmarks. |
| **HTTP `403 STANDALONE_APP_MODE`** | The server was started with `--app <appId>`, which intentionally blocks workbench, design, and MCP routes so end users only access the Application Player at `/`. |
| **HTTP `403 CORE_ONLY_MODE`** | The server was started with `--core-only` (`DATASHEET_CORE_ONLY=true`), which intentionally disables Tier 3 Forms, Summary Reports, Applications, and QBE/Graph translation routes and MCP tools. |
| **HTTP `409 CONFLICT` on pending-change approval** | The target row changed or was deleted after the changeset was staged (`expectedEtag` mismatch). Re-stage from the latest row or inspect the diff in **Pending** inside the Grid UI. |
| **HTTP `401` with `WWW-Authenticate: Bearer resource_metadata=...`** | Auth is enabled on `/mcp` or `/datasheets/:dsId/mcp`. Fetch the RFC 9728 Protected Resource Metadata document URL advertised in the header (`/.well-known/oauth-protected-resource/...`) to complete OAuth 2.1 discovery. |
| **Python or Node.js plugin shows no worker** | Confirm `python3` or `node` is on `PATH` and `DATASHEET_LOCAL_WORKERS=true` (or point `DATASHEET_PYTHON_WORKER_URL` / `DATASHEET_JS_WORKER_URL` at running Docker worker containers). |

## Legacy `Cell` Compatibility Aliases

The term **Site** replaced **Cell** for deployment instances (spreadsheet/form/report **cells** keep the name *cell*). For backward compatibility, the following legacy aliases are still accepted:

| Canonical Name | Legacy Alias |
| --- | --- |
| `--site-id` | `--cell-id` (`--site-id` takes precedence) |
| `DATASHEET_SITE_ID` / `datasheet.site.id` | `DATASHEET_CELL_ID` / `datasheet.cell.id` |
| `DATASHEET_SITE_API_URL` | `DATASHEET_CELL_API_URL` |
| `X-Site-Api-Url`, `X-Site-Auth` | `X-Cell-Api-Url`, `X-Cell-Auth` |
| `GET /api/v1/site/info` | `GET /api/v1/cell/info` |
| `site:system` | `cell:system` |
| `site-admin` | `cell-admin` (plus `admin`) |
| MCP `get_site_info` | `get_cell_info` |
| JSON fields `*SiteId`, `*SiteUrl`, `rewriteSiteReferences` | `*CellId`, `*CellUrl`, `rewriteCellReferences` |
| Backup/restore/migrate scripts `--no-rewrite-site-refs` / `-NoRewriteSiteRefs` | `--no-rewrite-cell-refs` / `-NoRewriteCellRefs` |
