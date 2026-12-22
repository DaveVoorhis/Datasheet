<p style="text-align: center;">
  <img src="assets/logo.svg" alt="The Datasheet logo" width="84" height="84">
</p>

# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform for building live data workbenches, APIs, reports, and standalone applications.

Instead of splitting relational databases, spreadsheets, application UIs, reporting tools, REST APIs, and source control across separate stacks, The Datasheet brings them together inside a single collaborative workspace built on the **Uniform Cell Architecture**.

Whether you want to edit a SQLite or PostgreSQL table like a spreadsheet, generate a form-driven application for your team, publish analytical PDF and interactive HTML reports, or host validated REST endpoints backed by Java, Python, or Node.js logic, you use the same self-contained **Cell Engine**.

## Documentation Guides

- [Getting Started and First Tour](getting-started.md) — Build or download The Datasheet, launch it locally, and tour the seeded demo workspace.
- [Tutorial: Building an Application](building-applications.md) — Step-by-step guide to creating an Equipment Lending Tracker with tables, lookups, Views, Forms, a Summary Report, and a deployable Application.
- [Setting Up a Local Datasheet](local-setup.md) — Run locally as a desktop app, fat JAR, or daemon; manage workspaces; connect SQL, files, and REST APIs; and wire up AI assistants via MCP.
- [Setting Up a Hosted Datasheet](hosted-setup.md) — Deploy a shared server behind HTTPS with OIDC/OAuth 2.0 or JWT IAM, granular RBAC, external IAM database storage, Dockerized workers, and multi-Cell sharing.
- [Cell Logic, Plugins and Hosted APIs](cell-logic-and-apis.md) — Write validation hooks, hosted REST endpoints, form and report code-behind, programmatic datasources, and custom column types in Java, Python, or Node.js.
- [Reference: CLI, Config, URIs and Shortcuts](reference.md) — Complete tables for command-line flags, environment variables, `ds://` URIs, filter syntax, keyboard shortcuts, `cell:system` tables, and troubleshooting.

## On This Page

