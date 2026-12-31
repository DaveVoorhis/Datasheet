# The Datasheet

**The Datasheet** is a local-first, governed **Site Engine** that mounts SQL databases, flat files, REST APIs, Git repositories, and remote `ds://` peers behind one transactional, hook-guarded **MCP server, REST API, and live operator grid**.

Three governing principles shape the **Uniform Site Architecture**:

1. **Governed Site Engine Core (Tier 1):** Every deployment—from local `--mcp-stdio` to a shared container—runs the exact same **Site Engine**, exposing uniform `ds://` URIs, hosted REST/OpenAPI endpoints, Liquibase migrations, 2PC/XA coordination, OIDC/OAuth 2.1 (RFC 9728) RBAC, scoped MCP tool profiles (`readonly` / `analyst` / `operator` / `admin`), persistent redacted `site:system/Mcp_Audit` logging, and hook-guarded dry-run / staged changeset approval (`site:system/Pending_Changes`).
2. **Operator Workbench (Tier 2):** Every mounted SQL database, file, REST API, linked `ds://` feed, programmatic source, and Git repository appears in one live virtual grid alongside interactive SQL sessions, Editable ERDs, Code Workbench & Debugger, `site:system` registries, and the **Pending** changeset review panel.
3. **Optional Presentation Pack (Tier 3):** Forms, master-detail subforms, visual QBE/Graph View builders, 2D/3D Summary Reports, and standalone Applications remain intact for existing workloads and can be disabled cleanly with `--core-only` (`DATASHEET_CORE_ONLY=true`) for headless deployments.

## 60-Second AI Governance Quickstart

```bash
# 1. Build all modules (skipping tests for fastest first launch; omit -DskipTests to run the full test suite)
mvn clean install -DskipTests

# 2A. Launch headless HTTP + Streamable HTTP MCP (/mcp) + Operator Grid UI (http://127.0.0.1:8080/)
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --noopen --no-splash --daemon
```

Or run headless HTTP + Grid review with Docker Compose (the multi-stage `deploy/Dockerfile` builds from source with JDK 25):

```bash
docker compose -f deploy/docker-compose.yml up --build
```

To include isolated Python and Node.js workers with `--profile workers`:

```bash
DATASHEET_PYTHON_WORKER_URL=http://worker-python:9091 \
DATASHEET_JS_WORKER_URL=http://worker-js:9092 \
  docker compose -f deploy/docker-compose.yml --profile workers up --build
```

Or launch directly over local **stdio MCP** (for Claude Desktop, Cursor, or IDE clients):

```bash
# 2B. Stdio JSON-RPC 2.0 MCP (logs go strictly to stderr; stdout carries pure JSON-RPC)
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --mcp-stdio --mcp-profile operator
```

`deploy/gitops-example/migrations/products/seed-changelog.xml` auto-creates and seeds `Inventory` (`SKU-1001`..`SKU-1003`) on cold launch, and every write to `products/Inventory` or `file:products-csv/products` passes through `deploy/gitops-example/code/java/src/main/java/example/StockGuardPlugin.java` (rejecting negative stock or `>20%` price jumps). Pass `dryRun: true` to preview hook verdicts without mutating data, pass `stage: true` (or set `mcpPolicy.requireApproval: true`) to queue writes for human approval in the **Pending** panel, and query `site:system/Mcp_Audit` for every invocation. See [docs/getting-started.md](docs/getting-started.md) for the full walkthrough.

To launch the full default demo workspace (including the optional Tier 3 presentation pack) locally instead:

```bash
java -jar datasheet/target/datasheet-<version>-all.jar
```

Run headless without opening a browser using `--noopen --daemon`. Set `DATASHEET_HOST=0.0.0.0` to accept remote connections, and enable `DATASHEET_AUTH_ENABLED=true` whenever exposing a Site beyond localhost.

## Documentation and Downloads

