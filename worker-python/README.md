# ds-runtime-python

Zero-external-dependency Python 3 worker implementing the uniform Datasheet Cell Logic worker HTTP contract. It can run standalone, inside Docker, or be spawned automatically on loopback by the engine's `LocalWorkerManager`.

See the [root README](../README.md) and [Module Boundaries & Polyglot Runtime Architecture](../README.md#module-boundaries--polyglot-runtime-architecture) for details.

## Key Files

- `worker.py` — `ThreadingHTTPServer` exposing `GET /health`, `POST /artifacts/load`, `/invoke/{plugin}`, `/endpoint/{plugin}`, `/datasource/{plugin}`, `/type/{plugin}`, and `/form/{plugin}`. Uses `importlib` namespace isolation for commit-pinned artifacts and `contextvars` for request-scoped `RestCellContext` proxies.
- `cell_context.py` — HTTP-backed `RestCellContext` client for querying datasources, reading schemas, running guarded CRUD, calling peer Cells/endpoints, and propagating transaction IDs and Bearer JWTs.
- `plugins/sample_python_plugins.py` — Built-in sample plugins covering every SPI:
  - `PythonStockGuardPlugin` (hook)
  - `PythonInventorySummaryPlugin` (REST endpoint)
  - `PythonMetricsDatasourcePlugin` (read-only datasource)
  - `PythonScratchpadDatasourcePlugin` (update-able datasource)
  - `PythonSemverTypePlugin` (custom type)
  - `PythonInventoryFormCodeBehindPlugin` (form code-behind)
- `Dockerfile` — Runs `worker.py` on `python:3.12-slim` exposing port `9091` with a `/plugins` volume and healthcheck.

## Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_WORKER_HOST` | `127.0.0.1` (`0.0.0.0` in Docker) | HTTP bind address. |
| `DATASHEET_WORKER_PORT` | `9091` | HTTP listen port. |
| `DATASHEET_PLUGIN_DIR` | `./plugins` (`/plugins` in Docker) | Directory for plugin modules and loaded commit artifacts. |
| `DATASHEET_BUILTIN_PLUGIN_DIR` | `./plugins` (`/app/builtin-plugins` in Docker) | Directory scanned for built-in plugins on startup. |
| `DATASHEET_SDK_PYTHON_DIR` | *(empty)* | Optional path providing Python SDK modules for workspace plugins. |
| `DATASHEET_CELL_ID` | `local-cell` | Cell identifier passed to `RestCellContext`. |
| `DATASHEET_CELL_API_URL` | `http://host.docker.internal:8080` | Fallback Cell API URL when `X-Cell-Api-Url` is omitted. |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret required in `X-Worker-Secret`. |
| `DATASHEET_AUTH_TOKEN` | *(empty)* | Optional fallback Bearer token for callbacks to the configured Cell API origin. |

## Run

```bash
# Run locally with Python 3.9+
python3 worker-python/worker.py

# Build and run with Docker
docker build -t ds-runtime-python:latest worker-python
docker run --rm -p 9091:9091 \
  -e DATASHEET_CELL_ID=local-cell \
  -e DATASHEET_CELL_API_URL=http://host.docker.internal:8080 \
  ds-runtime-python:latest
```
