---
layout: default
title: Getting Started
nav_order: 2
---

# Getting Started and First Tour

You can start using The Datasheet as a standalone visual desktop application with **no coding, command line, or AI setup required**, or launch it headless from the terminal or Docker for API, GitOps, and governed MCP workflows:

- **Desktop App & Guided Workbench Tour (Recommended for most users):** Begin right below at [Step 1 — Install or Build The Datasheet](#step-1---install-or-build-the-datasheet) to download the pre-built macOS, Windows, or Linux app (Java runtime included) and tour tables, spreadsheets, visual queries, forms, and reports in your browser.
- **Headless, GitOps & Governed MCP (Platform & Software Engineers):** Jump directly to the [60-Second AI Governance Quickstart](#60-second-ai-governance-quickstart) to mount `deploy/gitops-example/` over HTTP, Docker Compose, or `--mcp-stdio` with `SitePlugin` hook enforcement, staged approvals, and `Mcp_Audit` logging.

---

## Step 1 - Install or Build The Datasheet

Choose either a pre-built platform package or a source build.

### Option A: Download a Pre-Built Release from GitHub

Download the package for your operating system and CPU architecture from [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest). For everyday desktop use, choose the **Desktop Application Package** column (no separate Java install or terminal commands required); the right-hand column is for headless server, CLI, and MCP deployments.

| Platform | Desktop Application Package | Server / CLI / MCP Archive |
| --- | --- | --- |
| macOS (Apple Silicon) | `Datasheet-<version>-macos-aarch64.dmg` | `Datasheet-<version>-macos-aarch64-server.tar.gz` |
| macOS (Intel) | `Datasheet-<version>-macos-x64.dmg` | `Datasheet-<version>-macos-x64-server.tar.gz` |
| Linux (x86_64 / ARM64) | `Datasheet-<version>-linux-{x64,aarch64}.tar.gz` | `Datasheet-<version>-linux-{x64,aarch64}-server.tar.gz` |
| Windows (x86_64 / ARM64) | `Datasheet-<version>-windows-{x64,aarch64}.zip` | `Datasheet-<version>-windows-{x64,aarch64}-server.zip` |

Every release also includes **`SHA256SUMS.txt`** so you can verify downloaded archives. Packages bundle a custom JRE, so you do **not** need a separate Java installation:

- **macOS:** Drag `Datasheet.app` to Applications and open it.
- **Linux:** Extract the archive and run `./Datasheet`.
- **Windows:** Extract the archive and run `Datasheet.exe`.

By default, packaged desktop apps store user workspaces in `~/.datasheet-data`.

#### Verify Your Download (Optional)

Place the downloaded archive and `SHA256SUMS.txt` in the same directory, then run:

- **macOS:**
  ```bash
  shasum -a 256 --ignore-missing -c SHA256SUMS.txt
  ```
- **Linux:**
  ```bash
  sha256sum --ignore-missing -c SHA256SUMS.txt
  ```
- **Windows (PowerShell):**
  ```powershell
  Get-FileHash Datasheet-<version>-windows-x64.zip -Algorithm SHA256
  ```
  Compare the printed hash against the matching line in `SHA256SUMS.txt`.

#### First-Launch Notes (macOS and Windows)

Pre-built GitHub releases are currently unsigned, so your OS may show a security prompt on first launch — you can approve it directly in the UI without using Terminal:

- **macOS (Gatekeeper):** Open **System Settings → Privacy & Security** and click **Open Anyway**. *(Command-line alternative: remove the quarantine attribute with `xattr -cr /Applications/Datasheet.app`.)*
- **Windows (SmartScreen):** On the *"Windows protected your PC"* prompt, click **More info** and then **Run anyway**.

### Option B: Build from Source

Prerequisites:

- **Java JDK 25** (matching `<maven.compiler.release>` in `pom.xml`)
- **Apache Maven**
- **Python 3** and **Node.js** *(optional)* — automatically launched on loopback when available so you can run Python and JavaScript plugins locally
- **Docker** *(optional)* — only needed if you want to run multi-language workers in isolated containers

Clone and build all modules (`sdk`, `worker`, and the shaded engine JAR; omit `-DskipTests` to run the full test suite):

```bash
git clone https://github.com/DaveVoorhis/Datasheet.git
cd Datasheet
mvn clean install -DskipTests
```

Start your local Site (replace `<version>` with the version built in `datasheet/target/`, for example `0.15.0`):

```bash
java -jar datasheet/target/datasheet-<version>-all.jar
```

When launched from the JAR, workspaces are stored under `./.datasheet-data` unless you pass `--data-dir <path>` or set `DATASHEET_DATA_DIR`.

### What Happens on Launch?

On default startup, The Datasheet:

1. Displays a native splash screen and an early startup progress page (disable with `--no-splash` or `DATASHEET_SPLASH=false`).
2. Seeds an instructional demo datasheet (a sample inventory, finance, and fulfillment workspace provided for demonstration only) on first launch when `--data-dir` is empty (disable with `--no-bootstrap` or `DATASHEET_BOOTSTRAP_DEMO=false`).
3. Binds the HTTP server to **`127.0.0.1:8080`** and opens **http://localhost:8080/** in your default browser (disable with `--noopen`).
4. Shuts down cleanly when the browser frontend closes (keep it running headless with `--noopen --daemon`).

To confirm the version from the command line without starting the server, run:

```bash
java -jar datasheet/target/datasheet-<version>-all.jar --version
```

---

## Step 2 - Understand the Workbench Layout

Once the browser finishes loading, the workbench is organized into three main areas:

![The Datasheet workbench layout showing the sidebar, location bar, toolbar, and Inventory grid](assets/screenshots/workbench-grid.png)

*The workbench layout with the `default` demo workspace open to `ds://local-site/datasheets/default/inventory/Inventory`.*

### Left Sidebar

- **Brand Header:** Shows the running Engine version badge (hover for SDK compatibility details), connection status badge, and the **IAM** button.
- **Datasheet Panel:** Switch which Datasheet is open in your browser tab using the dropdown (a Site can host multiple active Datasheets at once), create a blank or cloned Datasheet with **+ New**, or back up, migrate, mount, rename, or delete Datasheets with **Manage**.
- **Sidebar Search:** Filter any table, View, Form, Report, Application, endpoint, or code file instantly (`Esc` clears).
- **Datasources:** *(click **Migrate** in the header to copy/migrate tables, Views, or databases across sources and targets)*
  - **SQL Databases** (`+ Connect`, plus **`+ View`** and **`+ Proc`** on writable SQL databases)
  - **REST Datasources** (`+ Link`)
  - **Linked `ds://`** (`+ Link`)
  - **Programmatic** (`+ Mount`)
  - **Files** (`+ File`)
  - **Git-as-a-Database**
  - **Views** (`+ View`, organized into collapsible hierarchical groups)
  - **Updates** (`+ Update`, organized into collapsible hierarchical groups)
  - **System** (`site:system` internal registry tables, collapsed by default)
- **Forms** (`+ Form`), **Reports** (`+ Report`), and **Applications** (`Deploy`, `+ App`) — all supporting collapsible hierarchical groups.
- **APIs & Sharing:** **Shared via `ds://`** (`+ Share`) and **Hosted REST Endpoints**.
- **Code:** Live status indicator, **Edit** (opens the inline Code Workbench), **Debug** (live debugger panel), **IDE** (opens the `code/` folder in your local IDE or file manager), **Components** (`+`), **Hooks** (`+ Hook`), **Types**, and **Runtimes**.

You can drag (or use the keyboard on) the vertical divider to resize the sidebar, or click the chevron button to collapse it and maximize the grid area.

### Top Location Bar

- **Back / Forward / Home** navigation history buttons (`Alt+Left` / `Alt+Right`).
- **`ds://` URI Bar:** Displays the address of the active resource, supports autocomplete, and lets you jump directly to any resource with **Go** or copy its URI with **Copy**.
- **Install App:** Appears when your browser supports installing The Datasheet as a Progressive Web App (PWA).
- **Theme Toggle:** Switch between **Auto** (follows OS preference), **Light**, and **Dark** modes. All grids, editors, ERDs, and charts update automatically.

### Main Toolbar and Grid Bar

When viewing a table or View, the toolbar adapts to the active resource (showing buttons such as **Schema**, **ERD**, **SQL Session**, **+ Add Column**, **+ Add Row**, **Discard**, and **Commit Changes**). Directly beneath it, the grid bar gives you:

- Global search across all columns (`/` focuses the search box)
- **Filters** toggle for per-column filter expressions
- **Arrange sorted** (groups multi-column sorted columns side-by-side on the left) and **Reset columns**
- Quick actions (**Create Form**, **Create Report**, **Migrate Table** on SQL tables/views or **Migrate / Derive** on non-SQL sources, plus **Edit SQL View** / **To Datasheet View** / **Drop View** on SQL views and **To SQL View** on Datasheet Views)
- Live WebSocket/SSE sync pill (`Live`), running `Sum`/`Avg` selection stats, and **Pages** vs. **Infinite** scroll toggle

---

## Step 3 - Hands-On Tour of the Seeded Demo Workspace

> **Demonstration Only — Not a Core Product:** The Datasheet is a **general-purpose platform**, not an inventory, finance, or fulfillment product. The `default` demo datasheet is seeded by default solely for **instructional purposes** — to demonstrate what The Datasheet can do and help you learn how to use it. To start your own project, create a blank Datasheet via **+ New** in the sidebar, or disable demo seeding with `--no-bootstrap` (or `DATASHEET_BOOTSTRAP_DEMO=false`).

On first launch, The Datasheet creates the `default` workspace populated with realistic sample resources. Work through these five short stops in your browser to get a feel for the platform — stops 1 through 4 require no coding or command line, and stop 5 previews optional plugin code and hosted REST APIs.

### 1. Edit Data, Filter Rows and Trigger a Validation Hook

1. Under **Datasources → SQL Databases**, expand **`inventory`** and click **`Inventory`**.
2. Notice the live cell grid with typed columns, inline row editing, and cursor pagination.
3. Click in the global filter box (or press `/`) and try filtering by text, or enable the per-column filter row (**Filters**) and try expressions such as:
   - `<=50` on `stock` to find low-stock items
   - `10..100` on `price` for an inclusive range
   - `!Discontinued` on `status` to exclude values
   - `=null` or `!null` to check empty cells
4. Double-click a **`price`** cell and **more than double it** (or increase it by more than 20%), then click **Commit Changes**.
   - The edit is rejected with **HTTP 422** and an explanatory message from **`PriceGuardPlugin`**, which enforces a 20% maximum price increase across the UI, Forms, REST endpoints, and MCP.
5. Click **Discard**, or change the price by **10% or less**, and click **Commit Changes** to save cleanly.
6. Try clicking **+ Add Row** to stage a new row inline right inside the grid.

### 2. Inspect and Edit the Schema, ERD, SQL Views, Stored Routines and SQL Session

1. While viewing `inventory`, click **ERD** in the toolbar.
   - Explore the entity-relationship diagram for `Inventory`, `Locations`, `Suppliers`, `StockLevels`, `Orders`, and `OrderItems`.
   - Switch between **Detailed** and **Overview** modes, drag tables to arrange them, and try exporting to **HTML**, **PDF**, **DOCX**, **DOC**, or **SVG**.
   - On writable databases, try the **Editable ERD** tools right from the toolbar or by selecting a table: **`+ Table`**, **`+ Child Table`**, **`+ Column`**, **`+ FK`**, or **`Connect FK`** (press **`C`** to drag or click foreign keys between tables — including self-referential FKs), and click **`Migrations`** to inspect or revert Liquibase changeSets.
2. Expand **`fulfillment`** (a managed embedded H2 database built with Liquibase history) to explore:
   - **`Carriers`** (self-referential FK `parent_carrier_id`, `EMAIL` and `CURRENCY` custom type bindings, and `STATIC` `service_tier` lookup) and **`Shipments`** (auto-generated **UUID** primary key and `STATIC` `status` lookup).
   - Native **SQL Views**: **`ActiveShipments`** and **`CarrierCostSummary`** — open them as grids or click **Edit SQL View** to edit them in the SQL/Graph/QBE View Designer.
   - **Stored Routines**: **`CalculateFreightQuote`** (`FUNC`) and **`GetShipmentsByRegion`** (`PROC`) — click either routine to inspect DDL, enter parameters, and click **Execute** to inspect the return value or result set.
3. Click **SQL Session** in the toolbar of `inventory` or `fulfillment` to open a dedicated transactional SQL worksheet and run queries using `Cmd/Ctrl+Enter`:

```sql
SELECT sku, name, category, price, stock
FROM Inventory
ORDER BY stock ASC;
```

You can sort, filter, reorder columns, inspect multiple statement result tabs, export CSV, and explicitly **Commit** or **Rollback** transactional statements.

![Entity-Relationship Diagram for the inventory database](assets/screenshots/erd-diagram.png)

*The `inventory` database ERD displaying all six seeded tables and their foreign-key relationships.*

### 3. Explore File Datasources, Views and Updates

First, expand **Datasources → Files** to explore all three supported file formats:

- **`regional-sales`** (`.csv`) — quarterly regional unit sales and revenue, editable inline.
- **`dispatch-checklist`** (`.txt`) — toggle between 1:1 row view and the full **Text Editor** (regex Find/Replace, Go to Line, line transforms).
- **`supplier-catalog`** (`.xlsx`) — multi-sheet workbook with live evaluated Excel formulas (`volume_discount_price`) and a per-tab header offset on `PriceList`.

Next, under **Datasources → Views** (organized into collapsible hierarchical groups such as `Inventory/*`, `Procurement/*`, `Finance/*`, and `Fulfillment/*`), open each seeded example:

- **`low-stock-alerts`** — authored in SQL across `Inventory`, `StockLevels`, and `Locations`.
- **`orders-pipeline`** — authored in the visual **Relational Graph** editor.
- **`budget-utilization-qbe`** — authored with **Query by Example (QBE)** against the `finance` database.
- **`inventory-eur-rates`** — a cross-source View joining SQL `inventory.Inventory` with programmatic `prog:fx-rates`.
- **`inventory-stock-search`** — a parameterized live View accepting `:min_stock` (enter a value in the inline parameter bar or navigate to `ds://local-site/datasheets/default/views/inventory-stock-search?min_stock=50`).
- **`regional-sales-performance`** — a cross-source View joining CSV `file:regional-sales` with SQL `inventory.Inventory`.

Click **Edit View** on any View to switch between **SQL**, **Graph**, and **QBE** modes (The Datasheet warns before any lossy conversion), or click **To SQL View** to convert a compatible View into a native database view via Liquibase.

![Visual Relational Graph View editor for orders-pipeline](assets/screenshots/view-graph-editor.png)

*The `orders-pipeline` View open in the visual Relational Graph editor, showing the operator palette, connected nodes, right-hand inspector, and generated Tutorial D expression.*

Next, expand **Datasources → Updates** to inspect reusable write operations such as **`log-low-stock-work-notes`**, **`sync-inventory-from-search`**, **`delete-orders-from-pipeline`**, and **`log-delayed-shipments-work-notes`** (reading directly from the `fulfillment.ActiveShipments` SQL view). Click **Dry-Run Preview** to see what rows an Update would affect without changing any data.

![Parameterized View inventory-stock-search with Min Stock set to 50](assets/screenshots/parameterized-view.png)

*The parameterized `inventory-stock-search` View displaying its inline `VIEW PARAMS` bar (`Min Stock: 50`) and live filtered results.*

### 4. Try Forms, Summary Reports and Applications

1. Under **Forms** (grouped under `Procurement/Orders`, `Finance/Budgets`, `Inventory/Catalog`, `Fulfillment/Dispatch`, `Tools`, and `Subforms`), open:
   - **`order-entry-master-detail`** — a master-detail form linking `Orders` to its reusable `orderitems-subform`.
   - **`inventory-manager-cb`** — a form wired to Java code-behind (`InventoryFormCodeBehindPlugin`), including low-stock highlighting and discount/restock buttons.
   - **`quick-quote-calculator`** — a calculator form that calls the hosted `/datasheets/default/endpoints/quotes/:sku` REST endpoint directly.
   - **`shipment-dispatch-form`** — an H2-backed dispatch form showcasing auto-UUID, datetime, rating, divider, text area, FK + static lookups, `CURRENCY`, and the hosted `PROCEDURE` freight-quote endpoint.
2. Under **Reports**, open **`inventory-executive-summary`**, **`stock-3d-analytics`**, and **`fulfillment-dispatch-sheet`** (a **banded Grid** report enriched by **`FulfillmentReportCodeBehindPlugin`** with computed `AT_RISK` / `ON_TRACK` SLA flags) to preview multi-band analytical reports with KPI bars, breakpoints, 2D/3D charts, and interactive Plotly visuals. Use **PDF**, **DOCX**, **DOC**, or **HTML** in the toolbar to export them.
3. Under **Applications**, select **`operations-portal`** or **`fulfillment-hub`** and click **Launch App**.
   - It opens in a new tab at `/datasheets/default/apps/operations-portal` inside the focused **Application Player** — hiding workbench chrome and SQL editors so end users see only the application's navigation bar, forms, and reports.

![3D Inventory Multivariate Analytics report preview](assets/screenshots/report-3d-analytics.png)

*The `stock-3d-analytics` Summary Report previewing interactive WebGL `SCATTER_3D` and `SURFACE_3D` visualizations.*

### 5. Browse Live Code and Call a Hosted REST Endpoint

1. In the **Code** section of the sidebar, click **Edit** to open the inline **Code Workbench** (or click **Debug** to launch the live multi-language **Code Debugger** and step through Java, Python, or Node.js hooks with breakpoints and watches).
2. Inspect the workspace's canonical `code/` Git repository (`git:code`):
   - `java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java` — the price guard you triggered in step 1.
   - `java/src/main/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePlugin.java` — the quote/price endpoint handler.
   - `java/src/main/java/org/reldb/datasheet/workspace/reports/logistics/fulfillment/FulfillmentReportCodeBehindPlugin.java` — report code-behind computing SLA flags for `fulfillment-dispatch-sheet`.
   - `python/hooks/promo_guard.py` and `js/hooks/sku-badge.js` — realistic Python discount/stock validation and Node.js SKU normalization hooks ready to test in the debugger.
   - `endpoints.json` — the manifest mapping URLs under `/datasheets/:dsId/endpoints/*` to custom plugins, SQL queries, stored procedures (`PROCEDURE`), or table CRUD endpoints.

![Inline Code Workbench editing PriceGuardPlugin.java](assets/screenshots/code-workbench.png)

*The inline Code Workbench showing `PriceGuardPlugin.java` alongside the workspace's Java, Python, and Node.js components, runtime status pills, and Git/build toolbar.*

3. Call the live hosted endpoints (including the H2 stored function `PROCEDURE` route) and generated OpenAPI 3.1 document from your terminal:

```bash
curl "http://localhost:8080/datasheets/default/endpoints/quotes/SKU-1001?qty=4&discount=0.10"
curl "http://localhost:8080/datasheets/default/endpoints/inventory/low-stock?threshold=50"
curl "http://localhost:8080/datasheets/default/endpoints/fulfillment/freight-quote?P1=EXPRESS&P2=12.5&P3=true"
curl http://localhost:8080/datasheets/default/api/v1/endpoints/openapi.json
```

---

## 60-Second AI Governance Quickstart

This path uses the minimal single-directory workspace in `deploy/gitops-example/` (separate from the larger default demo workspace tour):

1. **Inspect the workspace:** `deploy/gitops-example/` contains:
   - `manifest.json` — mounts SQLite (`${DATASHEET_PRODUCTS_DB_URL:jdbc:sqlite:data/products.db}`), writable `data/products.csv` (`file:products-csv`, `primaryKeyColumn: "sku"`), `StockGuardPlugin` hooks on both `products/Inventory` and `file:products-csv/products`, and `mcpPolicy.profile = "operator"`.
   - `migrations/products/seed-changelog.xml` — idempotent Liquibase changelog that auto-creates and seeds `Inventory` (`SKU-1001`, `SKU-1002`, `SKU-1003`) on cold launch when `data/products.db` does not exist yet.
   - `data/products.csv` — writable sample CSV matching the seeded SQL rows.
   - `code/java/src/main/java/example/StockGuardPlugin.java` — ~40 lines blocking negative stock, negative prices, and `>20%` price jumps.
2. **Launch the workspace** (choose Option A or Option B):

   **Option A — HTTP + Streamable HTTP MCP + Operator Grid UI** *(recommended for the **Pending** Grid UI and `curl` audit steps below)*:
   ```bash
   java -jar datasheet/target/datasheet-<version>-all.jar \
     --data-dir ./deploy/gitops-example \
     --core-only \
     --noopen --no-splash --daemon
   ```
   Or build and run straight from source via Docker Compose (`docker compose -f deploy/docker-compose.yml up --build`). Option A serves Streamable HTTP MCP at `http://127.0.0.1:8080/mcp`, REST APIs, and the Operator Grid UI at `http://127.0.0.1:8080/`.

   **Option B — Local Stdio MCP** *(for Claude Desktop, Cursor, or IDE MCP clients)*:
   ```bash
   java -jar datasheet/target/datasheet-<version>-all.jar \
     --data-dir ./deploy/gitops-example \
     --core-only \
     --mcp-stdio --mcp-profile operator
   ```
   A single notice on `stderr` confirms the active MCP profile and `--mcp-profile readonly` override while `stdout` carries pure JSON-RPC 2.0. Because `--mcp-stdio` binds an ephemeral internal port, use Option A when following the Grid UI and `curl` steps below.
3. **Exercise uniform governance** on `products / Inventory` (`primaryKey: "SKU-1001"`, or `file:products-csv / products`):
   - **Valid write** (`update_row` with a small price change) returns `status: "APPROVED"` and commits through `StockGuardPlugin`.
   - **Hook-rejected write** (`update_row` with a `>20%` price jump or `stock < 0`) is rejected with exact hook feedback (`dryRun: true` previews the same rejection without mutating SQLite).
   - **Staged write** (`update_row` with `stage: true`, or enforced automatically via `mcpPolicy.requireApproval: true`) queues a `PENDING` row in `site:system/Pending_Changes` — open `http://127.0.0.1:8080/`, click the **Pending** badge in the Grid UI to inspect the before/after diff, and click **Approve & Commit** (or **Reject**).
4. **Audit every call:** Query the audit log directly (with Option A running) or open `site:system → Mcp_Audit` in the Grid UI to see principal, `client_name`, transport, redacted arguments, `hook_status`, `outcome`, and `duration_ms`:
   ```bash
   curl http://127.0.0.1:8080/datasheets/gitops-products/api/v1/system/tables/Mcp_Audit/rows
   ```

---

## Next Steps

- Ready to build your own app from scratch? Follow [Tutorial: Building an Application](building-applications.md).
- Want to connect your own databases, files, or AI tools locally? Read [Setting Up a Local Datasheet](local-setup.md).
- Ready to deploy for a team over HTTPS? See [Setting Up a Hosted Datasheet](hosted-setup.md).
