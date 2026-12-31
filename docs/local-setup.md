---
layout: default
title: Local Setup
nav_order: 3
---

# Setting Up a Local Datasheet

A local **Site** runs on your workstation, binds to `127.0.0.1` by default, and gives you full access to SQL databases, files, external REST APIs, Git repositories, multi-language plugins, and MCP-compatible AI assistants.

---

## Choosing How to Run Locally

| Mode | Command / Launcher | Default Data Directory | Best For |
| --- | --- | --- | --- |
| **Packaged desktop app** | macOS `Datasheet.app`, Linux `./Datasheet`, Windows `Datasheet.exe` | `~/.datasheet-data` | Everyday use with no JDK required |
| **Shaded fat JAR** | `java -jar datasheet/target/datasheet-<version>-all.jar` | `./.datasheet-data` | Developing from source or running custom projects |
| **Local background daemon** | `DatasheetServer.sh` / `.cmd` or add `--noopen --daemon` | `~/.datasheet-data` or `./.datasheet-data` | Always-on local API, shared `ds://` host, or HTTP MCP server |

By default, opening the UI starts the server and closing the browser shuts it back down. Pass `--noopen --daemon` whenever you want the engine to stay running in the background.

---

## Starting Clean vs. Pre-Seeding

When `--data-dir` is empty, The Datasheet seeds the instructional demo datasheet (a sample inventory, finance, and fulfillment workspace provided for demonstration only — not a core product) by default. Use `--data-dir`, `--no-bootstrap` (or `DATASHEET_BOOTSTRAP_DEMO=false`), and `--seed-dir` to start clean for your own domain or control what your local Site starts with:

```bash
# Separate clean workspace directory with no demo data
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ~/my-datasheets \
  --no-bootstrap

# Seed an empty data directory from an existing datasheet folder or .dsapp.zip
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ~/project-a-data \
  --seed-dir ~/exports/starter-app.dsapp.zip
```

You can also run multiple isolated Sites side-by-side on different ports and IDs:

```bash
java -jar datasheet/target/datasheet-<version>-all.jar \
  --site-id laptop-lab \
  --port 8081 \
  --data-dir ~/lab-data
```

---

## Managing Multiple Datasheets

A single Site can host multiple **Datasheets** at once, loading each one on demand. Each Datasheet stores its configuration and local assets in `<dataDir>/datasheets/<id>/` (or a mounted external folder), while external SQL databases, REST APIs, linked `ds://` feeds, external files, or a custom `code/` directory can live outside it. Site-wide state — such as IAM storage and distributed transaction recovery logs — lives at the Site's root `<dataDir>`:

```text
<dataDir>/datasheets/<id>/
├── manifest.json   # Datasheet metadata, datasources, Views, Updates, Forms, Apps, Reports, hooks, lookups, endpoints
├── db/             # Local SQLite database files
├── files/          # Mounted or uploaded CSV, TXT, and Excel files
├── code/           # Canonical Git repository (git:code) with java/, python/, js/, endpoints.json, .sdk/
├── derived/        # Materialized View storage
└── migrations/     # Liquibase schema changelog history
```

Open the **Manage** button in the sidebar's **Datasheet** section to:

- **Create** a new blank workspace or clone an existing one.
- **Mount an external directory** so a workspace lives directly inside your project's Git repository or synced folder.
- **Rename** or **delete** workspaces.
- **Export / Import JSON** for lightweight manifest-only sharing (secrets redacted as `***`).
- **Backup & Restore (`.dsbackup.zip`)** for complete, checksum-verified archives including live SQLite (`VACUUM INTO`) and managed H2 (`BACKUP TO`) snapshots, external database snapshots, file datasources, materialized Views, Updates, migrations, and the `code/` Git repository.
- **Site Migration / Copy** to push or pull whole Datasheets directly between Sites (`COPY` or `MIGRATE`, with automatic `ds://` self-site URI rewriting).
- **Automated scripts:** Ready-to-schedule `scripts/datasheet-backup.{sh,ps1}`, `scripts/datasheet-restore.{sh,ps1}`, and `scripts/datasheet-migrate.{sh,ps1}` support both online (Site API) and `--offline` CLI operation. See `scripts/README.md` for scheduling examples.

---

## Connecting Your Own Data

### SQL Databases

SQLite and H2 are bundled out of the box and work with zero setup. To connect **PostgreSQL**, **MySQL**, **MariaDB**, **SQL Server**, **Oracle**, or **Sybase**, make the vendor JDBC driver JAR available on the classpath:

- **Packaged desktop app or `StandAloneServer` archive:** Drop the JDBC driver JAR into the `lib/` directory. It is picked up automatically on startup.
- **Shaded fat JAR:** Launch with `-cp` instead of `-jar` so the extra driver JARs are loaded alongside the engine:

