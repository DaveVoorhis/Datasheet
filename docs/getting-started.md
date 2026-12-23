[Home](index.md) · **Getting Started** · [Building Applications](building-applications.md) · [Local Setup](local-setup.md) · [Hosted Setup](hosted-setup.md) · [Cell Logic & APIs](cell-logic-and-apis.md) · [Reference](reference.md)

# Getting Started and First Tour

This guide walks you through installing or building **The Datasheet**, launching your first local **Cell**, and exploring the built-in demo workspace so you can see how tables, Views, Updates, Forms, Reports, Applications, live code, and hosted APIs fit together.

---

## Step 1 - Install or Build The Datasheet

Choose either a pre-built platform package or a source build.

### Option A: Download a Pre-Built Release from GitHub

Download the package for your operating system and CPU architecture from [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest):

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

Pre-built GitHub releases are currently unsigned, so your OS may show a security prompt on first launch:

- **macOS (Gatekeeper):** Open **System Settings → Privacy & Security** and click **Open Anyway**, or remove the quarantine attribute in Terminal:
  ```bash
  xattr -cr /Applications/Datasheet.app
  ```
- **Windows (SmartScreen):** On the *"Windows protected your PC"* prompt, click **More info** and then **Run anyway**.

### Option B: Build from Source

Prerequisites:

- **Java JDK 25** (matching `<maven.compiler.release>` in `pom.xml`)
- **Apache Maven**
- **Python 3** and **Node.js** *(optional)* — automatically launched on loopback when available so you can run Python and JavaScript plugins locally
- **Docker** *(optional)* — only needed if you want to run polyglot workers in isolated containers

Clone and build the shaded engine JAR:

```bash
git clone https://github.com/DaveVoorhis/Datasheet.git
cd Datasheet
mvn -pl datasheet -am package -DskipTests
```

Start your local Cell (replace `<version>` with the version built in `datasheet/target/`, for example `0.1.0-SNAPSHOT`):

```bash
java -jar datasheet/target/datasheet-<version>-all.jar
```

When launched from the JAR, workspaces are stored under `./.datasheet-data` unless you pass `--data-dir <path>` or set `DATASHEET_DATA_DIR`.

### What Happens on Launch?

On default startup, The Datasheet:

1. Displays a native splash screen and an early startup progress page (disable with `--no-splash` or `DATASHEET_SPLASH=false`).
2. Seeds a rich demo workspace on first launch when `--data-dir` is empty (disable with `--no-bootstrap`).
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

*The workbench layout with the `default` demo workspace open to `ds://local-cell/datasheets/default/inventory/Inventory`.*

### Left Sidebar

- **Brand Header:** Shows the running Engine version badge (hover for SDK compatibility details), connection status badge, and the **IAM** button.
- **Datasheet Panel:** Switch which Datasheet is open in your browser tab using the dropdown (a Cell can host multiple active Datasheets at once), create a blank or cloned Datasheet with **+ New**, or back up, migrate, mount, rename, or delete Datasheets with **Manage**.
- **Sidebar Search:** Filter any table, View, Form, Report, Application, endpoint, or code file instantly (`Esc` clears).
- **Datasources:**
  - **SQL Databases** (`+ Connect`)
  - **REST Datasources** (`+ Link`)
  - **Linked `ds://`** (`+ Link`)
  - **Programmatic** (`+ Mount`)
  - **Files** (`+ File`)
  - **Git-as-a-Database**
  - **Views** (`+ View`)
  - **Updates** (`+ Update`)
  - **System** (`cell:system` internal registry tables, collapsed by default)
- **Forms** (`+ Form`), **Reports** (`+ Report`), and **Applications** (`Deploy`, `+ App`).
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
- Quick actions (**Create Form**, **Create Report**, **Migrate Table**)
- Live WebSocket/SSE sync pill (`Live`), running `Sum`/`Avg` selection stats, and **Pages** vs. **Infinite** scroll toggle

---

## Step 3 - Hands-On Tour of the Seeded Demo Workspace

On first launch, The Datasheet creates the `default` workspace populated with realistic sample resources. Work through these five short stops to get a feel for the platform.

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

### 2. Inspect the Schema, ERD and Interactive SQL Session

1. While viewing `inventory`, click **ERD** in the toolbar.
   - Explore the entity-relationship diagram for `Inventory`, `Locations`, `Suppliers`, `StockLevels`, `Orders`, and `OrderItems`.
   - Switch between **Detailed** and **Overview** modes, drag tables to arrange them, and try exporting to **HTML**, **PDF**, **DOCX**, or **DOC**.
2. Click **SQL Session** in the toolbar to open a dedicated transactional SQL worksheet.
3. Run a query using `Cmd/Ctrl+Enter`:

```sql
SELECT sku, name, category, price, stock
FROM Inventory
ORDER BY stock ASC;
```

