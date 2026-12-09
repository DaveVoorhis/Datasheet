# Datasheet Architecture

## 1. Vision & Philosophy

**The Datasheet** collapses the traditional separation between relational databases, application logic, source control, and user interfaces into a single, spreadsheet-like collaborative workbench.

Three design principles govern the codebase:

1. **Uniform Cell Architecture (Location Transparency):**
   Every host—whether a developer's laptop or a shared enterprise server—runs the same **Cell Engine** exposing the same **Cell API**. Resources—SQL tables, Git repositories, hosted REST endpoints, and mounted external REST APIs—are addressed uniformly with `ds://<cell-id>/<resource>` URIs (including optional `?query=params`).
2. **Unified Virtual Grid Layer (JDBC + Git + External REST):**
   `DataProviderRegistry` unifies three `GridDataProvider` implementations behind one schema (`TableMetadata` / `DatasheetType`, including `JSON`) and mutation model:
   - `JdbcGridDataProvider` (`DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`) for relational databases via JDBC/ODBC, including live `CREATE TABLE` and `ALTER TABLE ... ADD COLUMN` schema evolution.
   - `GitGridDataProvider` (`GitRepositoryManager`) projecting Git repos as `Commits`, `Branches`, and `Source_Files` grids.
   - `RestGridDataProvider` (`RestDatasourceCatalog`, `RestDataService`, `JsonPointerExtractor`, `OpenApiImporter`) projecting external REST APIs (`rest:<id>`) into editable virtual tables with parameterized queries, `GET`/`POST`/`PUT`/`PATCH`/`DELETE` mapping, imperative non-CRUD actions, and OpenAPI 3.0/3.1 import.
3. **Code, Routes, and Version Control as First-Class Data:**
   Application logic ("Cell Logic") and hosted REST route manifests (`endpoints.json`) are versioned in Git. Committing `endpoints.json` through the Grid UI or REST API automatically hot-reloads the Cell's hosted `/endpoints/*` table (`EndpointRegistry`) via `GitEndpointManifestLoader` and updates the live OpenAPI 3.1.0 document (`/api/v1/endpoints/openapi.json`).

## 2. System Topology

```
  +-----------------------------------------------+   +-----------------------------------+
  |          Dynamic Grid UI (Browser)            |   |    AI Assistants / MCP Clients    |
  |  SQL Tables | External REST | Git | Endpoints |   |   Tools | ds:// Resources | Prompts|
  +-----------------------+-----------------------+   +-----------------+-----------------+
                          | REST / HTTP(S)                              | Streamable HTTP (/mcp),
                          v                                             | SSE (/mcp/sse), or Stdio
+-------------------------------------------------------------------------------+
|                            Datasheet Cell Engine                              |
|  +-----------------+   +----------------------+   +------------------------+  |
|  | CellRouter      |-->| GuardedMutationSvc   |-->| LogicExecutor          |  |
|  | (Vert.x)        |   | & HookRegistry       |   | - InProcess (dev)      |  |
|  |  /api/v1/*      |   +----------+-----------+   | - Container (HTTP/JVM) |  |
|  |  /endpoints/*   |              |               +-----------+------------+  |
|  |  /mcp, /mcp/sse |              |                           |               |
|  +--------+--------+              |                           | REST callback |
|           |                       v                           | (RestCellCtx) |
|  +--------+--------+   +----------------------+               v               |
|  | McpServerService|-->| EndpointDispatcher   |   +------------------------+  |
|  | Tools/Resources |   | PLUGIN / SQL / TABLE |   | Cell Worker Container  |  |
|  | Prompts + Stdio |   | + OpenApiGenerator   |   | (ds-runtime-jvm)       |  |
|  +--------+--------+   +----------+-----------+   |  - CellPlugin JARs     |  |
|           |                       |               |  - RestEndpointPlugins |  |
|           v                       v               +------------------------+  |
|  +-------------------------------------------+                                |
|  |           DataProviderRegistry            |                                |
|  |  JdbcGridProvider | GitGrid | RestGrid    |                                |
|  +---------+-------------+-------------+-----+                                |
|            |             |             |                                      |
|            v             v             v                                      |
|     SQLite / SQL       JGit       External JSON REST APIs                     |
|     (HikariCP)      (endpoints)   (Bearer / API Key / Basic)                  |
+-------------------------------------------------------------------------------+
```

