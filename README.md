# The Datasheet

**The Datasheet** is a distributed, database-agnostic, editable grid and polyglot logic platform built on the **Uniform Cell Architecture**.

It unifies relational databases (accessed via standard JDBC/ODBC drivers), version-controlled application logic (hosted in Git and executed in isolated runtimes), and a schema-driven spreadsheet-like Grid UI—with **no conceptual distinction between local and shared hosts**.

## Core Terminology

| Term | Meaning |
| --- | --- |
| **Cell** | An individual, autonomous instance of the Datasheet system (local on a laptop or shared on a central server—technically identical). |
| **Cell Engine** | The host software (`datasheet-cell-engine`) managing JDBC pools, JGit repositories, plugin execution, peer routing, and the REST API. |
| **Cell API** | The uniform REST-over-HTTP(S) surface exposed by every Cell for data, metadata, logic, Git grids, peers, and transactions. |
| **Cell SDK** | The contract library (`org.reldb.datasheet.cell.sdk`) defining `CellPlugin` and the `CellContext` membrane API. |
| **Cell Logic** | Version-controlled business rules, validators, and functions (starting with Java JARs, designed for polyglot containerized workers). |
| **Cell URI** | Location-transparent addressing using `ds://<cell-id>/<resource>` (e.g., `ds://local-cell/demo-sqlite/Inventory`). |

## Repository Layout

```
Datasheet/
├── datasheet-cell-sdk/         # CellPlugin, CellContext, TriggerEvent, CellUri, RestCellContext
├── datasheet-sample-plugins/   # Reference plugin: PriceGuardPlugin (rejects >20% price hikes)
├── datasheet-cell-worker/      # Containerized JVM runtime worker (ds-runtime-jvm + Dockerfile)
├── datasheet-cell-engine/      # Vert.x Cell Engine, HikariCP catalog, JGit VFS, Grid UI
└── docs/
    └── ARCHITECTURE.md         # Architectural design summary
```

## Prerequisites

- **Java 21+** (tested with OpenJDK 24 / `--release 21`)
- **Apache Maven 3.9+**
- **Docker** (optional—only required when running Cell Logic in isolated worker containers)

## Build & Test

```bash
mvn test
mvn package
```

## Run the Vertical Slice Prototype

Start a local Cell Engine (automatically seeds a SQLite `Inventory` table, a JGit `cell-logic` repository containing `PriceGuardPlugin.java`, and binds `PriceGuardPlugin` to `Inventory.price`):

```bash
java -jar datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar
```

Open **http://localhost:8080/** to explore the **Single Pane of Glass** Grid UI:
- Edit a `price` cell in `demo-sqlite / Inventory` by <= 20% and click **Commit Changes** (approved and saved to SQLite).
- Try increasing a `price` by > 20% (intercepted by `PriceGuardPlugin` and rejected with HTTP `422`).
- Browse `git:cell-logic / Commits`, `Branches`, and `Source_Files` in the same grid; click a file's content to edit and commit directly to Git.

### Example `curl` Commands

```bash
# Inspect Cell identity, datasources, Git repos, and active hooks
curl http://localhost:8080/api/v1/cell/info

# Reflect unified schema & attached plugins for Inventory
curl http://localhost:8080/api/v1/datasources/demo-sqlite/tables/Inventory/schema

# Attempt a >20% price hike (rejected with HTTP 422 by PriceGuardPlugin)
curl -i -X PATCH http://localhost:8080/api/v1/datasources/demo-sqlite/tables/Inventory/rows/1 \
  -H "Content-Type: application/json" \
  -d '{"price": 99.99}'

# View Git commit history as a grid result set
curl http://localhost:8080/api/v1/logic/repos/cell-logic/commits
```

## Running Cell Logic in a Container (`ds-runtime-jvm`)

Build the worker image and point a Cell Engine at it:

```bash
docker build -t ds-runtime-jvm:latest datasheet-cell-worker

docker run --rm -p 9090:9090 \
  -e DATASHEET_CELL_ID=local-cell \
  -e DATASHEET_CELL_API_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/datasheet-sample-plugins/target:/plugins:ro" \
  ds-runtime-jvm:latest

DATASHEET_WORKER_URL=http://localhost:9090 \
  java -jar datasheet-cell-engine/target/datasheet-cell-engine-0.1.0-SNAPSHOT-all.jar
```

## Configuration (Environment Variables)

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_CELL_ID` | `local-cell` | Unique identifier of this Cell |
| `DATASHEET_HOST` | `0.0.0.0` | HTTP bind address |
| `DATASHEET_PORT` | `8080` | HTTP listen port |
| `DATASHEET_DATA_DIR` | `.datasheet-data` | Local storage directory for demo SQLite DB and Git repos |
| `DATASHEET_BOOTSTRAP_DEMO` | `true` | Seed sample `Inventory` table and `cell-logic` Git repo on startup |
| `DATASHEET_WORKER_URL` | *(empty — in-process)* | Base URL of a containerized `datasheet-cell-worker` |
