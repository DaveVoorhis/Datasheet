# datasheet

`org.reldb.datasheet:datasheet` is the core host server for **The Datasheet**—a Java / Vert.x application implementing the Uniform Cell Architecture.

See the [root README](../README.md) and [Architecture](../README.md#architecture) for full platform documentation.

## Responsibilities

- **HTTP, Streaming & MCP Server:** Exposes the Cell REST API (`/api/v1/*`), hosted endpoints (`/endpoints/*`), WebSocket/SSE live sync, standalone application player (`/apps/<appId>` or `/`), and MCP server (`/mcp`, `/mcp/sse`, `--mcp-stdio`).
- **Unified Virtual Grid Layer:** Aggregates relational SQL, Git repos, external REST APIs, linked `ds://` feeds, programmatic plugins, CSV/TXT/Excel files, Views, Forms, Applications, Summary Reports, and `cell:system` registries behind one `GridDataProvider` contract.
- **Lifecycle & Startup:** Boots via `Datasheet` with an optional native splash screen and early startup progress host (`EarlyStartupHttpHost`, `DesktopSplashController`).
- **Web Frontend:** Serves modular native ES-module assets for the Grid UI, Visual Form Designer, Report Designer, ERD Viewer, Code Workbench, and Form-Only Application Player.

## Key Packages (`src/main/java/org/reldb/datasheet`)

| Package(s) | Purpose |
| --- | --- |
| *(root)* | Entry point (`Datasheet`). |
| `server` | Server wiring (`CellEngineServer`), startup splash/progress (`EarlyStartupHttpHost`, `DesktopSplashController`, `StartupProgress`), browser launcher, session tracker, seeding, demo bootstrap, `VertxRuntimeDefaults`, and `EngineVersion`. |
| `api`, `api.routes` | Vert.x router facade (`CellRouter`), shared helpers (`RouterSupport`), binary CBOR/MessagePack codecs, and 18 `RouteModule` implementations. |
| `provider` | `DataProviderRegistry` and the 11 `GridDataProvider` implementations. |
| `catalog`, `migration`, `lookup`, `erd` | JDBC/HikariCP pooling, interactive SQL sessions, Liquibase schema migrations, column lookups, and ERD layout/export (`HTML`, `PDF`, `DOCX`, `DOC`, `SVG`). |
| `rest`, `programmatic`, `file`, `derived`, `git`, `resource` | External REST/OpenAPI, `DatasourcePlugin`, CSV/TXT/Excel file connectors, SQL/Graph/QBE Views, JGit repos, and `ds://` sharing/linking. |
| `form`, `app`, `report` | Grid-based Forms, master-detail subforms, endpoint-calling forms, deployable/standalone Applications, PWA support, and Summary Reports with 2D/3D charts and PDF/DOCX/DOC/HTML export. |
| `code`, `execution`, `type` | Canonical `code/` workspace, SDK bundling, file watching, local worker spawning, IDE launching, `HookRegistry`, `GuardedMutationService`, `GitArtifactService`, and custom Datasheet types. |
| `store`, `config`, `iam`, `peer`, `tx`, `stream`, `mcp`, `system`, `endpoint`, `util` | Workspace management, CLI/env config, offline JWT/RBAC, peer client, 2PC/XA transactions, `GridEventBus`, 50-tool MCP server, `cell:system` schemas, and hosted endpoint dispatch. |

## Frontend Assets

- `src/main/resources/webroot/` — Modular ES-module Grid UI (`app.js`, `app/*`), Forms runtime & designer (`forms-ui.js`, `forms/*`), shared utilities (`shared/*`), and Application Player (`app.html`, `app-runner.js`).
- `tools/codemirror-bundle/` — Build source for the bundled CodeMirror editor under `webroot/vendor/codemirror/`.

## Build, Test & Run

```bash
# Build shaded fat JAR (datasheet-<version>-all.jar)
mvn -pl datasheet -am package -DskipTests

# Run unit, integration, and Playwright tests
mvn -pl datasheet test

# Run locally (binds 127.0.0.1:8080 and opens the browser)
java -jar datasheet/target/datasheet-<version>-all.jar
```
