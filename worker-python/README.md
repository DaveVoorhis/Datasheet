# ds-runtime-python

Zero-external-dependency Python worker implementing the uniform Datasheet Code worker HTTP contract. It can run standalone, inside Docker, or be spawned automatically on loopback by the engine's `LocalWorkerManager`.

See the [root README](../README.md) and [Module Boundaries & Multi-Language Runtime Architecture](../README.md#module-boundaries--multi-language-runtime-architecture) for details.

## Key Files

- `worker.py` — `ThreadingHTTPServer` exposing `GET /health` (including `reportPlugins`), `POST /artifacts/load`, `/invoke/{plugin}`, `/endpoint/{plugin}`, `/datasource/{plugin}`, `/type/{plugin}`, `/form/{plugin}`, and `/report/{plugin}`. Uses `importlib` namespace isolation for commit-pinned artifacts, prunes superseded `workspace:<dsId>:python:r*` revisions on load, and uses `contextvars` for request-scoped `RestSiteContext` proxies (honoring datasheet-scoped `X-Site-Api-Url`, with legacy `X-Cell-Api-Url` fallback). When `DATASHEET_WORKER_DEBUG_ALLOWED=true`, also exposes the `sys.settrace` debugger endpoints `GET /_debug/events` and `POST /_debug/{enable,disable,breakpoints,options,command,variables,evaluate}`.
- `site_context.py` — HTTP-backed `RestSiteContext` client for querying datasources, reading schemas, running guarded CRUD, calling peer Sites/endpoints, and propagating transaction IDs and Bearer JWTs. Includes compatibility aliases (`RestCellContext`, `get_cell_id`, `call_remote_cell`).
- `plugins/sample_python_plugins.py` — Built-in sample plugins covering every SPI:
  - `PythonStockGuardPlugin` (hook)
  - `PythonInventorySummaryPlugin` (REST endpoint)
  - `PythonMetricsDatasourcePlugin` (read-only datasource)
  - `PythonScratchpadDatasourcePlugin` (update-able datasource)
  - `PythonSemverTypePlugin` (custom type)
  - `PythonInventoryFormCodeBehindPlugin` (form code-behind)
- `Dockerfile` — Runs `worker.py` on a slim Python base image exposing port `9091` with a `/plugins` volume and healthcheck.

## Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_WORKER_HOST` | `127.0.0.1` (`0.0.0.0` in Docker) | HTTP bind address. |
| `DATASHEET_WORKER_PORT` | `9091` | HTTP listen port. |
| `DATASHEET_PLUGIN_DIR` | `./plugins` (`/plugins` in Docker) | Directory for plugin modules and loaded commit artifacts. |
| `DATASHEET_BUILTIN_PLUGIN_DIR` | `./plugins` (`/app/builtin-plugins` in Docker) | Directory scanned for built-in plugins on startup. |
| `DATASHEET_SDK_PYTHON_DIR` | *(empty)* | Optional path providing Python SDK modules for workspace plugins. |
| `DATASHEET_SITE_ID` | `local-site` | Site identifier passed to `RestSiteContext` (fallback alias: `DATASHEET_CELL_ID`). |
| `DATASHEET_SITE_API_URL` | `http://host.docker.internal:8080` | Fallback Site API URL when `X-Site-Api-Url` is omitted (include `/datasheets/<dsId>` when calling datasheet-scoped routes directly; fallback alias: `DATASHEET_CELL_API_URL`). |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret required in `X-Worker-Secret`. |
| `DATASHEET_AUTH_TOKEN` | *(empty)* | Optional fallback Bearer token for callbacks to the configured Site API origin. |
| `DATASHEET_WORKER_DEBUG_ALLOWED` | *(empty / `false`)* | Set to `true` to enable `/_debug/*` `sys.settrace` debugger control endpoints (set automatically by `LocalWorkerManager`). |

## Run

```bash
# Run locally with Python
python3 worker-python/worker.py

# Build and run with Docker
docker build -t ds-runtime-python:latest worker-python
docker run --rm -p 9091:9091 \
  -e DATASHEET_SITE_ID=local-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  ds-runtime-python:latest
```
