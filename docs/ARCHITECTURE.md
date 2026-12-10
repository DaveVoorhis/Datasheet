# Datasheet Architecture

## 1. Vision & Philosophy

**The Datasheet** collapses the traditional separation between relational databases, application logic, source control, and user interfaces into a single, spreadsheet-like collaborative workbench.

Three design principles govern the codebase:

1. **Uniform Cell Architecture (Location Transparency) & Persisted Workspaces:**
   Every host—whether a developer's laptop or a shared enterprise server—runs the same **Cell Engine** exposing the same **Cell API**. Resources—SQL tables, Git repositories, hosted REST endpoints, external REST APIs, derived datasources, and exposed `ds://` feeds—are addressed uniformly with `ds://<cell-id>/<resource>` URIs (including optional `?query=params`). `DatasheetManager` persists each workspace as a `DatasheetManifest` (`<dataDir>/datasheets/<id>.json`) with live switching, cloning, secret-redacted export, and import.
2. **Unified Virtual Grid Layer (6 `GridDataProvider`s):**
   `DataProviderRegistry` unifies six `GridDataProvider` implementations behind one schema (`TableMetadata` / `DatasheetType`, including `JSON`), cursor pagination (`PageCursor`), and mutation model:
   - `JdbcGridDataProvider` (`DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`) for relational databases via JDBC/ODBC, including connection testing, live DDL (`CREATE TABLE`, table/column rename & drop, `ALTER TABLE ... ADD COLUMN`), keyset/offset cursor pagination, `XADataSource` support, and `${ENV_VAR}` credential resolution (`EnvPlaceholderResolver`).
   - `GitGridDataProvider` (`GitRepositoryManager`) projecting Git repos (`git:<repo>`) as `Commits`, `Branches`, and `Source_Files` grids.
   - `RestGridDataProvider` (`RestDatasourceCatalog`, `RestDataService`, `JsonPointerExtractor`, `OpenApiImporter`) projecting external REST APIs (`rest:<id>`) into editable virtual tables with JSON/YAML OpenAPI 3.0/3.1 import, parameterized queries, `GET`/`POST`/`PUT`/`PATCH`/`DELETE` mapping, RPC-style `Rest_Operations`, and `${ENV_VAR}` token/header resolution.
   - `DsGridDataProvider` (`ExternalDsCatalog`, `ExternalDsDataService`, `ExposedResourceService`) enabling Cells to expose any local datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed and link remote or local `ds://` resources as `ds:<id>` virtual datasources (with Caller JWT forwarding via `PeerCellClient`).
   - `DerivedGridDataProvider` (`DerivedDatasourceCatalog`, `DerivedDataService`) creating `derived:<id>` datasources via `SQL_QUERY` (single-source) or `CROSS_SOURCE_SQL` (joining 1..N inputs across SQL, REST, `ds://`, Git, and system tables via SQLite), evaluated live or persisted as editable SQLite materializations with on-demand refresh.
   - `SystemGridDataProvider` (`SystemSchemas`) projecting the Cell's internal registries as `cell:system` grids (`Endpoints`, `Hooks`, `Plugins`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions`).
3. **Code, Routes, and Version Control as First-Class Data:**
   Application logic ("Cell Logic") and hosted REST route manifests (`endpoints.json`) are versioned in Git. Committing `endpoints.json` through the Grid UI or REST API automatically hot-reloads the Cell's hosted `/endpoints/*` table (`EndpointRegistry`) via `GitEndpointManifestLoader` and updates the live OpenAPI 3.1.0 document (`/api/v1/endpoints/openapi.json`). `GitArtifactService` compiles `.java` sources or extracts `.jar`/`.py`/`.js` artifacts pinned to exact commit hashes (`<repo>@<commitHash>`) and loads them into isolated `URLClassLoader` scopes or polyglot worker pools.

## 2. System Topology

