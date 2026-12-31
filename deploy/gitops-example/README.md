# GitOps Example Workspace

A minimal, single-directory **The Datasheet** workspace designed to be checked straight into Git and launched with zero interactive UI clicks.

## Contents

- `manifest.json` — Mounts a SQLite database (`${DATASHEET_PRODUCTS_DB_URL:jdbc:sqlite:data/products.db}`), a writable CSV file (`data/products.csv`), `StockGuardPlugin` hooks, and `mcpPolicy.profile = "operator"`.
- `code/java/src/main/java/example/StockGuardPlugin.java` — Blocks negative `stock`, negative `price`, and `>20%` price changes uniformly across Grid UI, REST, and MCP.
- `data/products.csv` — Sample tabular dataset.

## Launch

```bash
java -jar datasheet/target/datasheet-0.15.0-all.jar \
  --data-dir ./deploy/gitops-example \
  --core-only \
  --noopen --no-splash --daemon
```

Or via Docker Compose:

```bash
docker compose -f deploy/docker-compose.yml up --build
```

Include isolated Python and Node.js workers with `--profile workers`.
