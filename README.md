# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform built on the **Uniform Cell Architecture**.

It unifies relational databases (accessed via standard JDBC/ODBC drivers with Liquibase-backed schema migrations and foreign-key lookups), **external RESTful APIs mounted as editable virtual datasources**, **programmatic `DatasourcePlugin`-backed datasources** (both read-only and update-able across JVM, Python, Node.js, and Git commits), **Views** (derived datasources authored interchangeably as **SQL**, visual **Relational Graph**, or **Query-by-Example (QBE)**), **`ds://` resource sharing and linking** across Cells, **hosted REST endpoints** (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`) with automatic OpenAPI 3.1 export, version-controlled application logic (hosted in Git and executed in isolated runtimes), **persisted directory-based Datasheet workspaces**, and a schema-driven spreadsheet-like Grid UI with a `ds://` location bar—with **no conceptual distinction between local and shared hosts**.

## Core Terminology

| Term | Meaning |
| --- | --- |
| **Cell** | An individual, autonomous instance of the Datasheet system (local on a laptop or shared on a central server—technically identical). |
| **Datasheet** | A self-contained persisted workspace directory (`<dataDir>/datasheets/<id>/manifest.json`, or a mounted external directory) bundling SQL/REST/`ds://`/Programmatic/View datasources, Git repos, exposed resources, hooks, column lookups, endpoints, peers, and Liquibase migration archives. |
| **Cell Engine** | The host software (`engine` / `datasheet-engine`) managing JDBC pools, Liquibase schema migrations, column lookups, external REST connectors, programmatic `DatasourcePlugin` connectors, Views (derived SQLite materializations and visual query translation), `ds://` sharing/linking, hosted `/endpoints/*` dispatch, JGit repositories, plugin execution, peer routing, and the REST/MCP APIs. |
| **Cell API** | The uniform REST-over-HTTP(S) surface exposed by every Cell for Datasheet workspaces, SQL/REST/`ds://`/Programmatic/View datasources, migrations, lookups, `cell:system` grids, hosted endpoints, Git grids, logic hooks, peers, and transactions. |
| **Cell SDK** | The contract library (`org.reldb.datasheet.cell.sdk`) defining `CellPlugin`, `DatasourcePlugin`, `RestEndpointPlugin`, `DatasourceRequest`/`DatasourceResponse`, `EndpointRequest`/`EndpointResponse`, `LookupOption`, and the `CellContext` membrane API. |
| **Cell Logic** | Version-controlled business rules, dynamic lookup providers, validators, programmatic datasource implementations, and REST endpoint handlers (Java JARs/sources compiled dynamically per Git commit, plus Python and Node.js worker runtimes). |
| **Cell URI** | Location-transparent addressing using `ds://<cell-id>/<resource>` (e.g., `ds://local-cell/datasheets/default`, `ds://local-cell/inventory-sqlite/Inventory`, `ds://local-cell/prog:fx-rates/ExchangeRates`, `ds://local-cell/resources/inventory-feed`, `ds://local-cell/endpoints/quotes/SKU-1001?qty=4`, or `ds://local-cell/rest:partner/products`). |

## Repository Layout

```
Datasheet/
├── sdk/            # CellPlugin, DatasourcePlugin, RestEndpointPlugin, CellContext, TriggerEvent, CellUri, RestCellContext, LookupOption
├── sample-plugins/ # Reference plugins: PriceGuardPlugin, InventoryQuotePlugin, FxRatesDatasourcePlugin (RO), WorkNotesDatasourcePlugin (RW)
├── worker/         # Containerized JVM runtime worker (ds-runtime-jvm + Dockerfile, /artifacts/load, /invoke, /endpoint, /datasource)
├── worker-python/  # Containerized Python 3 worker (ds-runtime-python + worker.py + RestCellContext, incl. programmatic plugins)
├── worker-js/      # Containerized Node.js worker (ds-runtime-js + worker.js + RestCellContext, incl. programmatic plugins)
├── engine/         # Vert.x Cell Engine, 7 GridDataProviders, LiquibaseMigrationService, LookupService,
│                   # ProgrammaticDataService, DerivedDefinitionTranslator (SQL/Graph/QBE), GitArtifactService, IAM/JWT, 2PC/XA, SSE/WS, MCP, Grid UI
└── docs/
    └── ARCHITECTURE.md           # Architectural design summary
```

See [Module Boundaries & Polyglot Runtime Architecture](docs/ARCHITECTURE.md#3-module-boundaries--polyglot-runtime-architecture) for why the SDK, polyglot workers, and engine are separated.

## Prerequisites

- **Java 21+** (tested with OpenJDK 24 / `--release 21`)
- **Apache Maven 3.9+**
- **Python 3.9+** and **Node.js 18+** (optional—for running `ds-runtime-python` and `ds-runtime-js` polyglot workers locally or in integration tests)
- **Docker** (optional—only required when running Cell Logic workers in isolated containers)

## Build & Test

```bash
mvn test
mvn package
```

`mvn test` executes the JVM unit/integration tests (including Liquibase schema migration/FK/lookup tests, derived SQL/Graph/QBE translation tests, Git artifact compilation, polyglot Python/Node.js worker tests, offline IAM RBAC tests, 2PC/XA distributed transaction tests, SSE/WebSocket + CBOR/MessagePack payload tests) and headless Chromium browser UI tests (`WebUiPlaywrightTest`) via **Playwright for Java**. On a fresh machine where Playwright browsers are not yet cached, install headless Chromium once:

```bash
mvn -pl engine test-compile exec:java \
  -Dexec.classpathScope=test \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.args="install chromium"
```

To run only the browser UI suite:

```bash
mvn -pl engine test -Dtest=WebUiPlaywrightTest
```

## Run the Vertical Slice Prototype

Start a local Cell Engine (automatically seeds multiple examples across every datasource type: two FK-linked SQLite databases [`inventory-sqlite` with `Inventory`, `Locations`, `Suppliers`, `StockLevels`, `Orders`, `OrderItems`, plus `finance-sqlite` with `CostCenters`, `Budgets`, `Invoices`], two REST connectors [`rest:inventory-api`, `rest:cell-directory`], two exposed `ds://` feeds & two linked `ds://` datasources [`ds:shared-finance`, `ds:shared-notes`], three programmatic datasources [`prog:fx-rates`, `prog:fx-rates-eur`, `prog:work-notes`], four Derived Views [`low-stock-alerts` SQL, `orders-pipeline` Graph, `budget-utilization-qbe` QBE, `inventory-eur-rates` cross-source SQL+Programmatic], two JGit repositories [`git:cell-logic` containing `PriceGuardPlugin.java` & `endpoints.json`, plus `git:ops-policies`], `PriceGuardPlugin` attached to `Inventory.price`, and 8 hosted REST endpoints):

```bash
java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar
```

By default, starting `CellEngineMain` automatically opens **http://localhost:8080/** (or the configured `DATASHEET_HOST`/`DATASHEET_PORT`) in your default browser once the server is listening. Pass `--noopen` (or set `DATASHEET_OPEN_BROWSER=false`) to start headless without launching a browser, then open **http://localhost:8080/** manually to explore the **Single Pane of Glass** Grid UI:
- **`ds://` Browser Location Bar, Collapsible Sidebar & Inline Workspace Panels:** Navigate directly to any `ds://<cell-id>/...` resource (Datasheet workspaces, tables, Programmatic datasources, Views, row keys, hosted endpoints, or Git files) using the top location bar with autocomplete, **Back**/`Forward`/**Home** history buttons, and **Copy**. Use the sidebar toggle handle to collapse/expand the navigation pane and maximize grid space; toolbar actions include **Reload Grid** (re-fetch displayed rows/schema), **Sync ds://** (sync remote `ds://` metadata), **Recompute View** (rebuild a View from its inputs), and **Share ds://**, while definition editors and configuration workbenches (**Edit Source**, **Edit REST**, **Edit ds://**, **Edit Prog**, **Edit View**, **Edit Git**, **Schema**, **+ View**, **+ Connect**, **+ Table**, **+ Link**, **+ Mount**, **+ Share**, **Manage**, **Runtimes**, Git/JSON code editor) render inline inside the main workspace area rather than pop-up modal boxes so navigation and the location bar remain unobstructed.
- **Datasource Renaming & Stale-Reference Advisories:** Rename any datasource type (**SQL**, **REST**, **`ds://`**, **Programmatic**, **View**, or **Git**) directly from its **Edit** toolbar panel (or via `/api/v1/*/rename` and MCP `rename_datasource`). Renaming automatically updates internal references across Views (SQL, Relational Graph, and QBE definitions + materialized SQLite `.db` files/tables), Shared `ds://` resources, plugin hooks, column lookups, hosted endpoints (including Git `endpoints.json`), and Liquibase migration folders. Rename mappings are recorded in the Datasheet manifest (and viewable under **Manage → Recorded Datasource Renames**), so stale REST, peer `ds://`, MCP, or location-bar references to old names receive an HTTP `410 Gone` (`DATASOURCE_RENAMED`) advisory naming the replacement datasource.
- **Live Streaming Sync & Binary Wire Protocols:** Look at the **Live: WS** status pill above the grid—changes made via REST, MCP, hosted endpoints, or peer Cells push over `/api/v1/ws/grid` (with automatic SSE `/api/v1/stream/events` fallback) and refresh the grid automatically; click the pill to pause/resume. Data/query/endpoint routes also support **CBOR** (`application/cbor`) and **MessagePack** (`application/msgpack`) via `Content-Type`, `Accept`, or `?format=cbor|msgpack`.
- **Datasheet Workspaces:** Switch between persisted Datasheets in the sidebar dropdown, click **+ New** to create a blank or cloned workspace, or click **Manage** to rename, mount an existing directory, export (with secrets redacted), import, or delete workspaces.
- **Edit, Lookups & Validate Live:** Edit a `price` cell in `inventory-sqlite / Inventory` by <= 20% and click **Commit Changes** (or press `Enter` / `Cmd+S`) to save to SQLite; increasing `price` by > 20% is intercepted by `PriceGuardPlugin` and rejected with HTTP `422`. Columns backed by foreign keys or manual lookups (`STATIC`, `TABLE`, `CODE`) render dropdown selectors and resolve display labels in the grid. Deleting rows (individually or via multi-row **Select all** / **Delete selected**) prompts for confirmation; use **Discard** to revert staged changes, or `Escape` inside a cell to revert that cell. If the server disconnects, a recovery modal preserves unsaved edits until connectivity returns.
- **Insert Rows Inline:** Click **+ Add Row** to add an editable row directly at the bottom of the grid with typed inputs, lookup dropdowns, boolean checkboxes, and JSON modal support—commit a single row with `✓`, remove it with `×`, or batch it with cell edits via **Commit Changes (N)**.
- **Spreadsheet Grid Controls & Pagination:**
  - **Sort, Arrange & Filter:** Click any column header (`ASC` → `DESC` → unsorted) or `Shift+Click` for multi-column sorting (type-aware for numbers, booleans, dates, and natural strings, keeping blanks at the bottom), then click **Arrange sorted** to move sorted columns side-by-side on the left in precedence order. Press `/` to search all columns, or use the per-column **Filters** row (`!exclude`, `=null`/`!null`, `>`, `>=`, `<`, `<=`, `=`, `!=`, `min..max`, and boolean/lookup dropdowns).
  - **Navigate & Inspect:** Sticky header and `#` row gutter (click to select rows), draggable column resizers (double-click to reset), `ArrowUp`/`ArrowDown` and `Shift+Enter` cell navigation, and live numeric `Sum`/`Avg` stats for the active column.
  - **Cursor Pages & Infinite Scroll:** Toggle between explicit cursor **Pages** (`First`/`Prev`/`Next`) and virtualized **Infinite** scrolling (`25`–`500` rows per page/chunk).
- **Manage Schemas, Foreign Keys, Lookups & Liquibase Migrations:** Click **+ Connect** to test and mount SQL/JDBC/XA databases (supports `${ENV_VAR}` credential placeholders), **+ Table** to create tables (with optional foreign keys), **+ Add Column** to run an implicit Liquibase `ADD COLUMN` migration, or **Schema** to open the tabbed schema workbench:
  - *Columns & Foreign Keys:* Rename/drop tables and columns, and add/drop single or composite foreign keys.
  - *Lookups:* Attach `STATIC`, `TABLE`, or `CODE` (plugin-backed) lookups to columns (taking precedence over automatic `FOREIGN_KEY` lookups).
  - *Migrations & Audit:* Inspect Liquibase change history (`DATABASECHANGELOG`), revert changes while restoring archived pre-drop column/table data, audit and prune cancelled drop+re-add pairs, export clean changelogs, and deploy migrations to target datasources.
- **External REST Datasources:** Click **+ Link** under **REST Datasources** to mount any external JSON REST API (manually or by importing a JSON/YAML OpenAPI 3.0/3.1 spec) as an editable virtual Datasheet with JSON cell editing, parameterized query filters, custom RPC actions, and `HookRegistry` write guards.
- **Programmatic Datasources (`prog:<id>`):** Click **+ Mount** under **Programmatic** to bind any `DatasourcePlugin` (JVM built-in or Git commit-pinned, Python, or Node.js) as a virtual Datasheet—either **read-only** (`FxRatesDatasourcePlugin`, `PythonMetricsDatasourcePlugin`, `JsBuildInfoDatasourcePlugin`, or any plugin mounted with `readOnly: true`) or **update-able** (`WorkNotesDatasourcePlugin`, `PythonScratchpadDatasourcePlugin`, `JsTodoDatasourcePlugin`) with inline CRUD, pagination/sorting/filtering, optional `QUERY` execution, plugin config JSON, `HookRegistry` write guards, Views, and `ds://` resource sharing. Click **Edit Prog** to modify runtime/plugin/config, toggle `readOnly`, rename, or unmount.
- **Views (`ds://<cell-id>/views/<name>`) — SQL, Relational Graph & QBE:** Click **+ View** to author single-source (`SQL_QUERY`) or cross-source (`CROSS_SOURCE_SQL`) views across SQL, REST, `ds://`, Programmatic, Git, and system tables (the View name is its single output name everywhere). Switch live between **SQL**, **Relational Graph** (icons-on-strings visual algebra pipeline with Tutorial D readout and per-node query result previews), and **Query-by-Example (QBE)** tabular skeletons—if switching to a mode would lose part of the definition, the UI warns and asks for confirmation while still letting you choose another mode. Views can be evaluated live or persisted as editable SQLite materializations with **Recompute View** and **Edit View** (distinct from **Reload Grid**, which re-fetches the currently stored rows/schema into the UI).
- **Share & Link `ds://` Resources:** Click **+ Share** (or **Share ds://** in the toolbar) to expose any datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed, and click **+ Link** under **Linked ds://** to discover and mount remote or local `ds://` resources as `ds:<id>`.
- **Cell Logic Runtimes & Git Commit Artifacts:** Click **Runtimes** in the **Active Cell Logic** sidebar section to inspect loaded plugins across `jvm-inprocess`, `jvm-container`, `python`, and `js`, register worker nodes dynamically, or compile/load Git-commit-pinned `.java`/`.jar`/`.py`/`.js` artifacts.
- **Offline IAM / JWT Authentication:** Click **IAM** in the sidebar header to inspect authentication status (`HS256`/`RS256`/`ES256`, roles/permissions) and apply a Bearer JWT when `DATASHEET_AUTH_ENABLED=true`.
- **Hosted REST Endpoints & System Datasources (`cell:system`):** Toggle **Show** under **System Datasources** to inspect `Endpoints`, `Hooks`, `Plugins`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions` directly as grids. Manage and live-invoke `/endpoints/*` routes (`PLUGIN`, `SQL`, and `TABLE_RESOURCE`) in the inline **Try** drawer and inspect the generated **OpenAPI 3.1** specification.
- **Git-as-a-Database:** Browse `git:cell-logic / Commits`, `Branches`, and `Source_Files` in the same grid; editing and committing `endpoints.json` automatically hot-reloads the Cell's hosted REST routes, and `.java`/`.py`/`.js` commits can be compiled or extracted and pinned directly on hooks and endpoints.

### Example `curl` Commands

```bash
# Inspect Cell identity, active datasheet, SQL/REST/ds:///derived datasources, hosted endpoints, Git repos, and hooks
curl http://localhost:8080/api/v1/cell/info

# List persisted Datasheet workspaces
curl http://localhost:8080/api/v1/datasheets

# Reflect unified schema & attached plugins for Inventory
curl http://localhost:8080/api/v1/datasources/inventory-sqlite/tables/Inventory/schema

# Attempt a >20% price hike (rejected with HTTP 422 by PriceGuardPlugin)
curl -i -X PATCH http://localhost:8080/api/v1/datasources/inventory-sqlite/tables/Inventory/rows/1 \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

# Request rows encoded as binary CBOR or MessagePack
curl -s "http://localhost:8080/api/v1/datasources/inventory-sqlite/tables/Inventory/rows?format=cbor" --output rows.cbor
curl -s -H "Accept: application/msgpack" http://localhost:8080/api/v1/datasources/inventory-sqlite/tables/Inventory/rows --output rows.mpk

# Call a hosted PLUGIN REST endpoint (GET with path & query parameters)
curl "http://localhost:8080/endpoints/quotes/SKU-1001?qty=4&discount=0.10"

# Call a hosted PLUGIN write endpoint (enforces PriceGuardPlugin via CellContext.updateRow!)
curl -i -X PATCH http://localhost:8080/endpoints/quotes/SKU-1001/price \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

# Call a declarative SQL REST endpoint with named query parameter
curl "http://localhost:8080/endpoints/inventory/low-stock?threshold=50"

# Call a hook-guarded TABLE_RESOURCE REST endpoint (GET / POST / PUT / DELETE)
curl http://localhost:8080/endpoints/inventory/items

# Export live OpenAPI 3.1.0 specification for all hosted endpoints
curl http://localhost:8080/api/v1/endpoints/openapi.json

# Build a Git-commit-pinned plugin artifact and load into registered workers
curl -X POST http://localhost:8080/api/v1/logic/artifacts/build \
  -H "Content-Type: application/json" \
  -d '{"gitRepo": "cell-logic", "commitHash": "HEAD", "runtime": "jvm-inprocess", "loadWorkers": true}'

# Subscribe to live SSE grid push events
curl -N "http://localhost:8080/api/v1/stream/events"

# Distributed 2PC across local XA/JDBC branches & peer Cells
TX_ID=$(curl -s -X POST http://localhost:8080/api/v1/transactions -H "Content-Type: application/json" -d '{}' | jq -r .txId)
curl -X POST http://localhost:8080/api/v1/transactions/$TX_ID/enlist -H "Content-Type: application/json" -d '{"participantUri": "ds://peer-cell"}'
curl -X POST http://localhost:8080/api/v1/datasources/inventory-sqlite/tables/Inventory/rows -H "Content-Type: application/json" -H "X-Datasheet-Tx: $TX_ID" -d '{"sku":"SKU-2PC","name":"Distributed Item","category":"Hardware","price":50,"stock":10,"status":"Active"}'
curl -X POST http://localhost:8080/api/v1/transactions/$TX_ID/prepare -H "Content-Type: application/json" -d '{}'
curl -X POST http://localhost:8080/api/v1/transactions/$TX_ID/commit -H "Content-Type: application/json" -d '{}'

# Mount an external REST API as a virtual Datasheet (or POST /api/v1/rest/import-openapi)
curl -X POST http://localhost:8080/api/v1/rest \
  -H "Content-Type: application/json" \
  -d '{
    "id": "jsonplaceholder",
    "baseUrl": "https://jsonplaceholder.typicode.com",
    "resources": [
      { "name": "Posts", "listPath": "/posts", "itemPath": "/posts/{id}", "primaryKeyField": "id" }
    ]
  }'

# Query the mounted external REST API through the uniform Grid API
curl "http://localhost:8080/api/v1/rest/jsonplaceholder/resources/Posts/rows?limit=5"

# Inspect and mutate programmatic datasources (read-only prog:fx-rates vs update-able prog:work-notes)
curl http://localhost:8080/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows
curl -X POST http://localhost:8080/api/v1/programmatic/work-notes/tables/WorkNotes/rows \
  -H "Content-Type: application/json" \
  -d '{"title": "Inspect FK orders", "owner": "alice", "priority": "HIGH", "completed": false}'

# Expose inventory-sqlite as a ds:// resource and inspect cell:system tables
curl -X POST http://localhost:8080/api/v1/resources \
  -H "Content-Type: application/json" \
  -d '{"datasourceId": "inventory-sqlite", "resourceName": "inventory-feed", "includedTables": ["Inventory"]}'
curl http://localhost:8080/api/v1/system/tables

# View Git commit history as a grid result set
curl http://localhost:8080/api/v1/logic/repos/cell-logic/commits

# Rename a datasource (SQL, REST, DS, VIEW, or GIT), update internal references, and inspect recorded renames
curl -X POST http://localhost:8080/api/v1/datasources/inventory-sqlite/rename \
  -H "Content-Type: application/json" \
  -d '{"newId": "inventory-db"}'
curl http://localhost:8080/api/v1/datasources/renames
```

## MCP Server (AI Integration)

Every Cell Engine includes a built-in **Model Context Protocol (MCP)** server (`2024-11-05`, `2025-03-26`, `2025-06-18`) so AI assistants can create, inspect, query, share, and update Datasheets while enforcing IAM RBAC (returning HTTP `401` or JSON-RPC `-32003` when denied) and the Cell's `GuardedMutationService` plugin hooks.

### Transports & Endpoints

- **Streamable HTTP:** `POST http://localhost:8080/mcp` (plus `GET /mcp` SSE stream and `DELETE /mcp` session termination via `Mcp-Session-Id`)
- **Legacy HTTP+SSE:** `GET http://localhost:8080/mcp/sse` and `POST http://localhost:8080/mcp/messages?sessionId=...`
- **Local Stdio (`--mcp-stdio`):** Runs JSON-RPC 2.0 over `stdin`/`stdout` with all logs directed to `stderr`:

```bash
java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar --mcp-stdio
```

#### Example Client Configurations

**Stdio (Claude Desktop / Cursor / local IDE):**

```json
{
  "mcpServers": {
    "datasheet": {
      "command": "java",
      "args": [
        "-jar",
        "/absolute/path/to/engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar",
        "--mcp-stdio"
      ],
      "env": {
        "DATASHEET_DATA_DIR": "/absolute/path/to/.datasheet-data"
      }
    }
  }
}
```

**Streamable HTTP (when the Cell Engine server is already running):**

```json
{
  "mcpServers": {
    "datasheet": {
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

### Exposed Capabilities

- **44 MCP Tools:**
  - *Datasheet Workspaces:* `list_datasheets`, `create_datasheet`, `mount_datasheet`, `switch_datasheet`
  - *Discovery & Datasource Lifecycle:* `get_cell_info`, `list_datasources`, `create_sqlite_datasource`, `register_sql_datasource`, `register_rest_datasource`, `register_programmatic_datasource`, `import_openapi_datasource`, `create_derived_datasource`, `update_derived_datasource`, `translate_derived_definition`, `refresh_derived_datasource`, `delete_derived_datasource`, `edit_datasource`, `rename_datasource`, `unregister_datasource`
  - *Schema, Migrations & Lookups:* `list_tables`, `get_table_schema`, `create_table`, `add_column`, `manage_table_schema`, `manage_schema_migrations`, `manage_column_lookup`
  - *Hook-Guarded Data & Queries:* `list_rows`, `get_row`, `insert_row`, `update_row`, `delete_row`, `query_sql`, `invoke_rest_action`
  - *Sharing, Endpoints, Hooks, Git & Runtimes:* `expose_resource`, `discover_peer_resources`, `link_ds_resource`, `list_endpoints`, `manage_endpoint`, `invoke_endpoint`, `manage_plugin_hook`, `git_file`, `build_git_artifact`, `manage_workers`
  - *Distributed Transactions:* `manage_transactions`
- **MCP Resources & Templates (`ds://`):** `ds://<cellId>/info`, `ds://<cellId>/datasheet`, `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/datasheets/{datasheetId}`, `ds://<cellId>/{datasourceId}/{tableName}/schema`, `ds://<cellId>/{datasourceId}/{tableName}/rows`, and `ds://<cellId>/git:{repo}/files/{+path}`
- **MCP Prompts:** `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api`

## Running Cell Logic in Polyglot Containers (`ds-runtime-jvm`, `ds-runtime-python`, `ds-runtime-js`)

Build and start any combination of JVM, Python, or Node.js workers and point a Cell Engine at them (workers can also be registered live via `POST /api/v1/logic/workers` or the UI **Runtimes** modal):

```bash
# JVM worker (ds-runtime-jvm, default port 9090)
docker build -t ds-runtime-jvm:latest worker
docker run --rm -p 9090:9090 \
  -e DATASHEET_CELL_ID=local-cell \
  -e DATASHEET_CELL_API_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/sample-plugins/target:/plugins:ro" \
  ds-runtime-jvm:latest

# Python 3 worker (ds-runtime-python, default port 9091)
python3 worker-python/worker.py

# Node.js worker (ds-runtime-js, default port 9092)
node worker-js/worker.js

# Connect Cell Engine to all three worker pools (headless):
DATASHEET_WORKER_URL=http://localhost:9090 \
DATASHEET_PYTHON_WORKER_URL=http://localhost:9091 \
DATASHEET_JS_WORKER_URL=http://localhost:9092 \
  java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar --noopen
```

## Configuration (Environment Variables)

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_CELL_ID` | `local-cell` | Unique identifier of this Cell |
| `DATASHEET_HOST` | `0.0.0.0` | HTTP bind address (`127.0.0.1` when `--mcp-stdio` is active) |
| `DATASHEET_PORT` | `8080` | HTTP listen port (`0` ephemeral when `--mcp-stdio` is active and unset) |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Root data directory storing `datasheets/<id>/` directories (`manifest.json`, `db/`, `repos/`, `derived/`, `migrations/`), `datasheets/registry.json`, `iam-policies.json`, and compiled artifact caches |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed multi-datasource demo (`inventory-sqlite`, `finance-sqlite`, `rest:*`, `ds:*`, `prog:*`, 4 SQL/Graph/QBE Views, `git:cell-logic` & `git:ops-policies`, and 8 endpoints) on startup |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Comma-separated base URL(s) of `ds-runtime-jvm` container worker(s) |
| `DATASHEET_PYTHON_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-python` worker(s) |
| `DATASHEET_JS_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-js` worker(s) |
| `DATASHEET_AUTH_ENABLED` | `false` | Require verified Bearer JWT tokens (`HS*`, `RS*`, `ES*`) and enforce RBAC policies across REST, `/endpoints/*`, `ds://`, WS/SSE, and MCP |
| `DATASHEET_JWT_SECRET` | *(empty)* | Shared HMAC secret for `HS256`/`HS384`/`HS512` offline JWT verification |
| `DATASHEET_JWT_PUBLIC_KEY` / `_FILE` | *(empty)* | PEM public key (inline or path) for `RS*` / `ES*` offline JWT verification |
| `DATASHEET_JWKS_JSON` / `_FILE` | *(empty)* | Offline JWKS JSON (inline or path; also auto-loads `<dataDir>/jwks.json`) |
| `DATASHEET_JWT_ISSUER` / `_AUDIENCE` | *(empty)* | Expected `iss` / `aud` claim validation when configured |
| `DATASHEET_MCP_STDIO` | `false` | Run MCP JSON-RPC 2.0 over `stdin`/`stdout` (equivalent to `--mcp-stdio`) |
| `DATASHEET_OPEN_BROWSER` | `true` | Automatically open the UI URL in the default browser on startup (set to `false` or pass `--noopen` to disable; ignored in `--mcp-stdio` mode) |

Worker processes also accept `DATASHEET_WORKER_PORT`, `DATASHEET_PLUGIN_DIR`, `DATASHEET_BUILTIN_PLUGIN_DIR` (Python/JS), `DATASHEET_CELL_ID`, `DATASHEET_CELL_API_URL` (fallback if `X-Cell-Api-Url` header is omitted), and `DATASHEET_AUTH_TOKEN`.

JDBC URLs/credentials and external REST tokens/headers also support `${ENV_VAR}` and `${ENV_VAR:default}` placeholders resolved from environment variables or JVM system properties.
