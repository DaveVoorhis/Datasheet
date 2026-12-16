# Datasheet Architecture

## 1. Vision & Philosophy

**The Datasheet** collapses the traditional separation between relational databases, application logic, source control, and user interfaces into a single, spreadsheet-like collaborative workbench.

Three design principles govern the codebase:

1. **Uniform Cell Architecture (Location Transparency) & Self-Contained Workspaces:**
   Every host—whether a developer's laptop or a shared enterprise server—runs the same **Cell Engine** exposing the same **Cell API**, **MCP server**, and **Grid UI**. Resources—Datasheet workspaces, SQL tables, Git repositories, hosted REST endpoints, external REST APIs, Programmatic `DatasourcePlugin` connectors (`prog:<id>`), File datasources (`file:<id>`), Views (`ds://<cell-id>/views/<name>`), Datasheet column types (`ds://<cell-id>/types/<name>`), and exposed `ds://` feeds—are addressed uniformly with `ds://<cell-id>/<resource>` URIs (including optional `?query=params` and direct navigation in the UI's `ds://` location bar). `DatasheetManager` persists each workspace in its own directory (`<dataDir>/datasheets/<id>/manifest.json` or an explicitly mounted directory via `/api/v1/datasheets/mount`) owning `db/`, `files/`, `repos/`, `derived/`, and `migrations/`, with live switching, cloning, secret-redacted export, and import.
2. **Unified Virtual Grid Layer (8 `GridDataProvider`s):**
   `DataProviderRegistry` unifies eight `GridDataProvider` implementations behind one schema (`TableMetadata` / `DatasheetType` + `customType`, including `JSON`, `ForeignKeyMetadata`, and `ColumnLookupMetadata`), cursor pagination (`PageCursor`), and mutation model:
   - `JdbcGridDataProvider` (`DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`, `SqlSessionManager`, `LiquibaseMigrationService`) for relational databases via JDBC/ODBC, including connection testing, automatic or selective existing table inclusion (`autoIncludeTables` / `includedTables`), stateful interactive SQL sessions (`SqlSessionManager` over dedicated non-pooled JDBC connections supporting multi-statement scripts, rowset grids, temp tables, and `COMMIT`/`ROLLBACK`), implicit Liquibase-backed DDL (`CREATE TABLE`, table/column rename & drop, `ALTER TABLE ... ADD COLUMN`, single/composite foreign keys, pre-drop archival & reversion auditing), keyset/offset cursor pagination, `XADataSource` support, and datasource-scoped `${DB_URL}`/`${DB_USERNAME}`/`${DB_PASSWORD}`/`${<DATASOURCE_ID>_*}` credential resolution (`EnvPlaceholderResolver`).
   - `GitGridDataProvider` (`GitRepositoryManager`) projecting Git repos (`git:<repo>`) as `Commits`, `Branches`, and `Source_Files` grids.
   - `RestGridDataProvider` (`RestDatasourceCatalog`, `RestDataService`, `JsonPointerExtractor`, `OpenApiImporter`) projecting external REST APIs (`rest:<id>`) into editable virtual tables with JSON/YAML OpenAPI 3.0/3.1 import, parameterized queries, `GET`/`POST`/`PUT`/`PATCH`/`DELETE` mapping, RPC-style `Rest_Operations`, and `${ENV_VAR}` token/header resolution.
   - `DsGridDataProvider` (`ExternalDsCatalog`, `ExternalDsDataService`, `ExposedResourceService`) enabling Cells to expose any local datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed and link remote or local `ds://` resources as `ds:<id>` virtual datasources (with Caller JWT forwarding via `PeerCellClient`).
   - `ProgrammaticGridDataProvider` (`ProgrammaticDatasourceCatalog`, `ProgrammaticDataService`, `ProgrammaticDatasourceConfig`) backing `prog:<id>` virtual datasources implemented by `DatasourcePlugin` classes across `jvm-inprocess`, `jvm-container`, `python`, and `js` runtimes (optionally pinned to a Git repo & commit), supporting both read-only and update-able grids (`LIST_TABLES`, `INSPECT_TABLE`, `LIST_ROWS`, `GET_ROW`, `INSERT_ROW`, `UPDATE_ROW`, `DELETE_ROW`, optional `QUERY`), per-datasource config maps, Views, and `ds://` sharing.
   - `FileGridDataProvider` (`FileDatasourceCatalog`, `FileDataService`, `FileDatasourceConfig`, `FileDatasourceFormat`) backing `file:<id>` datasources over `.csv` (custom delimiter/charset/headerless/BOM/type inference), `.txt` (line-oriented plain text with a single `STRING` `line` attribute), and `.xls`/`.xlsx` Excel workbooks (formula evaluation, style preservation, single-tab/split-sheet/workbook modes, and configurable 1-based `startRow`, `startColumn`, and per-tab `sheetOffsets` with per-tab `hasHeader` to skip and preserve leading headings and left-side legends across reads and writes) with per-file `ReentrantReadWriteLock` synchronization and atomic file replacement.
   - `DerivedGridDataProvider` (`DerivedDatasourceCatalog`, `DerivedDataService`, `DerivedDefinitionTranslator`, `DerivedSqlParser`) exposing **Views** (`views/<name>`, URI `ds://<cell-id>/views/<name>`) authored interchangeably in **SQL** (`SQL_QUERY` / `CROSS_SOURCE_SQL`), visual **Relational Graph** (`GRAPH`, with per-node result previews), or **Query-by-Example** (`QBE`) across SQL, REST, `ds://`, Programmatic, File, Git, and system tables, evaluated live or persisted as editable SQLite materializations with on-demand refresh.
   - `SystemGridDataProvider` (`SystemSchemas`) projecting the Cell's internal registries as `cell:system` grids (`Endpoints`, `Hooks`, `Plugins`, `Types`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions`).