For pre-built releases, step-by-step tutorials, and setup guides, see **[docs/index.md](docs/index.md)** (published at **[thedatasheet.org](https://thedatasheet.org)**):

- **Download & Get Started:** [docs/getting-started.md](docs/getting-started.md) and [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest)
- **Local & Hosted Setup:** [docs/local-setup.md](docs/local-setup.md) and [docs/hosted-setup.md](docs/hosted-setup.md)
- **Code, Plugins & Hosted APIs:** [docs/logic-and-apis.md](docs/logic-and-apis.md)
- **CLI, Config, URIs & Shortcuts:** [docs/reference.md](docs/reference.md)
- **Optional Presentation Pack — Building an Application:** [docs/building-applications.md](docs/building-applications.md)

## Core Concepts

| Term | Meaning |
| --- | --- |
| **Datasheet** | A self-contained, portable workspace hosted by a Site, bundling its own datasources, Views, Updates, Forms, Summary Reports, Applications, Datasheet Code, hosted APIs, and shared resources. |
| **Site** | A running deployment of the platform—identical on an individual workstation or a shared server—with its own identity, security, APIs, and one or more hosted Datasheets. |
| **Site Engine** | The server software powering every Site, managing datasources, schema migrations, code execution, routing, security, transactions, and web, API, and MCP interfaces. |
| **Site API** | The uniform HTTP, streaming, and MCP surface exposed by every Site for data access, administration, hosted endpoints, and applications. |
| **Datasheet SDK** | The minimal contract library defining plugin interfaces, shared data models, addressing helpers, and the `SiteContext` membrane. |
| **Datasheet Code** | Version-controlled executable code within a Datasheet—such as validation hooks, dynamic lookups, custom data types, programmatic datasources, form and report code-behind, and hosted API handlers. |
| **`ds://` URI** | Location-transparent `ds://` addressing that uniquely identifies any Datasheet or resource hosted by a local or remote Site. |
| **Summary Report** | A structured analytical report over one or more datasources or Views, supporting grouped sections, summaries and subtotals, narrative text, charts, and multi-format export. |
| **Application** | A versioned, deployable end-user package built from a Datasheet's Forms and Summary Reports, presented as a focused application without exposing workbench or administration tools. |

Examples of `ds://` URIs (illustrated using resources from the built-in instructional demo datasheet):

- `ds://local-site/datasheets/default`
- `ds://local-site/datasheets/default/inventory/Inventory` and `ds://local-site/datasheets/default/inventory/sql`
- `ds://local-site/datasheets/default/inventory/erd`
- `ds://local-site/datasheets/default/prog:fx-rates/ExchangeRates` and `ds://local-site/datasheets/default/file:regional-sales/regional-sales`
- `ds://local-site/datasheets/default/fulfillment/procedures/CalculateFreightQuote`
- `ds://local-site/datasheets/default/views/low-stock-alerts` and `ds://local-site/datasheets/default/rest:inventory-api/Items`
- `ds://local-site/datasheets/default/forms/order-entry-master-detail`, `ds://local-site/datasheets/default/apps/operations-portal`, `ds://local-site/datasheets/default/reports/inventory-executive-summary`
- `ds://local-site/datasheets/default/applications/Applications`, `ds://local-site/datasheets/default/app:operations-portal/Forms`, `ds://local-site/datasheets/default/report:inventory-executive-summary/Charts`
- `ds://local-site/datasheets/default/types/EMAIL`, `ds://local-site/datasheets/default/resources/inventory-feed`, and `ds://local-site/datasheets/default/endpoints/quotes/SKU-1001?qty=4`

## Repository Layout

```text
Datasheet/
├── sdk/             # Plugin SPIs, DTOs, SemVer utilities, SiteContext, SiteUri, RestSiteContext
├── worker/          # Isolated JVM worker (ds-runtime-jvm + Dockerfile)
├── worker-python/   # Zero-dependency Python worker (ds-runtime-python + Dockerfile)
├── worker-js/       # Zero-dependency Node.js worker (ds-runtime-js + Dockerfile)
├── deploy/          # Multi-arch distribution builders, fetchJDKs.sh, release.sh, updateVersion.sh, native launchers
├── scripts/         # External backup, restore, and Site-to-Site migration scripts (Bash & PowerShell)
└── datasheet/       # Vert.x Site Engine, 11 GridDataProviders, Code Workbench, ERD, Forms/Apps/Reports, MCP & Web UI
```

### Module Guides

- [docs/index.md](docs/index.md) — User documentation ([thedatasheet.org](https://thedatasheet.org)) covering downloads, tutorials, and local/hosted setup guides.
- [datasheet/README.md](datasheet/README.md) — Core Vert.x Site Engine, packages, and web frontend.
- [sdk/README.md](sdk/README.md) — Plugin contract library, `SiteContext`, and SemVer helpers.
- [worker/README.md](worker/README.md) — Isolated JVM worker (`ds-runtime-jvm`).
- [worker-python/README.md](worker-python/README.md) — Python worker (`ds-runtime-python`).
- [worker-js/README.md](worker-js/README.md) — Node.js worker (`ds-runtime-js`).
- [deploy/README.md](deploy/README.md) — Multi-platform packaging, JDK fetching, release automation, and standalone app bundles.

See [Module Boundaries & Multi-Language Runtime Architecture](#module-boundaries--multi-language-runtime-architecture) for why the SDK, multi-language workers, and engine are separated.

## Prerequisites

- **Java JDK** (matching `<maven.compiler.release>` in [pom.xml](pom.xml))
- **Apache Maven**
- **Python** and **Node.js** *(optional)* — for running `ds-runtime-python` and `ds-runtime-js` locally (auto-spawned on loopback when available) or in integration tests.
- **Docker** *(optional)* — only required when running Datasheet Code workers in isolated containers.

## Build & Test

```bash
mvn test
mvn clean install
```

`mvn test` runs JVM unit and integration tests covering Liquibase migrations and FK lookups, file datasources, SQL/Graph/QBE View translation, Form/subform predicates, endpoint-calling forms, Application packaging and standalone guards, Summary Reports and 2D/3D exports, ERD layout and exports, the unified `code/` workspace and Git artifacts, multi-language Python/Node.js workers, offline IAM RBAC, 2PC/XA transactions, streaming codecs, and startup splash handling.

It also runs headless Chromium UI suites via **Playwright for Java**, including `WebUiPlaywrightTest`, `FileDatasourcePlaywrightTest`, `FormsIntegrationAndPlaywrightTest`, `EndpointFormsIntegrationAndPlaywrightTest`, `ApplicationsIntegrationAndPlaywrightTest`, `ReportsIntegrationAndPlaywrightTest`, `ErdIntegrationAndPlaywrightTest`, `CodeWorkbenchPlaywrightTest`, `PwaInstallabilityIntegrationAndPlaywrightTest`, `EarlyStartupSplashTest`, and `FrontendLifecycleTest`.

On a fresh machine where Playwright browsers are not yet cached, install headless Chromium once:

```bash
mvn -pl datasheet test-compile exec:java \
  -Dexec.classpathScope=test \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.args="install chromium"
```

To run only the main browser UI suite:

```bash
mvn -pl datasheet test -Dtest=WebUiPlaywrightTest
```

## Run Locally

Start a local Site Engine (auto-seeding the instructional demo datasheet when `--data-dir` is empty; pass `--no-bootstrap` to start clean):

```bash
java -jar datasheet/target/datasheet-<version>-all.jar
```

By default, `Datasheet`:

- Shows a native splash screen and early startup progress page (`EarlyStartupHttpHost`, disabled via `--no-splash` or `DATASHEET_SPLASH=false`).
- Opens **http://localhost:8080/** (or the configured host/port) in your default browser once listening (disable via `--noopen` or `DATASHEET_OPEN_BROWSER=false`).
- Shuts down automatically once the frontend closes (keep running headless via `--daemon` or `DATASHEET_DAEMON=true`).
- Supports `--seed-dir <path>` to populate an empty `--data-dir` on first launch and `--version` / `-V` to print Engine and SDK semantic versions and exit.

For building standalone distributable archives and packaged applications (custom JREs and native launchers for Linux, macOS, and Windows), see [deploy/README.md](deploy/README.md).

### Seeded Demo Workspace

> **Demonstration Only — Not a Core Product:** The Datasheet is a **general-purpose platform**, not an inventory, finance, or fulfillment system. An inventory and finance system is simply one example of what The Datasheet can be used to build. When `--data-dir` is empty, the Site Engine seeds the `default` demo datasheet below purely for **instructional purposes**—to demonstrate what The Datasheet can do and help users understand how to use it. Create a blank Datasheet in the sidebar for your own domain, or disable demo seeding with `--no-bootstrap` (or `DATASHEET_BOOTSTRAP_DEMO=false`).

| Area | Seeded Examples |
| --- | --- |
| **SQL Databases (3)** | `inventory` (`Inventory`, `Locations`, `Suppliers`, `StockLevels`, `Orders`, `OrderItems`), `finance` (`CostCenters`, `Budgets`, `Invoices`), and managed embedded H2 `fulfillment` (`Carriers` with self-referential FK, `Shipments` with auto-UUID PK, SQL views `ActiveShipments` & `CarrierCostSummary`, and H2 stored routines `CalculateFreightQuote` & `GetShipmentsByRegion`). |
| **File Datasources (3)** | `file:regional-sales` (CSV, RW), `file:dispatch-checklist` (TXT line mode), and `file:supplier-catalog` (XLSX with formulas and per-tab `SheetOffset`). |
| **REST & `ds://` Sharing** | `rest:inventory-api`, `rest:site-directory`, two exposed `ds://` feeds, and linked `ds:shared-finance` and `ds:shared-notes`. |
| **Programmatic & Types** | `prog:fx-rates` (RO USD), `prog:fx-rates-eur` (RO EUR), `prog:work-notes` (RW), shareable custom types `EMAIL` and `CURRENCY`, and static/table lookups. |
| **Derived Views (6)** | `low-stock-alerts` (SQL), `orders-pipeline` (Graph), `budget-utilization-qbe` (QBE), `inventory-eur-rates` (cross-source SQL + Programmatic), `inventory-stock-search` (parametric live SQL), and `regional-sales-performance` (cross-source CSV + SQL, live), organized in hierarchical groups. |
| **Updates (4)** | `log-low-stock-work-notes` (INSERT), `sync-inventory-from-search` (MERGE), `delete-orders-from-pipeline` (DELETE), and `log-delayed-shipments-work-notes` (INSERT from SQL view `ActiveShipments`). |
| **Forms (13)** | `order-entry-master-detail`, `order-predicate-review`, `cost-center-budgets`, `inventory-manager-cb`, `stock-search-view-form`, `work-notes-form`, `quick-quote-calculator`, `stock-update-console`, `shipment-dispatch-form`, plus reusable subforms (`orderitems-subform`, `location-detail-subform`, `invoices-subform`, `budget-lines-subform`), organized in hierarchical groups. |
| **Applications (6)** | `operations-portal`, `finance-console`, read-only `warehouse-kiosk`, hidden-nav `quote-calculator`, programmatic `work-notes-desk`, and H2-backed `fulfillment-hub`. |
| **Summary Reports (9)** | `inventory-executive-summary`, `finance-budget-analysis`, `stock-3d-analytics`, `warehouse-stock-heatmap`, `orders-fulfillment-trends`, `fx-currency-exposure`, `pricing-distribution-stats`, `system-governance-catalog`, and banded `GRID`-mode `fulfillment-dispatch-sheet` (`FulfillmentReportCodeBehindPlugin` + chart), covering all 22 2D/3D chart types. |
| **Code, Hooks & APIs** | `git:code` (10 Java/Python/JS plugins including `PriceGuardPlugin`, `FulfillmentReportCodeBehindPlugin`, `promo_guard.py`, `sku-badge.js`, unit tests, and `endpoints.json`), `git:ops-policies`, and 9 hosted REST endpoints (including `PROCEDURE` route `GET /fulfillment/freight-quote`). |

## Key Capabilities

### Workbench & Grid UI

- **Modular ES Frontend & Themes:** Native browser ES modules under `webroot/app/*`, `webroot/forms/*`, and `webroot/shared/*` with **Auto / Light / Dark** switching (`localStorage["datasheet.theme"]`, OS preference tracking, cross-tab sync, and automatic Plotly chart re-theming).
- **`ds://` Location Bar & Sidebar:** Navigate directly to any `ds://` resource with autocomplete, **Back** / **Forward** / **Home** history buttons, and **Copy**. Collapsible, drag/keyboard-resizable sidebar sections organize **Datasources**, **Forms**, **Reports**, **Applications**, **APIs & Sharing**, and **Code**.
- **Inline Workspace Panels & Confirmations:** Definition editors, SQL sessions, the Code Workbench, Live Code Debugger, Editable ERD, Visual Form Designer, 6-tab Report Designer, and Application panels render inline inside the workspace rather than blocking modals. Permanent/destructive actions always ask for confirmation.
- **Hierarchical Groups:** Organize Views, Updates, Forms, Summary Reports, and Applications into nested folder groups (e.g., `Procurement/Orders`, `Logistics/Fulfillment`). Moving a live Form or Report into a group automatically repackages its `code/` plugin file, tests, and imports.
- **Spreadsheet Editing & Navigation:** Inline editing, inline **+ Add Row** (with one-click UUID v4 **Gen** buttons), foreign-key/lookup dropdowns, popup text editor (`F2` / `Alt+Enter` on string cells), multi-column sorting (`Shift+Click` + **Arrange sorted**), drag-and-drop column reordering (including SQL session result grids), global `/` search, per-column filter expressions (`!exclude`, `=null`/`!null`, comparisons, `min..max`), sticky gutter/headers, column resizing, live `Sum`/`Avg` stats, and cursor **Pages** vs. **Infinite** scroll.
- **Engine & SDK SemVer Badge:** The sidebar header shows the running Engine version (with SDK compatibility tooltip) from `/api/v1/site/info` or public `GET /api/v1/version`.

### Datasources & Views

- **Datasheet Workspaces:** Switch, create (blank or cloned), rename, mount external directories, export (secret-redacted), import, delete, create/verify/restore full **`.dsbackup.zip`** backups (including SQLite `VACUUM INTO`, managed embedded H2 `BACKUP TO`, external JDBC snapshots, files, and `code/` Git history), or **copy/migrate** whole datasheets between Sites (Push/Pull, `COPY`/`MIGRATE`). Automated Bash/PowerShell scripts live in [`scripts/`](scripts/README.md).
- **Datastore, Table & View Migration (`DatabaseMigratorService`):** Plan and execute migrations across five target kinds (`SQL_TABLE`, `NEW_SQL_DATABASE`, `FILE_DATASOURCE`, `SQL_VIEW`, `DATASHEET_VIEW`), including bidirectional Datasheet View ↔ SQL View conversion (`/views/:id/migrate-to-sql-view`, `/datasources/:id/views/:view/migrate-to-datasheet-view`).
- **External REST Datasources (`rest:<id>`):** Mount JSON REST APIs manually or by importing OpenAPI JSON/YAML specs, with parameterized query filters, JSON cell editing, RPC actions, and hook guards.
- **Programmatic Datasources (`prog:<id>`):** Bind JVM (built-in or Git commit-pinned), Python, or Node.js `DatasourcePlugin` implementations in read-only or update-able mode, with optional `QUERY` execution, Views, and `ds://` sharing.
- **File Datasources (`file:<id>`):** Browse, upload, or create `.csv` (custom delimiter/charset/BOM/type inference), `.txt` (1:1 line rows plus full **Text Editor** with regex Find/Replace, Go to Line, and line transforms), and `.xls`/`.xlsx` files (formula evaluation, style preservation, `WORKBOOK`/`SINGLE`/`SPLIT` modes, and global or per-tab `startRow`/`startColumn`/`hasHeader` offsets).
- **Views (`ds://<site-id>/datasheets/<dsId>/views/<name>`):** Single-source or cross-source SQLite Views authored interchangeably in **SQL**, visual **Relational Graph** (with Tutorial D readout and node previews), or **QBE**, warning before lossy mode switches. Supports typed `:paramName` parameters (`#view-params-modal`, inline parameter bar, `ds://...?param=value`, `POST /datasheets/:dsId/api/v1/views/:id/invoke`), live evaluation, and editable materializations.
- **Updates (`ds://<site-id>/datasheets/<dsId>/updates/<id>`):** Declarative `INSERT`, `UPDATE`, `MERGE`, and `DELETE` data pipelines from any table or View into a writable target with dry-run diff previews and execution (`/datasheets/:dsId/api/v1/updates/*`).
- **Share & Link `ds://` Resources:** Expose any local datasource as `ds://<site-id>/datasheets/<dsId>/resources/<name>` and link local or remote feeds as `ds:<id>`.
- **Datasource Renaming & `410 Gone` Advisories:** Rename `SQL`, `REST`, `DS`, `PROGRAMMATIC`, `FILE`, `VIEW`, or `GIT` datasources atomically across Views, Forms, Reports, shared resources, hooks, lookups, endpoints, and migration folders. Stale references to old IDs return HTTP `410 Gone` (`DATASOURCE_RENAMED`) naming the replacement.

### Schemas, Types, ERDs & Interactive SQL

- **SQL Databases, Views, Procedures & Liquibase Migrations:** Connect SQLite, H2 (embedded managed or external), PostgreSQL, MySQL, MariaDB, Oracle, Sybase, or SQL Server (including read-only mode and `${DB_URL}`/`${DB_USERNAME}`/`${DB_PASSWORD}`/`${<DATASOURCE_ID>_*}` env placeholders). Automatic or selective table inclusion, dropdown-based single/composite/self-referential FK builders, Liquibase `DATABASECHANGELOG` history, pre-drop data archival on revert, reversion pruning, changelog export, and deployment. Create, replace, and drop physical **SQL Views** and **Stored Procedures / Functions** via Liquibase (`SqlObjectService`, excluding stored procedures on SQLite) and execute routines directly over REST, MCP, or hosted `PROCEDURE` endpoints.
- **Column Lookups & Custom Types:** Attach `STATIC`, `TABLE`, or `CODE` lookups (taking precedence over automatic `FOREIGN_KEY` lookups). Built-in `UUID` validates case-insensitively, normalizes to lowercase, and supports auto-generated UUID v4 primary keys; register declarative or programmatic `DatasheetTypePlugin` types (JVM, Python, Node.js, or Git commits) and share/link them via `ds://<site-id>/datasheets/<dsId>/types/<name>`.
- **Editable Entity-Relationship Diagrams (`ds://<site-id>/datasheets/<dsId>/<db>/erd`):** Inspect and edit per-database schemas inline with **Detailed** and **Overview** modes, draggable table layout, Light/Dark themes, and export to **HTML**, **PDF**, **DOCX**, **DOC**, or **SVG** via `/datasheets/:dsId/api/v1/datasources/:id/erd/export`. When `!readOnly` and IAM grants `ALTER`, supports **+ Table**, **+ Child Table**, **+ Column**, **+ FK** (existing/composite or new column with DDL preview), **Connect FK** (`C` shortcut or hover `+` handle), **Drop FK**, and a migrations-only drawer.
- **Interactive SQL Sessions (`ds://<site-id>/datasheets/<dsId>/<db>/sql`):** Open stateful non-pooled JDBC sessions to run ad-hoc queries, DDL/DML, or multi-statement scripts (`Cmd/Ctrl+Enter`) with statement result tabs, sortable/filterable/reorderable grids, CSV export, history, temp tables, and explicit `Commit`/`Rollback`.

### Forms, Applications & Summary Reports

- **Grid-Based Forms (`ds://<site-id>/datasheets/<dsId>/forms/<name>`):** Design spreadsheet-grid layouts (23 widget types, merged cells, formulas, conditional rules, multi-line popup editor) backed by `forms` and `form:<id>` virtual datasources. Supports:
  - *Master-Detail Subforms:* `FOREIGN_KEY`, `FIELD_MAPPING`, and zero-eval `PREDICATE` (`$parent.<attr>`, `PARENT('attr')`) filtering with live parent refresh and **Test Restriction**.
  - *Multi-Language Code-Behind:* Attach Java, Python, or Node.js `FormCodeBehindPlugin` handlers (`form_Open`, `form_Current`, `form_BeforeInsert`, `form_BeforeUpdate`, `<field>_Change`, `<widget>_Click`) with scaffolding and dynamic widget patches.
  - *Parametric View Write Targets:* Bind forms to parameterized Views with inline parameter inputs, auto-detected writable base tables, and guarded record saves/deletes.
  - *Field-Level Lookups:* Inherit datasource/FK lookups or override per field (`AUTO`, `NONE`, `STATIC`, `TABLE`, `CODE`).
  - *Endpoint-Calling Forms:* Generate callable forms from hosted `/datasheets/:dsId/endpoints/*` routes or external REST operations (`POST /datasheets/:dsId/api/v1/forms/generate-endpoint`, MCP `manage_form` `generate_from_endpoint`) wired to `CALL_ENDPOINT` actions.
- **Standalone & Deployable Applications (`ds://<site-id>/datasheets/<dsId>/apps/<app-id>`):** Package `homeFormId`, navigable `formIds`/`reportIds`, SemVer releases, and uploaded or auto-generated SVG/PNG/ICO icons. Served by the stripped **Application Player** (`app.html` + `app-runner.js`) at `/datasheets/:dsId/apps/<appId>` or `/` in `--app` standalone mode (with HTTP `403 STANDALONE_APP_MODE` blocking workbench/design/MCP routes), installable as **Progressive Web Apps** (manifests, rasterized `any`/`maskable` PNG icons, and scoped Service Workers), and exportable as `.dsapp.zip` bundles, runnable standalone ZIPs, remote pushes, or native installers (`deploy/buildProduct.sh --app-bundle`). Exposed as `applications` and `app:<id>` system datasources.
- **Summary Reports (`ds://<site-id>/datasheets/<dsId>/reports/<id>`):** Build classic multi-band or **banded `GRID`-mode** reports (`ReportDefinitionMode.GRID`) with token headers/footers, computed columns, interactive expression builders, multi-level breakpoints and subtotals, KPI summary bars, Markdown narratives, secondary dataset tables, multi-language **`ReportCodeBehindPlugin`** hooks, and **22 chart types** (16 2D via JFreeChart + 6 3D via perspective Java2D, plus interactive offline Plotly.js in previews/HTML). Export to **PDF**, **DOCX**, **DOC**, interactive/standalone **HTML**, or **JSON**, and query/edit definitions via `reports` and `report:<id>` system datasources.

### Code Workspace, Runtimes & Hosted APIs

- **Unified `code/` Workspace, Workbench & Live Multi-Language Debugger:** All executable Datasheet Code (`java/`, `python/`, `js/`, tests, and `endpoints.json`) lives in one canonical IDE-buildable `code/` Git repository (`git:code`) with offline-materialized `.sdk/` assets, `LIVE` file watching and hot-reload, conflict-safe CRUD, two-gear Java builds (fast SDK-only `javac` + Maven/IDE deps), scaffolding, deliberate Git commits, loopback-only **Open in IDE**, and a built-in **Live Multi-Language Code Debugger** supporting breakpoints, stepping, watches, and expression evaluation across **Java (JDWP)**, **Python (`sys.settrace`)**, and **Node.js (`node:inspector`)**.
- **Multi-Language Runtimes & Local Workers:** Run Java (`jvm-inprocess` or `jvm-container`), Python, and Node.js plugins pinned to Git commits (`<repo>@<commitHash>`). Local Python and Node.js workers launch automatically on loopback when installed (`DATASHEET_LOCAL_WORKERS=true`) and no external worker pool is configured.
- **Hosted REST Endpoints & Try Endpoint:** Manage `PLUGIN`, `SQL`, `TABLE_RESOURCE`, and `PROCEDURE` routes under `/datasheets/:dsId/endpoints/*` (hot-reloaded from `endpoints.json`), generate live **OpenAPI** specs at `/datasheets/:dsId/api/v1/endpoints/openapi.json`, test endpoints or generate callable forms from **Try Endpoint**, and inspect internal registries via `site:system` (`Endpoints`, `Hooks`, `Plugins`, `Types`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, `Transactions`, `Mcp_Audit`, `Pending_Changes`).

### Realtime Sync, Security & Transactions

- **Live Streaming & Heartbeat:** Changes push per-datasheet over WebSocket `/datasheets/:dsId/ws/grid` (with SSE `/datasheets/:dsId/stream/events` fallback) alongside a lightweight `ping`/`PONG` and `204` `GET /api/v1/heartbeat` monitor that preserves unsaved edits during disconnects.
- **Binary Wire Protocols:** Data, query, and endpoint routes negotiate JSON, **CBOR** (`application/cbor`), and **MessagePack** (`application/msgpack`) via `Content-Type`, `Accept`, or `?format=cbor|msgpack`.
- **Portable IAM, OIDC / OAuth 2.0, JWT & Granular RBAC:** When `DATASHEET_AUTH_ENABLED=true`, requests are authenticated via Site sessions (local users or OIDC/OAuth 2.0 providers) or verified Bearer JWTs (`HS*`, `RS*`, `ES*` via shared secret, PEM, or offline JWKS) and evaluated against granular RBAC policies stored in portable Site-level `iam.db` (or an external IAM database). Export/import IAM separately from `.dsbackup.zip` via `/api/v1/iam/export`, `/api/v1/iam/import`, and `--migrate-iam-db`.
- **Distributed 2PC / XA:** Coordinate multi-branch transactions (`X-Datasheet-Tx`) across local `XADataSource` / JDBC connections and remote peer Sites with automatic Phase 1 abort rollback, a durable CRC32-verified Write-Ahead Recovery Log (`<dataDir>/tx-wal/2pc-wal.log`), automatic startup and periodic in-doubt recovery (`XAResource.recover()` replay and presumed abort across coordinator and participant crashes), and WAL inspection/recovery/compaction endpoints (`/api/v1/transactions/wal`, `/api/v1/transactions/recover`, `/api/v1/transactions/wal/compact`).

## Example `curl` Commands

The examples below target the seeded `default` demo datasheet (an example inventory, finance, and fulfillment workspace provided for instruction):

```bash
# Site version, identity, default/loaded datasheets, and datasheet-scoped info
curl http://localhost:8080/api/v1/version
curl http://localhost:8080/api/v1/site/info
curl http://localhost:8080/api/v1/datasheets
curl http://localhost:8080/datasheets/default/api/v1/info

# Unified table schema and hook-guarded mutation (>20% price hike rejected with HTTP 422)
curl http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/schema
curl -i -X PATCH http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1 \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

# Binary CBOR / MessagePack encoding
curl -s "http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?format=cbor" --output rows.cbor
curl -s -H "Accept: application/msgpack" http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows --output rows.mpk

# Hosted REST endpoints (PLUGIN, SQL, TABLE_RESOURCE) and OpenAPI spec
curl "http://localhost:8080/datasheets/default/endpoints/quotes/SKU-1001?qty=4&discount=0.10"
curl -i -X PATCH http://localhost:8080/datasheets/default/endpoints/quotes/SKU-1001/price \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'
curl "http://localhost:8080/datasheets/default/endpoints/inventory/low-stock?threshold=50"
curl http://localhost:8080/datasheets/default/endpoints/inventory/items
curl http://localhost:8080/datasheets/default/api/v1/endpoints/openapi.json

# Code workspace, Git commits, and commit-pinned artifact builds
curl http://localhost:8080/datasheets/default/api/v1/code/workspace
curl http://localhost:8080/datasheets/default/api/v1/logic/repos/code/commits
curl -X POST http://localhost:8080/datasheets/default/api/v1/logic/artifacts/build \
  -H "Content-Type: application/json" \
  -d '{"gitRepo": "code", "commitHash": "HEAD", "runtime": "jvm-inprocess", "loadWorkers": true}'

# Database ERD model and export (html, pdf, docx, doc, svg)
curl http://localhost:8080/datasheets/default/api/v1/datasources/inventory/erd
curl -s "http://localhost:8080/datasheets/default/api/v1/datasources/inventory/erd/export?format=svg&mode=detailed" --output inventory-erd.svg

# Live SSE events (per-datasheet) and lightweight 204 heartbeat
curl -N "http://localhost:8080/datasheets/default/stream/events"
curl -i http://localhost:8080/api/v1/heartbeat

# Interactive SQL session
SID=$(curl -s -X POST http://localhost:8080/datasheets/default/api/v1/datasources/inventory/sql-sessions -H "Content-Type: application/json" -d '{}' | jq -r .sessionId)
curl -X POST "http://localhost:8080/datasheets/default/api/v1/datasources/inventory/sql-sessions/$SID/execute" \
  -H "Content-Type: application/json" \
  -d '{"sql": "SELECT sku, name, price FROM Inventory ORDER BY price DESC"}'

# Distributed 2PC across local XA/JDBC branches & peer Sites
TX_ID=$(curl -s -X POST http://localhost:8080/api/v1/transactions -H "Content-Type: application/json" -d '{}' | jq -r .txId)
curl -X POST "http://localhost:8080/api/v1/transactions/$TX_ID/enlist" -H "Content-Type: application/json" -d '{"participantUri": "ds://peer-site"}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows \
  -H "Content-Type: application/json" -H "X-Datasheet-Tx: $TX_ID" \
  -d '{"sku":"SKU-2PC","name":"Distributed Item","category":"Hardware","price":50,"stock":10,"status":"Active"}'
curl -X POST "http://localhost:8080/api/v1/transactions/$TX_ID/prepare" -H "Content-Type: application/json" -d '{}'
curl -X POST "http://localhost:8080/api/v1/transactions/$TX_ID/commit" -H "Content-Type: application/json" -d '{}'

# External REST, programmatic, and file datasources
curl -X POST http://localhost:8080/datasheets/default/api/v1/rest \
  -H "Content-Type: application/json" \
  -d '{"id":"jsonplaceholder","baseUrl":"https://jsonplaceholder.typicode.com","resources":[{"name":"Posts","listPath":"/posts","itemPath":"/posts/{id}","primaryKeyField":"id"}]}'
curl "http://localhost:8080/datasheets/default/api/v1/rest/jsonplaceholder/resources/Posts/rows?limit=5"
curl http://localhost:8080/datasheets/default/api/v1/programmatic/fx-rates/tables/ExchangeRates/rows
curl -X POST http://localhost:8080/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows \
  -H "Content-Type: application/json" \
  -d '{"title": "Inspect FK orders", "owner": "alice", "priority": "HIGH", "completed": false}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/files \
  -H "Content-Type: application/json" \
  -d '{"id": "notes-txt", "filePath": "files/notes.txt", "createIfMissing": true}'
curl http://localhost:8080/datasheets/default/api/v1/files/notes-txt/tables/notes/rows

# Rename a datasource (SQL, REST, DS, PROGRAMMATIC, FILE, VIEW, or GIT) and inspect recorded renames
curl -X POST http://localhost:8080/datasheets/default/api/v1/datasources/inventory/rename \
  -H "Content-Type: application/json" \
  -d '{"newId": "inventory-db"}'
curl http://localhost:8080/datasheets/default/api/v1/datasources/renames

# Expose a ds:// resource and inspect site:system tables
curl -X POST http://localhost:8080/datasheets/default/api/v1/resources \
  -H "Content-Type: application/json" \
  -d '{"datasourceId": "inventory-db", "resourceName": "inventory-feed", "includedTables": ["Inventory"]}'
curl http://localhost:8080/datasheets/default/api/v1/system/tables

# Parameterized View
curl -X POST http://localhost:8080/datasheets/default/api/v1/views \
  -H "Content-Type: application/json" \
  -d '{"id":"stock-by-category","kind":"SQL_QUERY","sourceDatasourceId":"inventory-db","sql":"SELECT sku, name, stock FROM Inventory WHERE category = :category AND stock <= :max_stock","parameters":[{"name":"category","type":"STRING","required":true},{"name":"max_stock","type":"INTEGER","required":true,"defaultValue":"100"}]}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/views/stock-by-category/invoke \
  -H "Content-Type: application/json" \
  -d '{"paramValues": {"category": "Hardware", "max_stock": 50}}'

# SQL views, stored procedures, hosted PROCEDURE endpoint, Updates preview, and migration planning
curl http://localhost:8080/datasheets/default/api/v1/datasources/fulfillment/tables/ActiveShipments/rows
curl -X POST http://localhost:8080/datasheets/default/api/v1/datasources/fulfillment/procedures/CalculateFreightQuote/execute \
  -H "Content-Type: application/json" \
  -d '{"positionalParams": ["EXPRESS", 12.5, true]}'
curl "http://localhost:8080/datasheets/default/endpoints/fulfillment/freight-quote?P1=EXPRESS&P2=12.5&P3=true"
curl -X POST http://localhost:8080/datasheets/default/api/v1/updates/log-delayed-shipments-work-notes/preview \
  -H "Content-Type: application/json" -d '{}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/migrator/plan \
  -H "Content-Type: application/json" \
  -d '{"targetKind":"SQL_VIEW","sourceDatasourceId":"views","sourceTableName":"low-stock-alerts","targetDatasourceId":"inventory","targetName":"LowStockAlertsView"}'

# Forms: View-backed, endpoint-calling, code-behind events, and subform queries
curl -X POST http://localhost:8080/datasheets/default/api/v1/forms/generate \
  -H "Content-Type: application/json" \
  -d '{"id": "stock-form", "datasourceId": "views", "tableName": "stock-by-category", "save": true}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/forms/generate-endpoint \
  -H "Content-Type: application/json" \
  -d '{"id": "quote-caller", "endpointId": "ep-get-quote", "save": true}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/forms/stock-form/events \
  -H "Content-Type: application/json" \
  -d '{"eventType": "WIDGET_CLICK", "widgetId": "btnApplyDiscount", "values": {"price": 100.0}}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/forms/subforms/query \
  -H "Content-Type: application/json" \
  -d '{"parentDatasourceId":"inventory-db","parentTableName":"Orders","subform":{"formId":"orderitems-subform","linkMode":"PREDICATE","predicate":"order_id == $parent.id && quantity >= 25"},"parentValues":{"id":1}}'

# Applications: create, icon generation, release, bundle export, and deploy
curl -X POST http://localhost:8080/datasheets/default/api/v1/applications \
  -H "Content-Type: application/json" \
  -d '{"id":"floor-kiosk","name":"Floor Kiosk","homeFormId":"inventory-manager-cb","formIds":["inventory-manager-cb","quick-quote-calculator"],"versionBumpMode":"patch","showNavigation":true,"readOnly":false}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/applications/floor-kiosk/icon/generate \
  -H "Content-Type: application/json" \
  -d '{"style": "badge", "symbol": "boxes", "shape": "rounded"}'
curl -X POST http://localhost:8080/datasheets/default/api/v1/applications/floor-kiosk/release \
  -H "Content-Type: application/json" \
  -d '{"bump": "auto", "notes": "Initial kiosk release"}'
curl -s "http://localhost:8080/datasheets/default/api/v1/applications/operations-portal/package/bundle?bump=none" --output operations-portal.dsapp.zip
curl -X POST "http://localhost:8080/datasheets/default/api/v1/applications/deploy?mode=MERGE_ACTIVE" \
  -H "Content-Type: application/zip" --data-binary @operations-portal.dsapp.zip

# Summary Reports: export PDF, DOCX, DOC, HTML, PNG chart, or query virtual tables
curl -s "http://localhost:8080/datasheets/default/api/v1/reports/inventory-executive-summary/render?format=pdf" --output inventory-summary.pdf
curl -s "http://localhost:8080/datasheets/default/api/v1/reports/finance-budget-analysis/render?format=docx" --output finance-budget.docx
curl -s "http://localhost:8080/datasheets/default/api/v1/reports/stock-3d-analytics/render?format=html&embedPlotlyScript=true" --output stock-3d.html
curl -s "http://localhost:8080/datasheets/default/api/v1/reports/stock-3d-analytics/charts/stock-scatter3d.png?dark=true" --output scatter3d.png
curl http://localhost:8080/datasheets/default/api/v1/reports/tables/Reports/rows
```

## MCP Server (AI Integration)

Every Site Engine includes a built-in **Model Context Protocol (MCP)** server enforcing IAM RBAC (HTTP `401` or JSON-RPC `-32003` when denied) and `GuardedMutationService` plugin hooks.

### Transports & Endpoints

- **Streamable HTTP:** `POST http://localhost:8080/mcp` (plus `GET /mcp` SSE stream and `DELETE /mcp` session termination via `Mcp-Session-Id`).
- **Legacy HTTP+SSE:** `GET http://localhost:8080/mcp/sse` and `POST http://localhost:8080/mcp/messages?sessionId=...`.
- **Local Stdio (`--mcp-stdio`):** Runs JSON-RPC 2.0 over `stdin`/`stdout` with logs routed strictly to `stderr`:

```bash
java -jar datasheet/target/datasheet-<version>-all.jar --mcp-stdio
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
        "/absolute/path/to/datasheet/target/datasheet-<version>-all.jar",
        "--mcp-stdio"
      ],
      "env": {
        "DATASHEET_DATA_DIR": "/absolute/path/to/.datasheet-data"
      }
    }
  }
}
```

**Streamable HTTP (when the Site Engine server is already running):**

```json
{
  "mcpServers": {
    "datasheet": {
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

### Governance, Profiles, Audit & OAuth 2.1 Discovery

- **MCP Tool Profiles & Policy:** Tools are filtered at both `tools/list` and `tools/call` across four profiles (full / `--core-only` counts): **`readonly`** (11/10), **`analyst`** (18/17), **`operator`** (27/26), and **`admin`** (63/62). Configure the Site ceiling via `--mcp-profile` / `DATASHEET_MCP_PROFILE`, `--mcp-tools-allow` / `DATASHEET_MCP_TOOLS_ALLOW`, and `--mcp-tools-deny` / `DATASHEET_MCP_TOOLS_DENY`, and narrow per Datasheet via `mcpPolicy` (`profile`, `allowTools`, `denyTools`, `requireApproval`, `requireApprovalRoles`) in `manifest.json`. Manifest policies are strictly monotonic (they can never widen the Site ceiling or bypass IAM/RBAC or action/argument guards). Unauthenticated `--mcp-stdio` defaults to `operator`; `--core-only` hides and rejects (`-32003 CORE_ONLY_MODE`) Tier 3 tools, virtual datasources, and `ds://` resources.
- **Dry-Run & Staged Changesets (`dryRun` / `stage`):** Strict boolean `dryRun: true` on `insert_row`, `update_row`, `delete_row`, and `execute_update` validates RBAC, types, preconditions, and `SitePlugin` hooks under a read-only `SiteContext` (`X-Datasheet-Dry-Run: true` callback protection) without mutating live data. `stage: true` (or `mcpPolicy.requireApproval: true` / `requireApprovalRoles`) queues validated writes in `site:system/Pending_Changes` for human review in the Operator Workbench **Pending** panel (ETag checks return HTTP `409 CONFLICT` on concurrent edits).
- **Persistent Redacted Audit (`site:system/Mcp_Audit`):** Every MCP tool call and failed `resources/read` call is recorded immediately with redacted arguments (`McpAuditRedactor`), including `principal`, `client_name`, `transport`, `arguments_redacted`, `hook_status`, `outcome`, and `duration_ms`. When auth is enabled, non-admins require explicit `TABLE:site:system:Mcp_Audit:read` and see only records scoped to the active Datasheet.
- **OAuth 2.1 Discovery (RFC 9728):** When `DATASHEET_AUTH_ENABLED=true`, unauthenticated requests to `/mcp` or `/datasheets/:dsId/mcp` return HTTP `401` with `WWW-Authenticate: Bearer resource_metadata="<url>"` pointing at `/.well-known/oauth-protected-resource`, `/.well-known/oauth-protected-resource/mcp`, or `/.well-known/oauth-protected-resource/datasheets/:dsId/mcp`.

### Exposed Capabilities

- **63 MCP Tools (across 10 tool modules):**
  - *Datasheet Workspaces, Backups & Site Info (9):* `list_datasheets`, `create_datasheet`, `mount_datasheet`, `switch_datasheet`, `get_site_info`, `list_datasources`, `backup_datasheet`, `restore_datasheet`, `transfer_datasheet`
  - *Datasource Administration (9):* `create_sqlite_datasource`, `register_sql_datasource`, `register_rest_datasource`, `register_programmatic_datasource`, `register_file_datasource`, `import_openapi_datasource`, `edit_datasource`, `rename_datasource`, `unregister_datasource`
  - *Derived Views (5):* `create_derived_datasource`, `update_derived_datasource`, `translate_derived_definition`, `refresh_derived_datasource`, `delete_derived_datasource`
  - *Updates (5):* `list_updates`, `create_update`, `update_update`, `execute_update`, `delete_update`
  - *Schema, SQL Views, Stored Procedures, Migrations & Lookups (11):* `list_tables`, `get_table_schema`, `create_table`, `add_column`, `manage_table_schema`, `manage_schema_migrations`, `manage_column_lookup`, `manage_datasheet_types`, `migrate_database_or_table`, `manage_sql_views`, `manage_stored_procedures`
  - *Hook-Guarded Data, Staged Changesets & Queries (9):* `list_rows`, `get_row`, `insert_row`, `update_row`, `delete_row`, `list_pending_changes`, `get_pending_change`, `query_sql`, `invoke_rest_action`
  - *Sharing & Hosted Endpoints (6):* `expose_resource`, `discover_peer_resources`, `link_ds_resource`, `list_endpoints`, `manage_endpoint`, `invoke_endpoint`
  - *Code Workspace, Hooks, Git & 2PC (6):* `manage_code_workspace`, `manage_plugin_hook`, `git_file`, `build_git_artifact`, `manage_workers`, `manage_transactions`
  - *Forms (1):* `manage_form` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `generate_from_table`, `generate_from_endpoint`, `related_tables`, `query_subform`, `suggest_write_targets`, `list_code_behind_plugins`, `invoke_event`, `scaffold_code_behind`, `save_record`, `delete_record`)
  - *Applications & Summary Reports (2):* `manage_application` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `release`, `list_releases`, `set_icon`, `generate_icon`, `clear_icon`, `export_bundle`, `export_standalone`, `deploy`, `deploy_remote`) and `manage_report` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `generate_from_table`, `preview`, `render`)
- **MCP Resources & Templates (`ds://`):** `ds://<siteId>/info`, `ds://<siteId>/datasheets/{datasheetId}`, `ds://<siteId>/datasheets/{datasheetId}/endpoints/openapi.json`, `ds://<siteId>/datasheets/{datasheetId}/{datasourceId}/{tableName}/(schema|rows)`, `ds://<siteId>/datasheets/{datasheetId}/views/{viewName}/(schema|rows)`, `ds://<siteId>/datasheets/{datasheetId}/updates/{updateId}`, `ds://<siteId>/datasheets/{datasheetId}/reports/{reportId}`, and `ds://<siteId>/datasheets/{datasheetId}/git:{repo}/files/{+path}`. (Fixed-datasheet MCP endpoints are served at `/datasheets/:dsId/mcp`, `/datasheets/:dsId/mcp/sse`, and `/datasheets/:dsId/mcp/messages`.)
- **MCP Prompts:** `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api`.

## Running Datasheet Code in Multi-Language Containers

Local Python and Node.js workers spawn automatically on loopback when `DATASHEET_LOCAL_WORKERS=true` and runtimes are installed. To run isolated workers explicitly (locally or via Docker) and connect a Site Engine to them:

```bash
# JVM worker (ds-runtime-jvm, default port 9090)
docker build -t ds-runtime-jvm:latest worker
docker run --rm -p 9090:9090 \
  -e DATASHEET_SITE_ID=local-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/.datasheet-data/datasheets/default/code/.built:/plugins:ro" \
  ds-runtime-jvm:latest

# Python worker (ds-runtime-python, default port 9091)
python3 worker-python/worker.py

# Node.js worker (ds-runtime-js, default port 9092)
node worker-js/worker.js

# Connect Site Engine to all three worker pools
DATASHEET_WORKER_URL=http://localhost:9090 \
DATASHEET_PYTHON_WORKER_URL=http://localhost:9091 \
DATASHEET_JS_WORKER_URL=http://localhost:9092 \
  java -jar datasheet/target/datasheet-<version>-all.jar --noopen --daemon
```

## Configuration (Environment Variables)

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_SITE_ID` | `local-site` | Unique identifier of this Site. |
| `DATASHEET_HOST` | `127.0.0.1` | HTTP bind address (set `0.0.0.0` explicitly for remote access). |
| `DATASHEET_PORT` | `8080` | HTTP listen port (`0` ephemeral in `--mcp-stdio` mode when unset). |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Root data directory storing `datasheets/<id>/`, `datasheets/registry.json`, `iam-policies.json`, `tx-wal/`, and artifact caches. |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed the instructional demo datasheet (a sample inventory, finance, and fulfillment workspace provided for demonstration only—not a core product) when empty: `inventory`, `finance`, managed H2 `fulfillment`, 3 file datasources, REST/`ds://`/`prog:*`, 6 Views, 4 Updates, 13 Forms, 6 Applications, 9 Reports, `git:code`, `git:ops-policies`, and 9 endpoints. Disable with `false` or `--no-bootstrap`. |
| `DATASHEET_SEED_DIR` | *(empty)* | Bundled seed directory, extracted app bundle, or `.dsapp.zip` copied when `--data-dir` is empty (`--seed-dir`). |
| `DATASHEET_STANDALONE_APP` | *(empty)* | Lock the engine into form-only standalone mode for `<appId>` at `/` (`--app` / `--standalone-app`). |
| `DATASHEET_STANDALONE_DATASHEET` | *(default datasheet)* | Datasheet ID hosting the standalone `--app` bundle when serving multiple datasheets. |
| `DATASHEET_DEPLOY_APP` | *(empty)* | Auto-deploy a `.dsapp.zip` bundle or directory on startup (`--deploy-app`). |
| `DATASHEET_MAX_BACKUP_BYTES` | *(default limit)* | Maximum allowed size in bytes for `.dsbackup.zip` backup/restore archives. |
| `DATASHEET_SPLASH` | `true` | Show the native JVM splash screen and early startup progress page (`--no-splash` disables). |
| `DATASHEET_LOCAL_WORKERS` | `true` | Auto-spawn loopback Python/Node.js workers when no external worker pool is configured. |
| `DATASHEET_ALLOW_REMOTE_DEBUG` | `false` | Allow remote (non-loopback) live code debugger attachments when explicitly enabled. |
| `DATASHEET_BLOCK_PRIVATE_NETWORKS` | `false` | Block outbound REST/link requests targeting private or link-local IP ranges. |
| `DATASHEET_DISABLE_IDE_LAUNCH` | `false` | Disable loopback **Open in IDE** launching from the Code Workbench. |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Comma-separated base URL(s) of `ds-runtime-jvm` worker(s). |
| `DATASHEET_PYTHON_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-python` worker(s). |
| `DATASHEET_JS_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-js` worker(s). |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret sent/verified via `X-Worker-Secret` between engine and workers. |
| `DATASHEET_WORKER_DEBUG_ALLOWED` | `false` | Permit worker debug endpoints (`/_debug/*` on Python/Node.js workers and JDWP on JVM workers). |
| `DATASHEET_WORKER_PLATFORM_THREADS` | `false` | Use platform threads instead of virtual threads in `ds-runtime-jvm`. |
| `DATASHEET_CORE_ONLY` | `false` | Disable Tier 3 presentation routes, virtual datasources, MCP tools/resources, and UI sections (`CORE_ONLY_MODE`). Cannot be combined with `--app`. |
| `DATASHEET_MCP_PROFILE` | *(auto)* | Scoped MCP tool profile ceiling: `readonly`, `analyst`, `operator`, or `admin` (unauthenticated `--mcp-stdio` defaults to `operator`; authenticated non-admins default to the RBAC-derived cap up to `operator`). |
| `DATASHEET_MCP_TOOLS_ALLOW` | *(empty)* | Comma-separated MCP tool allowlist layered onto the active profile (action/argument guards remain enforced below `admin`). |
| `DATASHEET_MCP_TOOLS_DENY` | *(empty)* | Comma-separated MCP tool denylist enforced after profile and allowlist resolution. |
| `DATASHEET_AUTH_ENABLED` | `false` | Require authentication (sessions, OIDC/OAuth 2.0, or verified Bearer JWTs) and enforce granular RBAC policies. |
| `DATASHEET_IAM_ENCRYPTION_KEY` | *(empty)* | Reserved IAM secret encryption key blocked from `${ENV_VAR}` datasource/REST placeholder expansion by `EnvPlaceholderResolver` (protect `iam.db` or an external IAM DB at rest with filesystem or database encryption; see [docs/reference.md](docs/reference.md) for all external IAM DB, session, and OIDC vars). |
| `DATASHEET_JWT_SECRET` | *(empty)* | Shared HMAC secret for `HS256`/`HS384`/`HS512` offline verification. |
| `DATASHEET_JWT_PUBLIC_KEY` / `_FILE` | *(empty)* | PEM public key (inline or file path) for `RS*` / `ES*` offline verification. |
| `DATASHEET_JWKS_JSON` / `_FILE` | *(empty)* | Offline JWKS JSON (inline or path; also auto-loads `<dataDir>/jwks.json`). |
| `DATASHEET_JWT_ISSUER` / `_AUDIENCE` | *(empty)* | Expected `iss` / `aud` claim validation when configured. |
| `DATASHEET_CORS_ORIGINS` | *(empty — same-origin)* | Comma-separated allowed CORS and MCP HTTP `Origin` values (`--cors-origins`). |
| `DATASHEET_MCP_STDIO` | `false` | Run MCP JSON-RPC 2.0 over `stdin`/`stdout` (equivalent to `--mcp-stdio`). |
| `DATASHEET_OPEN_BROWSER` | `true` | Open the UI URL in the default browser on startup (`--noopen` disables; ignored in `--mcp-stdio`). |
| `DATASHEET_DAEMON` | `false` | Keep the backend running after the frontend closes (equivalent to `--daemon`). |

Worker processes also accept `DATASHEET_WORKER_HOST` (default `127.0.0.1`; `0.0.0.0` in Docker), `DATASHEET_WORKER_PORT`, `DATASHEET_WORKER_SECRET`, `DATASHEET_PLUGIN_DIR`, `DATASHEET_BUILTIN_PLUGIN_DIR` (Python/JS), `DATASHEET_SDK_PYTHON_DIR` (Python), `DATASHEET_SDK_JS_DIR` (JS), `DATASHEET_SITE_ID`, `DATASHEET_SITE_API_URL`, and `DATASHEET_AUTH_TOKEN`.

JDBC URLs/credentials (`${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}`, and datasource-scoped `${<DATASOURCE_ID>_*}`) and external REST tokens/headers support `${ENV_VAR}` and `${ENV_VAR:default}` placeholders resolved from environment variables or JVM system properties.

## Architecture

### System Topology

```text
+--------------------------------------------------------------+   +------------------------------------------------+
|       Dynamic Grid UI (webroot/*) & Application Player       |   |          AI Assistants / MCP Clients           |
|   ds:// Bar | SQL | REST | Prog | Files | Views | Updates    |   |     63 Tools | ds:// Resources | 3 Prompts     |
|  Forms | Apps | Reports | Editable ERD | Code & Debug | Themes  |   |  Streamable HTTP (/mcp), Legacy SSE, & Stdio   |
+------------------------------+-------------------------------+   +-----------------------+------------------------+
                               | HTTP(S) / WS / SSE (JSON, CBOR, MsgPack)                  | HTTP / SSE / Stdio + JWT
                               v                                                           v
+-------------------------------------------------------------------------------------------------------------------+
|                                               Datasheet Site Engine                                               |
|  +-----------------------------------+   +------------------------------+   +----------------------------------+  |
|  | SiteRouter (24 RouteModules)      |-->| IamService & Auth            |-->| GuardedMutationService           |  |
|  |  /api/v1/* (Site-level)           |   | - OIDC/OAuth 2.0 & Sessions  |   | & HookRegistry                   |  |
|  |  /datasheets/:dsId/api/v1/*       |   | - Offline JWT / JWKS / PEM   |   +----------------+-----------------+  |
|  |  /datasheets/:dsId/apps/:appId    |   | - Granular RBAC Policies     |                    |                    |
|  |  /datasheets/:dsId/endpoints/*    |   +------------------------------+                    v                    |
|  |  /datasheets/:dsId/ws/grid        |                                      +----------------------------------+  |
|  |  /datasheets/:dsId/stream/events  |   +------------------------------+   | CompositeLogicExecutor           |  |
|  |  /mcp, /datasheets/:dsId/mcp      |   | GridEventBus & PayloadCodec  |   | - InProcess (URLClassLoader)     |  |
|  +-----------------+-----------------+   | - Per-datasheet WS / SSE     |   | - ContainerLogicExecutor         |  |
|                    |                     | - JSON / CBOR / MessagePack  |   | - CodeWorkspaceManager           |  |
|                    v                     +------------------------------+   |   & GitArtifactService           |  |
|  +-----------------------------------+                                      +----------------+-----------------+  |
|  | EndpointDispatcher, Erd, Migrator |   +------------------------------+                    | HTTP + Headers     |
|  | - PLUGIN / SQL / TABLE / PROC     |   | TransactionCoordinator       |                    | (Artifact / Auth)  |
|  | - Live OpenAPI 3.1 generation     |   | & TxBranchManager            |                    v                    |
|  | - Editable ERD, Backup & Migrate  |   | - 2PC + XAResource + Peers   |   +----------------------------------+  |
|  +-----------------+-----------------+   | - CRC32 Write-Ahead Log      |   | Multi-Language Worker Pools      |  |
|                    |                     +--------------+---------------+   | (WorkerPoolRegistry +            |  |
|                    |                                    |                   |  LocalWorkerManager)             |  |
|                    |                                    |                   | - ds-runtime-jvm (Java)          |  |
|                    |                                    |                   | - ds-runtime-python (Python)     |  |
|                    |                                    |                   | - ds-runtime-js (Node.js)        |  |
|                    v                                    v                   +----------------------------------+  |
|  +-------------------------------------------------------------------------------------------------------------+  |
|  |                   DatasheetManager -> DatasheetRuntime (per :dsId) -> DataProviderRegistry                  |  |
|  |   Jdbc  |   Git   |   Rest  |  ds://  |   Prog  |   File  | Derived |   Form  |   App   |  Report |  System |  |
|  +----+---------+---------+---------+---------+---------+---------+---------+---------+---------+---------+----+  |
|       |         |         |         |         |         |         |         |         |         |         |       |
|       v         v         v         v         v         v         v         v         v         v         v       |
|      SQL       Git       REST     Peers    Plugins    Files     Views     Forms      Apps    Reports    System    |
+-------------------------------------------------------------------------------------------------------------------+
```

### Unified Virtual Grid Layer (11 GridDataProviders)

`DataProviderRegistry` unifies eleven `GridDataProvider` implementations behind one schema (`TableMetadata` / `DatasheetType` + `customType`, `ForeignKeyMetadata`, `ColumnLookupMetadata`), cursor pagination (`PageCursor`), and mutation model:

| Provider | Prefixes / Tables | Backing Services & Role |
| --- | --- | --- |
| `JdbcGridDataProvider` | `<db>` | `DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`, `SqlSessionManager`, `LiquibaseMigrationService`. Handles JDBC/ODBC/XA pools, auto or selective table inclusion, interactive SQL sessions, implicit Liquibase DDL with archival, and `${ENV_VAR}` placeholders (`EnvPlaceholderResolver`). |
| `GitGridDataProvider` | `git:<repo>` | `GitRepositoryManager`. Projects JGit repositories as `Commits`, `Branches`, and `Source_Files` grids. |
| `RestGridDataProvider` | `rest:<id>` | `RestDatasourceCatalog`, `RestDataService`, `JsonPointerExtractor`, `OpenApiImporter`. Projects external JSON REST APIs and OpenAPI imports into editable tables and RPC `Rest_Operations`. |
| `DsGridDataProvider` | `ds:<id>` | `ExternalDsCatalog`, `ExternalDsDataService`, `ExposedResourceService`. Exposes local datasources as `ds://<site-id>/resources/<name>` feeds and links remote/local feeds with Bearer JWT forwarding. |
| `ProgrammaticGridDataProvider` | `prog:<id>` | `ProgrammaticDatasourceCatalog`, `ProgrammaticDataService`. Runs `DatasourcePlugin` connectors (read-only or update-able, optional `QUERY`) across JVM, Python, Node.js, and Git commits. |
| `FileGridDataProvider` | `file:<id>` | `FileDatasourceCatalog`, `FileDataService`. Serves `.csv`, `.txt` (line-oriented `line` attribute), and `.xls`/`.xlsx` (formula evaluation, style preservation, `WORKBOOK`/`SINGLE`/`SPLIT`, per-tab `sheetOffsets` and `hasHeader`) with `ReentrantReadWriteLock` synchronization and atomic file replacement. |
| `DerivedGridDataProvider` | `views` | `DerivedDatasourceCatalog`, `DerivedDataService`, `DerivedDefinitionTranslator`, `DerivedSqlParser`. Exposes SQL, Graph, and QBE Views (optionally parameterized), evaluated live or persisted as editable SQLite materializations. |
| `FormGridDataProvider` | `forms`, `form:<id>` | `FormCatalog`, `FormService`, `FormSchemas`. Projects Forms as queryable/editable tables (`Forms`, `Form_Columns`, `Form_Rows`, `Form_Cells`; per-form `Form`, `Columns`, `Rows`, `Cells`) with cycle detection and span validation. |
| `ApplicationGridDataProvider` | `applications`, `app:<id>` | `ApplicationCatalog`, `ApplicationService`, `ApplicationSchemas`. Projects Applications (`Applications`, `Application_Forms`, `Application_Reports`, read-only `Application_Releases`; per-app `Application`, `Forms`, `Reports`, read-only `Releases`) with `homeFormId` integrity. |
| `ReportGridDataProvider` | `reports`, `report:<id>` | `ReportCatalog`, `ReportService`, `ReportSchemas`. Projects Summary Reports (`Reports`, `Report_Columns`, `Report_Breakpoints`, `Report_Sections`, `Report_Charts`; per-report `Report`, `Columns`, `Breakpoints`, `Sections`, `Charts`). |
| `SystemGridDataProvider` | `site:system` | `SystemSchemas`. Exposes internal registries (`Endpoints`, `Hooks`, `Plugins`, `Types`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, `Transactions`, `Mcp_Audit`, `Pending_Changes`), marking system datasources with `system: true`. |

### Module Boundaries & Multi-Language Runtime Architecture

The Maven build and sibling worker directories separate **the plugin contract**, **sandboxed execution runtimes**, and **the stateful host server**:

```text
worker         ──┼──▶ sdk
engine         ──┘
worker-python  (standalone Python stdlib HTTP worker + RestSiteContext)
worker-js      (standalone Node.js HTTP worker + RestSiteContext)
```

All executable datasheet code (hooks, `endpoints.json`, endpoint handlers, programmatic datasources, custom types, form code-behind, lookup plugins, and tests) lives in the datasheet's canonical `code/` repository (`code/.git`, projected as `git:code`). There are no hidden runtime classpath plugins.

- **`sdk` (`datasheet-sdk`):** Minimal contract library with Jackson as its only runtime dependency—containing SPI interfaces (`SitePlugin`, `DatasheetTypePlugin`, `DatasourcePlugin`, `RestEndpointPlugin`, `FormCodeBehindPlugin`, `ReportCodeBehindPlugin`), `FormCodeBehindHandlerCache`, `ReportCodeBehindHandlerCache`, DTOs, SemVer utilities (`SemanticVersion`, `VersionInfo`, `SdkVersion`), `SiteUri`, and `RestSiteContext`. Plugins cannot couple to Vert.x, HikariCP, JDBC drivers, or JGit, and compiled JARs run identically against `LocalSiteContext` (in-process) or `RestSiteContext` (HTTP with Bearer JWT and `X-Datasheet-Tx`).
- **Uniform Worker HTTP Contract (`ds-runtime-jvm`, `ds-runtime-python`, `ds-runtime-js`):**
  - `GET /health` — runtime type, `sdkVersion` (JVM), capability-grouped plugin lists (`plugins`, `restEndpoints`, `datasources`, `typePlugins`, `formPlugins`, `reportPlugins`), and loaded artifact keys.
  - `POST /artifacts/load` — base64-encoded `.jar`, `.py`, or `.js` bundles keyed by `<repo>@<commitHash>` into isolated loaders/namespaces.
  - `POST /invoke/{plugin}`, `/endpoint/{plugin}`, `/datasource/{plugin}`, `/type/{plugin}`, `/form/{plugin}`, `/report/{plugin}` — honors `X-Plugin-Artifact`, resolves datasheet-scoped `X-Site-Api-Url` callbacks, checks optional `X-Worker-Secret`, and forwards `X-Site-Auth` / `Authorization` Bearer JWTs and `transactionId`.
  - Live debug routes (`/_debug/*`): `POST /_debug/{enable,disable}` on `worker-js` (`node:inspector`), and `GET /_debug/events` + `POST /_debug/{enable,disable,breakpoints,options,command,variables,evaluate}` on `worker-python` (`sys.settrace`), gated by `DATASHEET_WORKER_DEBUG_ALLOWED`.
  - **`worker`:** JDK `HttpServer` + Virtual Threads fat JAR (`site-worker.jar`) with commit-scoped `URLClassLoader` isolation (`PluginJarLoader`).
  - **`worker-python`:** Zero-dependency Python `ThreadingHTTPServer` (`worker.py`, `site_context.py`) using `importlib` commit isolation and `contextvars` context proxies.
  - **`worker-js`:** Zero-dependency Node.js `http` server (`worker.js`, `site-context.js`) using isolated module loading and `AsyncLocalStorage` context proxies.
- **`datasheet`:** Stateful host owning `EngineVersion`, Vert.x routing, the 11 `GridDataProvider`s, service subsystems, SLF4J/Logback logging (`log4j-to-slf4j`, `jcl-over-slf4j`, `openhtmltopdf-slf4j`), and the modular ES web frontend. `CompositeLogicExecutor` dispatches across `InProcessLogicExecutor` (`ServiceLoader` + commit-pinned `URLClassLoader`s), `ContainerLogicExecutor`, and round-robin `WorkerPoolRegistry` pools, while `GitArtifactService` caches immutable commit artifacts (`javax.tools.ToolProvider` `.java` compilation with generated `META-INF/services`, prebuilt `.jar`, or `.py`/`.js` scripts). `LocalWorkerManager` lazily spawns loopback-only Python/Node.js workers when no external worker pool is configured (outside `jvm-container` strict mode).

### Runtime Internals & Subsystems

- **Request & Guarded Mutation Flow:** `SiteRouter` (24 `RouteModule`s, CORS/security headers) → `IamService` / `JwtVerifier` (offline `HS*`/`RS*`/`ES*` JWT & RBAC; `HealthAndSessionRoutes` stays public; `ApplicationAndPwaRoutes.enforceStandaloneMode` returns `403` in `--app` mode) → `GuardedMutationService` (permission check → `HookRegistry` triggers via `LogicExecutor` → reject with `422` or commit through `GridDataProvider` → broadcast via `GridEventBus`).
- **Startup & Shutdown Lifecycle:** `Datasheet` launches `EarlyStartupHttpHost` + `DesktopSplashController` to serve live SSE startup progress (returning `503` on API/MCP routes) before atomically swapping to `SiteRouter` via `handoffTo()`. `FrontendSessionTracker` shuts the engine down when browser sessions close unless `--daemon` is active.

| Subsystem | Key Classes / Modules | Core Mechanism |
| --- | --- | --- |
| **Transactions (2PC / XA)** | `TransactionCoordinator`, `TxBranchManager`, `TxWriteAheadLog` | Coordinates `XADataSource` (`XAResource`) and non-XA JDBC branches plus peer callbacks; Phase 1 abort rolls back all branches (`409`), backed by an fsynced CRC32 WAL (`tx-wal/2pc-wal.log`) with startup/periodic in-doubt recovery and atomic compaction. |
| **Streaming & Codecs** | `GridEventBus`, `PayloadCodec` | Dual SSE (`/stream/events`) + WebSocket (`/ws/grid`) push, `204` `/heartbeat`, and symmetric JSON/CBOR/MessagePack encoding. |
| **Code Workspace, Debug & Endpoints** | `CodeWorkspaceManager`, `CodeWorkspaceWatcher`, `CodeDebugService`, `SdkBundleMaterializer`, `LocalIdeLauncher`, `EndpointDispatcher` | Manages `code/`, offline `.sdk/`, `LIVE` hot-reload, SHA-256 conflict checks, `javac`/Maven builds, loopback Open-in-IDE, live JDWP/`sys.settrace`/`node:inspector` debugging, `/endpoints/*` dispatch (`PLUGIN`/`SQL`/`TABLE_RESOURCE`/`PROCEDURE`), and OpenAPI. |
| **Schemas, SQL Objects & Migrations** | `LiquibaseMigrationService`, `SqlObjectService`, `DatabaseMigratorService`, `LookupService`, `DatasheetTypeService`, `SqlSessionManager` | Liquibase DDL with pre-drop archival, SQL views & stored procedures/functions, 5-target datastore/table/view migrations, FK/manual lookups, custom `DatasheetTypePlugin`s & auto-UUID PKs, and non-pooled SQL sessions. |
| **Views, Updates & Editable ERDs** | `DerivedDefinitionTranslator`, `ViewParameterSupport`, `UpdateService`, `ErdService`, `ErdLayoutEngine`, `ErdExportService` | Loss-aware SQL/Graph/QBE translation with positional `?` bindings; `INSERT`/`UPDATE`/`MERGE`/`DELETE` Update pipelines; editable database ERD with DDL preview and HTML/PDF/DOCX/DOC/SVG export. |
| **Forms, Apps & Reports** | `FormService`, `SubformQueryService`, `FormViewWriteService`, `EndpointFormGenerator`, `ApplicationService`, `PwaSupport`, `ApplicationPackageService`, `ReportExecutionEngine`, `ReportCodeBehindService`, `ReportExportService` | Grid forms, zero-eval subform predicates (`FormPredicateEvaluator` / `form-expr.js`), View write-back, endpoint-calling forms, PWA/icon/bundle packaging, classic & banded `GRID` reports with code-behind, and 2D/3D report IR exported to HTML/PDF/DOCX/DOC/JSON. |
| **Backups & Transfers** | `DatasheetBackupService`, `DatasheetManager` | Full `.dsbackup.zip` backup/verify/restore (SQLite `VACUUM INTO`, managed embedded H2 `BACKUP TO`, external JDBC snapshots, files, `code/` Git history) and Site-to-Site push/pull (`COPY`/`MIGRATE`). |
| **Datasource Renaming** | `DatasheetManager`, `DatasourceRenameSupport` | Atomic cascading renames across all 7 datasource kinds with transitive rename history returning HTTP `410 Gone`. |
| **MCP Server** | `McpServerService`, `McpHttpTransport`, `McpStdioTransport`, `McpToolRegistry` | Transport-agnostic JSON-RPC 2.0 over HTTP/SSE/stdio; 63 tools across 10 `McpToolModule`s, `McpResourceProvider`, and `McpPromptProvider`. |
| **Modular Web Frontend** | `webroot/{shared,app,forms}/*`, `theme-init.js`, `txt-editor-tools.js` | Native ES modules, bundled CodeMirror (`datasheet/tools/codemirror-bundle/`), Light/Dark theming, and inline workspace panels. |

## Authorship

The Datasheet is produced by **Dave Voorhis**, with code and documentation co-authored by **Google Gemini**.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).

There are no pure GPL or AGPL dependencies in The Datasheet or `datasheet-sdk`, so applications built with The Datasheet are not obligated to be GPL-licensed. For redistribution caveats — including LGPL-2.1-or-later reporting libraries (`jfreechart` and `openhtmltopdf`) currently shaded into `datasheet-<version>-all.jar`, dual-licensed components (`logback` [EPL-2.0 / LGPL-2.1], `h2` [MPL-2.0 / EPL-1.0], and `jaxb-api` [CDDL-1.1 / GPL-2.0 with the Classpath Exception]), bundled OpenJDK JREs (GPL-2.0 with the Classpath Exception) in native packages, and third-party JDBC driver licenses (such as Oracle's MySQL Connector/J) — see [THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt), [docs/building-applications.md#licensing-notes-for-distributing-applications](docs/building-applications.md#licensing-notes-for-distributing-applications), and [deploy/README.md#licensing-and-redistribution-notes](deploy/README.md#licensing-and-redistribution-notes).
