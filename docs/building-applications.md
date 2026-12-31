---
layout: default
title: Building Applications
nav_order: 7
---

# Tutorial: Building an Application

> **Tier 3 — Optional Presentation Pack (Maintenance Mode):** Forms, subforms, visual QBE/Graph builders, 2D/3D Summary Reports, and standalone Applications are optional presentation-tier features that remain fully supported for existing workloads and are disabled under `--core-only` (`DATASHEET_CORE_ONLY=true`). For headless Site Engine, GitOps, and governed MCP workflows, start with [Getting Started](getting-started.md), [Local Setup](local-setup.md), and [Hosted Setup](hosted-setup.md).

In this tutorial, you will build a complete **Equipment Lending Tracker** (`equipment-tracker`) from an empty workspace — starting with relational tables, adding lookups and a View, designing a master-detail Form with a subform, creating a Summary Report, packaging everything into a versioned **Application**, and distributing it as a PWA, portable bundle, or native desktop/server installer.

Make sure you have a running local Site first (see [Getting Started and First Tour](getting-started.md)).

---

## Step 1 - Create a Fresh Datasheet Workspace

While first launch seeds an instructional inventory, finance, and fulfillment demo workspace, The Datasheet is a general-purpose platform — keeping each real project in its own **Datasheet** workspace makes it easy to export, back up, or turn into a standalone app without mixing in the demo examples.

1. In the **Datasheet** panel at the top of the left sidebar, click **+ New**.
2. Create a blank workspace named **`equipment-lab`**.
3. Confirm **`equipment-lab`** is selected in the workspace dropdown.

Behind the scenes, The Datasheet creates `<dataDir>/datasheets/equipment-lab/` with its own `manifest.json`, `db/`, `files/`, `code/`, `derived/`, and `migrations/` directories.

---

## Step 2 - Create Your Database and Tables

1. Under **Datasources → SQL Databases**, click **+ Connect**.
2. Create a local SQLite or H2 database with datasource ID **`lending`** (both SQLite and H2 are bundled out of the box, so no external server or driver is needed).
3. Create the **`Equipment`** table:
   - `id` — `INTEGER` (primary key)
   - `asset_tag` — `STRING` (e.g., `EQ-101`)
   - `name` — `STRING`
   - `category` — `STRING`
   - `condition` — `STRING`
   - `available` — `BOOLEAN` (or `INTEGER` `1`/`0`)
   - `daily_rate` — `DECIMAL`
4. Create the **`Loans`** table with a foreign key pointing back to `Equipment`:
   - `id` — `INTEGER` (primary key)
   - `equipment_id` — `INTEGER` (foreign key referencing `Equipment.id`)
   - `borrower_name` — `STRING`
   - `borrower_email` — `STRING` (or assign the shareable custom type `EMAIL`)
   - `checked_out_on` — `DATE`
   - `due_on` — `DATE`
   - `returned` — `BOOLEAN` (or `INTEGER` `1`/`0`)

Whenever you add columns (**+ Add Column**) or modify tables (**Schema**), The Datasheet records the change as a versioned **Liquibase** migration and archives affected data before destructive changes.

You can also design and evolve schemas directly inside the **Editable ERD**: click **ERD** on `lending`, then use **`+ Table`**, **`+ Child Table`**, **`+ Column`**, **`+ FK`** (supporting single, composite, and self-referential foreign keys with live Liquibase DDL preview), or toggle **`Connect FK`** (**`C`**) to wire relationships by dragging or clicking between tables. Click **`Migrations`** on the ERD toolbar to inspect or revert Liquibase changeSets.

If you need to seed tables from existing CSV/Excel spreadsheets, REST APIs, or Views (or export tables out to a new file or database), click **Migrate** in the sidebar or **Migrate / Derive** in any grid bar to plan and run Liquibase-tracked migrations (`SQL_TABLE`, `NEW_SQL_DATABASE`, `FILE_DATASOURCE`, `SQL_VIEW`, or `DATASHEET_VIEW`). On H2 and external SQL databases, you can also create native **SQL Views** (`+ View`) and **Stored Procedures / Functions** (`+ Proc`).

Enter a few sample rows inline in `Equipment` and `Loans` using **+ Add Row** and click **Commit Changes**.

---

## Step 3 - Add Lookups, a View and Optional Updates

### Attach Column Lookups

- On `Equipment.condition`, attach a **`STATIC`** lookup with options `New`, `Good`, and `Needs Repair`.
- Open `Loans` and notice that `equipment_id` automatically provides a **foreign-key dropdown** populated from `Equipment`.

Lookups support `STATIC`, `TABLE`, and `CODE` sources (manual lookups take precedence over automatic foreign-key lookups) and are inherited automatically by Forms.

