# ds-runtime-js

Zero-external-dependency Node.js worker implementing the uniform Datasheet Code worker HTTP contract. It can run standalone, inside Docker, or be spawned automatically on loopback by the engine's `LocalWorkerManager`.

See the [root README](../README.md) and [Module Boundaries & Multi-Language Runtime Architecture](../README.md#module-boundaries--multi-language-runtime-architecture) for details.

## Key Files

- `worker.js` — Node.js `http` server exposing `GET /health` (including `reportPlugins`), `POST /artifacts/load`, `/invoke/{plugin}`, `/endpoint/{plugin}`, `/datasource/{plugin}`, `/type/{plugin}`, `/form/{plugin}`, and `/report/{plugin}`. Isolates commit-pinned artifacts from the module cache, prunes superseded `workspace:<dsId>:js:r*` revisions on load, and uses `AsyncLocalStorage` for request-scoped `RestSiteContext` proxies (honoring datasheet-scoped `X-Site-Api-Url`, with legacy `X-Cell-Api-Url` fallback). When `DATASHEET_WORKER_DEBUG_ALLOWED=true`, also exposes `POST /_debug/enable` and `POST /_debug/disable` to toggle the Node.js `node:inspector` V8 CDP debugger.
- `site-context.js` — HTTP-backed `RestSiteContext` client for querying datasources, reading schemas, running guarded CRUD, calling peer Sites/endpoints, and propagating transaction IDs and Bearer JWTs. Includes compatibility aliases (`RestCellContext`, `getCellId`, `callRemoteCell`).
- `plugins/sample-js-plugins.js` — Built-in sample plugins covering every SPI:
  - `JsSkuGuardPlugin` (hook)
  - `JsCatalogStatsPlugin` (REST endpoint)
  - `JsBuildInfoDatasourcePlugin` (read-only datasource)
  - `JsTodoDatasourcePlugin` (update-able datasource)
  - `JsHexColorTypePlugin` (custom type)
  - `JsInventoryFormCodeBehindPlugin` (form code-behind)
- `Dockerfile` — Runs `worker.js` on a Node.js Alpine base image exposing port `9092` with a `/plugins` volume and healthcheck.

## Environment Variables

| Variable | Default | Description |
| --- | --- | --- |
| `DATASHEET_WORKER_HOST` | `127.0.0.1` (`0.0.0.0` in Docker) | HTTP bind address. |
| `DATASHEET_WORKER_PORT` | `9092` | HTTP listen port. |
| `DATASHEET_PLUGIN_DIR` | `./plugins` (`/plugins` in Docker) | Directory for plugin modules and loaded commit artifacts. |
| `DATASHEET_BUILTIN_PLUGIN_DIR` | `./plugins` (`/app/builtin-plugins` in Docker) | Directory scanned for built-in plugins on startup. |
| `DATASHEET_SDK_JS_DIR` | *(empty)* | Optional path providing the `datasheet-sdk` JS module resolution root. |
| `DATASHEET_SITE_ID` | `local-site` | Site identifier passed to `RestSiteContext` (fallback alias: `DATASHEET_CELL_ID`). |
| `DATASHEET_SITE_API_URL` | `http://host.docker.internal:8080` | Fallback Site API URL when `X-Site-Api-Url` is omitted (include `/datasheets/<dsId>` when calling datasheet-scoped routes directly; fallback alias: `DATASHEET_CELL_API_URL`). |
| `DATASHEET_WORKER_SECRET` | *(empty)* | Optional shared secret required in `X-Worker-Secret`. |
| `DATASHEET_AUTH_TOKEN` | *(empty)* | Optional fallback Bearer token for callbacks to the configured Site API origin. |
| `DATASHEET_WORKER_DEBUG_ALLOWED` | *(empty / `false`)* | Set to `true` to enable loopback `/_debug/enable` and `/_debug/disable` inspector control endpoints (set automatically by `LocalWorkerManager`). |

## Run

```bash
# Run locally with Node.js
node worker-js/worker.js

# Build and run with Docker
docker build -t ds-runtime-js:latest worker-js
docker run --rm -p 9092:9092 \
  -e DATASHEET_SITE_ID=local-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  ds-runtime-js:latest
```
