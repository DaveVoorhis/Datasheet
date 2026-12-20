# datasheet-worker (`ds-runtime-jvm`)

`org.reldb.datasheet:datasheet-worker` is the isolated JVM runtime worker for executing Datasheet `CellPlugin` JARs outside the host Cell Engine process (typically in a container). It uses the JDK's built-in `HttpServer` with Virtual Threads and depends only on `datasheet-sdk` plus SLF4J/Logback.

See the [root README](../README.md) and [Module Boundaries & Polyglot Runtime Architecture](../README.md#module-boundaries--polyglot-runtime-architecture) for details.

## Key Components

- `CellWorkerMain` — Serves the uniform HTTP worker contract and binds a thread-local `RestCellContext` proxy pointing back to the host Cell Engine API:
  - `GET /health`
  - `POST /artifacts/load` (base64 `.jar` bundles keyed by `<repo>@<commitHash>`)
  - `POST /invoke/{plugin}`, `/endpoint/{plugin}`, `/datasource/{plugin}`, `/type/{plugin}`, `/form/{plugin}`
- `PluginJarLoader` — Discovers and loads `CellPlugin` implementations from plugin JARs using commit-scoped `URLClassLoader` isolation.
- `Dockerfile` — Packages the shaded JAR on an Eclipse Temurin Alpine JRE base image exposing port `9090` with a `/plugins` volume and healthcheck.

## Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_WORKER_HOST` | `127.0.0.1` (`0.0.0.0` in Docker) | HTTP bind address. |
| `DATASHEET_WORKER_PORT` | `9090` | HTTP listen port. |
| `DATASHEET_PLUGIN_DIR` | `/plugins` | Directory scanned for default JARs and extracted commit artifacts. |
| `DATASHEET_CELL_ID` | `local-cell` | Cell identifier passed to `RestCellContext`. |
| `DATASHEET_CELL_API_URL` | `http://host.docker.internal:8080` | Fallback Cell API URL when `X-Cell-Api-Url` is omitted. |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret required in `X-Worker-Secret`. |
| `DATASHEET_AUTH_TOKEN` | *(empty)* | Optional fallback Bearer token for callbacks to the configured Cell API origin. |

## Build & Run

```bash
# Build shaded fat JAR (datasheet-worker-<version>-all.jar)
mvn -pl worker -am package -DskipTests

# Run directly
java -jar worker/target/datasheet-worker-<version>-all.jar

# Build and run with Docker
docker build -t ds-runtime-jvm:latest worker
docker run --rm -p 9090:9090 \
  -e DATASHEET_CELL_ID=local-cell \
  -e DATASHEET_CELL_API_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/.datasheet-data/datasheets/default/code/.built:/plugins:ro" \
  ds-runtime-jvm:latest
```