### Create a View

1. Under **Datasources → Views**, click **+ View**.
2. Name the View **`checked-out-equipment`**.
3. Define it using **SQL**, the visual **Relational Graph**, or **QBE** mode. For example, in SQL mode:

```sql
SELECT
    l.id AS loan_id,
    e.asset_tag,
    e.name AS equipment_name,
    e.category,
    l.borrower_name,
    l.borrower_email,
    l.checked_out_on,
    l.due_on
FROM Loans l
JOIN Equipment e ON e.id = l.equipment_id
WHERE l.returned = 0
ORDER BY l.due_on ASC
```

If you want users to filter dynamically at runtime, add a typed `:category` parameter (for example `AND e.category = :category`). You can then open the View via `ds://local-site/datasheets/equipment-lab/views/checked-out-equipment?category=Audio` or bind a Form directly to the parameterized View. Assign slash-separated **Groups** (such as `Operations/Equipment`) to Views, Updates, Forms, Reports, and Applications to keep large workspaces organized into collapsible sidebar trees.

![Visual Relational Graph View editor for orders-pipeline](assets/screenshots/view-graph-editor.png)

*Example visual Relational Graph View (`orders-pipeline` from the demo workspace) showing how Joins, Projections, and Ordering compose without hand-writing SQL.*

> **Tip — Reusable Updates & Visual Expression Builders:** When you need batch writes between datasources (for example, marking overdue items or syncing staged imports), click **+ Update** under **Datasources → Updates** to build a parameterized `INSERT`, `MERGE`, or `DELETE` operation. Always run **Dry-Run Preview** first to inspect proposed row changes before clicking **Run Update**. Filter and predicate fields across Views, Forms, and Reports include a dual-mode visual/text **Expression Builder** (`predicate`, `form`, and `sql` dialects).

---

## Step 4 - Design Grid-Based Forms

Forms turn raw tables and Views into clean, structured screens laid out on a spreadsheet grid.

![Master-detail Order Entry form with embedded subforms](assets/screenshots/form-master-detail.png)

*The seeded `order-entry-master-detail` form linking `Orders` to outbound FK (`location-detail-subform`), inbound FK (`orderitems-subform`), and cross-database (`invoices-subform`) subforms.*

### Generate and Customize the Parent Form

1. Open `Equipment` in the grid.
2. Click **Create Form** in the grid bar (or **+ Form** in the sidebar) to generate **`equipment-form`**.
3. Click **Edit** in the toolbar to open the inline **Visual Form Designer**.

The designer includes **23 widget types** — covering text and numeric inputs, dates and pickers, checkboxes and toggles, lookups, JSON and file inputs, sliders, ratings, badges, progress bars, computed fields, images, and buttons — along with merged cells and flexible row and column sizing.

Button widgets can run common actions without writing code: saving, creating, duplicating, resetting, or deleting records; printing; setting field values; running an Update; calling a REST endpoint; opening another form or `ds://` URI; or invoking custom code-behind.

### Embed a Master-Detail Subform

1. Open `Loans`, click **Create Form**, and save it as **`loans-subform`**.
2. Return to **`equipment-form`**, click **Edit**, and embed **`loans-subform`** as a subform panel.
3. Choose how child rows stay synchronized with the selected parent `Equipment` record:
   - **`FOREIGN_KEY`** — follows the database FK (`Loans.equipment_id` → `Equipment.id`) automatically.
   - **`FIELD_MAPPING`** — matches explicit parent/child columns when no FK is declared.
   - **`PREDICATE`** — a custom filter expression referencing the parent record with `$parent.<attr>` or `PARENT('attr')`, for example:

```text
equipment_id == $parent.id && returned == false
```

4. Click **Test Restriction** to verify the filtered child rows for a sample parent record.

### Optional: Code-Behind and Endpoint-Calling Forms

- **Form Code-Behind:** Click **`</> Code`** on any form to scaffold a Java, Python, or Node.js handler in the workspace `code/` repository. Handlers can respond to form open/load, record navigation, field changes, button clicks, parameter updates, and before/after save or delete events. See [Datasheet Code, Plugins and Hosted APIs](logic-and-apis.md) for examples.
- **Endpoint-Calling Forms:** You can also generate a form directly from any hosted REST endpoint or external REST operation using **Try Endpoint** (or via the Site API and MCP), with its submit button pre-wired to call the endpoint.

---

## Step 5 - Create a Summary Report

