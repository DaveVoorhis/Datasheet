# GitOps Example Workspace

A minimal, single-directory **The Datasheet** workspace designed to be checked straight into Git and launched with zero interactive UI clicks.

## Contents

- `manifest.json` — Mounts a SQLite database (`${DATASHEET_PRODUCTS_DB_URL:jdbc:sqlite:data/products.db}`), a writable CSV file (`file:products-csv` with `primaryKeyColumn: "sku"`), `StockGuardPlugin` hooks on both `products/Inventory` and `file:products-csv/products`, and `mcpPolicy.profile = "operator"`.
- `migrations/products/seed-changelog.xml` — Idempotent Liquibase changelog that auto-creates and seeds `Inventory` (`SKU-1001`..`SKU-1003`) on cold launch when `data/products.db` does not exist yet.
- `code/java/src/main/java/example/StockGuardPlugin.java` — Blocks negative `stock`, negative `price`, and `>20%` price changes uniformly across Grid UI, REST, and MCP on both `products/Inventory` and `file:products-csv/products`.
- `data/products.csv` — Sample writable tabular dataset matching the seeded SQL rows.

## Launch

```bash
java -jar datasheet/target/datasheet-<version>-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --noopen --no-splash --daemon
```

Or via Docker Compose (the multi-stage `deploy/Dockerfile` builds from source with JDK 25, so no prior local `mvn` run is required):

```bash
docker compose -f deploy/docker-compose.yml up --build
```

To include isolated Python and Node.js workers with `--profile workers`, pass the worker URL env vars (and override `DATASHEET_WORKER_SECRET` in production; it defaults to a matching value across all three services locally):

```bash
DATASHEET_PYTHON_WORKER_URL=http://worker-python:9091 \
DATASHEET_JS_WORKER_URL=http://worker-js:9092 \
  docker compose -f deploy/docker-compose.yml --profile workers up --build
```
