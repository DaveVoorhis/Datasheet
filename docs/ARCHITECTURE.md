# Datasheet Architecture

## 1. Vision & Philosophy

**The Datasheet** collapses the traditional separation between relational databases, application logic, source control, and user interfaces into a single, spreadsheet-like collaborative workbench.

Three design principles govern the codebase:

1. **Uniform Cell Architecture (Location Transparency) & Persisted Workspaces:**
   Every host—whether a developer's laptop or a shared enterprise server—runs the same **Cell Engine** exposing the same **Cell API**. Resources—SQL tables, Git repositories, hosted REST endpoints, external REST APIs, derived datasources, and exposed `ds://` feeds—are addressed uniformly with `ds://<cell-id>/<resource>` URIs (including optional `?query=params`). `DatasheetManager` persists each workspace as a `DatasheetManifest` (`<dataDir>/datasheets/<id>.json`) with live switching, cloning, secret-redacted export, and import.
2. **Unified Virtual Grid Layer (6 `GridDataProvider`s):**
   `DataProviderRegistry` unifies six `GridDataProvider` implementations behind one schema (`TableMetadata` / `DatasheetType`, including `JSON`), cursor pagination (`PageCursor`), and mutation model:
   - `JdbcGridDataProvider` (`DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`) for relational databases via JDBC/ODBC, including connection testing, live DDL (`CREATE TABLE`, table/column rename & drop, `ALTER TABLE ... ADD COLUMN`), keyset/offset cursor pagination, and `${ENV_VAR}` credential resolution (`EnvPlaceholderResolver`).
   - `GitGridDataProvider` (`GitRepositoryManager`) projecting Git repos (`git:<repo>`) as `Commits`, `Branches`, and `Source_Files` grids.
   - `RestGridDataProvider` (`RestDatasourceCatalog`, `RestDataService`, `JsonPointerExtractor`, `OpenApiImporter`) projecting external REST APIs (`rest:<id>`) into editable virtual tables with JSON/YAML OpenAPI 3.0/3.1 import, parameterized queries, `GET`/`POST`/`PUT`/`PATCH`/`DELETE` mapping, RPC-style `Rest_Operations`, and `${ENV_VAR}` token/header resolution.
   - `DsGridDataProvider` (`ExternalDsCatalog`, `ExternalDsDataService`, `ExposedResourceService`) enabling Cells to expose any local datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed and link remote or local `ds://` resources as `ds:<id>` virtual datasources.
   - `DerivedGridDataProvider` (`DerivedDatasourceCatalog`, `DerivedDataService`) creating `derived:<id>` datasources via `SQL_QUERY` (single-source) or `CROSS_SOURCE_SQL` (joining 1..N inputs across SQL, REST, `ds://`, Git, and system tables via SQLite), evaluated live or persisted as editable SQLite materializations with on-demand refresh.
   - `SystemGridDataProvider` (`SystemSchemas`) projecting the Cell's internal registries as `cell:system` grids (`Endpoints`, `Hooks`, `Plugins`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions`).
3. **Code, Routes, and Version Control as First-Class Data:**
   Application logic ("Cell Logic") and hosted REST route manifests (`endpoints.json`) are versioned in Git. Committing `endpoints.json` through the Grid UI or REST API automatically hot-reloads the Cell's hosted `/endpoints/*` table (`EndpointRegistry`) via `GitEndpointManifestLoader` and updates the live OpenAPI 3.1.0 document (`/api/v1/endpoints/openapi.json`).

## 2. System Topology