You can sort, filter, reorder columns, inspect multiple statement result tabs, export CSV, and explicitly **Commit** or **Rollback** transactional statements.

![Entity-Relationship Diagram for the inventory database](assets/screenshots/erd-diagram.png)

*The `inventory` database ERD displaying all six seeded tables and their foreign-key relationships.*

### 3. Explore Views and Updates

Under **Datasources → Views**, open each seeded example to see how Views work:

- **`low-stock-alerts`** — authored in SQL across `Inventory`, `StockLevels`, and `Locations`.
- **`orders-pipeline`** — authored in the visual **Relational Graph** editor.
- **`budget-utilization-qbe`** — authored with **Query by Example (QBE)** against the `finance` database.
- **`inventory-eur-rates`** — a cross-source View joining SQL `inventory.Inventory` with programmatic `prog:fx-rates`.
- **`inventory-stock-search`** — a parameterized live View accepting `:min_stock` (enter a value in the inline parameter bar or navigate to `ds://local-cell/datasheets/default/views/inventory-stock-search?min_stock=50`).

Click **Edit View** on any View to switch between **SQL**, **Graph**, and **QBE** modes (The Datasheet warns before any lossy conversion).

![Visual Relational Graph View editor for orders-pipeline](assets/screenshots/view-graph-editor.png)

*The `orders-pipeline` View open in the visual Relational Graph editor, showing the operator palette, connected nodes, right-hand inspector, and generated Tutorial D expression.*

Next, expand **Datasources → Updates** to inspect reusable write operations such as **`log-low-stock-work-notes`** and **`delete-orders-from-pipeline`**. Click **Dry-Run Preview** to see what rows an Update would affect without changing any data.

![Parameterized View inventory-stock-search with Min Stock set to 50](assets/screenshots/parameterized-view.png)

*The parameterized `inventory-stock-search` View displaying its inline `VIEW PARAMS` bar (`Min Stock: 50`) and live filtered results.*

### 4. Try Forms, Summary Reports and Applications

1. Under **Forms**, open:
   - **`order-entry-master-detail`** — a master-detail form linking `Orders` to its reusable `orderitems-subform`.
   - **`inventory-manager-cb`** — a form wired to Java code-behind (`InventoryFormCodeBehindPlugin`), including low-stock highlighting and discount/restock buttons.
   - **`quick-quote-calculator`** — a calculator form that calls the hosted `/datasheets/default/endpoints/quotes/:sku` REST endpoint directly.
2. Under **Reports**, open **`inventory-executive-summary`** and **`stock-3d-analytics`** to preview multi-band analytical reports with KPI bars, breakpoints, 2D/3D charts, and interactive Plotly visuals. Use **PDF**, **DOCX**, **DOC**, or **HTML** in the toolbar to export them.
3. Under **Applications**, select **`operations-portal`** and click **Launch App**.
   - It opens in a new tab at `/datasheets/default/apps/operations-portal` inside the focused **Application Player** — hiding workbench chrome and SQL editors so end users see only the application's navigation bar, forms, and reports.

![3D Inventory Multivariate Analytics report preview](assets/screenshots/report-3d-analytics.png)

*The `stock-3d-analytics` Summary Report previewing interactive WebGL `SCATTER_3D` and `SURFACE_3D` visualizations.*

### 5. Browse Live Code and Call a Hosted REST Endpoint

1. In the **Code** section of the sidebar, click **Edit** to open the inline **Code Workbench**.
2. Inspect the workspace's canonical `code/` Git repository (`git:code`):
   - `java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java` — the price guard you triggered in step 1.
   - `java/src/main/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePlugin.java` — the quote/price endpoint handler.
   - `python/hooks/promo_guard.py` and `js/hooks/sku-badge.js` — sample Python and Node.js hooks.
   - `endpoints.json` — the manifest mapping URLs under `/datasheets/:dsId/endpoints/*` to custom plugins, SQL queries, or table CRUD endpoints.

![Inline Code Workbench editing PriceGuardPlugin.java](assets/screenshots/code-workbench.png)

*The inline Code Workbench showing `PriceGuardPlugin.java` alongside the workspace's Java, Python, and Node.js components, runtime status pills, and Git/build toolbar.*

3. Call the live hosted endpoint and its generated OpenAPI 3.1 document from your terminal:

```bash
curl "http://localhost:8080/datasheets/default/endpoints/quotes/SKU-1001?qty=4&discount=0.10"
curl "http://localhost:8080/datasheets/default/endpoints/inventory/low-stock?threshold=50"
curl "http://localhost:8080/datasheets/default/api/v1/endpoints/openapi.json"
```

---

## Next Steps

- Ready to build your own app from scratch? Follow [Tutorial: Building an Application](building-applications.md).
- Want to connect your own databases, files, or AI tools locally? Read [Setting Up a Local Datasheet](local-setup.md).
- Ready to deploy for a team over HTTPS? See [Setting Up a Hosted Datasheet](hosted-setup.md).