- [What is The Datasheet?](#what-is-the-datasheet)
- [Three Core Ideas](#three-core-ideas)
- [Core Concepts](#core-concepts)
- [What You Can Build](#what-you-can-build)
- [Quick Taste](#quick-taste)
- [Get The Datasheet](#get-the-datasheet)
- [License](#license)

---

## What is The Datasheet?

Most data-backed tools force you to choose between two worlds:

- **Spreadsheets** are immediate and visual, but fragile for relational integrity, multi-user APIs, version-controlled logic, and production deployment.
- **Custom database applications** are robust, but require stitching together a database, backend framework, frontend UI, reporting engine, authentication layer, and deployment pipeline before you can ship a single screen.

The Datasheet collapses that gap. You start directly with your data — SQLite, PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, Sybase, CSV/TXT/Excel files, external REST/OpenAPI APIs, or programmatic plugins — and layer on Views, Updates, Forms, Summary Reports, validation hooks, hosted REST endpoints, and deployable Applications as you need them.

Everything runs identically on a developer laptop or a shared server, and every change passes through the same schema checks, permission policies, and plugin hooks whether it comes from the browser Grid UI, a Form, a REST endpoint, or an AI assistant via MCP.

## Three Core Ideas

### 1. Uniform Cell Architecture

Every instance of The Datasheet — local desktop workbench, headless daemon, standalone app server, or shared enterprise host — runs the exact same **Cell Engine**. Every Cell exposes the same Web Grid UI (or locked form-only **Application Player** in `--app` mode), REST API (`/api/v1/*`), hosted endpoints (`/endpoints/*`), WebSocket/SSE live sync, and **Model Context Protocol (MCP)** server (`/mcp`, `/mcp/sse`, `--mcp-stdio`).

Resources are addressed uniformly with `ds://<cell-id>/<resource>` URIs across local and remote Cells.

### 2. Unified Virtual Grid

Eleven `GridDataProvider` implementations present very different backends behind one consistent schema, cursor pagination, filtering, sorting, and mutation model:

- **SQL Databases** (`<db>`) via JDBC/HikariCP with Liquibase schema migrations
- **External REST APIs** (`rest:<id>`) configured manually or imported from OpenAPI JSON/YAML
- **Linked `ds://` Feeds** (`ds:<id>`) shared by local or remote Cells
- **Programmatic Datasources** (`prog:<id>`) backed by Java, Python, or Node.js plugins
- **Files** (`file:<id>`) for `.csv`, `.txt`, `.xls`, and `.xlsx`
- **Git Repositories** (`git:<repo>`) projecting `Commits`, `Branches`, and `Source_Files`
- **Derived Views** (`views`) authored in SQL, visual Relational Graph, or QBE (optionally parameterized)
- **Forms** (`forms`, `form:<id>`), **Applications** (`applications`, `app:<id>`), **Summary Reports** (`reports`, `report:<id>`), and **`cell:system`** internal registries

### 3. Code, Routes and Version Control as First-Class Data

Executable logic in Java, Python, and Node.js — hooks, hosted REST endpoint handlers, programmatic datasources, custom column types, form/report code-behind, and tests — together with hosted route manifests (`endpoints.json`) lives in the workspace's canonical `code/` Git repository (`git:code`). Edits hot-reload live during development and can be committed for immutable, commit-pinned execution (`code@<commitHash>`).

## Core Concepts

| Term | Meaning |
| --- | --- |
| **Cell** | An autonomous instance of The Datasheet — identical on a laptop or a shared server — identified by `--cell-id` (default: `local-cell`). |
| **Datasheet** | A self-contained workspace directory (`<dataDir>/datasheets/<id>/` or a mounted external directory) owning `manifest.json`, `db/`, `files/`, `code/`, `derived/`, and `migrations/`. |
| **Datasource** | A connected source of tables or records: SQL database, file, external REST API, linked `ds://` feed, programmatic plugin, or Git repository. |
| **View** | A single-source or cross-source derived query authored interchangeably in **SQL**, visual **Graph**, or **QBE**. Can be live or materialized, and optionally parameterized with `:paramName`. |
| **Update** | A reusable, parameterized `INSERT`, `MERGE`, or `DELETE` operation between datasources with **Dry-Run Preview** before committing changes. |
| **Form** | A spreadsheet-grid UI layout with 23 widget types, merged cells, formulas, master-detail subforms, field-level lookups, endpoint calls, and optional polyglot code-behind. |
| **Summary Report** | A multi-band analytical report with headers, footers, breakpoints, subtotals, KPI bars, Markdown narratives, 22 2D/3D chart types, and PDF/DOCX/DOC/HTML/JSON export. |
| **Application** | A deployable, form-only package anchored by a `homeFormId` with optional navigable forms and reports, SemVer releases, custom/PWA icons, and standalone distribution bundles. |
| **Cell Logic** | Version-controlled hooks, dynamic lookups, custom column types, programmatic datasources, form/report code-behind, and REST endpoint handlers written in Java, Python, or Node.js. |
| **`ds://` URI** | Location-transparent addressing for any resource inside a Cell, such as `ds://local-cell/inventory/Inventory`, `ds://local-cell/views/low-stock-alerts`, or `ds://local-cell/apps/operations-portal`. |

Examples of `ds://` URIs you can paste straight into the location bar:

- `ds://local-cell/datasheets/default` — open a Datasheet workspace
- `ds://local-cell/inventory/Inventory` — browse a SQL table grid
- `ds://local-cell/inventory/sql` — open an interactive SQL session
- `ds://local-cell/inventory/erd` — view the database entity-relationship diagram
- `ds://local-cell/views/inventory-stock-search?min_stock=50` — invoke a parameterized View
- `ds://local-cell/forms/order-entry-master-detail` — open a master-detail Form
- `ds://local-cell/reports/inventory-executive-summary` — open a Summary Report
- `ds://local-cell/apps/operations-portal` — inspect an Application
- `ds://local-cell/endpoints/quotes/SKU-1001?qty=4` — address a hosted REST endpoint

## What You Can Build

- **Live Data Workbenches:** Replace ad-hoc database GUIs and brittle CSV scripts with a searchable, filterable, multi-source spreadsheet workbench that respects foreign keys, custom types, and Liquibase migrations.
- **Standalone and PWA Applications:** Design grid-based forms and master-detail screens, bundle them into a versioned **Application**, install them as a Progressive Web App, or export portable `.dsapp.zip` bundles and native desktop/server installers locked to form-only mode (`--app`).
- **Analytical Reports:** Build grouped, subtotalled reports with 2D/3D charts (16 2D JFreeChart + 6 3D perspective Java2D, plus offline interactive Plotly.js) and export them to PDF, DOCX, DOC, HTML, or JSON.
- **Hosted REST APIs:** Publish `PLUGIN`, `SQL`, and `TABLE_RESOURCE` routes under `/endpoints/*` with live OpenAPI 3.1 generation, JSON/CBOR/MessagePack negotiation, and hook-guarded writes.
- **AI-Connected Workspaces:** Expose every Cell safely through the built-in MCP server (50 tools, `ds://` resources, and 3 workflow prompts) over Streamable HTTP, legacy SSE, or `--mcp-stdio`.

## Quick Taste

If you have **Java JDK 25** and **Apache Maven** installed, clone the repository and launch a local Cell in two commands (it automatically seeds a full demo workspace on first launch):

```bash
mvn -pl datasheet -am package -DskipTests
java -jar datasheet/target/datasheet-<version>-all.jar
```

Your browser opens automatically to **http://localhost:8080/**. Ready for a guided tour? Continue to [Getting Started and First Tour](getting-started.md).

## Get The Datasheet

- **Pre-Built Releases (macOS, Linux, Windows):** [GitHub Releases (Latest)](https://github.com/DaveVoorhis/Datasheet/releases/latest)
- **Source Code:** [github.com/DaveVoorhis/Datasheet](https://github.com/DaveVoorhis/Datasheet)
- **Packaging and Installers:** See `deploy/buildProduct.sh` in the repository for building macOS `.dmg`, Linux `.tar.gz`, Windows `.zip`, and `StandAloneServer` packages with bundled custom JREs.

## License

The Datasheet is licensed under the [Apache License, Version 2.0](https://github.com/DaveVoorhis/Datasheet/blob/main/LICENSE).