```
  +----------------------------------------------------------+   +-----------------------------------+
  |               Dynamic Grid UI (Browser)                  |   |    AI Assistants / MCP Clients    |
  | Workspaces | SQL | REST | ds:// | Derived | Git | System |   |   Tools | ds:// Resources | Prompts|
  +----------------------------+-----------------------------+   +-----------------+-----------------+
                               | REST / HTTP(S)                                    | Streamable HTTP (/mcp),
                               v                                                   | SSE (/mcp/sse), or Stdio
+---------------------------------------------------------------------------------------------------+
|                                      Datasheet Cell Engine                                        |
|  +-----------------+   +----------------------+   +------------------------+                      |
|  | CellRouter      |-->| GuardedMutationSvc   |-->| LogicExecutor          |                      |
|  | (Vert.x)        |   | & HookRegistry       |   | - InProcess (dev)      |                      |
|  |  /api/v1/*      |   +----------+-----------+   | - Container (HTTP/JVM) |                      |
|  |  /endpoints/*   |              |               +-----------+------------+                      |
|  |  /mcp, /mcp/sse |              |                           |                                   |
|  +--------+--------+              v                           | REST callback (RestCellContext)   |
|           |            +----------------------+               v                                   |
|  +--------+--------+   | EndpointDispatcher   |   +------------------------+                      |
|  | McpServerService|-->| PLUGIN / SQL / TABLE |   | Cell Worker Container  |                      |
|  | 35 Tools + Res  |   | + OpenApiGenerator   |   | (ds-runtime-jvm)       |                      |
|  | Prompts + Stdio |   +----------+-----------+   |  - CellPlugin JARs     |                      |
|  +--------+--------+              |               |  - RestEndpointPlugins |                      |
|           |   +-------------------+               +------------------------+                      |
|           |   |   +---------------------+                                                         |
|           v   v   v  (DatasheetManager / ExposedResourceService)                                  |
|  +---------------------------------------------------------------------------------------------+  |
|  |                                    DataProviderRegistry                                     |  |
|  |  JdbcGrid  |  GitGrid  |  RestGrid  |  DsGrid (ds://)  |  DerivedGrid  |  SystemGrid        |  |
|  +-----+------------+------------+--------------+----------------+-----------------+-----------+  |
|        |            |            |              |                |                 |              |
|        v            v            v              v                v                 v              |
|   SQLite / SQL    JGit     External REST    Peer Cells     SQLite Materialize   cell:system       |
|   (HikariCP)   (endpoints) (OpenAPI/JSON)  (ExposedRes)    & Cross-Source SQL   (9 registries)    |
+---------------------------------------------------------------------------------------------------+
```

## 3. Module Boundaries & Dependency Architecture

The Maven multi-module layout separates **the plugin contract**, **the sandboxed execution runtime**, and **the stateful host server** so that plugins and workers never couple to or link against host internals:

```
datasheet-sample-plugins ──┐
datasheet-cell-worker  ────┼──▶ datasheet-cell-sdk
datasheet-cell-engine  ────┘
```

- **`datasheet-cell-sdk` (Minimal Contract & Location-Transparent Membrane):**
  Contains only the SPI interfaces (`CellPlugin`, `RestEndpointPlugin`, `CellContext`), DTOs (`TriggerEvent`, `ActionResponse`, `EndpointRequest`, `EndpointResponse`), `CellUri`, and the HTTP-backed `RestCellContext` client—with Jackson as its only runtime dependency.
  - *Thin dependency surface:* Plugin authors only depend on the SDK and cannot accidentally couple to Vert.x, HikariCP, JDBC drivers, or JGit.
  - *No circular dependencies:* Both the engine (caller) and workers/plugins (callees) depend solely on the shared SDK contract.
  - *Location transparency:* `CellContext` is implemented both by `LocalCellContext` (in-process) and `RestCellContext` (over HTTP), allowing the exact same compiled plugin JAR to run unchanged in either mode.
- **`datasheet-cell-worker` (Isolated, Swappable Container Runtime):**
  Packages a standalone executable fat JAR (`cell-worker.jar` / `ds-runtime-jvm`) built on the JDK's `HttpServer`, `datasheet-cell-sdk`, and SLF4J/Logback—with no Vert.x, JDBC drivers, or JGit on its classpath.
  - *Capability & security isolation:* Plugin JARs mounted at `/plugins` and loaded by `PluginJarLoader` have no direct access to database pools, credentials, or Git storage on disk. Every data operation must flow back over HTTP via `RestCellContext` to the host Cell API, ensuring `GuardedMutationService` cannot be bypassed.
  - *Fault isolation & independent scaling:* A plugin crash or OOM terminates only the worker container, leaving the host Cell Engine running; worker pools can also be restarted or scaled independently.
  - *Minimal image & polyglot symmetry:* Keeping engine dependencies out of the worker keeps container images small and establishes the HTTP worker contract (`/health`, `/invoke/{plugin}`, `/endpoint/{plugin}`) that future non-JVM workers (`ds-runtime-python`, `ds-runtime-js`) will implement identically.
- **`datasheet-cell-engine` (Stateful Host & Control/Data Plane):**
  Owns Vert.x routing, the six `GridDataProvider`s, `DatasheetManager`, `ExposedResourceService`, `GuardedMutationService`, the MCP server, and the Grid UI. Behind the `LogicExecutor` abstraction, it can switch cleanly between `InProcessLogicExecutor` (fast local dev and integration tests via `ServiceLoader`, for which the engine currently depends on `datasheet-sample-plugins` to power the zero-config demo) and `ContainerLogicExecutor` (delegating over HTTP when `DATASHEET_WORKER_URL` is configured).

## 4. Guarded Write Membrane & Hosted REST Flow

