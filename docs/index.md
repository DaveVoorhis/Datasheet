---
layout: home
title: Home
nav_order: 1
permalink: /
---

<p style="text-align: center;">
  <img src="assets/logo.svg" alt="The Datasheet logo" width="84" height="84">
</p>

# The Datasheet

**The Datasheet** lets you work with SQL databases, CSV and Excel spreadsheets, text files, and web APIs together in one live, spreadsheet-like workbench — with real relational integrity, validation rules, visual and SQL queries, forms, reports, and APIs built in.

You do not need to write code, use the command line, or use AI tools to get started. Download the self-contained desktop app to explore, clean, query, and present data on your own computer — or run the exact same **Site Engine** on a shared server for a team.

**One set of rules — for people, APIs, and (optionally) AI:** As your needs grow, you can attach validation hooks and hosted REST endpoints in Java, Python, or Node.js, enforce role-based access control (RBAC), and — if you choose to connect AI assistants through the built-in **Model Context Protocol (MCP)** server — ensure every AI change passes the exact same column checks, `SitePlugin` hooks, redacted audit log (`site:system/Mcp_Audit`), dry-run previews, and human approval queue (`site:system/Pending_Changes`) as a manual edit.

### Choose How to Start

- **Desktop & Visual Workbench (No setup or coding required):** [Download the pre-built macOS, Windows, or Linux app](getting-started.md#step-1---install-or-build-the-datasheet) (bundles its own Java runtime) and work with tables, spreadsheets, visual queries, editable ERDs, forms, and reports in your browser.
- **Platform, GitOps & Governed AI / MCP:** Run the [60-Second AI Governance Quickstart](getting-started.md#60-second-ai-governance-quickstart) (`--core-only`, Docker Compose, or `--mcp-stdio`) to mount databases, files, and APIs behind a hook-guarded REST and MCP server.

![The Datasheet workbench showing the Inventory SQL table](assets/screenshots/workbench-grid.png)

*The Datasheet workbench showing the built-in demo datasheet (a sample inventory, finance, and fulfillment workspace provided for demonstration): uniform `ds://` location bar, multi-source sidebar, attached validation hook banner, and live editable SQL grid.*

## Documentation Guides

- [Getting Started and First Tour](getting-started.md) — Download and launch the zero-setup desktop app for a guided browser tour — or jump directly to the 60-second headless & AI governance quickstart.
- [Setting Up a Local Datasheet](local-setup.md) — Manage workspaces and backups, connect your own SQL databases, CSV/Excel files, and REST APIs, or run locally in headless (`--core-only`) and MCP modes.
- [Setting Up a Hosted Datasheet](hosted-setup.md) — Deploy behind HTTPS with OIDC/OAuth 2.1 (RFC 9728), granular RBAC, external IAM storage, `deploy/docker-compose.yml`, and multi-Site sharing.
- [Datasheet Code, Plugins and Hosted APIs](logic-and-apis.md) — Write validation hooks, hosted REST endpoints, programmatic datasources, and custom column types in Java, Python, or Node.js.
- [Reference: CLI, Config, URIs and Shortcuts](reference.md) — Complete tables for CLI flags, environment variables, `ds://` URIs, `site:system` tables (`Mcp_Audit`, `Pending_Changes`), and legacy aliases.
- [Optional Presentation Pack — Tutorial: Building an Application](building-applications.md) — Step-by-step guide to creating Forms, Views, Summary Reports, and deployable Applications.

## On This Page

- [What is The Datasheet?](#what-is-the-datasheet)
- [Three Core Ideas](#three-core-ideas)
- [Three-Tier Architecture](#three-tier-architecture)
- [Core Concepts](#core-concepts)
- [What You Can Build](#what-you-can-build)
- [Quick Taste](#quick-taste)
- [Get The Datasheet](#get-the-datasheet)
- [Authorship](#authorship)
- [License](#license)

---

## What is The Datasheet?

Most data-backed tools force you to choose between two worlds:

- **Spreadsheets** are immediate and visual, but fragile for relational integrity, multi-user APIs, version-controlled code, and production deployment.
- **Custom database applications** are robust, but require stitching together a database, backend framework, frontend UI, reporting engine, authentication layer, and deployment pipeline before you can ship a single screen.

The Datasheet collapses that gap. You start directly with your data — SQL databases (SQLite, PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, and Sybase), CSV/text/Excel files, external REST APIs, or custom code — and layer on Views, Updates, Forms, Summary Reports, validation hooks, hosted REST endpoints, and deployable Applications as you need them.

Everything runs identically whether on an individual workstation or a shared server, so a project you start on your desktop moves straight into team or server deployment with the same rules and interfaces.

> **About the built-in demo datasheet:** The Datasheet is a **general-purpose platform**, not an inventory, finance, or fulfillment product. An inventory and finance system is just one example of what you can build with it. The sample workspace shown in these screenshots and seeded by default on first launch is provided purely for **instructional and demonstration purposes** — to illustrate what The Datasheet can do and help you learn how to use it. You can create blank Datasheets for your own domain at any time, or disable demo seeding with `--no-bootstrap` (or `DATASHEET_BOOTSTRAP_DEMO=false`).

## Three Core Ideas

### 1. Uniform Site Architecture

Every instance of The Datasheet — whether a local desktop workbench, a background service, a dedicated app server, or a shared team host — runs the exact same **Site Engine**. There is no separate "desktop edition" and "server edition" to reconcile when you move from prototyping to production.

A single Site can host multiple live **Datasheets** at once, exposing the same web workbench, REST API, real-time sync, hosted endpoints, and **Model Context Protocol (MCP)** server for AI assistants — or locking down cleanly to a focused end-user **Application Player**. Every Datasheet and resource shares a uniform `ds://` address, so linking data across workspaces or remote Sites works the same way as working locally.

### 2. Unified Virtual Grid

Whether data lives in a relational database, a flat file, a web API, or custom code, The Datasheet presents it through one consistent grid model — with the same schemas, filtering, sorting, permissions, and validated editing everywhere:

- **SQL Databases** — connect SQLite or H2 (both bundled), PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, or Sybase with tracked Liquibase schema migrations, native SQL views, stored procedures and functions, and an **Editable ERD**
- **Files** — work directly with `.csv`, `.txt`, `.xls`, and `.xlsx` files without brittle import scripts
- **External REST APIs** — connect JSON APIs manually or by importing an OpenAPI specification
- **Linked `ds://` Feeds** — subscribe to live tables shared by other Datasheets or remote Sites
- **Programmatic Sources** — back tables with custom Java, Python, or Node.js plugins
- **Git Repositories** — browse commits, branches, and source files as queryable grids
- **Views & Migrations** — query and join across sources using SQL, a visual Relational Graph, or Query by Example (QBE) with optional runtime parameters, and copy/migrate tables or convert between Datasheet Views and SQL Views via Liquibase
- **Workspace Artifacts & System Registries** — even Forms, Summary Reports, Applications, and internal Site registries can be inspected and queried as grids (organized into collapsible hierarchical sidebar groups)

![Visual Relational Graph View editor for orders-pipeline](assets/screenshots/view-graph-editor.png)

*Authoring the `orders-pipeline` View in the visual Relational Graph editor — connecting tables and relational-algebra operators with live Tutorial D translation and interchangeable SQL / Graph / QBE tabs.*

### 3. Code, APIs and Version Control as First-Class Data

Application code belongs with the data it governs, not scattered across separate repos and deployment scripts. Validation hooks, custom column types, form and report code-behind, programmatic datasources, tests, and hosted REST endpoint definitions — written in **Java**, **Python**, or **Node.js** — all live inside each Datasheet's built-in Git repository and can be browsed right alongside your tables.

Edit in the built-in Code Workbench or open the workspace directly in your own IDE — and step through Java, Python, and Node.js plugins directly with the built-in live **Code Debugger** (conditional breakpoints, logpoints, call stack, watches, and console evaluation). Changes hot-reload as you iterate, and once tested you can commit them to Git and pin execution to an exact commit for reproducible, auditable releases.

![Inline Code Workbench editing PriceGuardPlugin.java](assets/screenshots/code-workbench.png)

*The inline Code Workbench editing `PriceGuardPlugin.java` with CodeMirror 6 highlighting, Java/Python/Node.js plugin browser, one-click IDE launch, live builds, and Git commit status.*

## Three-Tier Architecture

Out of the box, The Datasheet includes both the core data engine and its visual presentation tools. For headless server, GitOps, or API/MCP deployments that do not need forms or reports, `--core-only` (`DATASHEET_CORE_ONLY=true`) runs just Tier 1 and Tier 2:

| Tier | Scope | Role |
| --- | --- | --- |
| **Tier 1 — Site Engine Core (Default)** | Vert.x Site Engine, multi-source data providers (SQL, CSV/TXT/XLSX, REST, Git, `ds://`), Git-pinned `SitePlugin` workers (Java, Python, Node.js), OIDC/OAuth 2.1 (RFC 9728) + RBAC, Liquibase migrations, 2PC/XA coordination, hosted REST/OpenAPI endpoints, scoped MCP server (`readonly` / `analyst` / `operator` / `admin`) + `Mcp_Audit` | Primary data and governance engine (`--core-only` runs Tier 1 + Tier 2 headless). |
| **Tier 2 — Operator Workbench (Included Inspector)** | Live virtual Grid UI, interactive SQL & Editable ERD views, Code Workbench & Debugger, `site:system` registries, **Pending** staged-changeset review | Human-in-the-loop control plane for data editing, inspection, debugging, audit review, and approvals. |
| **Tier 3 — Optional Presentation Pack (Maintenance Mode)** | Forms, master-detail subforms, visual QBE/Graph View builders, 2D/3D Summary Reports, standalone Application Player | Supported and retained intact for interactive workloads and standalone apps; disabled in `--core-only` deployments. |

## Core Concepts

| Term | Meaning |
| --- | --- |
| **Datasheet** | A self-contained, portable workspace hosted by a Site, bundling its own datasources, Views, Updates, Forms, Summary Reports, Applications, Datasheet Code, hosted APIs, and shared resources. |
| **Site** | A running deployment of the platform — identical on an individual workstation or a shared server — with its own identity, security, APIs, and one or more hosted Datasheets. |
| **Datasource** | A connected source of structured data — such as a relational database, file, external API, linked feed from another Site, programmatic source, or repository — presented through a unified grid. |
| **View** | A derived query across one or more datasources — live or materialized, and optionally parameterized — authored textually or visually. |
| **Update** | A reusable, optionally parameterized write operation that inserts, merges, or deletes data across datasources, with preview support before changes are committed. |
| **Form** | A grid-based user interface for viewing, entering, and acting on data, supporting input controls, formulas, master-detail subforms, lookups, API actions, and optional code-behind. |
| **Summary Report** | A structured analytical report over one or more datasources or Views, supporting grouped sections, summaries and subtotals, narrative text, charts, and multi-format export. |
| **Application** | A versioned, deployable end-user package built from a Datasheet's Forms and Summary Reports, presented as a focused application without exposing workbench or administration tools. |
| **Datasheet Code** | Version-controlled executable code within a Datasheet — such as validation hooks, dynamic lookups, custom data types, programmatic datasources, form and report code-behind, and hosted API handlers. |
| **`ds://` URI** | A location-transparent address that uniquely identifies any Datasheet or resource hosted by a local or remote Site. |

Examples of `ds://` URIs (drawn from the built-in instructional demo datasheet) that you can paste straight into the location bar:

- `ds://local-site/datasheets/default` — open a Datasheet workspace
- `ds://local-site/datasheets/default/inventory/Inventory` — browse a SQL table grid
- `ds://local-site/datasheets/default/inventory/sql` — open an interactive SQL session
- `ds://local-site/datasheets/default/inventory/erd` — view and edit the database entity-relationship diagram
- `ds://local-site/datasheets/default/fulfillment/procedures/CalculateFreightQuote` — inspect and execute a stored function
- `ds://local-site/datasheets/default/file:regional-sales/regional-sales` — browse a CSV file datasource
- `ds://local-site/datasheets/default/views/inventory-stock-search?min_stock=50` — invoke a parameterized View
- `ds://local-site/datasheets/default/forms/order-entry-master-detail` — open a master-detail Form
- `ds://local-site/datasheets/default/reports/inventory-executive-summary` — open a Summary Report
- `ds://local-site/datasheets/default/apps/operations-portal` — inspect an Application
- `ds://local-site/datasheets/default/endpoints/quotes/SKU-1001?qty=4` — address a hosted REST endpoint

## What You Can Build

### Live Data Workbenches

Replace ad-hoc database GUIs and brittle CSV scripts with a searchable, filterable, multi-source spreadsheet workbench that respects foreign keys, custom types, and Liquibase migrations.

![Interactive Entity-Relationship Diagram for the inventory SQLite database](assets/screenshots/erd-diagram.png)

*Live ERD view for the `inventory` SQLite database showing primary/foreign keys, nullability badges, relationships, and export options (PDF, DOCX, DOC, HTML).*

### Standalone and PWA Applications

Design grid-based forms and master-detail screens, bundle them into a versioned **Application**, install them as a Progressive Web App, or ship portable application bundles and native desktop or server installers locked cleanly to end-user mode.

![Operations Portal running in the form-only Application Player](assets/screenshots/application-player.png)

*The `operations-portal` application running in the stripped, form-only Application Player with its own navigation bar and master-detail Order Entry screen.*

### Analytical Reports

Build grouped, subtotalled reports — in **Structured** mode or the visual **Banded Grid Designer** — with KPI summary bars, narrative sections, optional Java/Python/Node.js **code-behind**, and 22 built-in 2D and 3D chart types, and export them to PDF, Word (DOCX/DOC), standalone interactive HTML, or JSON.

![3D Inventory Multivariate Analytics summary report](assets/screenshots/report-3d-analytics.png)

*The `stock-3d-analytics` Summary Report rendering interactive WebGL `SCATTER_3D` and `SURFACE_3D` plots with runtime filtering and multi-format export.*

### Hosted REST APIs

Turn tables, parameterized SQL queries, stored procedures and functions, or custom Java, Python, and Node.js handlers into live REST endpoints — complete with automatic OpenAPI 3.1 specs, JSON and binary (CBOR/MessagePack) support, and the same validation hooks and permissions as your UI.

![Hosted REST Endpoints registry grid in The Datasheet](assets/screenshots/hosted-endpoints.png)

*The Endpoints registry grid listing live table, SQL, and plugin routes with one-click testing and OpenAPI 3.1 export.*

### AI-Connected Workspaces & Governed MCP

When you want AI assistants involved, connect them safely through the built-in Model Context Protocol (MCP) server (Streamable HTTP `/mcp`, legacy SSE, and `--mcp-stdio`) with scoped tool profiles (`readonly` / `analyst` / `operator` / `admin`), uniform `SitePlugin` hook enforcement across UI/REST/MCP, `dryRun` previews and human-approved staged changesets (`site:system/Pending_Changes`), persistent redacted audit trails (`site:system/Mcp_Audit`), and OAuth 2.1 RFC 9728 discovery.

## Quick Taste

### Desktop Demo Download

Download a pre-built release for your platform from [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest) — every package bundles a custom JRE, so no separate Java installation is required:

- **macOS (Apple Silicon / Intel):** Open the `.dmg`, drag `Datasheet.app` to Applications, and launch it.
- **Linux (x86_64 / ARM64):** Extract the `.tar.gz` archive and run `./Datasheet`.
- **Windows (x86_64 / ARM64):** Extract the `.zip` archive and run `Datasheet.exe`.

On first launch, The Datasheet opens your browser to **http://localhost:8080/** and automatically seeds an instructional demo datasheet (a sample inventory, finance, and fulfillment workspace) so you can explore a working example right away. The demo is for illustration and learning, not a core product — when you are ready to build for your own domain, create a new blank Datasheet from the sidebar or launch with `--no-bootstrap` (or `DATASHEET_BOOTSTRAP_DEMO=false`).

Ready for a guided tour — or looking for `SHA256SUMS.txt` verification, macOS/Windows first-launch notes, server/CLI packages, or building from source? Continue to [Getting Started and First Tour](getting-started.md).

### 60-Second AI Governance Quickstart

Clone the repository and launch the minimal Git-checked-in `deploy/gitops-example` workspace (`Inventory` auto-seeds via Liquibase and `StockGuardPlugin` guards both SQL and CSV):

```bash
# Headless HTTP + Streamable HTTP MCP (/mcp) + Operator Grid UI (http://127.0.0.1:8080/)
mvn clean install -DskipTests
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --noopen --no-splash --daemon

# Or run with Docker Compose (multi-stage JDK 25 build; no prior local mvn run needed)
docker compose -f deploy/docker-compose.yml up --build

# Or run over local stdio MCP (for Claude Desktop / Cursor / IDE clients)
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --mcp-stdio --mcp-profile operator
```

Follow the full walkthrough in [60-Second AI Governance Quickstart](getting-started.md#60-second-ai-governance-quickstart).

## Get The Datasheet

- **Pre-Built Releases (macOS, Linux, Windows):** [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest)
- **Source Code:** [github.com/DaveVoorhis/Datasheet](https://github.com/DaveVoorhis/Datasheet)
- **Packaging and Installers:** See `deploy/buildProduct.sh` in the repository for building macOS `.dmg`, Linux `.tar.gz`, Windows `.zip`, and `StandAloneServer` packages with bundled custom JREs.

## Authorship

The Datasheet is produced by **Dave Voorhis**, with code and documentation co-authored by **Google Gemini**.

## License

The Datasheet is licensed under the [Apache License, Version 2.0](https://github.com/DaveVoorhis/Datasheet/blob/main/LICENSE).

There are no pure GPL or AGPL dependencies in The Datasheet or `datasheet-sdk`, so applications built with The Datasheet and plugins targeting `datasheet-sdk` are not obligated to be GPL-licensed. Engine distributions include certain weak-copyleft or exception-licensed components — `jfreechart` and `openhtmltopdf` (LGPL-2.1-or-later), dual-licensed `logback` (EPL-2.0 / LGPL-2.1), `h2` (MPL-2.0 / EPL-1.0), and `jaxb-api` (CDDL-1.1 / GPL-2.0 with the Classpath Exception), plus bundled OpenJDK JREs (GPL-2.0 with the Classpath Exception) in native installers. See [THIRD-PARTY-NOTICES.txt](https://github.com/DaveVoorhis/Datasheet/blob/main/THIRD-PARTY-NOTICES.txt) and [Licensing Notes for Distributing Applications](building-applications.md#licensing-notes-for-distributing-applications) for redistribution details regarding shaded LGPL libraries and external JDBC drivers (such as MySQL Connector/J).