## 3. Guarded Write Membrane & Hosted REST Flow

All mutations—whether triggered from the Grid UI (`PATCH`/`PUT`/`POST`/`DELETE`), an AI client invoking MCP tools (`insert_row`, `update_row`, `delete_row`), a `RestEndpointPlugin` calling `CellContext.insertRow`/`updateRow`/`deleteRow`, a hosted `TABLE_RESOURCE` endpoint under `/endpoints/*`, or an edit to a mounted external REST datasource (`rest:<id>`)—pass through a single gate: **`GuardedMutationService`**.

1. `GuardedMutationService` fetches the existing row (for `UPDATE`/`DELETE`) via the resolved `GridDataProvider` and looks up matching hooks in `HookRegistry` for `(datasource, table, column)`.
2. For each matching hook, it builds a `TriggerEvent` containing the old value, proposed new value, full row context, and optional `X-Datasheet-Tx` transaction ID, and invokes the plugin via `LogicExecutor`.
3. If any plugin returns `ActionResponse.reject(reason)`, the engine aborts with HTTP `422 Unprocessable Entity` (or `isError: true` in MCP tool responses) before touching the underlying SQL database or external REST API.
4. Otherwise, approved (or `ActionResponse.modify(value)`) changes are committed through the resolved `GridDataProvider`.

### MCP Server Surface (`McpServerService`)

`McpServerService` exposes transport-agnostic JSON-RPC 2.0 handlers (`2024-11-05`, `2025-03-26`, `2025-06-18`) over both **`McpHttpTransport`** (Streamable HTTP on `/mcp` and legacy HTTP+SSE on `/mcp/sse` + `/mcp/messages`) and **`McpStdioTransport`** (`--mcp-stdio` / `DATASHEET_MCP_STDIO=true`, isolating all logs to `stderr`):
- **`McpToolRegistry`**: 25 tools spanning Cell discovery, SQLite/JDBC/REST/OpenAPI datasource creation, table/column DDL, hook-guarded CRUD, parameterized SQL queries, `ds://` resource sharing, hosted `/endpoints/*` management, plugin hooks, and Git operations.
- **`McpResourceProvider`**: Exposes `ds://<cellId>/info`, `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/{datasourceId}/{tableName}/(schema|rows)`, and `ds://<cellId>/git:{repo}/files/{+path}` as MCP resources and templates.
- **`McpPromptProvider`**: Provides `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api` workflow prompts.

### Hosted REST Endpoints (`/endpoints/*`)

`EndpointRegistry` stores routes as a first-class virtual grid (`cell:system / Endpoints`) supporting three handler kinds via `EndpointDispatcher`:
- **`PLUGIN`**: Invokes a `RestEndpointPlugin` (in-process or in `datasheet-cell-worker` via `POST /endpoint/{plugin}`) with full `EndpointRequest` (verb, path/query params, headers, parsed JSON body, `CellContext`).
- **`SQL`**: Executes zero-code parameterized SQL templates (`SqlTemplateExecutor`) binding `:param` placeholders from path, query, body, and default parameters.
- **`TABLE_RESOURCE`**: Exposes any JDBC or external REST table directly as a hook-guarded REST resource (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`).

All enabled endpoints are projected to **OpenAPI 3.1.0** at `GET /api/v1/endpoints/openapi.json` (with `x-datasheet` metadata) and can be imported directly into another Cell via `POST /api/v1/rest/import-openapi`.

## 4. Planned Next Milestones

- **Dynamic Git Artifact Compilation / Loading:** Automatically compile or pull versioned plugin JARs from the exact Git commit hash pinned on a `PluginHook` or `EndpointDefinition` and mount them into a container pool.
- **Polyglot Workers:** Add `ds-runtime-python` and `ds-runtime-js` worker images implementing the same `/health`, `/invoke/{plugin}`, and `/endpoint/{plugin}` HTTP worker contract.
- **Identity & Access Management (IAM):** Offline-capable JWT verification so local and shared Cells enforce identical per-table, per-endpoint, and per-plugin permissions.
- **Full 2PC Participant Callbacks:** Extend `TransactionCoordinator` to issue remote `/prepare`, `/commit`, and `/rollback` calls across enlisted peer Cells and JDBC XA resources.
- **Streaming & Binary Payloads:** Add SSE/WebSocket live grid push updates and optional MessagePack/CBOR encoding when high-volume datasets demand it.