```
  +----------------------------------------------------------+   +------------------------------------+
  |               Dynamic Grid UI (Browser)                  |   |     AI Assistants / MCP Clients    |
  | Workspaces | SQL | REST | ds:// | Derived | Git | System |   |   38 Tools | ds:// Res | Prompts   |
  | Live WS/SSE Sync | IAM JWT Auth Modal | Runtimes Builder |   | Streamable HTTP (/mcp), SSE, Stdio |
  +----------------------------+-----------------------------+   +-----------------+------------------+
                               | HTTP(S) / WS / SSE (JSON, CBOR, MessagePack)      | HTTP/SSE + JWT RBAC
                               v                                                   v
+------------------------------------------------------------------------------------------------------+
|                                        Datasheet Cell Engine                                         |
|  +-----------------+   +----------------------+   +----------------------------+                     |
|  | CellRouter      |-->| IamService           |-->| GuardedMutationService     |                     |
|  | (Vert.x)        |   | (Offline JWT/JWKS/   |   | & HookRegistry             |                     |
|  |  /api/v1/*      |   |  PEM + RBAC Policies)|   +-------------+--------------+                     |
|  |  /endpoints/*   |   +----------------------+                 |                                    |
|  |  /api/v1/ws/grid|                                            v                                    |
|  |  /api/v1/stream |   +----------------------+   +----------------------------+                     |
|  |  /mcp, /mcp/sse |   | GridEventBus         |   | CompositeLogicExecutor     |                     |
|  +--------+--------+   | (WS + SSE Push,      |   | - InProcess (commit-pinned |                     |
|           |            |  CBOR/MsgPack codec) |   |   URLClassLoader / SvcLoad)|                     |
|  +--------+--------+   +----------------------+   | - ContainerLogicExecutor   |                     |
|  | EndpointDispatch|                              |   & GitArtifactService     |                     |
|  | PLUGIN/SQL/TABLE|   +----------------------+   +-------------+--------------+                     |
|  | + OpenApiGen 3.1|   | TransactionCoord     |                 | HTTP + X-Plugin-Artifact           |
|  +--------+--------+   | & TxBranchManager    |                 | + X-Cell-Api-Url + X-Cell-Auth     |
|           |            | (2PC + XAResource    |                 v                                    |
|           |            |  + Peer Callbacks)   |   +----------------------------+                     |
|           |            +----------+-----------+   | Polyglot Worker Pools      |                     |
|           v                       v               | (WorkerPoolRegistry)       |                     |
|  +---------------------------------------------+  | - ds-runtime-jvm (Java 21) |                     |
|  |            DataProviderRegistry             |  | - ds-runtime-python (Py 3) |                     |
|  | Jdbc | Git | Rest | ds:// | Derived | System|  | - ds-runtime-js (Node.js)  |                     |
|  +--+------+-----+-------+--------+-------+----+  +----------------------------+                     |
|     |      |     |       |        |       |                                                          |
|     v      v     v       v        v       v                                                          |
|   SQL/XA JGit  REST   PeerCells SQLite  cell:system                                                  |
|   Pools  Repos OpenAPI (JWT fwd) Views  (9 tables)                                                   |
+------------------------------------------------------------------------------------------------------+
```

## 3. Module Boundaries & Polyglot Runtime Architecture

The Maven multi-module build and sibling polyglot worker runtimes separate **the plugin contract**, **the sandboxed execution runtimes**, and **the stateful host server** so that plugins and workers never couple to host internals:

```
datasheet-sample-plugins ──┐
datasheet-cell-worker  ────┼──▶ datasheet-cell-sdk
datasheet-cell-engine  ────┘
datasheet-cell-worker-python (standalone Python 3 stdlib HTTP worker + RestCellContext)
datasheet-cell-worker-js     (standalone Node.js HTTP worker + RestCellContext)
```

- **`datasheet-cell-sdk` (Minimal Contract & Location-Transparent Membrane):**
  Contains only the SPI interfaces (`CellPlugin`, `RestEndpointPlugin`, `CellContext`), DTOs (`TriggerEvent`, `ActionResponse`, `EndpointRequest`, `EndpointResponse`), `CellUri`, and the HTTP-backed `RestCellContext` client—with Jackson as its only runtime dependency.
  - *Thin dependency surface:* Plugin authors only depend on the SDK and cannot accidentally couple to Vert.x, HikariCP, JDBC drivers, or JGit.
  - *No circular dependencies:* Both the engine (caller) and workers/plugins (callees) depend solely on the shared SDK contract.
  - *Location transparency:* `CellContext` is implemented both by `LocalCellContext` (in-process) and `RestCellContext` (over HTTP with Bearer JWT and `X-Datasheet-Tx` propagation), allowing the exact same compiled plugin JAR to run unchanged in either mode.
