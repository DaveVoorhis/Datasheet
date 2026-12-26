# datasheet

`org.reldb.datasheet:datasheet` is the core host server for **The Datasheet**—a Java / Vert.x application implementing the Uniform Site Architecture.

See the [root README](../README.md) and [Architecture](../README.md#architecture) for full platform documentation.

## Responsibilities

- **Multi-Datasheet HTTP, Streaming & MCP Server:** Serves Site-level routes (`/api/v1/*`, `/mcp`, `/mcp/sse`, `--mcp-stdio`) alongside isolated datasheet-scoped surfaces (`/datasheets/<dsId>/api/v1/*`, `/datasheets/<dsId>/endpoints/*`, `/datasheets/<dsId>/ws/grid`, `/datasheets/<dsId>/stream/events`, `/datasheets/<dsId>/apps/<appId>`, and `/datasheets/<dsId>/mcp`). Multiple datasheets can be loaded and active concurrently.
- **Unified Virtual Grid Layer:** Aggregates relational SQL (tables, SQL views, and stored routines), Git repos, external REST APIs, linked `ds://` feeds, programmatic plugins, CSV/TXT/Excel files, derived Views, Updates, Forms, Applications, Summary Reports, and `site:system` registries behind one `GridDataProvider` contract.
- **Lifecycle & Startup:** Boots via `Datasheet` with an optional native splash screen and early startup progress host (`EarlyStartupHttpHost`, `DesktopSplashController`), plus offline CLI commands for IAM database migration and `.dsbackup.zip` backup/inspect/restore.
- **Web Frontend:** Serves modular native ES-module assets for the Grid UI, Editable ERD Viewer, SQL View/Procedure designers, Visual Form Designer, Structured & Banded Grid Report Designers, Code Workbench & Live Multi-Language Debugger, IAM Admin Console, and Form-Only Application Player.

## Key Packages (`src/main/java/org/reldb/datasheet`)

| Package(s) | Purpose |
| --- | --- |
| *(root)* | Entry point (`Datasheet`). |
| `server` | Server wiring (`SiteEngineServer`), startup splash/progress (`EarlyStartupHttpHost`, `DesktopSplashController`, `StartupProgress`), browser launcher, session tracker, seeding, demo bootstrap (`DemoBootstrapper`), `VertxRuntimeDefaults`, and `EngineVersion`. |
| `api`, `api.routes` | Vert.x router facade (`SiteRouter`), shared helpers (`RouterSupport`), binary CBOR/MessagePack codecs, and 23 `RouteModule` implementations. |
| `provider` | `DataProviderRegistry` and the 11 `GridDataProvider` implementations. |
| `catalog`, `migration`, `migrator`, `lookup`, `erd` | JDBC/HikariCP pooling (with managed SQLite and H2 file handling), interactive SQL sessions, `SqlObjectService` (SQL views and stored procedures/functions), Liquibase schema migrations, generalized datastore/table/view copy & migration (`DatabaseMigratorService`), column lookups, and Editable ERD layout/export (`HTML`, `PDF`, `DOCX`, `DOC`, `SVG`). |
| `rest`, `programmatic`, `file`, `derived`, `update`, `git`, `resource` | External REST/OpenAPI, `DatasourcePlugin`, CSV/TXT/Excel file connectors (including multi-table exports), SQL/Graph/QBE Views, reusable parameterized Updates (`INSERT`/`MERGE`/`DELETE`), JGit repos, and `ds://` sharing/linking. |
| `form`, `app`, `report` | Grid-based Forms, master-detail subforms, endpoint-calling forms, deployable/standalone Applications, PWA support, and Summary Reports (`STRUCTURED` & banded `GRID` layouts, `ReportCodeBehindService`, 22 2D/3D chart types, and PDF/DOCX/DOC/HTML export). |
| `code`, `debug`, `execution`, `type` | Canonical `code/` workspace, SDK bundling, file watching, local worker spawning, IDE launching, live multi-language debugging (Java JDI, Node.js V8 Inspector, Python `sys.settrace`), `HookRegistry`, `GuardedMutationService`, `GitArtifactService`, and custom Datasheet types. |
| `store`, `backup`, `config`, `iam`, `peer`, `tx`, `stream`, `mcp`, `system`, `endpoint`, `util` | Multi-datasheet runtime management (`DatasheetManager`, `DatasheetRuntime`), `.dsbackup.zip` backup/restore/transfer (including managed SQLite/H2 & external JDBC snapshots), CLI/env config, portable JDBC IAM (SQLite, H2, PostgreSQL, MySQL/MariaDB, SQL Server, Oracle) with OAuth 2.0/OIDC BFF, API tokens, offline JWT & granular RBAC, peer client, 2PC/XA transactions, `GridEventBus`, 61-tool MCP server (10 tool modules), `site:system` schemas, hosted endpoint dispatch (`PLUGIN`, `SQL`, `TABLE_RESOURCE`, `PROCEDURE`), and hierarchical group helpers (`GroupPathSupport`). |

## Frontend Assets

- `src/main/resources/webroot/` — Modular ES-module Grid UI (`app.js`, `app/*`), Forms runtime & designer (`forms-ui.js`, `forms/*`), shared utilities (`shared/*`, including dual-mode expression builders and update result renderers), and Application Player (`app.html`, `app-runner.js`).
- `tools/codemirror-bundle/` — Build source for the bundled CodeMirror editor under `webroot/vendor/codemirror/`.

## Build, Test & Run

```bash
# Build and install all modules, including the shaded fat JAR (datasheet-<version>-all.jar)
mvn clean install -DskipTests

# Run unit, integration, and Playwright tests
mvn -pl datasheet test

# Run locally (binds 127.0.0.1:8080 and opens the browser)
java -jar datasheet/target/datasheet-<version>-all.jar
```