```bash
java --enable-native-access=ALL-UNNAMED \
  -cp "datasheet/target/datasheet-<version>-all.jar:/path/to/jdbc-drivers/*" \
  org.reldb.datasheet.Datasheet
```

Once running, click **+ Connect** under **SQL Databases**, enter the JDBC URL and credentials, choose automatic or selective table inclusion, and optionally enable **read-only mode**.

> **Licensing note for external JDBC drivers:** Only SQLite and H2 are bundled with The Datasheet. If you add third-party JDBC driver JARs to `lib/` or the classpath — especially when packaging or redistributing a closed-source standalone application — verify each driver's license. In particular, **Oracle's MySQL Connector/J** (`mysql-connector-j`) uses **GPL-2.0 with the FOSS License Exception**, which does **not** cover closed-source distributions; use **MariaDB Connector/J** (LGPL-2.1, kept as a separate JAR) or a commercial license for closed-source MySQL distributions. See [Licensing Notes for Distributing Applications](building-applications.md#licensing-notes-for-distributing-applications).

### Keeping Secrets Out of Workspace Files

Never hardcode production passwords or API tokens inside workspace definitions you plan to export or commit to Git. JDBC URLs, usernames, passwords, and external REST headers/tokens support `${ENV_VAR}` and `${ENV_VAR:default}` placeholders resolved from environment variables or JVM system properties:

- Generic JDBC placeholders: `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}`
- Datasource-scoped placeholders: `${<DATASOURCE_ID>_URL}`, `${<DATASOURCE_ID>_USERNAME}`, `${<DATASOURCE_ID>_PASSWORD}`
- REST headers/tokens: `${API_TOKEN}` or `${API_BASE_URL:https://api.example.com}`

For example:

```bash
export INVENTORY_PASSWORD="your-local-secret"
java -jar datasheet/target/datasheet-<version>-all.jar
```

### Files (`.csv`, `.txt`, `.xls`, `.xlsx`)

Click **+ File** under **Datasources → Files** to upload, create, or mount local data files:

- **CSV (`.csv`):** Configure delimiter, charset, BOM handling, and automatic type inference.
- **Plain Text (`.txt`):** Edit lines 1:1 in **Row View** or toggle to the full **Text Editor** with regex Find/Replace, Go to Line, and line transforms (sort, dedupe, trim, case conversion).
- **Excel (`.xls`, `.xlsx`):** Preserves styles and evaluates formulas. Choose `WORKBOOK`, `SINGLE`, or `SPLIT` sheet mode, plus global or per-tab `startRow`, `startColumn`, and `hasHeader` offsets.

### External REST APIs (`rest:<id>`)

Click **+ Link** under **REST Datasources** to connect JSON REST APIs either manually or by importing an **OpenAPI JSON/YAML** specification. External APIs appear as editable grid tables plus RPC `Rest_Operations`, with support for parameterized filters, JSON cell editing, and validation hooks.

### Programmatic (`prog:<id>`) and Git (`git:<repo>`)

- **Programmatic:** Click **+ Mount** to bind a Java, Python, or Node.js `DatasourcePlugin` (read-only or update-able, optionally supporting `QUERY`).
- **Git-as-a-Database:** Browse commit history, branches, and source files of workspace Git repositories (`git:code`, `git:ops-policies`, or other linked repos) as structured grids.

---

### Editable ERD, SQL Views, Stored Routines and Datastore Migration

- **Editable ERD:** Open **ERD** on any writable SQL database to create tables, child tables, columns, and single/composite/self-referential foreign keys directly on the diagram (`+ Table`, `+ Child Table`, `+ Column`, `+ FK`, or `Connect FK` with **`C`**) — every change runs through Liquibase with revertible migration history.
- **SQL Views & Stored Procedures / Functions:** Use **`+ View`** on any writable SQL database to design native SQL views using the SQL/Graph/QBE View Designer with preview. On H2, PostgreSQL, MySQL/MariaDB, SQL Server, Oracle, and Sybase, use **`+ Proc`** to author, edit, drop, and execute stored procedures and functions (or expose them as hosted **`PROCEDURE`** REST endpoints).
- **Migrate / Derive:** Click **Migrate** in the sidebar or **Migrate / Derive** on any grid bar to plan and execute Liquibase-tracked `COPY` or `MIGRATE` operations between SQL tables/views, Datasheet Views, CSV/TXT/Excel files, REST APIs, `ds://` feeds, programmatic sources, Git repos, and `site:system` — targeting `SQL_TABLE`, `NEW_SQL_DATABASE`, `FILE_DATASOURCE`, `SQL_VIEW`, or `DATASHEET_VIEW`.

## Local Multi-Language Runtimes (Java, Python, Node.js)

You do not need Docker for local plugin development:

- **Java** plugins run in-process (`jvm-inprocess`) by default, compiled directly from the workspace `code/` directory.
- **Python 3** and **Node.js** workers spawn automatically on loopback when `python3` / `node` are available on your `PATH` and `DATASHEET_LOCAL_WORKERS=true` (the default).
- **Live Debugging:** Click **Debug** in the sidebar's **Code** section to debug Java (JDK JDI), Node.js (V8 Inspector CDP), and Python (`sys.settrace`) plugins on loopback with conditional breakpoints, logpoints, watches, and an in-workbench plugin runner.

Click **Runtimes** in the sidebar's **Code** section to inspect active workers, check loaded plugins, and build or reload commit-pinned artifacts.

## Connecting AI Assistants via MCP

Every Site Engine includes a built-in **Model Context Protocol (MCP)** server with:

- **63 MCP Tools** filtered by **MCP Tool Profiles** (`readonly` 11/10, `analyst` 18/17, `operator` 27/26, `admin` 63/62) spanning workspaces/backup/transfer, datasources, Views, Updates, schemas/migrations/lookups/types, datastore/view migrations (`migrate_database_or_table`), SQL views & stored procedures (`manage_sql_views`, `manage_stored_procedures`), hook-guarded CRUD with `dryRun`/`stage` and `list_pending_changes`/`get_pending_change`, SQL queries (enforcing `SqlReadOnlyGuard`), `ds://` sharing and endpoints (including `PROCEDURE`), code workspace/Git/workers/2PC, and optional Tier 3 Forms, Applications, and Summary Reports (omitted under `--core-only`).
- **`ds://` MCP Resources & Templates** (`info`, `datasheets/{datasheetId}`, `datasheets/{datasheetId}/endpoints/openapi.json`, table/View schemas and rows, `updates/{updateId}`, reports, and Git files; fixed-datasheet MCP endpoints are served at `/datasheets/:dsId/mcp`).
- **3 Workflow Prompts:** `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api`.

All MCP writes pass through the same validation hooks, column types, and IAM access policies as the web UI and REST API, and every invocation (plus failed `resources/read` calls) is recorded immediately with redacted arguments in `site:system/Mcp_Audit`.

### Option A: Local Stdio (Claude Desktop, Cursor, Local IDEs)

Use `--mcp-stdio` (all logs and a single startup notice naming the active profile and `--mcp-profile readonly` override are routed strictly to `stderr` so `stdout` carries pure JSON-RPC 2.0). Unauthenticated `--mcp-stdio` defaults to `operator` (blocks DDL, code, and admin tools while keeping hook-guarded CRUD working). Pass `--mcp-profile readonly` for read-only exploration, or configure per-Datasheet `mcpPolicy` (`profile`, `allowTools`, `denyTools`, `requireApproval`, `requireApprovalRoles`) in `manifest.json` — manifest policies can only narrow, never widen, the active Site ceiling.

```json
{
  "mcpServers": {
    "datasheet": {
      "command": "java",
      "args": [
        "-jar",
        "/path/to/Datasheet/datasheet/target/datasheet-<version>-all.jar",
        "--mcp-stdio",
        "--mcp-profile",
        "operator"
      ],
      "env": {
        "DATASHEET_DATA_DIR": "/path/to/your/.datasheet-data"
      }
    }
  }
}
```

### Dry-Run, Staged Changesets & Human-in-the-Loop Approval

- Pass `"dryRun": true` on `insert_row`, `update_row`, `delete_row`, or `execute_update` to validate RBAC, custom types, optimistic concurrency preconditions, and `SitePlugin` hooks (with a read-only `SiteContext`) without mutating live data.
- Pass `"stage": true` (or set `mcpPolicy.requireApproval: true` / `requireApprovalRoles`) to queue validated writes into `site:system/Pending_Changes` (`pending-changes.json`).
- Open the **Pending** badge in the Operator Workbench header to inspect before/after diffs and click **Approve & Commit** (re-runs hooks + ETag conflict check, returning HTTP `409 CONFLICT` on concurrent edits) or **Reject** with a reason.

### Option B: Streamable HTTP (When Your Local Site Is Already Running)

```json
{
  "mcpServers": {
    "datasheet": {
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

Legacy HTTP+SSE clients can connect to `GET http://localhost:8080/mcp/sse` and post to `POST http://localhost:8080/mcp/messages?sessionId=...`.

---

## Next Steps

- Ready to share a Site on a server with HTTPS, OIDC/OAuth 2.0 sign-in, and RBAC? Continue to [Setting Up a Hosted Datasheet](hosted-setup.md).
- Want to write custom hooks, REST endpoints, or form code-behind? See [Datasheet Code, Plugins and Hosted APIs](logic-and-apis.md).