1. Open `checked-out-equipment` (or `Equipment`) and click **Create Report** in the grid bar (or **+ Report** in the sidebar).
2. Save the report as **`lending-summary`**.
3. Open the Report Designer (**Edit Report**) in either **`STRUCTURED`** mode or the visual banded **`GRID`** designer (`reportHeader`, `pageHeader`, `breakSections`, `body`, `pageFooter`, `reportFooter` — convertible bidirectionally) to configure:
   - Tokenized headers and footers
   - Computed columns and multi-level breakpoints with subtotals
   - KPI summary bars and Markdown narrative sections
   - Charts from **22 built-in 2D and 3D chart types** (interactive in browser previews and HTML exports, and rendered cleanly for PDF and Word)
   - Optional multi-language **`ReportCodeBehindPlugin`** hooks (`BEFORE_EXECUTE`, `TRANSFORM_ROWS`, `AFTER_EVALUATE`, `CUSTOM`) to transform rows or compute extra metrics before rendering
4. Preview live with runtime filters (expression or visual builder mode) and export to **PDF**, **DOCX**, **DOC**, standalone interactive **HTML**, or **JSON**.

![Inventory Executive Summary report with KPI bar, narrative, and grouped table](assets/screenshots/summary-report.png)

*The `inventory-executive-summary` report showing KPI summary cards, grand totals, Markdown narrative, and grouped subtotals with runtime filtering and export controls.*

---

## Step 6 - Package into an Application

An **Application** bundles your forms and reports into a clean, end-user experience stripped of the workbench sidebar, SQL editors, and design controls.

1. Under **Applications** in the sidebar, click **+ App**.
2. Configure **`equipment-tracker`**:
   - **Name:** `Equipment Tracker`
   - **Home Form:** `equipment-form`
   - **Forms:** `equipment-form`
   - **Reports:** `lending-summary`
   - **Show Navigation:** enable to show the top navigation bar across included forms and reports (disable for single-form tools).
   - **Read-Only:** enable for kiosk or lookup-only deployments.
3. Click **Edit App** to generate a custom icon (or upload your own SVG/PNG/ICO). The Datasheet automatically generates the icon sizes needed for browser PWA installation and desktop packages.
4. Click **Release** to cut a Semantic Version release (for example **`1.0.0`**).
5. Click **Launch App** to open the **Application Player** at **`/datasheets/<dsId>/apps/equipment-tracker`** in a new tab.
   - If your browser supports PWAs, click **Install App** in the header to install Equipment Tracker as its own desktop or mobile app icon.

![Operations Portal running in the form-only Application Player](assets/screenshots/application-player.png)

*Example end-user view of the seeded `operations-portal` Application Player with top navigation across forms and summary reports.*

---

## Step 7 - Distribute and Deploy Your Application

Choose the packaging method that matches how your users will run the app.

### 1. Portable Bundle (`.dsapp.zip`)

Click **Export Bundle** in the Application toolbar (or fetch it from the Site API):

```bash
curl -fL "http://127.0.0.1:8080/datasheets/equipment-lab/api/v1/applications/equipment-tracker/package/bundle" \
  -o equipment-tracker.dsapp.zip
```

Install the bundle onto any other Site in one of three ways:

- Click **Deploy** in the target Site's **Applications** sidebar section.
- Upload via HTTP:

```bash
curl -X POST "http://target-site.example.com/api/v1/applications/deploy?mode=MERGE_ACTIVE" \
  -H "Content-Type: application/zip" \
  --data-binary @equipment-tracker.dsapp.zip
```

- Auto-deploy on server startup with `--deploy-app equipment-tracker.dsapp.zip`.

### 2. Push Directly to Another Site

Click **Deploy to Site** in the Application toolbar to push the application over HTTP directly into a remote hosted Site (see [Setting Up a Hosted Datasheet](hosted-setup.md)).

### 3. Standalone Runnable Archive

Click **Export Standalone** to download a self-contained runnable ZIP archive bundling the Site Engine and your application.

### 4. Native Desktop and Server Installers

From the repository's `deploy/` directory, package your `.dsapp.zip` bundle into native installers (macOS `.dmg`, Linux `.tar.gz`, Windows `.zip`, and `StandAloneServer` archives) with bundled custom JREs and icons picked up automatically. By default, `buildProduct.sh` runs a full `mvn clean install` (including tests); pass `--skip-tests` or `--skip-build` when iterating on standalone app packaging:

```bash
cd deploy
./buildProduct.sh \
  --app-bundle /path/to/equipment-tracker.dsapp.zip \
  --no-dmg
```

You can also package a workspace directory directly and lock it to form-only standalone mode with `--app-id`:

```bash
./buildProduct.sh \
  --app-name "EquipmentTracker" \
  --version "1.0.0" \
  --seed-dir "/path/to/equipment-lab" \
  --app-id "equipment-tracker" \
  --no-dmg
```