- **Isolated Polyglot Worker Runtimes (`ds-runtime-jvm`, `ds-runtime-python`, `ds-runtime-js`):**
  Every worker implements the identical uniform HTTP worker contract:
  - `GET /health` — reports runtime type, loaded plugins, REST endpoint plugins, and loaded commit-pinned artifact keys.
  - `POST /artifacts/load` — receives base64-encoded `.jar`, `.py`, or `.js` bundles keyed by `<repo>@<commitHash>` and mounts them into commit-isolated loaders/namespaces without overwriting other versions.
  - `POST /invoke/{plugin}` & `POST /endpoint/{plugin}` — honors `X-Plugin-Artifact`, dynamically resolves `X-Cell-Api-Url` callbacks (`RestCellContext`), and forwards `X-Cell-Auth` / `Authorization` Bearer JWTs + `transactionId`.
  - **`datasheet-cell-worker` (`ds-runtime-jvm`):** Standalone JDK `HttpServer` + Virtual Threads fat JAR (`cell-worker.jar`) loading `.jar` plugins via commit-scoped `URLClassLoader` (`PluginJarLoader`).
  - **`datasheet-cell-worker-python` (`ds-runtime-python`):** Zero-external-dependency Python 3 `ThreadingHTTPServer` (`worker.py` + `cell_context.py`) discovering classes (`handle_trigger` / `handle_request`) or module functions, with dynamic `importlib` commit namespace isolation.
  - **`datasheet-cell-worker-js` (`ds-runtime-js`):** Zero-external-dependency Node.js HTTP worker (`worker.js` + `cell-context.js`) supporting async/sync `handleTrigger`/`handleRequest` plugins (`vm` / `Module` cache-isolated artifact loading).
- **`datasheet-cell-engine` (Stateful Host & Control/Data Plane):**
  Owns Vert.x routing, the six `GridDataProvider`s, `DatasheetManager`, `ExposedResourceService`, `GuardedMutationService`, `IamService`, `TransactionCoordinator`, `GridEventBus`, `PayloadCodec`, the MCP server, and the Grid UI.
  - `CompositeLogicExecutor` dispatches hooks and hosted endpoints cleanly across `InProcessLogicExecutor` (`jvm-inprocess`, supporting both `ServiceLoader` built-ins and commit-pinned `GitArtifactService` `URLClassLoader`s), `ContainerLogicExecutor` (`jvm-container`, `python`, `js`), and round-robin `WorkerPoolRegistry` pools (`POST /api/v1/logic/workers`).
  - `GitArtifactService` builds and caches immutable commit artifacts on demand (`POST /api/v1/logic/artifacts/build` or automatically when executing a hook/endpoint with `gitRepo` + `gitCommitHash`): pulling prebuilt `.jar` files, invoking `javax.tools.ToolProvider.getSystemJavaCompiler()` on `.java` sources (auto-generating `META-INF/services` manifests and packaging commit JARs), or extracting `.py`/`.js` scripts and pushing them to worker pools.

## 4. Guarded Write Membrane, IAM, 2PC, Streaming & MCP

All mutations—whether triggered from the Grid UI (`PATCH`/`PUT`/`POST`/`DELETE`), an AI client invoking MCP tools (`insert_row`, `update_row`, `delete_row`), a `RestEndpointPlugin` calling `CellContext.insertRow`/`updateRow`/`deleteRow`, a hosted `TABLE_RESOURCE` endpoint under `/endpoints/*`, an edit to a mounted external REST datasource (`rest:<id>`), a linked `ds://` datasource (`ds:<id>`), an editable materialized derived datasource (`derived:<id>`), or mutable `cell:system` tables—pass through a single gate: **`GuardedMutationService`**.

