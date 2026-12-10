# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform built on the **Uniform Cell Architecture**.

It unifies relational databases (accessed via standard JDBC/ODBC drivers), **external RESTful APIs mounted as editable virtual datasources**, **derived datasources** (`SQL_QUERY` and cross-source `CROSS_SOURCE_SQL`), **`ds://` resource sharing and linking** across Cells, **hosted REST endpoints** (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`) with automatic OpenAPI 3.1 export, version-controlled application logic (hosted in Git and executed in isolated runtimes), **persisted Datasheet workspaces**, and a schema-driven spreadsheet-like Grid UI—with **no conceptual distinction between local and shared hosts**.

## Core Terminology

| Term | Meaning |
| --- | --- |
| **Cell** | An individual, autonomous instance of the Datasheet system (local on a laptop or shared on a central server—technically identical). |
| **Datasheet** | A persisted workspace manifest (`<dataDir>/datasheets/<id>.json`) bundling SQL, REST, `ds://`, and derived datasources, Git repos, exposed resources, hooks, endpoints, and peers. |
| **Cell Engine** | The host software (`datasheet-cell-engine`) managing JDBC pools, external REST connectors, derived SQLite materializations, `ds://` sharing/linking, hosted `/endpoints/*` dispatch, JGit repositories, plugin execution, peer routing, and the REST/MCP APIs. |
| **Cell API** | The uniform REST-over-HTTP(S) surface exposed by every Cell for Datasheet workspaces, SQL/REST/`ds://`/derived datasources, `cell:system` grids, hosted endpoints, Git grids, logic hooks, peers, and transactions. |
| **Cell SDK** | The contract library (`org.reldb.datasheet.cell.sdk`) defining `CellPlugin`, `RestEndpointPlugin`, `EndpointRequest`/`EndpointResponse`, and the `CellContext` membrane API. |
| **Cell Logic** | Version-controlled business rules, validators, and REST endpoint handlers (starting with Java JARs, designed for polyglot containerized workers). |
| **Cell URI** | Location-transparent addressing using `ds://<cell-id>/<resource>` (e.g., `ds://local-cell/demo-sqlite/Inventory`, `ds://local-cell/resources/inventory-feed`, `ds://local-cell/endpoints/quotes/SKU-1001?qty=4`, or `ds://local-cell/rest:partner/products`). |

## Repository Layout

```
Datasheet/
├── datasheet-cell-sdk/         # CellPlugin, RestEndpointPlugin, CellContext, TriggerEvent, CellUri, RestCellContext
├── datasheet-sample-plugins/   # Reference plugins: PriceGuardPlugin (>20% guard), InventoryQuotePlugin (GET/PATCH/POST REST)
├── datasheet-cell-worker/      # Containerized JVM runtime worker (ds-runtime-jvm + Dockerfile, /invoke & /endpoint)
├── datasheet-cell-engine/      # Vert.x Cell Engine, 6 GridDataProviders (JDBC/Git/REST/ds:///Derived/System), Workspaces, MCP, Grid UI
└── docs/
    └── ARCHITECTURE.md         # Architectural design summary
```

See [Module Boundaries & Dependency Architecture](docs/ARCHITECTURE.md#3-module-boundaries--dependency-architecture) for why `datasheet-cell-sdk`, `datasheet-cell-worker`, and `datasheet-cell-engine` are separated.

## Prerequisites

- **Java 21+** (tested with OpenJDK 24 / `--release 21`)
- **Apache Maven 3.9+**
- **Docker** (optional—only required when running Cell Logic in isolated worker containers)

## Build & Test

```bash
mvn test
mvn package
```

`mvn test` executes the JVM unit/integration tests as well as headless Chromium browser UI tests (`WebUiPlaywrightTest`) via **Playwright for Java**. On a fresh machine where Playwright browsers are not yet cached, install headless Chromium once:

```bash
mvn -pl datasheet-cell-engine test-compile exec:java \
  -Dexec.classpathScope=test \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.args="install chromium"
```

To run only the browser UI suite:

```bash
mvn -pl datasheet-cell-engine test -Dtest=WebUiPlaywrightTest
```

## Run the Vertical Slice Prototype

Start a local Cell Engine (automatically seeds a SQLite `Inventory` table, a JGit `cell-logic` repository containing `PriceGuardPlugin.java` and a versioned `endpoints.json` route manifest, attaches `PriceGuardPlugin` to `Inventory.price`, and mounts 8 hosted REST endpoints):

```bash
java -jar datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar
```

Open **http://localhost:8080/** to explore the **Single Pane of Glass** Grid UI:
- **Datasheet Workspaces:** Switch between persisted Datasheets in the sidebar dropdown, click **+ New** to create a blank or cloned workspace, or click **Manage** to rename, export (with secrets redacted), import, or delete workspaces.
- **Edit & Validate Live:** Edit a `price` cell in `demo-sqlite / Inventory` by <= 20% and click **Commit Changes** (or press `Enter` / `Cmd+S`) to save to SQLite; increasing `price` by > 20% is intercepted by `PriceGuardPlugin` and rejected with HTTP `422`. Deleting rows prompts for confirmation; use **Discard** to revert staged changes, or `Escape` inside a cell to revert that cell. If the server disconnects, a recovery modal preserves unsaved edits until connectivity returns.
- **Insert Rows Inline:** Click **+ Add Row** to add an editable row directly at the bottom of the grid with typed inputs, boolean checkboxes, and JSON modal support—commit a single row with `✓`, remove it with `×`, or batch it with cell edits via **Commit Changes (N)**.
- **Spreadsheet Grid Controls & Pagination:**
  - **Sort & Filter:** Click any column header (`ASC` → `DESC` → unsorted) or `Shift+Click` for multi-column sorting (type-aware for numbers, booleans, dates, and natural strings, keeping blanks at the bottom). Press `/` to search all columns, or use the per-column **Filters** row (`!exclude`, `=null`/`!null`, `>`, `>=`, `<`, `<=`, `=`, `!=`, `min..max`, and boolean dropdowns).
  - **Navigate & Inspect:** Sticky header and `#` row gutter (click to select a row), draggable column resizers (double-click to reset), `ArrowUp`/`ArrowDown` and `Shift+Enter` cell navigation, and live numeric `Sum`/`Avg` stats for the active column.
  - **Cursor Pages & Infinite Scroll:** Toggle between explicit cursor **Pages** (`First`/`Prev`/`Next`) and virtualized **Infinite** scrolling (`25`–`500` rows per page/chunk).
- **Manage Schemas & SQL Datasources:** Click **+ Connect** to test and mount SQL/JDBC databases (supports `${ENV_VAR}` credential placeholders), **+ Table** to create tables, **+ Add Column** to run `ALTER TABLE ... ADD COLUMN`, or **Schema** to rename/drop tables and columns.
- **External REST Datasources:** Click **+ Link** under **REST Datasources** to mount any external JSON REST API (manually or by importing a JSON/YAML OpenAPI 3.0/3.1 spec) as an editable virtual Datasheet with JSON cell editing, parameterized query filters, custom RPC actions, and `HookRegistry` write guards.
- **Derived Datasources (`derived:<id>`):** Click **+ Derive** to preview and create single-source (`SQL_QUERY`) or cross-source (`CROSS_SOURCE_SQL`) views across SQL, REST, `ds://`, Git, and system tables—either evaluated live or persisted as editable SQLite materializations with **Refresh Derived** and **Edit Derivation**.
- **Share & Link `ds://` Resources:** Click **+ Share** (or **Share ds://** in the toolbar) to expose any datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed, and click **+ Link** under **Linked ds://** to discover and mount remote or local `ds://` resources as `ds:<id>`.
- **Hosted REST Endpoints & System Datasources (`cell:system`):** Toggle **Show** under **System Datasources** to inspect `Endpoints`, `Hooks`, `Plugins`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions` directly as grids. Manage and live-invoke `/endpoints/*` routes (`PLUGIN`, `SQL`, and `TABLE_RESOURCE`) in the inline **Try** drawer and inspect the generated **OpenAPI 3.1** specification.
- **Git-as-a-Database:** Browse `git:cell-logic / Commits`, `Branches`, and `Source_Files` in the same grid; editing and committing `endpoints.json` automatically hot-reloads the Cell's hosted REST routes.

### Example `curl` Commands

```bash
# Inspect Cell identity, active datasheet, SQL/REST/ds:///derived datasources, hosted endpoints, Git repos, and hooks
curl http://localhost:8080/api/v1/cell/info

# List persisted Datasheet workspaces
curl http://localhost:8080/api/v1/datasheets

# Reflect unified schema & attached plugins for Inventory
curl http://localhost:8080/api/v1/datasources/demo-sqlite/tables/Inventory/schema

# Attempt a >20% price hike (rejected with HTTP 422 by PriceGuardPlugin)
curl -i -X PATCH http://localhost:8080/api/v1/datasources/demo-sqlite/tables/Inventory/rows/1 \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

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

# Expose demo-sqlite as a ds:// resource and inspect cell:system tables
curl -X POST http://localhost:8080/api/v1/resources \
  -H "Content-Type: application/json" \
  -d '{"datasourceId": "demo-sqlite", "resourceName": "inventory-feed", "includedTables": ["Inventory"]}'
curl http://localhost:8080/api/v1/system/tables

# View Git commit history as a grid result set
curl http://localhost:8080/api/v1/logic/repos/cell-logic/commits
```

## MCP Server (AI Integration)

Every Cell Engine includes a built-in **Model Context Protocol (MCP)** server (`2024-11-05`, `2025-03-26`, `2025-06-18`) so AI assistants can create, inspect, query, share, and update Datasheets while enforcing the Cell's `GuardedMutationService` plugin hooks.

### Transports & Endpoints

- **Streamable HTTP:** `POST http://localhost:8080/mcp` (plus `GET /mcp` SSE stream and `DELETE /mcp` session termination via `Mcp-Session-Id`)
- **Legacy HTTP+SSE:** `GET http://localhost:8080/mcp/sse` and `POST http://localhost:8080/mcp/messages?sessionId=...`
- **Local Stdio (`--mcp-stdio`):** Runs JSON-RPC 2.0 over `stdin`/`stdout` with all logs directed to `stderr`:

```bash
java -jar datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar --mcp-stdio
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
        "/absolute/path/to/datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar",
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

- **35 MCP Tools:**
  - *Datasheet Workspaces:* `list_datasheets`, `create_datasheet`, `switch_datasheet`
  - *Discovery & Datasource Lifecycle:* `get_cell_info`, `list_datasources`, `create_sqlite_datasource`, `register_sql_datasource`, `register_rest_datasource`, `import_openapi_datasource`, `create_derived_datasource`, `update_derived_datasource`, `refresh_derived_datasource`, `delete_derived_datasource`, `edit_datasource`, `unregister_datasource`
  - *Schema Management:* `list_tables`, `get_table_schema`, `create_table`, `add_column`, `manage_table_schema`
  - *Hook-Guarded Data & Queries:* `list_rows`, `get_row`, `insert_row`, `update_row`, `delete_row`, `query_sql`, `invoke_rest_action`
  - *Sharing, Endpoints, Hooks & Git:* `expose_resource`, `discover_peer_resources`, `link_ds_resource`, `list_endpoints`, `manage_endpoint`, `invoke_endpoint`, `manage_plugin_hook`, `git_file`
- **MCP Resources & Templates (`ds://`):** `ds://<cellId>/info`, `ds://<cellId>/datasheet`, `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/{datasourceId}/{tableName}/schema`, `ds://<cellId>/{datasourceId}/{tableName}/rows`, and `ds://<cellId>/git:{repo}/files/{+path}`
- **MCP Prompts:** `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api`

## Running Cell Logic in a Container (`ds-runtime-jvm`)

Build the worker image and point a Cell Engine at it:

```bash
docker build -t ds-runtime-jvm:latest datasheet-cell-worker

docker run --rm -p 9090:9090 \
  -e DATASHEET_CELL_ID=local-cell \
  -e DATASHEET_CELL_API_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/datasheet-sample-plugins/target:/plugins:ro" \
  ds-runtime-jvm:latest

DATASHEET_WORKER_URL=http://localhost:9090 \
  java -jar datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar
```

## Configuration (Environment Variables)

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_CELL_ID` | `local-cell` | Unique identifier of this Cell |
| `DATASHEET_HOST` | `0.0.0.0` | HTTP bind address (`127.0.0.1` when `--mcp-stdio` is active) |
| `DATASHEET_PORT` | `8080` | HTTP listen port (`0` ephemeral when `--mcp-stdio` is active and unset) |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Local storage directory for `datasheets/` manifests, demo/derived SQLite DBs, and Git repos |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed sample `Inventory` table, `cell-logic` Git repo, and `endpoints.json` manifest on startup |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Base URL of a containerized `datasheet-cell-worker` |
| `DATASHEET_MCP_STDIO` | `false` | Run MCP JSON-RPC 2.0 over `stdin`/`stdout` (equivalent to `--mcp-stdio`) |

JDBC URLs/credentials and external REST tokens/headers also support `${ENV_VAR}` and `${ENV_VAR:default}` placeholders resolved from environment variables or JVM system properties.