3. **Code, Routes, and Version Control as First-Class Data:**
   Application logic ("Cell Logic") and hosted REST route manifests (`endpoints.json`) are versioned in Git. Committing `endpoints.json` through the Grid UI or REST API automatically hot-reloads the Cell's hosted `/endpoints/*` table (`EndpointRegistry`) via `GitEndpointManifestLoader` and updates the live OpenAPI 3.1.0 document (`/api/v1/endpoints/openapi.json`). `GitArtifactService` compiles `.java` sources or extracts `.jar`/`.py`/`.js` artifacts pinned to exact commit hashes (`<repo>@<commitHash>`) and loads them into isolated `URLClassLoader` scopes or polyglot worker pools.

## 2. System Topology

```
  +----------------------------------------------------------+   +------------------------------------+
  |               Dynamic Grid UI (Browser)                  |   |     AI Assistants / MCP Clients    |
  | ds:// Bar | SQL | REST | ds:// | Prog | Files | Views  |   |   46 Tools | ds:// Res | Prompts   |
  | Graph/QBE + Node Preview | Types | Lookups | IAM/WS    |   | Streamable HTTP (/mcp), SSE, Stdio |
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
|  | Jdbc| Git| Rest| ds://| Prog| File| Deriv|Sys |  | - ds-runtime-js (Node.js)  |                     |
|  +--+------+-----+-------+-----+-----+------+--+  +----------------------------+                     |
|     |      |     |       |     |     |      |                                                        |
|     v      v     v       v     v     v      v                                                        |
|   SQL/XA JGit  REST   Peers  Plugin CSV/ SQLite/System                                               |
| +Liqui- Repos OpenAPI (JWT)  SPI    TXT/ Graph/QBE                                                   |
|  base                               XLS(X)                                                           |
+------------------------------------------------------------------------------------------------------+
```

## 3. Module Boundaries & Polyglot Runtime Architecture

The Maven multi-module build and sibling polyglot worker runtimes separate **the plugin contract**, **the sandboxed execution runtimes**, and **the stateful host server** so that plugins and workers never couple to host internals:

```
sample-plugins ──┐
worker         ──┼──▶ sdk
engine         ──┘
worker-python (standalone Python 3 stdlib HTTP worker + RestCellContext)
worker-js     (standalone Node.js HTTP worker + RestCellContext)
```

