[Home](index.md) · [Getting Started](getting-started.md) · [Building Applications](building-applications.md) · **Local Setup** · [Hosted Setup](hosted-setup.md) · [Cell Logic & APIs](cell-logic-and-apis.md) · [Reference](reference.md)

# Setting Up a Local Datasheet

A local **Cell** runs on your workstation, binds to `127.0.0.1` by default, and gives you full access to SQL databases, files, external REST APIs, Git repositories, polyglot plugins, and MCP-compatible AI assistants.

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

Use `--data-dir`, `--no-bootstrap`, and `--seed-dir` to control what your local Cell starts with:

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

You can also run multiple isolated Cells side-by-side on different ports and IDs:

```bash
java -jar datasheet/target/datasheet-<version>-all.jar \
  --cell-id laptop-lab \
  --port 8081 \
  --data-dir ~/lab-data
```

---

## Managing Multiple Datasheets

A Cell can host one or more **Datasheets** **simultaneously active and lazily loaded on first access**. Each Datasheet persists its manifest and local assets in `<dataDir>/datasheets/<id>/` (or a mounted external directory), while external SQL databases, REST APIs, linked `ds://` feeds, external files, or a custom `code/` directory may live outside it — and Cell-wide state (such as IAM storage and the 2PC recovery log) lives at the Cell's root `<dataDir>`:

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
- **Backup & Restore (`.dsbackup.zip`)** for complete, SHA-256 verified archives including local SQLite databases (`VACUUM INTO`), external JDBC database snapshots, external file datasources, derived snapshots, migrations, and the `code/` Git repository.
- **Cell Migration / Copy** to push or pull whole Datasheets directly between Cells (`COPY` or `MIGRATE`, with automatic `ds://` self-cell URI rewriting).
- **Automated scripts:** Ready-to-schedule `scripts/datasheet-backup.{sh,ps1}`, `scripts/datasheet-restore.{sh,ps1}`, and `scripts/datasheet-migrate.{sh,ps1}` support both online (Cell API) and `--offline` CLI operation. See `scripts/README.md` for scheduling examples.

---

## Connecting Your Own Data

### SQL Databases

SQLite is bundled out of the box and works with zero setup. To connect **PostgreSQL**, **MySQL**, **MariaDB**, **SQL Server**, **Oracle**, or **Sybase**, make the vendor JDBC driver JAR available on the classpath:

- **Packaged desktop app or `StandAloneServer` archive:** Drop the JDBC driver JAR into the `lib/` directory. It is picked up automatically on startup.
- **Shaded fat JAR:** Launch with `-cp` instead of `-jar` so the extra driver JARs are loaded alongside the engine:

```bash
java --enable-native-access=ALL-UNNAMED \
  -cp "datasheet/target/datasheet-<version>-all.jar:/path/to/jdbc-drivers/*" \
  org.reldb.datasheet.Datasheet
```

Once running, click **+ Connect** under **SQL Databases**, enter the JDBC URL and credentials, choose automatic or selective table inclusion, and optionally enable **read-only mode**.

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

## Local Polyglot Runtimes (Java, Python, Node.js)

You do not need Docker for local plugin development:

- **Java** plugins run in-process (`jvm-inprocess`) by default, compiled directly from the workspace `code/` directory.
- **Python 3** and **Node.js** workers spawn automatically on loopback when `python3` / `node` are available on your `PATH` and `DATASHEET_LOCAL_WORKERS=true` (the default).

Click **Runtimes** in the sidebar's **Code** section to inspect active workers, check loaded plugins, and build or reload commit-pinned artifacts.

---

## Connecting AI Assistants via MCP

Every Cell Engine includes a built-in **Model Context Protocol (MCP)** server with:

- **50 MCP Tools** spanning workspaces, datasources, Views, schemas/migrations/lookups/types, hook-guarded CRUD and SQL queries, `ds://` sharing and endpoints, code workspace/Git/workers/2PC, Forms, Applications, and Summary Reports.
- **`ds://` MCP Resources & Templates** (`info`, `datasheets/{datasheetId}`, `datasheets/{datasheetId}/endpoints/openapi.json`, table/View schemas and rows, reports, and Git files; fixed-datasheet MCP endpoints are served at `/datasheets/:dsId/mcp`).
- **3 Workflow Prompts:** `design-datasheet`, `analyze-datasheet`, and `expose-datasheet-api`.

All MCP writes go through `GuardedMutationService` (enforcing validation hooks) and IAM RBAC policies when auth is enabled.

### Option A: Local Stdio (Claude Desktop, Cursor, Local IDEs)

Use `--mcp-stdio` (all logs are routed strictly to `stderr` so `stdout` carries pure JSON-RPC 2.0). If using the `StandAloneServer` archive, you can also point at `DatasheetMcp.sh` / `DatasheetMcp.cmd`.

```json
{
  "mcpServers": {
    "datasheet": {
      "command": "java",
      "args": [
        "-jar",
        "/path/to/Datasheet/datasheet/target/datasheet-<version>-all.jar",
        "--mcp-stdio"
      ],
      "env": {
        "DATASHEET_DATA_DIR": "/path/to/your/.datasheet-data"
      }
    }
  }
}
```

### Option B: Streamable HTTP (When Your Local Cell Is Already Running)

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

- Ready to share a Cell on a server with HTTPS, OIDC/OAuth 2.0 sign-in, and RBAC? Continue to [Setting Up a Hosted Datasheet](hosted-setup.md).
- Want to write custom hooks, REST endpoints, or form logic? See [Cell Logic, Plugins and Hosted APIs](cell-logic-and-apis.md).