When launched in standalone `--app` mode, the Application Player is served directly at **`/`**, and all workbench, design, and MCP endpoints are blocked with HTTP **`403 STANDALONE_APP_MODE`**. On first launch, packaged apps copy their bundled seed data into `~/.datasheet-apps/<AppName>` (unless `--data-dir` or `DATASHEET_DATA_DIR` is specified).

### Licensing Notes for Distributing Applications

The Datasheet and `datasheet-sdk` are licensed under the **Apache License, Version 2.0** and contain **no pure GPL or AGPL dependencies**, so applications built with The Datasheet are not obligated to be GPL-licensed. When redistributing standalone exports or native installers (particularly in commercial or closed-source deployments), keep two practical caveats in mind:

- **Shaded LGPL and dual-licensed libraries (`datasheet-<version>-all.jar`, `datasheet-worker-<version>-all.jar`):** **JFreeChart** (`org.jfree:jfreechart`) and **OpenHTMLtoPDF** (`io.github.openhtmltopdf:openhtmltopdf-*`) are licensed under **LGPL-2.1-or-later** (weak copyleft) and are currently shaded into `datasheet-<version>-all.jar` (used by **Export Standalone** and `deploy/buildProduct.sh`). The shaded JARs also include dual-licensed components: **Logback** (`ch.qos.logback:logback-*`, EPL-2.0 / LGPL-2.1-only — elected under **EPL-2.0**, in both the engine and JVM worker JARs), **H2** (`com.h2database:h2`, MPL-2.0 / EPL-1.0 — elected under **MPL-2.0**), and **JAXB API** (`javax.xml.bind:jaxb-api`, transitive via Liquibase, CDDL-1.1 / GPL-2.0 with the Classpath Exception — elected under **CDDL-1.1**). While this does not place your application under GPL or LGPL, redistributors should satisfy **LGPL 2.1 §6 / LGPL 3 §4(d)** by preserving the bundled notices (`THIRD-PARTY-NOTICES.txt`, included in both standalone exports and native installers, plus `doc/licenses/` and `META-INF/LICENSE-*.txt` inside the shaded JARs) and allowing recipients to replace or relink those LGPL libraries (via the Apache-2.0 engine source/build, or by placing those LGPL JARs separately in `lib/` — packaged launchers already load `-cp "lib/*"`). Native packages also bundle an OpenJDK `jlink` JRE under **GPL-2.0 with the Classpath Exception**, which permits running non-GPL applications as long as `jre/legal/` notices remain intact.
- **External JDBC drivers:** Only **SQLite** (Apache-2.0 / Public Domain) and **H2** (MPL-2.0 / EPL-1.0) are bundled. If you bundle additional JDBC driver JARs into `lib/`, check their licenses carefully. In particular, **Oracle's MySQL Connector/J** (`mysql-connector-j`) is licensed under **GPL-2.0 with the FOSS License Exception**, which does **not** cover closed-source/proprietary applications without a commercial license from Oracle. For closed-source distributions connecting to MySQL, use **MariaDB Connector/J** (LGPL-2.1, kept as a separate JAR in `lib/`) or obtain a commercial MySQL driver license.

---

## Learning from the Built-In Demo Applications

Switch back to the `default` demo datasheet at any time to study the six seeded applications. They are instructional examples built around a sample inventory, finance, and fulfillment domain — not core products:

| Application ID | What It Demonstrates |
| --- | --- |
| `operations-portal` | Multi-form operational console combining master-detail orders, code-behind, parametric View search, programmatic notes, quote calculator, updates, and 2 summary reports. |
| `finance-console` | Cross-table financial console with `cost-center-budgets`, predicate review form, and budget/FX analytical reports. |
| `warehouse-kiosk` | Read-only floor kiosk displaying stock lookup, hub cards, and heatmap/distribution reports. |
| `quote-calculator` | Focused single-form tool (navigation hidden) calling a hosted REST endpoint (`/datasheets/default/endpoints/quotes/:sku`). |
| `work-notes-desk` | Application backed by a read-write programmatic datasource (`prog:work-notes`) linked alongside an orders form. |
| `fulfillment-hub` | H2-backed dispatch console pairing `shipment-dispatch-form` (auto-UUID, `STATIC`/FK lookups, `PROCEDURE` endpoint quote) with the banded grid report `fulfillment-dispatch-sheet` (`FulfillmentReportCodeBehindPlugin`). |

---

## Next Steps

- Learn how to manage local databases, files, secrets, and AI/MCP clients in [Setting Up a Local Datasheet](local-setup.md).
- Learn how to add custom validation hooks, endpoints, and form code-behind in [Datasheet Code, Plugins and Hosted APIs](logic-and-apis.md).
- Deploy your application securely for a team with [Setting Up a Hosted Datasheet](hosted-setup.md).