All mutations—whether triggered from the Grid UI (`PATCH`/`PUT`/`POST`/`DELETE`), an AI client invoking MCP tools (`insert_row`, `update_row`, `delete_row`), a `RestEndpointPlugin` calling `CellContext.insertRow`/`updateRow`/`deleteRow`, a hosted `TABLE_RESOURCE` endpoint under `/endpoints/*`, an edit to a mounted external REST datasource (`rest:<id>`), a linked `ds://` datasource (`ds:<id>`), an editable materialized derived datasource (`derived:<id>`), or mutable `cell:system` tables—pass through a single gate: **`GuardedMutationService`**.

1. `GuardedMutationService` fetches the existing row (for `UPDATE`/`DELETE`) via the resolved `GridDataProvider` and looks up matching hooks in `HookRegistry` for `(datasource, table, column)`.
2. For each matching hook, it builds a `TriggerEvent` containing the old value, proposed new value, full row context, and optional `X-Datasheet-Tx` transaction ID, and invokes the plugin via `LogicExecutor`.
3. If any plugin returns `ActionResponse.reject(reason)`, the engine aborts with HTTP `422 Unprocessable Entity` (or `isError: true` in MCP tool responses) before touching the underlying SQL database, external REST API, or peer Cell.
4. Otherwise, approved (or `ActionResponse.modify(value)`) changes are committed through the resolved `GridDataProvider`.

### MCP Server Surface (`McpServerService`)

`McpServerService` exposes transport-agnostic JSON-RPC 2.0 handlers (`2024-11-05`, `2025-03-26`, `2025-06-18`) over both **`McpHttpTransport`** (Streamable HTTP on `/mcp` and legacy HTTP+SSE on `/mcp/sse` + `/mcp/messages`) and **`McpStdioTransport`** (`--mcp-stdio` / `DATASHEET_MCP_STDIO=true`, isolating all logs to `stderr`):
- **`McpToolRegistry`**: 35 tools spanning Datasheet workspace management (`list_datasheets`, `create_datasheet`, `switch_datasheet`), Cell discovery, SQLite/JDBC/REST/OpenAPI/Derived datasource creation & editing, table/column DDL (`create_table`, `add_column`, `manage_table_schema`), hook-guarded CRUD, parameterized SQL queries, `ds://` resource sharing & linking, hosted `/endpoints/*` management, plugin hooks, and Git operations.
- **`McpResourceProvider`**: Exposes `ds://<cellId>/info`, `ds://<cellId>/datasheet` (active redacted `DatasheetManifest`), `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/{datasourceId}/{tableName}/(schema|rows)`, and `ds://<cellId>/git:{repo}/files/{+path}` as MCP resources and templates.
- **`McpPromptProvider`**: Provides `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api` workflow prompts.

### Hosted REST Endpoints (`/endpoints/*`)

`EndpointRegistry` stores routes as a first-class virtual grid (`cell:system / Endpoints`) supporting three handler kinds via `EndpointDispatcher`:
- **`PLUGIN`**: Invokes a `RestEndpointPlugin` (in-process or in `datasheet-cell-worker` via `POST /endpoint/{plugin}`) with full `EndpointRequest` (verb, path/query params, headers, parsed JSON body, `CellContext`).
- **`SQL`**: Executes zero-code parameterized SQL templates (`SqlTemplateExecutor`) binding `:param` placeholders from path, query, body, and default parameters.
- **`TABLE_RESOURCE`**: Exposes any JDBC or external REST table directly as a hook-guarded REST resource (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`).

All enabled endpoints are projected to **OpenAPI 3.1.0** at `GET /api/v1/endpoints/openapi.json` (with `x-datasheet` metadata) and can be imported directly into another Cell via `POST /api/v1/rest/import-openapi`.

## 5. Planned Next Milestones

- **Dynamic Git Artifact Compilation / Loading:** Automatically compile or pull versioned plugin JARs from the exact Git commit hash pinned on a `PluginHook` or `EndpointDefinition` and mount them into a container pool.
- **Polyglot Workers:** Add `ds-runtime-python` and `ds-runtime-js` worker images implementing the same `/health`, `/invoke/{plugin}`, and `/endpoint/{plugin}` HTTP worker contract.
- **Identity & Access Management (IAM):** Offline-capable JWT verification so local and shared Cells enforce identical per-table, per-endpoint, and per-plugin permissions.
- **Full 2PC Participant Callbacks:** Extend `TransactionCoordinator` to issue remote `/prepare`, `/commit`, and `/rollback` calls across enlisted peer Cells and JDBC XA resources.
- **Streaming & Binary Payloads:** Add SSE/WebSocket live grid push updates and optional MessagePack/CBOR encoding when high-volume datasets demand it.
