# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform built on the **Uniform Cell Architecture**.

It unifies relational databases (accessed via standard JDBC/ODBC drivers), **external RESTful APIs mounted as editable virtual datasources**, **hosted REST endpoints** (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`) with automatic OpenAPI 3.1 export, version-controlled application logic (hosted in Git and executed in isolated runtimes), and a schema-driven spreadsheet-like Grid UI—with **no conceptual distinction between local and shared hosts**.

## Core Terminology

| Term | Meaning |
| --- | --- |
| **Cell** | An individual, autonomous instance of the Datasheet system (local on a laptop or shared on a central server—technically identical). |
| **Cell Engine** | The host software (`datasheet-cell-engine`) managing JDBC pools, external REST connectors, hosted `/endpoints/*` dispatch, JGit repositories, plugin execution, peer routing, and the REST API. |
| **Cell API** | The uniform REST-over-HTTP(S) surface exposed by every Cell for SQL datasources, external REST datasources, hosted endpoints, Git grids, logic hooks, peers, and transactions. |
| **Cell SDK** | The contract library (`org.reldb.datasheet.cell.sdk`) defining `CellPlugin`, `RestEndpointPlugin`, `EndpointRequest`/`EndpointResponse`, and the `CellContext` membrane API. |
| **Cell Logic** | Version-controlled business rules, validators, and REST endpoint handlers (starting with Java JARs, designed for polyglot containerized workers). |
| **Cell URI** | Location-transparent addressing using `ds://<cell-id>/<resource>` (e.g., `ds://local-cell/demo-sqlite/Inventory`, `ds://local-cell/endpoints/quotes/SKU-1001?qty=4`, or `ds://local-cell/rest:partner/products`). |

## Repository Layout

```
Datasheet/
├── datasheet-cell-sdk/         # CellPlugin, RestEndpointPlugin, CellContext, TriggerEvent, CellUri, RestCellContext
├── datasheet-sample-plugins/   # Reference plugins: PriceGuardPlugin (>20% guard), InventoryQuotePlugin (GET/PATCH/POST REST)
├── datasheet-cell-worker/      # Containerized JVM runtime worker (ds-runtime-jvm + Dockerfile, /invoke & /endpoint)
├── datasheet-cell-engine/      # Vert.x Cell Engine, Unified GridDataProvider (JDBC + Git + REST), Hosted Endpoints, OpenAPI 3.1, Grid UI
└── docs/
    └── ARCHITECTURE.md         # Architectural design summary
```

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
- **Edit & Validate Live:** Edit a `price` cell in `demo-sqlite / Inventory` by <= 20% and click **Commit Changes** (or press `Enter` / `Cmd+S`) to save to SQLite; increasing `price` by > 20% is intercepted by `PriceGuardPlugin` and rejected with HTTP `422`. Use **Discard (N)** to revert staged changes, or `Escape` inside a cell to revert that cell.
- **Insert Rows Inline:** Click **+ Add Row** to add an editable row directly at the bottom of the grid with typed inputs, boolean checkboxes, and JSON modal support—commit a single row with `✓`, remove it with `×`, or batch it with cell edits via **Commit Changes (N)**.
- **Spreadsheet Grid Controls:**
  - **Sort:** Click any column header (`ASC` → `DESC` → unsorted) or `Shift+Click` for multi-column sorting (type-aware for numbers, booleans, dates, and natural strings, keeping blanks at the bottom).
  - **Filter:** Press `/` (or use the search bar) to filter across all columns, or toggle the per-column **Filters** row for substrings, `!exclude`, `=null`/`!null`, comparisons (`>`, `>=`, `<`, `<=`, `=`, `!=`), `min..max` ranges, and boolean dropdowns.
  - **Navigate & Inspect:** Sticky header and `#` row gutter (click to select a row), draggable column resizers (double-click to reset), `ArrowUp`/`ArrowDown` and `Shift+Enter` cell navigation, and live numeric `Sum`/`Avg` stats for the active column.
- **Manage Schemas & Datasources:** Click **+ Connect** to mount SQL/JDBC databases, **+ Table** to create tables, or **+ Column** to evolve existing SQL tables via `ALTER TABLE ... ADD COLUMN`.
- **Hosted REST Endpoints (`cell:system / Endpoints`):** View, toggle, register, or live-invoke `/endpoints/*` routes (`PLUGIN`, `SQL`, and `TABLE_RESOURCE`) in the inline **Try** drawer and inspect the generated **OpenAPI 3.1** specification.
- **External REST Datasources:** Click **+ Mount** in the sidebar to mount any external JSON REST API (manually or by importing an OpenAPI 3.0/3.1 spec) as an editable virtual Datasheet with JSON cell editing, parameterized query filters, custom actions, and the exact same `HookRegistry` write guards.
- **Git-as-a-Database:** Browse `git:cell-logic / Commits`, `Branches`, and `Source_Files` in the same grid; editing and committing `endpoints.json` automatically hot-reloads the Cell's hosted REST routes.

### Example `curl` Commands

```bash
# Inspect Cell identity, SQL & REST datasources, hosted endpoints, Git repos, and active hooks
curl http://localhost:8080/api/v1/cell/info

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

# View Git commit history as a grid result set
curl http://localhost:8080/api/v1/logic/repos/cell-logic/commits
```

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
| `DATASHEET_HOST` | `0.0.0.0` | HTTP bind address |
| `DATASHEET_PORT` | `8080` | HTTP listen port |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Local storage directory for demo SQLite DB and Git repos |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed sample `Inventory` table, `cell-logic` Git repo, and `endpoints.json` manifest on startup |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Base URL of a containerized `datasheet-cell-worker` |