- **`sdk` (`datasheet-sdk` — Minimal Contract & Location-Transparent Membrane):**
  Contains only the SPI interfaces (`CellPlugin`, including `provideLookupOptions`, `DatasheetTypePlugin`, `DatasourcePlugin`, `RestEndpointPlugin`, `CellContext`), DTOs (`TriggerEvent`, `ActionResponse`, `DatasheetTypeDefinition`, `DatasheetTypeRequest`, `DatasheetTypeResponse`, `DatasourceRequest`, `DatasourceResponse`, `EndpointRequest`, `EndpointResponse`, `TableMetadata`, `ForeignKeyMetadata`, `ColumnLookupMetadata`, `LookupOption`), `CellUri`, and the HTTP-backed `RestCellContext` client—with Jackson as its only runtime dependency.
  - *Thin dependency surface:* Plugin authors only depend on the SDK and cannot accidentally couple to Vert.x, HikariCP, JDBC drivers, or JGit.
  - *No circular dependencies:* Both the engine (caller) and workers/plugins (callees) depend solely on the shared SDK contract.
  - *Location transparency:* `CellContext` is implemented both by `LocalCellContext` (in-process) and `RestCellContext` (over HTTP with Bearer JWT and `X-Datasheet-Tx` propagation), allowing the exact same compiled plugin JAR to run unchanged in either mode (including against `prog:` datasources).
- **Isolated Polyglot Worker Runtimes (`ds-runtime-jvm`, `ds-runtime-python`, `ds-runtime-js`):**
  Every worker implements the identical uniform HTTP worker contract:
  - `GET /health` — reports runtime type, loaded plugins, type plugins, REST endpoint plugins, programmatic `DatasourcePlugin`s, and loaded commit-pinned artifact keys.
  - `POST /artifacts/load` — receives base64-encoded `.jar`, `.py`, or `.js` bundles keyed by `<repo>@<commitHash>` and mounts them into commit-isolated loaders/namespaces without overwriting other versions.
  - `POST /invoke/{plugin}`, `POST /endpoint/{plugin}`, `POST /datasource/{plugin}`, & `POST /type/{plugin}` — honors `X-Plugin-Artifact`, dynamically resolves `X-Cell-Api-Url` callbacks (`RestCellContext`), and forwards `X-Cell-Auth` / `Authorization` Bearer JWTs + `transactionId`.
  - **`worker` (`datasheet-worker` / `ds-runtime-jvm`):** Standalone JDK `HttpServer` + Virtual Threads fat JAR (`cell-worker.jar`) loading `.jar` plugins via commit-scoped `URLClassLoader` (`PluginJarLoader`).
  - **`worker-python` (`ds-runtime-python`):** Zero-external-dependency Python 3 `ThreadingHTTPServer` (`worker.py` + `cell_context.py`) discovering classes (`handle_trigger` / `handle_request` / `handle_datasource` / `handle_type`) or module functions, with dynamic `importlib` commit namespace isolation.
  - **`worker-js` (`ds-runtime-js`):** Zero-external-dependency Node.js HTTP worker (`worker.js` + `cell-context.js`) supporting async/sync `handleTrigger`/`handleRequest`/`handleDatasource`/`handleType` plugins (`vm` / `Module` cache-isolated artifact loading).
