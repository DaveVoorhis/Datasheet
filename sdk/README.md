# datasheet-sdk

`org.reldb.datasheet:datasheet-sdk` is the minimal Java contract library for writing Datasheet Cell Logic plugins and calling a Cell Engine over HTTP. Jackson (`jackson-databind` and `jackson-datatype-jsr310`) is its only runtime dependency so plugins never couple to Vert.x, JDBC drivers, HikariCP, or JGit.

See the [root README](../README.md) and [Module Boundaries & Polyglot Runtime Architecture](../README.md#module-boundaries--polyglot-runtime-architecture) for architectural context.

## Plugin SPI Interfaces

| Interface | Purpose |
| --- | --- |
| `CellPlugin` | Base plugin contract for row/column trigger hooks (`handleTrigger`), dynamic column lookups (`provideLookupOptions`), and SDK version checks (`getRequiredSdkVersion`). |
| `RestEndpointPlugin` | Implements hosted `PLUGIN` endpoints under `/endpoints/*` (`handleRequest`). |
| `DatasourcePlugin` | Implements programmatic `prog:<id>` virtual datasources (read-only or update-able CRUD + optional `QUERY`). |
| `DatasheetTypePlugin` | Implements custom validated/formatted column types (`DESCRIBE`, `VALIDATE`, `PARSE`, `FORMAT`). |
| `FormCodeBehindPlugin` | Implements form lifecycle, field change, and button click handlers (with helper `FormCodeBehindHandlerCache`). |
| `ReportCodeBehindPlugin` | Implements report lifecycle hooks (`BEFORE_EXECUTE`, `TRANSFORM_ROWS`, `AFTER_EVALUATE`, `CUSTOM`) with helper `ReportCodeBehindHandlerCache`. |

## Core Membrane, Models & Versioning

- **Cell Context Membrane:** `CellContext` provides location-transparent query, schema, guarded CRUD, remote Cell, endpoint, and transaction calls. `org.reldb.datasheet.sdk.http.RestCellContext` implements `CellContext` over HTTP for containerized/remote workers (note: pass `<baseUrl>/datasheets/<dsId>` as `cellApiBaseUrl` when targeting a datasheet-scoped API directly; the host engine supplies this automatically via `X-Cell-Api-Url`).
- **Addressing & Schema Models:** `CellUri` (enforcing canonical datasheet-scoped URIs of the form `ds://<cellId>/datasheets/<dsId>/...` for datasheet resources, including `views`, `updates`, `forms`, `applications`, `reports`, `resources`, `endpoints`, and `types`), `DatasheetType`, `CellValue`, `QueryResult`, `TableMetadata`, `ColumnMetadata`, `ForeignKeyMetadata`, `ColumnLookupMetadata`, `LookupOption`, and `PluginMetadata`.
- **Request/Response DTOs:** `TriggerEvent`, `ActionResponse`, `CellResponse`, `EndpointRequest`/`EndpointResponse`, `DatasourceRequest`/`DatasourceResponse`, `DatasheetTypeDefinition`/`Request`/`Response`, `FormEventRequest`/`FormEventResponse`, and `ReportEventRequest`/`ReportEventResponse`.
- **Semantic Versioning:** `SemanticVersion`, `VersionInfo`, and `SdkVersion` (backed by filtered `META-INF/datasheet-sdk-version.properties`).

## Datasource Access & Boundaries

- **Allowed via `CellContext`:**
  - Hook-guarded row CRUD (`insertRow`, `updateRow`, `deleteRow`) across writable providers: SQL, `rest:<id>`, `ds:<id>`, `prog:<id>`, `file:<id>`, writable materialized `views`, `git:<repo>` `Source_Files`, `forms`/`form:<id>`, `applications`/`app:<id>`, `reports`/`report:<id>`, and writable `cell:system` tables (`Endpoints`, `Hooks`, `Exposed_Resources`, `Peers`, `Datasheets`).
  - `executeQuery` against SQL, `ds:<id>` (when `allowQuery` is enabled), `prog:<id>` (when `supportsQuery` is true), and `views`.
  - `getTableMetadata`, `callEndpoint` / `callRemoteCell` with `ds://` URIs (including local/remote `rest:<id>` and exposed `resources`), and 2PC enlistment via `joinTransaction`.
  - Outside `CellContext`, plugins can also intercept writes via `CellPlugin.handleTrigger` and back programmatic `prog:<id>` datasources by implementing `DatasourcePlugin`.
- **Intentionally omitted from `CellContext`:**
  - Managing datasource definitions (registering, reconfiguring, renaming, or removing datasources; `cell:system`'s `Datasources` table is read-only).
  - SQL DDL and schema migrations (creating, altering, or dropping tables, columns, or foreign keys).
  - Arbitrary SQL updates (`executeUpdate` is not exposed; SQL `executeQuery` is query-only and read-only-guarded on read-only datasources).
  - A generic `listRows` method for non-SQL providers.
- **Runtime nuances (`LocalCellContext` vs. `RestCellContext`):**
  - In-process `LocalCellContext` invokes engine services directly—enforcing read-only flags, column types, and hooks, but not HTTP IAM role checks—and resolves `getTableMetadata` across all `GridDataProvider`s.
  - Worker `RestCellContext` (Java, JS, and Python) communicates over HTTP with the forwarded Bearer token so IAM policies (including admin checks on control-plane datasources) apply, and its `getTableMetadata` explicitly routes `rest:`, `ds:`, `prog:`, `file:`, `views`, and SQL datasources.

## Build & Test

```bash
# Run SDK unit tests
mvn -pl sdk test

# Package SDK JAR and attached -sources.jar (also bundled into workspace .sdk/)
mvn -pl sdk package
```
