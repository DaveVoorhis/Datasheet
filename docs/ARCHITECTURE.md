# Datasheet Architecture

## 1. Vision & Philosophy

**The Datasheet** collapses the traditional separation between relational databases, application logic, source control, and user interfaces into a single, spreadsheet-like collaborative workbench.

Three design principles govern the codebase:

1. **Uniform Cell Architecture (Location Transparency):**
   Every host—whether a developer's laptop or a shared enterprise server—runs the same **Cell Engine** exposing the same **Cell API**. Resources are addressed uniformly with `ds://<cell-id>/<resource>` URIs.
2. **DBMS Agnosticism via JDBC/ODBC:**
   A Cell encapsulates driver details and connection pools behind a virtual data layer (`DatasourceCatalog`, `SchemaIntrospector`, `JdbcDataService`), projecting any compliant relational database into unified `TableMetadata` schemas and JSON result sets.
3. **Code and Version Control as First-Class Data:**
   Application logic ("Cell Logic") is versioned in Git and projected through JGit (`GitRepositoryManager`) as virtual relational tables (`Commits`, `Branches`, `Source_Files`) rendered by the exact same Dynamic Grid UI as SQL tables.

## 2. System Topology

```
                   +-----------------------------------+
                   |     Dynamic Grid UI (Browser)     |
                   |  Schema-driven editable grids for |
                   |   SQL tables & Git virtual views  |
                   +-----------------+-----------------+
                                     | REST / HTTP(S)
                                     v
+-----------------------------------------------------------------------+
|                        Datasheet Cell Engine                          |
|  +-------------+   +------------------+   +------------------------+  |
|  | CellRouter  |-->| HookRegistry &   |-->| LogicExecutor          |  |
|  | (Vert.x)    |   | CellRegistry     |   | - InProcess (dev)      |  |
|  +------+------+   +------------------+   | - Container (HTTP/JVM) |  |
|         |                                 +-----------+------------+  |
|         +--------------------+                        |               |
|         v                    v                        | REST callback |
|  +---------------+   +------------------+             | (RestCellCtx) |
|  | JDBC Catalog  |   | Git Repo Manager |             v               |
|  | (HikariCP +   |   | (JGit Virtual    |   +----------------------+  |
|  |  Introspector)|   |  Grid Tables)    |   | Cell Worker Container|  |
|  +-------+-------+   +------------------+   | (ds-runtime-jvm)     |  |
|          |                                  |  - CellPlugin JARs   |  |
|          v                                  +----------------------+  |
|   SQLite / Postgres / Oracle / SQL Server / ODBC-bridged DBMS         |
+-----------------------------------------------------------------------+
```

## 3. Write Interception Flow

When a user edits a cell in the Grid UI and commits:

1. UI sends `PATCH /api/v1/datasources/{id}/tables/{table}/rows/{pk}` with `{ "price": 99.99 }`.
2. `CellRouter` reads the current row via `JdbcDataService` and queries `HookRegistry` for plugins bound to `(datasource, table, column)`.
3. For each matching hook, `CellRouter` builds a `TriggerEvent` containing the old value, proposed new value, full row context, and optional transaction ID, and invokes the plugin via `LogicExecutor`.
4. The `CellPlugin` can inspect the event, query local or remote datasources via `CellContext`, and return `ActionResponse.approve()`, `ActionResponse.modify(value)`, or `ActionResponse.reject(reason)`.
5. If any plugin rejects, the Cell Engine aborts with HTTP `422 Unprocessable Entity` and leaves the underlying database untouched. Otherwise, approved (or modified) values are committed via JDBC.

## 4. Planned Next Milestones

- **Dynamic Git Artifact Compilation / Loading:** Automatically compile or pull versioned plugin JARs from the exact Git commit hash pinned on a `PluginHook` and mount them into a container pool.
- **Polyglot Workers:** Add `ds-runtime-python` and `ds-runtime-js` worker images implementing the same `/health` and `/invoke/{plugin}` HTTP worker contract.
- **Identity & Access Management (IAM):** Offline-capable JWT verification so local and shared Cells enforce identical per-table and per-plugin permissions.
- **Full 2PC Participant Callbacks:** Extend `TransactionCoordinator` to issue remote `/prepare`, `/commit`, and `/rollback` calls across enlisted peer Cells and JDBC XA resources.
- **Streaming & Binary Payloads:** Add SSE/WebSocket live grid push updates and optional MessagePack/CBOR encoding when high-volume datasets demand it.