1. `GuardedMutationService` checks IAM table permissions, fetches the existing row (for `UPDATE`/`DELETE`) via the resolved `GridDataProvider`, and looks up matching hooks in `HookRegistry` for `(datasource, table, column)`.
2. For each matching hook, it builds a `TriggerEvent` containing the old value, proposed new value, full row context, and optional `X-Datasheet-Tx` transaction ID, and invokes the plugin via `LogicExecutor` (pinned to the `PluginHook`'s `runtime`, `gitRepo`, and `gitCommitHash` if configured).
3. If any plugin returns `ActionResponse.reject(reason)`, the engine aborts with HTTP `422 Unprocessable Entity` (or `isError: true` in MCP tool responses) before touching the underlying SQL database, external REST API, or peer Cell.
4. Otherwise, approved (or `ActionResponse.modify(value)`) changes are committed through the resolved `GridDataProvider`, and a live change event (`ROW_INSERTED`, `ROW_UPDATED`, `ROW_DELETED`) is broadcast on `GridEventBus`.

### Offline-Capable IAM & RBAC (`IamService`, `JwtVerifier`)

When `DATASHEET_AUTH_ENABLED=true`, every `/api/*`, `/endpoints*`, `/api/v1/stream/events`, `/api/v1/ws/grid`, and `/mcp*` request requires a verified Bearer JWT (except `/api/v1/health` and `/api/v1/iam/status`), failing closed with HTTP `401` (or JSON-RPC `-32003` / HTTP `401` for MCP):
- **Offline Signature Verification (`JwtVerifier`):** Verifies `HS256`/`HS384`/`HS512` symmetric HMAC secrets, `RS256`/`RS384`/`RS512` RSA signatures, and `ES256`/`ES384`/`ES512` ECDSA signatures (both IEEE P1363 raw and ASN.1 DER) using configured PEM public keys or offline JWKS (`kid`-matched RSA/EC JWK sets), validating `exp`, `nbf`, `iss`, and `aud` with zero runtime calls to an external IdP.
- **Uniform Policy Enforcement (`IamPolicyRule`):** Policies stored in `<dataDir>/iam-policies.json` (`/api/v1/iam/policies`) bind principals (`sub:<id>`, `role:<name>`, `*`) to `TABLE` (`read`, `insert`, `update`, `delete`, DDL), `ENDPOINT` (`GET:/path/:param`), and `PLUGIN` (`invoke`, `manage`) targets—matching JWT `roles` / `permissions` / `scope` claims identically across local tables, hosted endpoints, polyglot worker callbacks (`X-Cell-Auth`), linked `ds://` Cells (`PeerCellClient` Caller JWT forwarding), MCP tool calls, and the Grid UI IAM modal (`#auth-modal`).

### Distributed Two-Phase Commit (`TransactionCoordinator`, `TxBranchManager`)

`TransactionCoordinator` and `TxBranchManager` implement full 2PC coordination and participant callbacks across heterogeneous Cells and local databases:
- **Coordinator & Participant Endpoints:** `POST /api/v1/transactions` begins a global `txId`; `/enlist`, `/prepare`, `/commit`, `/rollback` drive coordinated phases; remote peer Cells expose `/api/v1/transactions/participant/:txId/{prepare,commit,rollback,abort}`.
- **XA & Transactional JDBC Branches:** Propagating `X-Datasheet-Tx: <txId>` on SQL mutations (local, peer, or via `RestCellContext.joinTransaction`) enlists datasource writes into `TxBranchManager`: true `javax.sql.XADataSource` sources execute `XAResource.start`/`end`/`prepare`/`commit`/`rollback` with global `Xid`s, while non-XA JDBC connections hold uncommitted `setAutoCommit(false)` transactions until Phase 2 commit/rollback. If any local branch or remote participant fails or votes abort during Phase 1, the coordinator automatically rolls back all other participants and returns HTTP `409 Conflict`.

### Live Grid Streaming & Binary Payloads (`GridEventBus`, `PayloadCodec`)

- **Real-Time Push (`GridEventBus`):** All row mutations (`ROW_INSERTED`, `ROW_UPDATED`, `ROW_DELETED`), 2PC completions (`TX_COMMITTED`, `TX_ROLLED_BACK`), derived materializations (`DERIVED_REFRESHED`), endpoint manifest reloads (`ENDPOINTS_UPDATED`), and Git commits (`GIT_COMMIT`) broadcast simultaneously over:
  - **Server-Sent Events (`GET /api/v1/stream/events`):** Supports `?datasourceId=`, `?tableName=`, and `?token=` query authentication for `EventSource`.
  - **Bidirectional WebSocket (`GET /api/v1/ws/grid`):** Supports `{ "action": "subscribe", "datasourceId": "...", "tableName": "...", "format": "json|cbor|msgpack" }`, `{ "action": "ping" }`, and automatic live refresh in the Grid UI (`#stream-status-pill`).
- **Binary Payload Encoding (`PayloadCodec`):** Standard REST data/query/endpoint routes and WebSocket frames negotiate JSON (`application/json`), **CBOR** (`application/cbor`), or **MessagePack** (`application/msgpack`) symmetrically via `Content-Type`, `Accept`, or `?format=cbor|msgpack` query parameters.

### Hosted REST Endpoints (`/endpoints/*`)

`EndpointRegistry` stores routes as a first-class virtual grid (`cell:system / Endpoints`) supporting three handler kinds via `EndpointDispatcher`:
- **`PLUGIN`**: Invokes a `RestEndpointPlugin` (in-process or in `jvm-container` / `python` / `js` workers via `POST /endpoint/{plugin}`) with full `EndpointRequest` and commit-pinned `EndpointDefinition` (`gitRepo` + `gitCommitHash`).
- **`SQL`**: Executes zero-code parameterized SQL templates (`SqlTemplateExecutor`) binding `:param` placeholders from path, query, body, and default parameters.
- **`TABLE_RESOURCE`**: Exposes any JDBC, external REST, or linked datasource table directly as a hook-guarded REST resource (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`).

All enabled endpoints are projected to **OpenAPI 3.1.0** at `GET /api/v1/endpoints/openapi.json` (with `x-datasheet` metadata) and can be imported directly into another Cell via `POST /api/v1/rest/import-openapi`.

### MCP Server Surface (`McpServerService`)

`McpServerService` exposes transport-agnostic JSON-RPC 2.0 handlers (`2024-11-05`, `2025-03-26`, `2025-06-18`) over both **`McpHttpTransport`** (Streamable HTTP on `/mcp` and legacy HTTP+SSE on `/mcp/sse` + `/mcp/messages`) and **`McpStdioTransport`** (`--mcp-stdio` / `DATASHEET_MCP_STDIO=true`, isolating all logs to `stderr`):
- **`McpToolRegistry`**: 38 tools spanning Datasheet workspace management (`list_datasheets`, `create_datasheet`, `switch_datasheet`), Cell discovery, SQLite/JDBC/REST/OpenAPI/Derived datasource creation & editing, table/column DDL (`create_table`, `add_column`, `manage_table_schema`), hook-guarded CRUD (`txId`-aware), parameterized SQL queries, `ds://` resource sharing & linking, hosted `/endpoints/*` management, plugin hooks, Git operations, commit artifact building (`build_git_artifact`), worker pool management (`manage_workers`), and distributed 2PC coordination (`manage_transactions`).
- **`McpResourceProvider`**: Exposes `ds://<cellId>/info`, `ds://<cellId>/datasheet` (active redacted `DatasheetManifest`), `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/{datasourceId}/{tableName}/(schema|rows)`, and `ds://<cellId>/git:{repo}/files/{+path}` as MCP resources and templates.
- **`McpPromptProvider`**: Provides `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api` workflow prompts.

## 5. Future Roadmap

- **WebAssembly (WASM / WASI) Sandboxed Plugins:** Sub-millisecond cold-start plugin sandboxes complementing containerized JVM/Python/JS workers.
- **Persistent Write-Ahead Recovery Log (WAL) for 2PC:** Durable heuristic/in-doubt recovery journal across coordinator crashes between Phase 1 and Phase 2.
- **Multi-Cursor CRDT Collaboration & Apache Arrow Flight Interchange:** Cell-level presence cursors and zero-copy columnar export for large analytical tables.
