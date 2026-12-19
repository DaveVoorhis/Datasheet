# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform built on the **Uniform Cell Architecture**.

## Quick Start

```bash
# 1. Build (skipping tests for fastest first launch)
mvn -pl engine -am package -DskipTests

# 2. Launch locally (binds 127.0.0.1:8080 by default and opens the Grid UI)
java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar
```

Run headless without opening a browser using `--noopen --daemon` (or set `DATASHEET_HOST=0.0.0.0` to accept remote connections; enable `DATASHEET_AUTH_ENABLED=true` whenever exposing a Cell beyond localhost).

It unifies relational databases (accessed via standard JDBC/ODBC drivers with Liquibase-backed schema migrations and foreign-key lookups), **external RESTful APIs mounted as editable virtual datasources**, **programmatic `DatasourcePlugin`-backed datasources** (both read-only and update-able across JVM, Python, Node.js, and Git commits), **file-backed datasources** (`.csv`, `.txt`, `.xls`, and `.xlsx` files in read-only or update-able mode), **Views** (derived datasources authored interchangeably as **SQL**, visual **Relational Graph**, or **Query-by-Example (QBE)**), **grid-based Forms and standalone/deployable Form-Only Applications** (bundled with a Cell Engine or deployed into an existing Cell), **sophisticated Summary Reports** (headers, footers, multi-level breakpoints with subtotals, composable sections, KPI summary bars, 2D & 3D charts, programmatic `reports`/`report:<id>` virtual datasources, and PDF/DOCX/DOC/HTML/JSON export), **`ds://` resource sharing and linking** across Cells, **hosted REST endpoints** (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`) with automatic OpenAPI 3.1 export, version-controlled application logic (hosted in Git and executed in isolated runtimes), **persisted directory-based Datasheet workspaces**, and a modularized ES-module spreadsheet-like Grid UI with **Auto/Light/Dark** theme switching and a `ds://` location bar—with **no conceptual distinction between local and shared hosts**.

## Core Terminology

| Term | Meaning |
| --- | --- |
| **Cell** | An individual, autonomous instance of the Datasheet system (local on a laptop or shared on a central server—technically identical). |
| **Datasheet** | A self-contained persisted workspace directory (`<dataDir>/datasheets/<id>/manifest.json`, or a mounted external directory) bundling SQL/REST/`ds://`/Programmatic/File/View datasources, Git repos, exposed resources, hooks, column lookups, endpoints, peers, and Liquibase migration archives. |
| **Cell Engine** | The host software (`engine` / `datasheet-engine`, versioned via SemVer 2.0.0 `EngineVersion`) managing JDBC pools, Liquibase schema migrations, column lookups, external REST connectors, programmatic `DatasourcePlugin` connectors, file connectors (`.csv`, `.txt`, `.xls`, `.xlsx`), Views (derived SQLite materializations and visual query translation), `ds://` sharing/linking, hosted `/endpoints/*` dispatch, JGit repositories, plugin execution, peer routing, and the REST/MCP APIs. |
| **Cell API** | The uniform REST-over-HTTP(S) surface exposed by every Cell for Datasheet workspaces, SQL/REST/`ds://`/Programmatic/File/View datasources, migrations, lookups, `cell:system`/`forms`/`applications`/`reports` system grids, report rendering & exports, version discovery (`/api/v1/version`), hosted endpoints, Git grids, logic hooks, peers, and transactions. |
| **Cell SDK** | The contract library (`org.reldb.datasheet.cell.sdk`, versioned via SemVer 2.0.0 `SdkVersion` / `SemanticVersion`) defining `CellPlugin`, `DatasheetTypePlugin`, `DatasourcePlugin`, `RestEndpointPlugin`, `FormCodeBehindPlugin`, `DatasheetTypeDefinition`/`Request`/`Response`, `DatasourceRequest`/`DatasourceResponse`, `EndpointRequest`/`EndpointResponse`, `FormEventRequest`/`FormEventResponse`, `LookupOption`, `SemanticVersion`, `VersionInfo`, and the `CellContext` membrane API. |
| **Cell Logic** | Version-controlled business rules, dynamic lookup providers, custom `DatasheetTypePlugin` validators/formatters, programmatic datasource implementations, form code-behind handlers, and REST endpoint handlers (Java JARs/sources compiled dynamically per Git commit, plus Python and Node.js worker runtimes). |
| **Cell URI** | Location-transparent addressing using `ds://<cell-id>/<resource>` (e.g., `ds://local-cell/datasheets/default`, `ds://local-cell/inventory/Inventory`, `ds://local-cell/prog:fx-rates/ExchangeRates`, `ds://local-cell/file:sales/sales`, `ds://local-cell/views/low-stock-alerts`, `ds://local-cell/forms/orders-form`, `ds://local-cell/apps/operations-portal`, `ds://local-cell/applications/Applications`, `ds://local-cell/app:operations-portal/Forms`, `ds://local-cell/reports/inventory-executive-summary`, `ds://local-cell/reports/Reports`, `ds://local-cell/report:inventory-executive-summary/Charts`, `ds://local-cell/types/EMAIL`, `ds://local-cell/resources/inventory-feed`, `ds://local-cell/endpoints/quotes/SKU-1001?qty=4`, or `ds://local-cell/rest:partner/products`). |
| **Summary Report** | A multi-band analytical report (`ReportDefinition`, `ds://<cell-id>/reports/<id>`) featuring headers, footers, multi-level breakpoints with rollups, computed columns, KPI summary bars, narrative Markdown & secondary dataset sections, 16 2D + 6 3D charts, multi-format output (`PDF`, `DOCX`, `DOC`, interactive/standalone `HTML`, `JSON`), and queryable/editable virtual datasources (`reports` and `report:<id>`). |
| **Application** | A deployable or standalone application package (`ApplicationDefinition`, `ds://<cell-id>/apps/<app-id>`) anchored by a required initial `homeFormId` and optional navigable form & summary report lists (`formIds`, `reportIds`), playable at `/apps/<appId>` or at `/` in `--app` standalone bundled-engine mode with zero workbench or design/editing functionality, and exposed as queryable/editable virtual datasources (`applications` and `app:<id>`). |

## Repository Layout

```
Datasheet/
├── sdk/            # CellPlugin, DatasheetTypePlugin, DatasourcePlugin, RestEndpointPlugin, FormCodeBehindPlugin, SemanticVersion, SdkVersion, VersionInfo, CellContext, CellUri, RestCellContext
├── sample-plugins/ # Reference plugins: PriceGuardPlugin, InventoryQuotePlugin, EmailTypePlugin, CurrencyTypePlugin, FxRatesDatasourcePlugin, WorkNotesDatasourcePlugin, InventoryFormCodeBehindPlugin
├── worker/         # Containerized JVM runtime worker (ds-runtime-jvm + Dockerfile, /artifacts/load, /invoke, /endpoint, /datasource, /type, /form)
├── worker-python/  # Containerized Python 3 worker (ds-runtime-python + worker.py + RestCellContext, incl. PythonSemverTypePlugin & PythonInventoryFormCodeBehindPlugin)
├── worker-js/      # Containerized Node.js worker (ds-runtime-js + worker.js + RestCellContext, incl. JsHexColorTypePlugin & JsInventoryFormCodeBehindPlugin)
├── _Deployment/    # Multi-arch <os>-<arch> distribution builders, fetchJDKs.sh, SemVer updateVersion.sh, & native launchers (Linux, macOS, Windows), incl. --app-bundle & --app-id packaging
├── engine/         # Vert.x Cell Engine (EngineVersion), 11 GridDataProviders, LiquibaseMigrationService, LookupService, DatasheetTypeService,
│                   # ProgrammaticDataService, FileDataService, FormService, SubformQueryService, FormPredicateEvaluator, FormCodeBehindService, FormViewWriteService,
│                   # ApplicationService, ApplicationPackageService, ReportService/Execution/Exporters (OpenHTMLToPDF/PDFBox, POI DOCX/DOC, JFreeChart, Plotly),
│                   # DerivedDefinitionTranslator (SQL/Graph/QBE), GitArtifactService, IAM/JWT, 2PC/XA, SSE/WS, MCP,
│                   # Modular ES Grid UI (webroot/app/*, webroot/forms/*) & Form-Only Application Player (webroot/app.html, webroot/app-runner.js)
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

`mvn test` executes the JVM unit/integration tests (including Liquibase schema migration/FK/lookup tests, `.csv`/`.txt`/`.xls`/`.xlsx` file datasource tests, derived SQL/Graph/QBE translation tests, Form/subform predicate evaluation tests, standalone/deployable Application packaging/standalone-guard tests, Summary Report rendering/2D+3D chart/PDF/DOCX/DOC/HTML export tests, Git artifact compilation, polyglot Python/Node.js worker tests, offline IAM RBAC tests, 2PC/XA distributed transaction tests, SSE/WebSocket + CBOR/MessagePack payload tests) and headless Chromium browser UI tests (`WebUiPlaywrightTest`, `FileDatasourcePlaywrightTest`, `FormsIntegrationAndPlaywrightTest`, `ApplicationsIntegrationAndPlaywrightTest`, `ReportsIntegrationAndPlaywrightTest`, `PwaInstallabilityIntegrationAndPlaywrightTest`, `FrontendLifecycleTest`) via **Playwright for Java**. On a fresh machine where Playwright browsers are not yet cached, install headless Chromium once:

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

## Run the Vertical Slice Prototype (or Standalone Product Build)

Start a local Cell Engine (automatically seeds multiple examples across every datasource, form, application, report, and type feature: two FK-linked SQLite databases [`inventory` with `Inventory`, `Locations`, `Suppliers`, `StockLevels`, `Orders`, `OrderItems`, plus `finance` with `CostCenters`, `Budgets`, `Invoices`], two REST connectors [`rest:inventory-api`, `rest:cell-directory`], two exposed `ds://` feeds & two linked `ds://` datasources [`ds:shared-finance`, `ds:shared-notes`], three programmatic datasources [`prog:fx-rates`, `prog:fx-rates-eur`, `prog:work-notes`], two shareable programmatic column types [`EMAIL`, `CURRENCY`], five Derived Views [`low-stock-alerts` SQL, `orders-pipeline` Graph, `budget-utilization-qbe` QBE, `inventory-eur-rates` cross-source SQL+Programmatic, and `inventory-stock-search` parametric live SQL View], eleven predefined Forms [`order-entry-master-detail` with outbound FK Location card, inbound FK OrderItems, and cross-database Finance Invoices, `order-predicate-review` with live `$parent` predicate filtering, `cost-center-budgets` finance master-detail, `inventory-manager-cb` with `InventoryFormCodeBehindPlugin`, `stock-search-view-form` parametric View with write targets, `work-notes-form` programmatic form, `quick-quote-calculator` unbound lookup/slider calculator, plus reusable `orderitems-subform`, read-only `location-detail-subform`, `invoices-subform`, and `budget-lines-subform`], five seeded Applications [`operations-portal` anchored on `order-entry-master-detail` + 2 reports, `finance-console` anchored on `cost-center-budgets` + 2 reports, read-only `warehouse-kiosk` anchored on `stock-search-view-form` + 2 reports, single-form hidden-nav `quote-calculator` anchored on `quick-quote-calculator`, and programmatic `work-notes-desk` anchored on `work-notes-form`], eight seeded Summary Reports (`inventory-executive-summary`, `finance-budget-analysis`, `stock-3d-analytics`, `warehouse-stock-heatmap`, `orders-fulfillment-trends`, `fx-currency-exposure`, `pricing-distribution-stats`, and `system-governance-catalog`, spanning SQL, Views, Programmatic plugins, Git commits, `cell:system`, summary-only breakpoints, custom themes/fonts, and all 22 2D/3D chart types), two JGit repositories [`git:cell-logic` containing `PriceGuardPlugin.java` & `endpoints.json`, plus `git:ops-policies`], `PriceGuardPlugin` attached to `Inventory.price`, and 8 hosted REST endpoints):

```bash
java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar
```

To build standalone distributable archives (with bundled custom JRE, shaded Engine JAR, native launchers, and optional `--seed-dir` sample/initial data directory) for Linux, macOS, and Windows:

```bash
cd _Deployment && ./buildProduct.sh
```

By default, starting `CellEngineMain` automatically opens **http://localhost:8080/** (or the configured `DATASHEET_HOST`/`DATASHEET_PORT`) in your default browser once the server is listening (pass `--seed-dir <path>` to populate initial data on an empty `--data-dir` at first launch, or `--version` / `-V` to print the Engine and SDK semantic versions and exit), and closes the backend automatically once the frontend closes; launchers and `CellEngineServer` also configure `--enable-native-access=ALL-UNNAMED`, `io.netty.noUnsafe=true`, and `vertx.disableDnsResolver=true` to avoid JDK 24+ startup warnings. Pass `--daemon` (or set `DATASHEET_DAEMON=true`) to keep the backend running after the frontend closes, and pass `--noopen` (or set `DATASHEET_OPEN_BROWSER=false`) to start headless without launching a browser, then open **http://localhost:8080/** manually to explore the **Single Pane of Glass** Grid UI:
- **Engine & SDK Semantic Versioning (`EngineVersion`, `SdkVersion`, `SemanticVersion`):** Both `datasheet-engine` and `datasheet-sdk` carry filtered build-time **SemVer 2.0.0** version metadata (`META-INF/datasheet-engine-version.properties`, `META-INF/datasheet-sdk-version.properties`, and JAR `Implementation-Version` / `Specification-Version` manifest entries). The main workbench header displays the running Engine version pill (`#engine-version-badge`, with Engine + SDK version details and compatibility tooltip) sourced from `/api/v1/cell/info` (or public `GET /api/v1/version` prior to IAM sign-in); `GET /api/v1/health`, MCP `initialize` (`serverInfo.version`), worker `GET /health` (`sdkVersion`), `CellContext.getSdkVersion()` / `getEngineVersion()`, and `CellPlugin.getRequiredSdkVersion()` expose and validate SemVer metadata consistently, and `_Deployment/updateVersion.sh` validates strict SemVer 2.0.0 syntax across Maven modules.
- **`ds://` Browser Location Bar, Collapsible & Resizable Sidebar, Light/Dark Theme Switching, Modular ES UI & Inline Workspace Panels:** The web frontend is organized as focused browser ES modules (`webroot/app.js` + `webroot/app/*`, `webroot/forms-ui.js` + `webroot/forms/*`, plus shared pure filtering helpers `webroot/app/filter-utils.js`, `form-expr.js`, and `txt-editor-tools.js`). Both the Workbench and the standalone Application Player support **Auto / Light / Dark** themes via `theme-init.js` (no-flash startup bootstrap from `localStorage["datasheet.theme"]` and `(prefers-color-scheme: light)`) and `app/theme.js` (3-state sidebar/header selector, live OS color-scheme listener, cross-tab `storage` synchronization, and automatic Light/Dark re-theming of live summary report charts). Navigate directly to any `ds://<cell-id>/...` resource (Datasheet workspaces, tables, SQL sessions via `ds://<cell-id>/<db>/sql`, Programmatic datasources, File datasources, Views, Forms, Applications via `ds://<cell-id>/apps/<id>`, Reports via `ds://<cell-id>/reports/<id>`, `applications`/`app:<id>`, `forms`/`form:<id>`, `reports`/`report:<id>`, Types, row keys, hosted endpoints, or Git files) using the top location bar with autocomplete, **Back**/`Forward`/**Home** history buttons, and **Copy**. Every sidebar section (**Datasources** [containing **SQL Databases**, **REST Datasources**, **Linked ds://**, **Programmatic**, **Files**, **Git-as-a-Database**, **Views**, and **System**], **Forms**, **Reports**, **Applications**, **APIs & Sharing** [containing **Shared via ds://** and **Hosted REST Endpoints**], and **Logic**) collapses/expands directly via its section/database header; under **Files**, `.csv`, `.txt`, and single-tab `.xls`/`.xlsx` files display as single lines with `RO`/`RW` and format badges right-aligned, while multi-tab Excel workbooks expand to list each sheet on its own line. The sidebar border drags smoothly (or adjusts via keyboard arrows, with double-click to reset to `290px` and persisted width in `localStorage`), and the outer sidebar toggle handle collapses the whole navigation pane to maximize grid space. Toolbar actions include **Reload Grid**, **SQL Session**, **Sync ds://**, **Recompute View**, and **Share ds://**, while definition editors, the interactive SQL Session workbench, the visual Form Designer, the 6-tab Report Designer, Application Editor/Release/Deploy panels, and configuration panels render inline inside the main workspace area rather than pop-up modal boxes so navigation and the location bar remain unobstructed.
- **Datasource Renaming & Stale-Reference Advisories:** Rename any datasource type (**SQL**, **REST**, **`ds://`**, **Programmatic**, **File**, **View**, or **Git**) directly from its **Edit** toolbar panel (or via `/api/v1/*/rename` and MCP `rename_datasource`). Renaming automatically updates internal references across Views (SQL, Relational Graph, and QBE definitions + materialized SQLite `.db` files/tables), Shared `ds://` resources, plugin hooks, column lookups, hosted endpoints (including Git `endpoints.json`), and Liquibase migration folders. Rename mappings are recorded in the Datasheet manifest (and viewable under **Manage → Recorded Datasource Renames**), so stale REST, peer `ds://`, MCP, or location-bar references to old names receive an HTTP `410 Gone` (`DATASOURCE_RENAMED`) advisory naming the replacement datasource.
- **Live Streaming Sync, Low-Load Heartbeat & Binary Wire Protocols:** Look at the **Live: WS** status pill above the grid—changes made via REST, MCP, hosted endpoints, or peer Cells push over `/api/v1/ws/grid` (with automatic SSE `/api/v1/stream/events` fallback) and refresh the grid automatically; click the pill to pause/resume. A lightweight background heartbeat (`ping`/`PONG` over the open WebSocket, falling back to `204 No Content` `GET /api/v1/heartbeat` when WebSocket is unavailable or paused) continuously monitors Cell Engine availability so unexpected server disconnects are surfaced and auto-recovered even when idle, while preserving unsaved edits. Data/query/endpoint routes also support **CBOR** (`application/cbor`) and **MessagePack** (`application/msgpack`) via `Content-Type`, `Accept`, or `?format=cbor|msgpack`.
- **Datasheet Workspaces:** Switch between persisted Datasheets in the sidebar dropdown, click **+ New** to create a blank or cloned workspace, or click **Manage** to rename, mount an existing directory, export (with secrets redacted), import, or delete workspaces.
- **Edit, Lookups, Popup Text Editor, Confirmations & Validate Live:** Edit a `price` cell in `inventory / Inventory` by <= 20% and click **Commit Changes** (or press `Enter` / `Cmd+S`) to save to SQLite; increasing `price` by > 20% is intercepted by `PriceGuardPlugin` and rejected with HTTP `422`. Every string attribute (`STRING`, `TEXT`, `UNKNOWN`) in the grid (both existing rows and inline new rows) can be edited inline or opened in the full popup text editor (`#text-cell-modal` via the cell's expand button or `F2`/`Alt+Enter`, plus double-click read-only inspection on non-editable string cells), with multi-line text preservation, line numbers, word wrap, undo/redo, Find/Replace (regex, case, whole-word, in-selection), Go to Line, and text transformations. Columns backed by foreign keys or manual lookups (`STATIC`, `TABLE`, `CODE`) render dropdown selectors and resolve display labels in the grid. All permanent and destructive operations—including row deletions (single or multi-row **Select all** / **Delete selected**), dropping tables/columns/foreign keys, removing lookups, reverting or pruning Liquibase migrations, removing/unlinking/unmounting/deleting datasources (SQL, REST, `ds://`, Programmatic, File, Views, Datasheet workspaces, and overwriting on import), unsharing `ds://` resources, removing custom Datasheet types or workers, and rolling back/discarding active SQL session transactions—prompt for user confirmation before executing; use **Discard** to revert staged grid edits, or `Escape` inside a cell to revert that cell. If the server disconnects, a recovery modal preserves unsaved edits until connectivity returns.
- **Insert Rows Inline & Auto-Generated Primary Keys:** Click **+ Add Row** to add an editable row directly at the bottom of the grid with typed inputs, lookup dropdowns, boolean checkboxes, popup text editor buttons on string cells, JSON modal support, and one-click **Gen** UUID v4 buttons on UUID primary key cells (or leave `autoGenerated` INTEGER/UUID primary key cells blank for server-side generation)—commit a single row with `✓`, remove it with `×`, or batch it with cell edits via **Commit Changes (N)**.
- **Spreadsheet Grid Controls & Pagination:**
  - **Sort, Arrange & Filter:** Click any column header (`ASC` → `DESC` → unsorted) or `Shift+Click` for multi-column sorting (type-aware for numbers, booleans, dates, and natural strings, keeping blanks at the bottom), then click **Arrange sorted** to move sorted columns side-by-side on the left in precedence order. Press `/` to search all columns, or use the per-column **Filters** row (`!exclude`, `=null`/`!null`, `>`, `>=`, `<`, `<=`, `=`, `!=`, `min..max`, and boolean/lookup dropdowns).
  - **Navigate & Inspect:** Sticky header and `#` row gutter (click to select rows), draggable column resizers (double-click to reset), `ArrowUp`/`ArrowDown` and `Shift+Enter` cell navigation, and live numeric `Sum`/`Avg` stats for the active column.
  - **Cursor Pages & Infinite Scroll:** Toggle between explicit cursor **Pages** (`First`/`Prev`/`Next`) and virtualized **Infinite** scrolling (`25`–`500` rows per page/chunk).
- **SQL Databases, Interactive SQL Sessions, Schemas, Foreign Keys, Lookups & Liquibase Migrations:** Click **+ Connect** under **SQL Databases** (presets for **SQLite File**, **PostgreSQL**, **MySQL**, **MariaDB**, **Oracle**, **Sybase**, and **SQL Server**) to test and mount SQL/JDBC/XA databases with optional **Connect as read-only database** mode and `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}`, or datasource-scoped `${<DATASOURCE_ID>_*}` placeholders (e.g., `${ANALYTICS_PG_DB_PASSWORD}`). Existing database tables are automatically included by default (**Automatically include all existing tables**), or you can click **Edit** next to any database in the sidebar to selectively include/exclude discovered tables, **Include All**, rename the database, or click **Remove Connection**. Click **SQL** next to any database in the sidebar (or **SQL Session** in the toolbar / `ds://<cell-id>/<db>/sql`) to open an interactive stateful SQL session (`/api/v1/datasources/:id/sql-sessions`): run ad-hoc `SELECT`, `WITH`, `VALUES`, `EXPLAIN`, `PRAGMA`, DML/DDL, or multi-statement scripts (`Cmd/Ctrl+Enter`), inspect rowset-producing outputs in a sortable/filterable grid with statement result tabs, CSV export, query history, temp tables, and explicit `Commit`/`Rollback` transaction controls (respecting read-only database & IAM rules). Click **+ Table** to create tables with typed columns (including `INTEGER` **AutoInc** and `UUID` **AutoGen** primary keys), custom Datasheet types, and single or composite foreign keys built with paired local/referenced column dropdown selectors and live column sync; click **+ Add Column** to run an implicit Liquibase `ADD COLUMN` migration; or click **Schema** to open the tabbed schema workbench:
  - *Columns & Foreign Keys:* Rename/drop tables and columns, bind/unbind custom Datasheet types on columns, toggle **Auto UUID** on UUID primary key columns, and add/drop single or composite foreign keys via dropdown column-pair builders with `ON DELETE`/`ON UPDATE` actions.
  - *Lookups:* Attach `STATIC`, `TABLE`, or `CODE` (plugin-backed) lookups to columns (taking precedence over automatic `FOREIGN_KEY` lookups).
  - *Migrations & Audit:* Inspect Liquibase change history (`DATABASECHANGELOG`), revert changes while restoring archived pre-drop column/table data, audit and prune cancelled drop+re-add pairs, export clean changelogs, and deploy migrations to target datasources.
- **Built-In `UUID`, Extensible & Shareable Datasheet Types (`ds://<cell-id>/types/<name>`):** Click **Types** in the **Logic** sidebar section (or inspect `cell:system / Types`) to inspect built-in types—including native `UUID` (validated case-insensitively and normalized to canonical lowercase across JDBC, REST/OpenAPI `format: uuid`, Views, SQL sessions, and grid cells, with optional server-side UUID v4 primary key auto-generation and inline UI generation)—define declarative constraints (regex patterns, enum choices, lengths, placeholders, input hints), or register programmatic `DatasheetTypePlugin` implementations across JVM (`EmailTypePlugin`, `CurrencyTypePlugin`), Python (`PythonSemverTypePlugin`), Node.js (`JsHexColorTypePlugin`), and Git commits. Types can be assigned to table columns at creation time or via Schema management, validated/normalized automatically on inserts and updates by `GuardedMutationService`, and shared/discovered/linked across Cells via `ds://<cell-id>/types/<name>` (`/api/v1/types/*`).
- **External REST Datasources:** Click **+ Link** under **REST Datasources** to mount any external JSON REST API (manually or by importing a JSON/YAML OpenAPI 3.0/3.1 spec) as an editable virtual Datasheet with JSON cell editing, parameterized query filters, custom RPC actions, and `HookRegistry` write guards.
- **Programmatic Datasources (`prog:<id>`):** Click **+ Mount** under **Programmatic** to bind any `DatasourcePlugin` (JVM built-in or Git commit-pinned, Python, or Node.js) as a virtual Datasheet—either **read-only** (`FxRatesDatasourcePlugin`, `PythonMetricsDatasourcePlugin`, `JsBuildInfoDatasourcePlugin`, or any plugin mounted with `readOnly: true`) or **update-able** (`WorkNotesDatasourcePlugin`, `PythonScratchpadDatasourcePlugin`, `JsTodoDatasourcePlugin`) with inline CRUD, pagination/sorting/filtering, optional `QUERY` execution, plugin config JSON, `HookRegistry` write guards, Views, and `ds://` resource sharing. Click **Edit Prog** to modify runtime/plugin/config, toggle `readOnly`, rename, or unmount.
- **File Datasources (`file:<id>` — `.csv`, `.txt`, `.xls`, `.xlsx`):** Click **+ File** under **Files** to browse server paths (`/api/v1/files/browse`), upload a local file, or create an empty `.csv`, `.txt`, `.xls`, or `.xlsx` file in **read-only** or **update-able** mode:
  - **CSV (`.csv`):** Supports custom delimiters, charsets, headered or headerless files, UTF-8 BOM stripping, type inference, optional primary key column (or row-index editing when omitted), and adding columns (`+ Add Column`).
  - **Plain Text (`.txt`):** Exposes each line as a row with a single `STRING` attribute named `line` (1:1 line reading/writing with atomic file replacement), and includes an inline **Row View** / **Text Editor** toggle in the `.txt` toolbar that defaults to the mode configured in **Edit File**. The **Text Editor** (`txt-editor-tools.js`) provides a line-number gutter, live cursor position, Undo/Redo history, Find & Replace (case-sensitive, whole-word, regex capture-group & `\n`/`\t` replacement, match highlighting, and in-selection scope), Go to Line (`line[:col]`), word-wrap toggle, and a **Tools** menu (case transforms, line sorting, deduplication, blank-line/trailing-whitespace trimming, line duplication, indent/outdent, clipboard copy, and `.txt` download).
  - **Excel (`.xls` / `.xlsx`):** Supports formula evaluation, cell style preservation, single-tab mounting, multi-tab workbook mounting (default `WORKBOOK` mode, listing tabs under an expandable workbook item in **Files**), single-tab extraction (`SINGLE`), or splitting tabs into distinct datasources (`SPLIT`). Supports configurable 1-based **Start Row**, **Start Column** (numeric index or Excel column letters such as `B`), and **Headers** (`hasHeader`)—configured globally for single-tab sheets or **per tab** via `sheetOffsets` on multi-tab workbooks in **+ File** / **Edit File**, REST, and MCP—to skip leading heading rows and left-side legend columns while preserving surrounding headings and legends during row inserts, updates, deletes, and column additions.
  - File datasources participate in `HookRegistry` write guards, Cross-Source Views, `ds://` sharing/linking, portable Datasheet cloning/exports (`files/`), and `Edit File` management.
- **Views (`ds://<cell-id>/views/<name>`) — SQL, Relational Graph, QBE & Optional Parameters:** Click **+ View** to author single-source (`SQL_QUERY`) or cross-source (`CROSS_SOURCE_SQL`) views across SQL, REST, `ds://`, Programmatic, File, Git, and system tables (the View name is its single output name everywhere, and column/attribute names with spaces or punctuation are properly quoted across SQL, Graph, QBE, and Liquibase migrations). Switch live between **SQL**, **Relational Graph** (icons-on-strings visual algebra pipeline with Tutorial D readout and per-node query result previews), and **Query-by-Example (QBE)** tabular skeletons—if switching to a mode would lose part of the definition, the UI warns and asks for confirmation while still letting you choose another mode. Views can also define optional typed **Parameters** (`:paramName` placeholders, configured manually or auto-detected via **Detect from Query**): opening a parametrised View prompts the user (`#view-params-modal`) for parameter values, exposes inline parameter controls above the grid, and supports direct invocation via `ds://<cell-id>/views/<name>?param=value`, `POST /api/v1/views/:id/invoke`, `GET /api/v1/views/:id/rows?param.<name>=...`, and MCP (`list_rows` `queryParams`). Views can be evaluated live or persisted as editable SQLite materializations with **Recompute View** and **Edit View** (distinct from **Reload Grid**, which re-fetches the currently stored rows/schema into the UI).
- **Grid-Based Forms, Visual Designer, Master-Detail Subforms, Polyglot Code-Behind, Parametric View Write Targets & Field Lookups (`ds://<cell-id>/forms/<name>`):** Click **+ Form** (or **Create Form** in any table/View toolbar) to design spreadsheet-grid layouts (`FormService` / `FormGridDataProvider`, also inspectable and editable directly as `forms` and `form:<id>` virtual datasources) with merged cells, resizable rows/columns, nested single-card and tabular subforms (including parameterized View subforms), reactive formulas (`SUBFORM_SUM`, etc.), conditional `visibleWhen`/`readOnlyWhen`/`requiredWhen` rules, validation, server/client filtering/sorting/pagination, and record list split view:
  - **Master-Detail Subforms & Safe Predicate Filtering (`SubformQueryService`, `FormPredicateEvaluator`):** Restrict embedded subform records from parent record values using **Foreign Key Relationship** (`FOREIGN_KEY` — discovering inbound child FKs, outbound parent FKs, self-referencing FKs, and View write-target FKs via `GET /api/v1/forms/related-tables`), **Attribute Value Mapping** (`FIELD_MAPPING` — arbitrary parent-to-child column mappings or `param.<name>` bindings onto parametric View subforms), or **Restricting Predicate Expression** (`PREDICATE` — zero-eval expression engine across Java and `form-expr.js` supporting `$parent.<attr>`, `$parent.[Attr Name]`, `PARENT('attr')`, child attributes, comparisons, `IN`/`LIKE`/`IS [NOT] NULL`, and logical operators, plus optional extra predicates in FK/mapping modes). Changes to parent fields referenced by mappings or predicates live-refresh embedded subforms (`POST /api/v1/forms/subforms/query`, `POST /api/v1/forms/:id/subforms/query`), subform inserts/updates support View `writeTargets`, and the Cell Inspector includes visual mapping/FK/predicate builders with a **Test Restriction** preview button.
  - **Polyglot Code-Behind-Forms (`FormCodeBehindPlugin`):** Attach code-behind handlers implemented in **Java** (`jvm-inprocess`, `jvm-container`, or Git-compiled artifacts), **Python**, or **Node.js** using VBA/VB-style event conventions (`form_Open`, `form_Current`, `form_BeforeInsert`, `form_BeforeUpdate`, `<field>_Change`, `<widget>_Click` via the `CODE_BEHIND` button action, or explicit `handlerName`). Includes `DESCRIBE` introspection, starter code scaffolding & Git commit/build (`/api/v1/forms/:id/code-behind/{describe,scaffold}`), event dispatch (`/api/v1/forms/:id/events`), dynamic widget patches (`WidgetStatePatch`), value updates without feedback loops, field errors, imperative UI commands (`FormCommand`), and `Edit in Git`.
  - **Parametric View Forms & Mutable Write Targets (`FormViewWriteService`):** Bind a form to a read-only or parameterized **View** (`views/<name>`, with default `viewParameters` and `ds://...?param=value` query params), open directly into the form with inline `#form-view-params-bar` parameter controls (focusing the first missing required parameter instead of blocking with a popup dialog, while keeping **Parameters…** `#view-params-modal` available on demand), auto-detect writable base tables (`/api/v1/forms/view-write-targets`), merge editability/PKs/lookups into `/api/v1/forms/:id/resolved-schema`, and save or delete records back to one or more mutable datasources through `GuardedMutationService` via `/api/v1/forms/:id/records/{save,delete}` (firing `BEFORE_*`/`AFTER_*` hooks and refreshing materialized Views automatically).
  - **Popup Text Editor on Multi-line / String Form Fields:** String (`TEXT_INPUT`), multi-line (`TEXT_AREA`), and tabular subform string cells provide the `.form-text-edit-btn` trigger (`F2` / `Alt+Enter`, plus double-click on `.is-multiline` previews with `⏎`) opening `#text-cell-modal` (`TxtEditorController`) for multi-line editing and read-only inspection.
  - **Datasource Lookups & Custom Form-Field Lookups (`FormFieldLookup`):** Form fields bound to columns with datasource lookups or FKs automatically expose selectable options (for both `LOOKUP` selects and regular `TEXT_INPUT`/`NUMBER_INPUT`/`UUID_INPUT` inputs via a searchable lookup popover and live display hint). Each field's Cell Inspector **Field Lookup** section (`AUTO`, `NONE`, `STATIC`, `TABLE`, `CODE`, `allowCustomValue`, plus **Test Lookup**) lets designers inherit, disable (`NONE`), or define custom static, cross-datasource table, or polyglot plugin lookups on individual form fields.
- **Standalone & Deployable Applications (`ds://<cell-id>/apps/<app-id>`):** Define applications anchored by a required initial `homeFormId`, an optional ordered list of navigable `formIds`, an optional ordered list of navigable `reportIds`, SemVer release history (`ApplicationVersionSupport`, `ApplicationRelease`), and an optional custom or auto-generated application icon (`ApplicationService`, `ApplicationIconSupport`, `ApplicationGridDataProvider`). Manage them from the sidebar **Applications** section (**+ App**, **Deploy**, **Edit**, **Release**, **Launch App**, **Export .dsapp.zip**, **Standalone ZIP**, **Push to Cell**, **App Forms DS**, **Delete**) or directly as system datasources under **Datasources → System** (`applications` with `Applications`, `Application_Forms`, `Application_Reports`, & read-only `Application_Releases`, and per-app `app:<id>` with `Application`, `Forms`, `Reports`, & read-only `Releases`, participating in Views, `ds://` sharing, and MCP):
  - **Uploadable & Auto-Generated Application Icons (`ApplicationIconSupport`):** In **Edit Application** / **+ App**, upload (or drag-and-drop) custom SVG, PNG, JPEG, WebP, GIF, or ICO icons (up to 512 KB, with strict XML XXE & XSS sanitization on SVG uploads) or click **Auto-Generate** / **Shuffle** to synthesize crisp dual-tone gradient SVG icons with configurable styles (`auto`, `badge`, `glyph`, `monogram`, `geometric`), 12 vector motifs, shapes (`rounded`, `circle`, `square`), initials, and colors. Icons display as sidebar thumbnails, in the Application detail card, and as the Application Player header icon and browser tab favicon, and are exported automatically as `icon.<ext>`, `icon.png`, and `icon.ico` inside `.dsapp.zip` and standalone bundles.
  - **Application Player (`/apps/<appId>` or `/` in Standalone Mode):** Rendered by `app.html` + `app-runner.js` using `FormsController({ appMode: true })` and shared `app/report-renderer.js` with **zero** workbench, sidebar, `ds://` location bar, table grids, or form/report designer controls, plus header **Home** / **Back** / form & summary report navigation (backed by SPA History API routes `/apps/<appId>/forms/<id>`, `/apps/<appId>/reports/<id>`, or `/forms/<id>`, `/reports/<id>` in standalone mode), interactive Plotly 2D/3D report viewing with runtime filter/parameter controls and PDF/DOCX/DOC/HTML/JSON export, and optional `readOnly: true` kiosk mode that also disables record creation/editing/deletion.
  - **Installable Browser SPAs / Progressive Web Apps (`PwaSupport`, `app/pwa.js`):** Both The Datasheet Workbench (`/`, `/manifest.webmanifest`, `/sw.js`, `/icons/datasheet-icon-*.png`, supporting `web+ds://` deep links via `?uri=`) and every hosted (`/apps/<appId>/manifest.webmanifest`, `/apps/<appId>/sw.js`) or standalone (`/manifest.webmanifest`, `/sw.js`) Application are independently installable in modern browsers as standalone SPAs. `PwaSupport` generates scoped Web App Manifests (including app shortcuts and configurable `pwaShortName`, `pwaDisplay`, `pwaThemeColor`, `pwaBackgroundColor`, and `pwaCategories` properties editable in **+ App** / **Edit Application**), dynamically rasterized `any` and `maskable` PNG app icons (`/apps/<appId>/icons/icon-{180,192,512}.png` and `icon-maskable-{192,512}.png`), server-injected `<meta>`/`<link>` tags, and isolated app-scoped Service Workers for offline shell caching, while `app/pwa.js` provides install prompts (**Install App** button and Safari Add-to-Dock/Home Screen guidance) and dynamic `<meta name="theme-color">` Light/Dark synchronization.
  - **Standalone Bundled Engine (`--app <appId>` / `DATASHEET_STANDALONE_APP`) & Packaging:** Export a portable `.dsapp.zip` bundle (`GET /api/v1/applications/:id/package/bundle`), deploy it locally (`POST /api/v1/applications/deploy`, in `MERGE_ACTIVE` or `DATASHEET` mode, or at startup via `--deploy-app <path>` / `--seed-dir <bundleOrDir>`) or push it to a peer Cell (`/api/v1/applications/:id/deploy-remote`), export a self-contained runnable archive (`GET /api/v1/applications/:id/package/standalone` with `run.sh`, `run-server.sh`, `run.cmd`, `run-server.cmd`), or build native platform installers (`_Deployment/buildProduct.sh --app-bundle <dsapp.zip>` or `--app-id <id>`, automatically embedding bundled `icon.png` / `icon.ico` assets when present). When `--app <appId>` is active, `CellRouter` serves `app.html` at `/` and rejects workbench, design, DDL, MCP, and disallowed form/report requests with HTTP `403` (`STANDALONE_APP_MODE`).
- **Summary Reports, 2D/3D Charts, Multi-Format Export & Report-as-Datasource (`ds://<cell-id>/reports/<id>`):** Click **+ Report** (or **Create Report** in any table/View grid toolbar) to build and execute flexible analytical reports (`ReportService`, `ReportExecutionEngine`, `ReportExportService`, `ReportGridDataProvider`):
  - **Rich Structure, Breakpoints & KPIs:** Define page headers and footers with token interpolation (`{{report.title}}`, `{{datasource}}`, `{{table}}`, `{{date}}`, `{{rowCount}}`, `{{agg:SUM(field)}}`, `{{page}}`/`{{pages}}`), computed columns & safe zero-eval expressions, currency/percent/date/number formatting, multi-level grouping breakpoints with custom group headers and subtotals, configurable top/bottom/both KPI `ReportSummaryBar` strips, and composable sections (`TITLE_BANNER`, `KPI_SUMMARY_BAR`, `RICH_TEXT` Markdown narratives, `DETAIL_TABLE`, `SUMMARY_TABLE`, `CHART`, `SUB_DATASET_TABLE` for secondary datasources, `PAGE_BREAK`, and `DIVIDER`).
  - **22 Built-In 2D & 3D Chart Types:** Render interactive client charts using the bundled offline `plotly.js` WebJar (`/vendor/plotly.min.js`, with WebGL 3D camera support, automatic Light/Dark theme sync via `MutationObserver`, and PNG fallback) plus static high-DPI server images via JFreeChart (16 2D types: `BAR`, `HORIZONTAL_BAR`, `STACKED_BAR`, `LINE`, `AREA`, `STACKED_AREA`, `PIE`, `DONUT`, `SCATTER`, `BUBBLE`, `HISTOGRAM`, `RADAR`, `WATERFALL`, `BOX`, `HEATMAP`, `GAUGE`) and perspective Java2D 3D projection (6 3D types: `BAR_3D`, `STACKED_BAR_3D`, `PIE_3D`, `SURFACE_3D`, `SCATTER_3D`, `LINE_3D`).
  - **Multiple Output Formats:** Render live previews (`POST /api/v1/reports/:id/preview`), individual chart PNGs (`GET /api/v1/reports/:id/charts/:chartId.png`), vector/print **PDF** (via OpenHTMLToPDF + Apache PDFBox), **DOCX** (via Apache POI `XWPFDocument` with styled tables and embedded high-DPI charts), **DOC** (Word-compatible MHTML multi-part archive), standalone/interactive **HTML** (with optional embedded Plotly bundle), and structured **JSON** via `/api/v1/reports/:id/render?format=pdf|docx|doc|html|json` or MCP `manage_report`.
  - **Programmatic Query & Modification:** Every report definition is projected as writable system datasources under **Datasources → System**: **`reports`** (`Reports`, `Report_Columns`, `Report_Breakpoints`, `Report_Sections`, `Report_Charts`) and per-report **`report:<id>`** (`Report`, `Columns`, `Breakpoints`, `Sections`, `Charts`), usable across REST, Cross-Source Views, `ds://` feeds, Grid edits, and MCP.
- **Share & Link `ds://` Resources:** Click **+ Share** (or **Share ds://** in the toolbar) to expose any datasource as a policy-governed `ds://<cell-id>/resources/<name>` feed, and click **+ Link** under **Linked ds://** to discover and mount remote or local `ds://` resources as `ds:<id>`.
- **Cell Logic Runtimes & Git Commit Artifacts:** Click **Runtimes** in the **Logic** sidebar section to inspect loaded plugins across `jvm-inprocess`, `jvm-container`, `python`, and `js`, register worker nodes dynamically, or compile/load Git-commit-pinned `.java`/`.jar`/`.py`/`.js` artifacts.
- **Offline IAM / JWT Authentication:** Click **IAM** in the sidebar header to inspect authentication status (`HS256`/`RS256`/`ES256`, roles/permissions) and apply a Bearer JWT when `DATASHEET_AUTH_ENABLED=true`.
- **Hosted REST Endpoints & System Datasources (`cell:system`, `forms`/`form:*`, `applications`/`app:*`, `reports`/`report:*`):** Expand **System** under **Datasources** in the sidebar to inspect all Cell system datasources directly as grids: **`cell:system`** (`Endpoints`, `Hooks`, `Plugins`, `Types`, `Datasources`, `Datasheets`, `Rest_Operations`, `Exposed_Resources`, `Peers`, and `Transactions`), **`forms`** (`Forms`, `Form_Columns`, `Form_Rows`, `Form_Cells`, plus nested per-form **`form:<id>`** groups with `Form`, `Columns`, `Rows`, `Cells`), **`applications`** (`Applications`, `Application_Forms`, `Application_Reports`, read-only `Application_Releases`, plus nested per-app **`app:<id>`** groups with `Application`, `Forms`, `Reports`, read-only `Releases`), and **`reports`** (`Reports`, `Report_Columns`, `Report_Breakpoints`, `Report_Sections`, `Report_Charts`, plus nested per-report **`report:<id>`** groups with `Report`, `Columns`, `Breakpoints`, `Sections`, `Charts`). Manage and live-invoke `/endpoints/*` routes (`PLUGIN`, `SQL`, and `TABLE_RESOURCE`) in the inline **Try** drawer and inspect the generated **OpenAPI 3.1** specification.
- **Git-as-a-Database:** Browse `git:cell-logic / Commits`, `Branches`, and `Source_Files` in the same grid; editing and committing `endpoints.json` automatically hot-reloads the Cell's hosted REST routes, and `.java`/`.py`/`.js` commits can be compiled or extracted and pinned directly on hooks and endpoints.

### Example `curl` Commands

```bash
# Inspect Cell identity, Engine/SDK versions, active datasheet, SQL/REST/ds:///derived datasources, hosted endpoints, Git repos, and hooks
curl http://localhost:8080/api/v1/version
curl http://localhost:8080/api/v1/cell/info

# List persisted Datasheet workspaces
curl http://localhost:8080/api/v1/datasheets

# Reflect unified schema & attached plugins for Inventory
curl http://localhost:8080/api/v1/datasources/inventory/tables/Inventory/schema

# Attempt a >20% price hike (rejected with HTTP 422 by PriceGuardPlugin)
curl -i -X PATCH http://localhost:8080/api/v1/datasources/inventory/tables/Inventory/rows/1 \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

# Request rows encoded as binary CBOR or MessagePack
curl -s "http://localhost:8080/api/v1/datasources/inventory/tables/Inventory/rows?format=cbor" --output rows.cbor
curl -s -H "Accept: application/msgpack" http://localhost:8080/api/v1/datasources/inventory/tables/Inventory/rows --output rows.mpk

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

# Subscribe to live SSE grid push events or check lightweight 204 heartbeat
curl -N "http://localhost:8080/api/v1/stream/events"
curl -i http://localhost:8080/api/v1/heartbeat

# Open an interactive SQL session and execute ad-hoc SQL against 'inventory'
SID=$(curl -s -X POST http://localhost:8080/api/v1/datasources/inventory/sql-sessions -H "Content-Type: application/json" -d '{}' | jq -r .sessionId)
curl -X POST "http://localhost:8080/api/v1/datasources/inventory/sql-sessions/$SID/execute" \
  -H "Content-Type: application/json" \
  -d '{"sql": "SELECT sku, name, price FROM Inventory ORDER BY price DESC"}'

# Distributed 2PC across local XA/JDBC branches & peer Cells
TX_ID=$(curl -s -X POST http://localhost:8080/api/v1/transactions -H "Content-Type: application/json" -d '{}' | jq -r .txId)
curl -X POST http://localhost:8080/api/v1/transactions/$TX_ID/enlist -H "Content-Type: application/json" -d '{"participantUri": "ds://peer-cell"}'
curl -X POST http://localhost:8080/api/v1/datasources/inventory/tables/Inventory/rows -H "Content-Type: application/json" -H "X-Datasheet-Tx: $TX_ID" -d '{"sku":"SKU-2PC","name":"Distributed Item","category":"Hardware","price":50,"stock":10,"status":"Active"}'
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

# Mount a CSV, TXT, or Excel file datasource (with optional per-tab start row/column offsets) and query its rows
curl -X POST http://localhost:8080/api/v1/files \
  -H "Content-Type: application/json" \
  -d '{"id": "notes-txt", "filePath": "files/notes.txt", "createIfMissing": true}'
curl http://localhost:8080/api/v1/files/notes-txt/tables/notes/rows
curl -X POST http://localhost:8080/api/v1/files \
  -H "Content-Type: application/json" \
  -d '{"id": "report-wb", "filePath": "/path/to/report.xlsx", "sheetOffsets": {"Quarterly": {"startRow": 4, "startColumn": 2}, "Targets": {"startRow": 2, "startColumn": "C"}}}'

# Expose inventory as a ds:// resource and inspect cell:system tables
curl -X POST http://localhost:8080/api/v1/resources \
  -H "Content-Type: application/json" \
  -d '{"datasourceId": "inventory", "resourceName": "inventory-feed", "includedTables": ["Inventory"]}'
curl http://localhost:8080/api/v1/system/tables

# View Git commit history as a grid result set
curl http://localhost:8080/api/v1/logic/repos/cell-logic/commits

# Rename a datasource (SQL, REST, DS, VIEW, or GIT), update internal references, and inspect recorded renames
curl -X POST http://localhost:8080/api/v1/datasources/inventory/rename \
  -H "Content-Type: application/json" \
  -d '{"newId": "inventory-db"}'
curl http://localhost:8080/api/v1/datasources/renames

# Create and invoke a parameterized View (live or materialized)
curl -X POST http://localhost:8080/api/v1/views \
  -H "Content-Type: application/json" \
  -d '{"id": "stock-by-category", "kind": "SQL_QUERY", "sourceDatasourceId": "inventory", "sql": "SELECT sku, name, stock FROM Inventory WHERE category = :category AND stock <= :max_stock", "parameters": [{"name": "category", "type": "STRING", "required": true}, {"name": "max_stock", "type": "INTEGER", "required": true, "defaultValue": "100"}]}'
curl -X POST http://localhost:8080/api/v1/views/stock-by-category/invoke \
  -H "Content-Type: application/json" \
  -d '{"paramValues": {"category": "Hardware", "max_stock": 50}}'

# Generate a form backed by a View with auto-detected mutable write targets, invoke code-behind events, & save a record
curl -X POST http://localhost:8080/api/v1/forms/generate \
  -H "Content-Type: application/json" \
  -d '{"id": "stock-form", "datasourceId": "views", "tableName": "stock-by-category", "save": true}'
curl -X POST http://localhost:8080/api/v1/forms/stock-form/events \
  -H "Content-Type: application/json" \
  -d '{"eventType": "WIDGET_CLICK", "widgetId": "btnApplyDiscount", "values": {"price": 100.0}}'
curl -X POST http://localhost:8080/api/v1/forms/stock-form/records/save \
  -H "Content-Type: application/json" \
  -d '{"isNewRecord": false, "primaryKey": "1", "values": {"id": 1, "stock": 42}, "viewParams": {"category": "Hardware", "max_stock": 50}}'

# Discover inbound/outbound/self FK relationships and query master-detail subform rows with FK, attribute mapping, or predicate filtering
curl "http://localhost:8080/api/v1/forms/related-tables?datasourceId=inventory&tableName=Orders"
curl -X POST http://localhost:8080/api/v1/forms/subforms/query \
  -H "Content-Type: application/json" \
  -d '{"parentDatasourceId": "inventory", "parentTableName": "Orders", "subform": {"formId": "orderitems-subform", "linkMode": "PREDICATE", "predicate": "order_id == $parent.id && quantity >= 25"}, "parentValues": {"id": 1}}'

# Create an Application, auto-generate or upload an icon, query applications & app:<id> datasources, export a .dsapp.zip or standalone ZIP, and deploy locally or remotely
curl -X POST http://localhost:8080/api/v1/applications \
  -H "Content-Type: application/json" \
  -d '{"id": "floor-kiosk", "name": "Floor Kiosk", "homeFormId": "inventory-manager-cb", "formIds": ["inventory-manager-cb", "quick-quote-calculator"], "versionBumpMode": "patch", "showNavigation": true, "readOnly": false}'
curl -X POST http://localhost:8080/api/v1/applications/floor-kiosk/icon/generate \
  -H "Content-Type: application/json" \
  -d '{"style": "badge", "symbol": "boxes", "shape": "rounded"}'
curl -X PUT http://localhost:8080/api/v1/applications/floor-kiosk/icon \
  -H "Content-Type: image/png" --data-binary @my-icon.png
curl "http://localhost:8080/api/v1/applications/floor-kiosk/icon?format=png&size=256" --output floor-kiosk-icon.png
curl -X POST http://localhost:8080/api/v1/applications/floor-kiosk/release \
  -H "Content-Type: application/json" \
  -d '{"bump": "auto", "notes": "Initial kiosk release"}'
curl http://localhost:8080/api/v1/applications/floor-kiosk/releases
curl http://localhost:8080/api/v1/applications/tables/Applications/rows
curl http://localhost:8080/api/v1/applications/tables/Application_Releases/rows
curl http://localhost:8080/api/v1/applications/operations-portal/tables/Forms/rows
curl -s "http://localhost:8080/api/v1/applications/operations-portal/package/bundle?bump=none" --output operations-portal.dsapp.zip
curl -s http://localhost:8080/api/v1/applications/operations-portal/package/standalone --output operations-portal-standalone.zip
curl -X POST "http://localhost:8080/api/v1/applications/deploy?mode=MERGE_ACTIVE" \
  -H "Content-Type: application/zip" --data-binary @operations-portal.dsapp.zip
curl -X POST http://localhost:8080/api/v1/applications/operations-portal/deploy-remote \
  -H "Content-Type: application/json" \
  -d '{"targetCellUrl": "http://127.0.0.1:8081", "mode": "DATASHEET", "targetDatasheetId": "ops-prod", "activate": true}'

# Generate, preview, query as datasources, and export Summary Reports (PDF, DOCX, DOC, HTML, PNG charts)
curl -X POST http://localhost:8080/api/v1/reports/generate \
  -H "Content-Type: application/json" \
  -d '{"id": "orders-exec", "datasourceId": "inventory", "tableName": "Orders", "groupByField": "status", "includeCharts": true, "save": true}'
curl -s "http://localhost:8080/api/v1/reports/inventory-executive-summary/render?format=pdf" --output inventory-summary.pdf
curl -s "http://localhost:8080/api/v1/reports/finance-budget-analysis/render?format=docx" --output finance-budget.docx
curl -s "http://localhost:8080/api/v1/reports/inventory-executive-summary/render?format=doc" --output inventory-summary.doc
curl -s "http://localhost:8080/api/v1/reports/stock-3d-analytics/render?format=html&embedPlotlyScript=true" --output stock-3d.html
curl -s "http://localhost:8080/api/v1/reports/stock-3d-analytics/charts/stock-scatter3d.png?dark=true" --output scatter3d.png
curl http://localhost:8080/api/v1/reports/tables/Reports/rows
curl http://localhost:8080/api/v1/reports/inventory-executive-summary/tables/Charts/rows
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

- **49 MCP Tools:**
  - *Datasheet Workspaces:* `list_datasheets`, `create_datasheet`, `mount_datasheet`, `switch_datasheet`
  - *Discovery & Datasource Lifecycle:* `get_cell_info`, `list_datasources`, `create_sqlite_datasource`, `register_sql_datasource`, `register_rest_datasource`, `register_programmatic_datasource`, `register_file_datasource`, `import_openapi_datasource`, `create_derived_datasource`, `update_derived_datasource`, `translate_derived_definition`, `refresh_derived_datasource`, `delete_derived_datasource`, `edit_datasource`, `rename_datasource`, `unregister_datasource`
  - *Schema, Types, Migrations & Lookups:* `list_tables`, `get_table_schema`, `create_table`, `add_column`, `manage_table_schema`, `manage_schema_migrations`, `manage_column_lookup`, `manage_datasheet_types`
  - *Forms & Polyglot Code-Behind:* `manage_form` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `generate_from_table`, `related_tables`, `query_subform`, `suggest_write_targets`, `list_code_behind_plugins`, `invoke_event`, `scaffold_code_behind`, `save_record`, `delete_record`)
  - *Standalone & Deployable Applications:* `manage_application` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `release`, `list_releases`, `set_icon`, `generate_icon`, `clear_icon`, `export_bundle`, `export_standalone`, `deploy`, `deploy_remote`)
  - *Summary Reports & 2D/3D Visualizations:* `manage_report` (`list`, `get`, `create`, `update`, `rename`, `duplicate`, `delete`, `generate_from_table`, `preview`, `render` for `html`/`pdf`/`docx`/`doc`/`json`)
  - *Hook-Guarded Data & Queries:* `list_rows`, `get_row`, `insert_row`, `update_row`, `delete_row`, `query_sql`, `invoke_rest_action`
  - *Sharing, Endpoints, Hooks, Git & Runtimes:* `expose_resource`, `discover_peer_resources`, `link_ds_resource`, `list_endpoints`, `manage_endpoint`, `invoke_endpoint`, `manage_plugin_hook`, `git_file`, `build_git_artifact`, `manage_workers`
  - *Distributed Transactions:* `manage_transactions`
- **MCP Resources & Templates (`ds://`):** `ds://<cellId>/info`, `ds://<cellId>/datasheet`, `ds://<cellId>/endpoints/openapi.json`, `ds://<cellId>/datasheets/{datasheetId}`, `ds://<cellId>/{datasourceId}/{tableName}/schema`, `ds://<cellId>/{datasourceId}/{tableName}/rows` (including `forms`, `applications`, `reports`, and `cell:system`), `ds://<cellId>/reports/{reportId}`, `ds://<cellId>/views/{viewName}/(schema|rows)`, and `ds://<cellId>/git:{repo}/files/{+path}`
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
  java -jar engine/target/datasheet-engine-0.1.0-SNAPSHOT-all.jar --noopen --daemon
```

## Configuration (Environment Variables)

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_CELL_ID` | `local-cell` | Unique identifier of this Cell |
| `DATASHEET_HOST` | `127.0.0.1` | HTTP bind address (defaults to loopback for safety; set `0.0.0.0` explicitly for remote access) |
| `DATASHEET_PORT` | `8080` | HTTP listen port (`0` ephemeral when `--mcp-stdio` is active and unset) |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Root data directory storing `datasheets/<id>/` directories (`manifest.json`, `db/`, `repos/`, `derived/`, `migrations/`), `datasheets/registry.json`, `iam-policies.json`, and compiled artifact caches |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed multi-datasource demo (`inventory`, `finance`, `rest:*`, `ds:*`, `prog:*`, 5 SQL/Graph/QBE/parametric Views, 11 master-detail/code-behind/View/unbound Forms, 5 Applications [`operations-portal`, `finance-console`, `warehouse-kiosk`, `quote-calculator`, `work-notes-desk`], 8 Summary Reports (`inventory-executive-summary`, `finance-budget-analysis`, `stock-3d-analytics`, `warehouse-stock-heatmap`, `orders-fulfillment-trends`, `fx-currency-exposure`, `pricing-distribution-stats`, `system-governance-catalog`), `git:cell-logic` & `git:ops-policies`, and 8 endpoints) on startup |
| `DATASHEET_SEED_DIR` | *(empty)* | Bundled seed datasheet directory, extracted application bundle directory, or `.dsapp.zip` archive copied when `--data-dir` is empty (`--seed-dir` / `-Ddatasheet.seed.dir`) |
| `DATASHEET_STANDALONE_APP` | *(empty)* | Lock Cell Engine into standalone form-only application mode for `<appId>` at `/` (`--app` / `--standalone-app` / `-Ddatasheet.standalone.app`) |
| `DATASHEET_DEPLOY_APP` | *(empty)* | Auto-deploy a `.dsapp.zip` application bundle or extracted bundle directory on startup (`--deploy-app` / `-Ddatasheet.deploy.app`) |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Comma-separated base URL(s) of `ds-runtime-jvm` container worker(s) |
| `DATASHEET_PYTHON_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-python` worker(s) |
| `DATASHEET_JS_WORKER_URL` | *(empty)* | Comma-separated base URL(s) of `ds-runtime-js` worker(s) |
| `DATASHEET_AUTH_ENABLED` | `false` | Require verified Bearer JWT tokens (`HS*`, `RS*`, `ES*`) and enforce RBAC policies across REST, `/endpoints/*`, `ds://`, WS/SSE, and MCP |
| `DATASHEET_JWT_SECRET` | *(empty)* | Shared HMAC secret for `HS256`/`HS384`/`HS512` offline JWT verification |
| `DATASHEET_JWT_PUBLIC_KEY` / `_FILE` | *(empty)* | PEM public key (inline or path) for `RS*` / `ES*` offline JWT verification |
| `DATASHEET_JWKS_JSON` / `_FILE` | *(empty)* | Offline JWKS JSON (inline or path; also auto-loads `<dataDir>/jwks.json`) |
| `DATASHEET_CORS_ORIGINS` | *(empty — same-origin)* | Comma-separated allowed CORS and MCP HTTP `Origin` values (`--cors-origins`) |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret sent/verified via `X-Worker-Secret` between Cell Engine and polyglot workers |
| `DATASHEET_JWT_ISSUER` / `_AUDIENCE` | *(empty)* | Expected `iss` / `aud` claim validation when configured |
| `DATASHEET_MCP_STDIO` | `false` | Run MCP JSON-RPC 2.0 over `stdin`/`stdout` (equivalent to `--mcp-stdio`) |
| `DATASHEET_OPEN_BROWSER` | `true` | Automatically open the UI URL in the default browser on startup (set to `false` or pass `--noopen` to disable; ignored in `--mcp-stdio` mode) |
| `DATASHEET_DAEMON` | `false` | Keep the backend running after the frontend closes (equivalent to `--daemon`; by default the backend closes when the frontend closes) |

Worker processes also accept `DATASHEET_WORKER_HOST` (default `127.0.0.1`; `0.0.0.0` inside container Dockerfiles), `DATASHEET_WORKER_PORT`, `DATASHEET_WORKER_SECRET`, `DATASHEET_PLUGIN_DIR`, `DATASHEET_BUILTIN_PLUGIN_DIR` (Python/JS), `DATASHEET_CELL_ID`, `DATASHEET_CELL_API_URL` (fallback if `X-Cell-Api-Url` header is omitted), and `DATASHEET_AUTH_TOKEN`.

JDBC URLs/credentials (including `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}`, and datasource-scoped `${<DATASOURCE_ID>_*}` names such as `${ANALYTICS_PG_DB_PASSWORD}`) and external REST tokens/headers support `${ENV_VAR}` and `${ENV_VAR:default}` placeholders resolved from environment variables or JVM system properties.

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
