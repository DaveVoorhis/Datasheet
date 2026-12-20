# datasheet-sdk

`org.reldb.datasheet:datasheet-sdk` is the minimal Java 25 contract library for writing Datasheet Cell Logic plugins and calling a Cell Engine over HTTP. Jackson (`jackson-databind` and `jackson-datatype-jsr310`) is its only runtime dependency so plugins never couple to Vert.x, JDBC drivers, HikariCP, or JGit.

See the [root README](../README.md) and [Module Boundaries & Polyglot Runtime Architecture](../README.md#module-boundaries--polyglot-runtime-architecture) for architectural context.

## Plugin SPI Interfaces

| Interface | Purpose |
| --- | --- |
| `CellPlugin` | Base plugin contract for row/column trigger hooks (`handleTrigger`), dynamic column lookups (`provideLookupOptions`), and SDK version checks (`getRequiredSdkVersion`). |
| `RestEndpointPlugin` | Implements hosted `PLUGIN` endpoints under `/endpoints/*` (`handleRequest`). |
| `DatasourcePlugin` | Implements programmatic `prog:<id>` virtual datasources (read-only or update-able CRUD + optional `QUERY`). |
| `DatasheetTypePlugin` | Implements custom validated/formatted column types (`DESCRIBE`, `VALIDATE`, `PARSE`, `FORMAT`). |
| `FormCodeBehindPlugin` | Implements form lifecycle, field change, and button click handlers (with helper `FormCodeBehindHandlerCache`). |

## Core Membrane, Models & Versioning

- **Cell Context Membrane:** `CellContext` provides location-transparent query, schema, guarded CRUD, remote Cell, endpoint, and transaction calls. `org.reldb.datasheet.cell.sdk.http.RestCellContext` implements `CellContext` over HTTP for containerized/remote workers.
- **Addressing & Schema Models:** `CellUri`, `DatasheetType`, `CellValue`, `QueryResult`, `TableMetadata`, `ColumnMetadata`, `ForeignKeyMetadata`, `ColumnLookupMetadata`, `LookupOption`, and `PluginMetadata`.
- **Request/Response DTOs:** `TriggerEvent`, `ActionResponse`, `CellResponse`, `EndpointRequest`/`EndpointResponse`, `DatasourceRequest`/`DatasourceResponse`, `DatasheetTypeDefinition`/`Request`/`Response`, and `FormEventRequest`/`FormEventResponse`.
- **Semantic Versioning:** `SemanticVersion`, `VersionInfo`, and `SdkVersion` (backed by filtered `META-INF/datasheet-sdk-version.properties`).

## Build & Test

```bash
# Run SDK unit tests
mvn -pl sdk test

# Package SDK JAR and attached -sources.jar (also bundled into workspace .sdk/)
mvn -pl sdk package
```