- **`engine` (`datasheet-engine` — Stateful Host & Control/Data Plane):**
  Owns Vert.x routing, the eight `GridDataProvider`s, `DatasheetManager`, `DatasheetTypeService`, `LiquibaseMigrationService`, `LookupRegistry`/`LookupService`, `ProgrammaticDataService`, `FileDataService`, `DerivedDefinitionTranslator`/`DerivedSqlParser`, `ExposedResourceService`, `GuardedMutationService`, `IamService`, `TransactionCoordinator`, `GridEventBus`, `PayloadCodec`, the MCP server, Logback/SLF4J logging (including `log4j-to-slf4j` bridging Apache POI's `log4j-api`), and the Grid UI.
  - `CompositeLogicExecutor` dispatches hooks and hosted endpoints cleanly across `InProcessLogicExecutor` (`jvm-inprocess`, supporting both `ServiceLoader` built-ins and commit-pinned `GitArtifactService` `URLClassLoader`s), `ContainerLogicExecutor` (`jvm-container`, `python`, `js`), and round-robin `WorkerPoolRegistry` pools (`POST /api/v1/logic/workers`).
  - `GitArtifactService` builds and caches immutable commit artifacts on demand (`POST /api/v1/logic/artifacts/build` or automatically when executing a hook/endpoint with `gitRepo` + `gitCommitHash`): pulling prebuilt `.jar` files, invoking `javax.tools.ToolProvider.getSystemJavaCompiler()` on `.java` sources (auto-generating `META-INF/services` manifests and packaging commit JARs), or extracting `.py`/`.js` scripts and pushing them to worker pools.

## 4. Guarded Write Membrane, IAM, 2PC, Streaming & MCP

All mutations—whether triggered from the Grid UI (`PATCH`/`PUT`/`POST`/`DELETE`), an AI client invoking MCP tools (`insert_row`, `update_row`, `delete_row`), a `RestEndpointPlugin` calling `CellContext.insertRow`/`updateRow`/`deleteRow`, a hosted `TABLE_RESOURCE` endpoint under `/endpoints/*`, an edit to a mounted external REST datasource (`rest:<id>`), a programmatic datasource (`prog:<id>`), a file datasource (`file:<id>`), a linked `ds://` datasource (`ds:<id>`), an editable materialized View (`views/<name>`), or mutable `cell:system` tables—pass through a single gate: **`GuardedMutationService`**.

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
  - **Bidirectional WebSocket (`GET /api/v1/ws/grid`):** Supports `{ "type": "subscribe", "datasourceId": "*", "tableName": "...", "format": "json|cbor|msgpack" }`, `{ "type": "ping" }` (`PONG` heartbeat reply), and automatic live refresh in the Grid UI (`#stream-status-pill`).
  - **Low-Load Availability Heartbeat (`GET`/`HEAD /api/v1/heartbeat`):** Public non-blocking `204 No Content` endpoint paired with WebSocket `ping`/`PONG` heartbeats in the Grid UI so backend unavailability is detected promptly with minimal bandwidth even while idle, triggering recovery while preserving staged edits.
- **Binary Payload Encoding (`PayloadCodec`):** Standard REST data/query/endpoint routes and WebSocket frames negotiate JSON (`application/json`), **CBOR** (`application/cbor`), or **MessagePack** (`application/msgpack`) symmetrically via `Content-Type`, `Accept`, or `?format=cbor|msgpack` query parameters.

### Hosted REST Endpoints (`/endpoints/*`)

`EndpointRegistry` stores routes as a first-class virtual grid (`cell:system / Endpoints`) supporting three handler kinds via `EndpointDispatcher`:
- **`PLUGIN`**: Invokes a `RestEndpointPlugin` (in-process or in `jvm-container` / `python` / `js` workers via `POST /endpoint/{plugin}`) with full `EndpointRequest` and commit-pinned `EndpointDefinition` (`gitRepo` + `gitCommitHash`).
- **`SQL`**: Executes zero-code parameterized SQL templates (`SqlTemplateExecutor`) binding `:param` placeholders from path, query, body, and default parameters.
- **`TABLE_RESOURCE`**: Exposes any JDBC, external REST, or linked datasource table directly as a hook-guarded REST resource (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`).

All enabled endpoints are projected to **OpenAPI 3.1.0** at `GET /api/v1/endpoints/openapi.json` (with `x-datasheet` metadata) and can be imported directly into another Cell via `POST /api/v1/rest/import-openapi`.

### Schema Migrations, Foreign Keys & Column Lookups (`LiquibaseMigrationService`, `LookupService`)

- **Implicit Liquibase Migrations (`LiquibaseMigrationService`):** All SQL schema changes (`CREATE TABLE`, `ADD COLUMN`, rename/drop table or column, add/drop foreign keys) execute as real Liquibase changelogs (`DATABASECHANGELOG` / `DATABASECHANGELOGLOCK`) stored under `<datasheetDir>/migrations/`. Before dropping a table or column, row data is archived under `migrations/archives/` so reverting a drop restores data locally. The engine also audits changelogs for cancelled drop+re-add reversion pairs (`/migrations/audit`), prunes/squashes those pairs (`/migrations/prune-reversions`), exports clean changelogs (`/migrations/export`), and deploys changelogs to target datasources (`/migrations/deploy`).
- **Foreign Keys & Column Lookups (`LookupRegistry`, `LookupService`):** `SchemaIntrospector` introspects single and composite foreign keys (`ForeignKeyMetadata`), and `LookupService` automatically exposes `FOREIGN_KEY` lookup descriptors alongside manual `STATIC`, `TABLE`, and `CODE` (`CellPlugin.provideLookupOptions` / polyglot workers) lookups registered via `/api/v1/lookups` (`DatasheetManifest.lookups`). Resolved `LookupOption` values drive inline dropdown editors, display-label rendering, and filter selectors in the Grid UI. In the Web UI, both **+ Table** and **Schema → Foreign Keys** share a dropdown-based single/composite FK pair builder with live local-column synchronization and automatic target-table PK pre-selection.

### Multi-Mode & Parameterized Views (`DerivedDefinitionTranslator`, `DerivedSqlParser`, `ViewParameterSupport`)

Views (`ds://<cell-id>/views/<name>`, with the View name serving as its single name across URIs and tables) support three interchangeable authoring modes backed by `DerivedDefinitionTranslator` (`/api/v1/views/translate`, reporting `lossless` and `warnings` so the UI can warn and ask confirmation before lossy switches while leaving other modes selectable, and safely quoting identifiers with spaces or punctuation across SQL, Graph, and QBE):
- **`SQL`:** Direct `SQL_QUERY` against a queryable datasource or `CROSS_SOURCE_SQL` joining inputs from any `GridDataProvider` in SQLite.
- **`GRAPH`:** Visual icons-on-strings relational algebra pipeline (`DerivedGraphSpec`: `RELATION`, `RESTRICT`, `PROJECT`, `RENAME`, `EXTEND`, `SUMMARIZE`, `JOIN`, `MATCHING`, `NOT_MATCHING`, `UNION`, `INTERSECT`, `MINUS`, `ORDER`) with topological compilation, Tutorial D algebraic readout, and per-node query result previews.
- **`QBE`:** Tabular Query-by-Example skeletons (`DerivedQbeSpec`) supporting `P.` projection, example variables (`_x`) for joins/expressions, row negation, condition boxes, computed columns, `AO.`/`DO.` sorting, and aggregates.
- **Optional Typed View Parameters (`DerivedDatasourceConfig.ViewParameter`, `ViewParameterSupport`):** Views can declare typed parameters (`name`, `type`, `label`, `description`, `required`, `defaultValue`) or embed `:paramName` placeholders in SQL, Graph `RESTRICT` predicates, or QBE cells (skipped safely inside string literals, comments, quoted identifiers, and `::` casts). `ViewParameterSupport` validates required parameters (`MissingViewParametersException` -> HTTP `400` `MISSING_VIEW_PARAMETERS`), coerces values by `DatasheetType`, and compiles `:paramName` tokens into positional `PreparedStatement` `?` bindings across `SQL_QUERY`, `CROSS_SOURCE_SQL`, materialized refresh, `POST /api/v1/views/:id/invoke`, `GET /api/v1/views/:id/rows?param.<name>=...`, `ds://` links, and MCP `list_rows`. In the Web UI, opening a parameterized View prompts the user via `#view-params-modal` (unless all required values are supplied via `ds://...?param=value`) and exposes inline parameter controls in `#params-bar`.

### Extensible & Shareable Datasheet Types (`DatasheetTypeService`, `DatasheetTypePlugin`)

- **Custom Type Registry & Auto-Generated UUID Primary Keys (`DatasheetTypeService`, `DatasheetTypePlugin`):** Extends the ten fundamental SQL-backed `DatasheetType` storage primitives (`STRING`, `TEXT`, `INTEGER`, `DECIMAL`, `BOOLEAN`, `DATE`, `TIMESTAMP`, `UUID`, `JSON`, `BINARY`) with named custom types (`CustomDatasheetTypeConfig` & `ColumnTypeBinding` persisted in `DatasheetManifest`)—defined declaratively or programmatically via `DatasheetTypePlugin` (`DESCRIBE`, `VALIDATE`, `PARSE`, `FORMAT`) across JVM (`EmailTypePlugin`, `CurrencyTypePlugin`), Python (`PythonSemverTypePlugin`), Node.js (`JsHexColorTypePlugin`), and Git commits. Built-in `UUID` columns validate case-insensitively and normalize to canonical lowercase across JDBC, REST/OpenAPI `format: uuid`, Views, and SQL sessions; `UUID` primary keys can also be marked `autoGenerated` (`ColumnMetadata.autoGenerated`, configured at table creation via `autoIncrement`/`autoGenerate`, toggled via `PATCH /api/v1/datasources/:id/tables/:table/columns/:col/auto-generate` or MCP `manage_table_schema`, or introspected from DBMS UUID default functions), persisted in `DatasheetManifest.autoGeneratedColumns` (`AutoGeneratedColumnBinding`), and automatically populated with UUID v4 values by `GuardedMutationService` / `JdbcDataService` when omitted or blank on insert.
- **Validation, Normalization & Cross-Cell Sharing (`ds://`):** `GuardedMutationService` validates and normalizes incoming INSERT/UPDATE values against built-in `UUID` rules and column-bound custom types before executing downstream hooks or JDBC mutations. Types marked `shareable` are published at `ds://<cell-id>/types/<name>` (`/api/v1/types/shared`) and can be discovered (`/api/v1/types/discover`), linked (`/api/v1/types/link`), and evaluated remotely across peer Cells via `CellRegistry`, `cell:system / Types`, `manage_datasheet_types`, and the UI **Types** workbench.

### Inline Definition Editors, Interactive SQL Sessions, Destructive Confirmations & Datasource Renaming (`DatasheetManager`, `SqlSessionManager`, `DatasourceRenameSupport`)

- **Inline Workspace Panels, Popup Text Editor, Confirmations & Resizable Sidebar (Web UI):** All View, SQL Session, and definition editors/workbenches (`#sql-session-panel`, `#derive-modal`, `#sql-modal`, `#edit-rest-modal`, `#edit-ds-modal`, `#prog-modal`, `#file-modal`, `#edit-git-modal`, `#schema-modal`, `#table-modal`, `#rest-modal`, `#link-ds-modal`, `#expose-resource-modal`, `#datasheet-modal`, `#logic-modal`, `#types-modal`, `#code-modal`) render inline as `.workspace-panel` elements inside `<main class="workspace">` instead of pop-up modal overlays, keeping the collapsible and drag/keyboard-resizable sidebar (`#sidebar-resizer`, persisted via `--sidebar-width` / `localStorage`, organized by **SQL Databases** with per-database **SQL**/**Edit**/**+ Table** and automatic table inclusion, **REST Datasources**, **Linked ds://**, **Programmatic**, **Files** showing CSV/TXT/single-tab Excel as single lines and multi-tab Excel workbooks as expandable tab groups, **Views**, **Shared via ds://**, **Hosted REST Endpoints**, **Git-as-a-Database**, **Active Cell Logic**, and **System Datasources**) and `ds://` location bar interactive. True interruptions (`#add-column-modal`, `#file-browser-modal`, `#connection-modal`, `#auth-modal`, `#text-cell-modal`, `#view-params-modal`) remain modal dialogs. Both the `.txt` file editor (`#txt-editor-view`) and the grid string cell popup editor (`#text-cell-modal`, available for all `STRING`/`TEXT`/`UNKNOWN` attributes via `.cell-text-edit-btn` or `F2`/`Alt+Enter`, plus double-click read-only inspection) share `TxtEditorController` (`txt-editor-tools.js`: line-number gutter, word wrap, undo/redo, regex/case/whole-word/in-selection Find & Replace, Go to Line, and line/case tools) while preserving multi-line string values cleanly. All permanent or destructive UI operations (row deletes, table/column/FK drops, lookup removals, migration reverts/prunes, datasource removals/unlinks/unmounts/deletes, resource unsharing, workspace deletion/overwrite, type/worker removal, and SQL transaction rollbacks) require explicit user confirmation before executing.
- **Interactive SQL Sessions (`SqlSessionManager`):** Exposes `/api/v1/datasources/:id/sql-sessions` (`POST` create, `GET` list, `POST /:sessionId/execute`, `POST /:sessionId/commit`, `POST /:sessionId/rollback`, `DELETE /:sessionId`) backed by dedicated non-pooled JDBC connections (`DatasourceCatalog.openDirectConnection`) so open session transactions never starve query pools. Supports multi-statement SQL splitting (respecting quotes, comments, and `$$...$$` dollar blocks), rowset grid results (`SELECT`, `WITH`, `VALUES`, `EXPLAIN`, `PRAGMA`) with type detection and `maxRows` truncation, DML/DDL execution with IAM & `readOnly` enforcement, and automatic cleanup on datasource invalidation/rename/switch.
- **Datasource Renaming & Reference Rewriting:** `DatasheetManager.renameDatasource` supports renaming all seven user-named datasource kinds (`SQL`, `REST`, `DS`, `PROGRAMMATIC`, `FILE`, `VIEW`, `GIT`) via `/api/v1/datasources/rename`, scoped `/rename` endpoints, PATCH `newId`, and MCP (`rename_datasource`). `DatasourceRenameSupport` and registry rewrite helpers atomically update Views (`sourceDatasourceId`, `inputs`, `GRAPH` `RELATION` nodes, `QBE` tables, and `SQL_QUERY` text targeting `views`), materialized SQLite `.db` files/tables (`DerivedDataService`), `LiquibaseMigrationService` migration directories, `ExposedResourceService`, `HookRegistry`, `LookupRegistry`, `EndpointRegistry`, and managed Git `endpoints.json` commits.
- **Persisted Rename History & External Advisories (`410 Gone`):** `DatasheetManifest.datasourceRenames` persists normalized `DatasourceRenameRecord` entries (`kind`, `oldId`, `newId`, `renamedAt`) across Datasheet saves, exports, clones, and restarts, collapsing transitive chains (`A -> B`, `B -> C` as `A -> C`, `B -> C`). Stale requests targeting an old name across Cell HTTP routes (`/api/v1/datasources/*`, `/rest/*`, `/ds/*`, `/programmatic/*`, `/files/*`, `/views/*`, `/logic/repos/*`, `/resources/*`), peer `ExternalDsDataService` calls (`DatasourceRenamedException`), and `McpToolRegistry` / `McpResourceProvider` return HTTP `410 Gone` (`code: "DATASOURCE_RENAMED"`, `oldId`, `newId`, `advice`).

### MCP Server Surface (`McpServerService`)

`McpServerService` exposes transport-agnostic JSON-RPC 2.0 handlers (`2024-11-05`, `2025-03-26`, `2025-06-18`) over both **`McpHttpTransport`** (Streamable HTTP on `/mcp` and legacy HTTP+SSE on `/mcp/sse` + `/mcp/messages`) and **`McpStdioTransport`** (`--mcp-stdio` / `DATASHEET_MCP_STDIO=true`, isolating all logs to `stderr`):
- **`McpToolRegistry`**: 46 tools spanning Datasheet workspace management (`list_datasheets`, `create_datasheet`, `mount_datasheet`, `switch_datasheet`), Cell discovery, SQLite/JDBC/REST/OpenAPI/Programmatic/File/Derived datasource creation, translation, editing & renaming (`register_programmatic_datasource`, `register_file_datasource`, `translate_derived_definition`, `rename_datasource`), table/column/FK DDL (`create_table`, `add_column`, `manage_table_schema`), Liquibase migrations & audit (`manage_schema_migrations`), column lookups (`manage_column_lookup`), extensible/shareable Datasheet types (`manage_datasheet_types`), hook-guarded CRUD (`txId`-aware), parameterized SQL queries, `ds://` resource sharing & linking, hosted `/endpoints/*` management, plugin hooks, Git operations, commit artifact building (`build_git_artifact`), worker pool management (`manage_workers`), and distributed 2PC coordination (`manage_transactions`).
- **`McpResourceProvider`**: Exposes `ds://<cellId>/info`, `ds://<cellId>/datasheet` (active redacted `DatasheetManifest`), `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/datasheets/{datasheetId}`, `ds://<cellId>/views/{viewName}/(schema|rows)`, `ds://<cellId>/{datasourceId}/{tableName}/(schema|rows)`, and `ds://<cellId>/git:{repo}/files/{+path}` as MCP resources and templates.
- **`McpPromptProvider`**: Provides `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api` workflow prompts.

## 5. Future Roadmap

- **WebAssembly (WASM / WASI) Sandboxed Plugins:** Sub-millisecond cold-start plugin sandboxes complementing containerized JVM/Python/JS workers.
- **Persistent Write-Ahead Recovery Log (WAL) for 2PC:** Durable heuristic/in-doubt recovery journal across coordinator crashes between Phase 1 and Phase 2.
- **Multi-Cursor CRDT Collaboration & Apache Arrow Flight Interchange:** Cell-level presence cursors and zero-copy columnar export for large analytical tables.
