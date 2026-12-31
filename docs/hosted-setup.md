---
layout: default
title: Hosted Setup
nav_order: 4
---

# Setting Up a Hosted Datasheet

A hosted **Site** runs the exact same engine you use locally, configured to run headless (`--noopen --daemon`) behind an HTTPS reverse proxy with **IAM authentication and role-based access control (RBAC)**. For larger or multi-tenant deployments, you can also back IAM with an external database and run plugin workers in isolated Docker containers.

> **Important:** Always enable `DATASHEET_AUTH_ENABLED=true` whenever exposing a Site beyond `127.0.0.1` / `localhost`.

---

## Step 1 - Prepare the Server Package and Directory Layout

1. Build or download the **`StandAloneServer`** archive for your server OS/architecture (for example `Datasheet-<version>-linux-x64-server.tar.gz`) using `deploy/buildProduct.sh` — or deploy the shaded `datasheet-<version>-all.jar` with **Java JDK 25**.
2. Extract the server archive to a dedicated path such as `/opt/datasheet`.
3. Create a persistent data directory owned by an unprivileged service user (for example `datasheet`):

```bash
sudo useradd --system --home-dir /var/lib/datasheet --shell /usr/sbin/nologin datasheet
sudo mkdir -p /var/lib/datasheet /etc/datasheet
sudo chown -R datasheet:datasheet /var/lib/datasheet
```

4. Drop any external JDBC driver JARs (PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, Sybase) into `/opt/datasheet/lib/` so they are loaded automatically on startup.
   - *Licensing note:* Third-party JDBC drivers carry their own licenses. In particular, **Oracle's MySQL Connector/J** (`mysql-connector-j`, GPL-2.0 with the FOSS License Exception) does **not** cover closed-source/proprietary distributions without a commercial license; consider **MariaDB Connector/J** (LGPL-2.1, kept as a separate JAR) instead. See [Licensing Notes for Distributing Applications](building-applications.md#licensing-notes-for-distributing-applications).
5. Store runtime configuration and secrets in `/etc/datasheet/datasheet.env` (readable only by root and the service user, `chmod 640`):

```bash
DATASHEET_SITE_ID=ops-prod-site
DATASHEET_HOST=127.0.0.1
DATASHEET_PORT=8080
DATASHEET_DATA_DIR=/var/lib/datasheet
# Skip seeding the instructional demo datasheet on hosted servers
DATASHEET_BOOTSTRAP_DEMO=false
DATASHEET_SPLASH=false
DATASHEET_OPEN_BROWSER=false
DATASHEET_DAEMON=true
DATASHEET_DISABLE_IDE_LAUNCH=true

# Security and IAM
DATASHEET_AUTH_ENABLED=true
DATASHEET_PUBLIC_BASE_URL=https://datasheet.example.com
DATASHEET_BOOTSTRAP_ADMIN=alice@example.com
DATASHEET_IAM_SESSION_SECRET=replace-with-a-long-random-secret
```

6. Create a `systemd` unit at `/etc/systemd/system/datasheet.service`:

```ini
[Unit]
Description=The Datasheet Site Engine
After=network.target

[Service]
Type=simple
User=datasheet
Group=datasheet
WorkingDirectory=/opt/datasheet
EnvironmentFile=/etc/datasheet/datasheet.env
ExecStart=/opt/datasheet/DatasheetServer.sh
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

Enable and start the service:

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now datasheet
sudo systemctl status datasheet
```

If you are running the shaded JAR directly instead of the `StandAloneServer` archive, replace `ExecStart` with:

```ini
ExecStart=/usr/bin/java --enable-native-access=ALL-UNNAMED -cp "/opt/datasheet/datasheet-<version>-all.jar:/opt/datasheet/lib/*" org.reldb.datasheet.Datasheet --noopen --daemon --no-splash
```

---

## Step 2 - Put an HTTPS Reverse Proxy in Front

Keep The Datasheet bound to `127.0.0.1:8080` and terminate TLS at a reverse proxy. Make sure the proxy forwards standard host/protocol headers, upgrades WebSockets for **`/datasheets/*/ws/grid`**, and disables response buffering for SSE streams (**`/datasheets/*/stream/events`**, **`/mcp`**, and **`/datasheets/*/mcp`**).

### Option A: Caddy

```caddyfile
datasheet.example.com {
    reverse_proxy 127.0.0.1:8080 {
        flush_interval -1
    }
}
```

Caddy handles TLS certificates, WebSocket upgrades, and forwarding headers automatically, and `flush_interval -1` keeps SSE streams flowing immediately.

### Option B: Nginx

```nginx
server {
    listen 443 ssl http2;
    server_name datasheet.example.com;

    ssl_certificate     /etc/letsencrypt/live/datasheet.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/datasheet.example.com/privkey.pem;

    location ~ ^/datasheets/[^/]+/ws/grid$ {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-Host $host;
        proxy_read_timeout 3600s;
    }

    location ~ ^/(datasheets/[^/]+/(stream/events|mcp)|mcp) {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-Host $host;
        proxy_set_header Connection "";
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 3600s;
    }

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header X-Forwarded-Host $host;
    }
}
```

Set `DATASHEET_PUBLIC_BASE_URL=https://datasheet.example.com` so OAuth/OIDC redirect URLs always match the public HTTPS origin. If external browser apps call this Site from another origin, also set `DATASHEET_CORS_ORIGINS=https://app.example.com`.

---

## Step 3 - Enable Authentication and Portable IAM

With `DATASHEET_AUTH_ENABLED=true`, requests require a verified session cookie, Bearer JWT, or API token (`dsat_...`) across REST APIs, `/datasheets/:dsId/endpoints/*`, `ds://`, WebSocket/SSE, worker callbacks, and MCP.

- **`DATASHEET_BOOTSTRAP_ADMIN`** (`--bootstrap-admin`): Set to an email address (e.g., `alice@example.com`) or `provider:sub` so that user automatically receives the **`site-admin`** role on first sign-in.
- **`DATASHEET_IAM_SESSION_SECRET`**: Stable signing secret for browser login sessions. Default session lifetimes are **8 hours total** (`DATASHEET_IAM_SESSION_TTL=28800`) and **1 hour idle** (`DATASHEET_IAM_SESSION_IDLE_TTL=3600`).

### Configure Identity Providers (OIDC / OAuth 2.0)

Click **IAM** in the sidebar (or use `/api/v1/iam/providers`) to register one or more identity providers. Built-in presets cover:

| Preset Key | Provider | Protocol | Default Provisioning |
| --- | --- | --- | --- |
| `keycloak` | Keycloak (OIDC) | OIDC | `JIT_ACTIVE` |
| `google` | Google | OIDC | `APPROVAL_REQUIRED` |
| `entra` | Microsoft Entra ID (OIDC) | OIDC | `APPROVAL_REQUIRED` |
| `facebook` | Facebook | OAuth 2.0 | `APPROVAL_REQUIRED` |
| `oidc` | Generic OIDC Provider (Okta, Auth0, Authentik, etc.) | OIDC | `APPROVAL_REQUIRED` |
| `oauth2` | Generic OAuth 2.0 Provider | OAuth 2.0 | `APPROVAL_REQUIRED` |

When registering The Datasheet inside your identity provider, configure this exact redirect/callback URI:

```text
<DATASHEET_PUBLIC_BASE_URL>/api/v1/auth/callback/<providerId>
```

For example: `https://datasheet.example.com/api/v1/auth/callback/keycloak`.

Use **`allowedDomains`** to restrict sign-ins to your organization, **`APPROVAL_REQUIRED`** when admins should approve new users before granting access, and **`rolesClaim`** (such as `realm_access.roles`, `roles`, or `groups`) to map external roles.

### Service Automation, OAuth 2.1 MCP Discovery & Offline JWT Verification

When `DATASHEET_AUTH_ENABLED=true`, `/mcp` and `/datasheets/:dsId/mcp` emit **RFC 9728** `WWW-Authenticate: Bearer resource_metadata="<url>"` headers on HTTP `401` responses, pointing at:

- `GET /.well-known/oauth-protected-resource`
- `GET /.well-known/oauth-protected-resource/mcp`
- `GET /.well-known/oauth-protected-resource/datasheets/:dsId/mcp`

Each metadata document returns `resource`, `authorization_servers` (from enabled OIDC providers, falling back to an HTTP(S) `DATASHEET_JWT_ISSUER`), `scopes_supported` (`["openid", "profile", "email"]`), and `bearer_methods_supported` (`["header"]`).

For scripts, CI pipelines, remote Sites, and MCP clients:

- **API Tokens (`dsat_...`):** Signed-in users can mint scoped personal/service tokens in the **IAM** modal (or via `POST /api/v1/iam/my-tokens`) and pass them as `Authorization: Bearer dsat_...`.
- **Offline JWTs (`HS*`, `RS*`, `ES*`):** Configure any of:
  - `DATASHEET_JWT_SECRET` — HMAC shared secret (`HS256`/`HS384`/`HS512`)
  - `DATASHEET_JWT_PUBLIC_KEY` or `DATASHEET_JWT_PUBLIC_KEY_FILE` — PEM public key (`RS*`/`ES*`)
  - `DATASHEET_JWKS_JSON` or `DATASHEET_JWKS_FILE` — offline JWKS JSON (also auto-loads `<dataDir>/jwks.json`)
  - `DATASHEET_JWT_ISSUER` and `DATASHEET_JWT_AUDIENCE` — optional `iss` / `aud` checks

---

## Step 4 - Configure Roles and Granular RBAC Permissions

The Datasheet ships with the built-in **`site-admin`** role (aliases `cell-admin`, `admin`) and lets you create custom roles in the **IAM** modal (or via `/api/v1/iam/roles` and `/api/v1/iam/permissions`).

Permissions combine:

- **Resource Types:** `DATASOURCE`, `TABLE`, `VIEW`, `UPDATE`, `FORM`, `REPORT`, `APPLICATION`, `ENDPOINT`, `PLUGIN`, `DATASHEET`, `ADMIN`, `ALL`
- **Actions:** `read`, `write`, `alter`, `delete`, `insert`, `update`, `invoke`, `admin`, `*`

To create a least-privilege role covering all forms, reports, and data targets used by a packaged Application, use the one-click generator endpoint:

```bash
curl -X POST "https://datasheet.example.com/datasheets/default/api/v1/iam/roles/generate-for-application/operations-portal" \
  -H "Authorization: Bearer $ADMIN_TOKEN"
```

---

## Step 5 - Scale IAM Storage to a Shared Database (Optional)

By default, IAM users, roles, providers, permissions, sessions, API tokens, and audit events live in an embedded SQLite database at `<dataDir>/iam.db`.

For multi-node or enterprise deployments, point IAM at H2, PostgreSQL, MySQL/MariaDB, SQL Server, or Oracle using `--iam-db-url`, `--iam-db-user`, `--iam-db-password`, and optionally `--iam-db-driver` (or the `DATASHEET_IAM_DB_*` environment variables).

You can migrate an existing SQLite IAM database directly into the target DBMS before switching over:

```bash
java -cp "/opt/datasheet/datasheet-<version>-all.jar:/opt/datasheet/lib/*" \
  org.reldb.datasheet.Datasheet \
  --data-dir /var/lib/datasheet \
  --migrate-iam-db \
  --iam-target-url "jdbc:postgresql://db.internal:5432/datasheet_iam" \
  --iam-target-user iam_user \
  --iam-target-password "$IAM_DB_PASS"
```

Pass `--iam-include-sessions` to copy active sessions, or `--iam-replace` to overwrite a non-empty target database. Then set `DATASHEET_IAM_DB_URL`, `DATASHEET_IAM_DB_USER`, and `DATASHEET_IAM_DB_PASSWORD` in `/etc/datasheet/datasheet.env` and restart the service.

---

## Step 6 - Run Headless (`--core-only`), GitOps Workspaces & Docker Workers

For API/MCP infrastructure deployments without the optional Forms, Reports, Applications, or QBE/Graph designer pack, launch with **`--core-only`** (`DATASHEET_CORE_ONLY=true`) and point `--data-dir` directly at a single version-controlled workspace directory containing `manifest.json` (with `${ENV_VAR}` placeholders and `mcpPolicy`), `code/`, and data files. The repository includes a ready-to-run template under **`deploy/gitops-example/`**, **`deploy/Dockerfile`**, and **`deploy/docker-compose.yml`**:

```bash
# Headless Site Engine only
docker compose -f deploy/docker-compose.yml up --build

# Headless Site Engine + isolated Python/Node.js workers (override DATASHEET_WORKER_SECRET in production)
DATASHEET_PYTHON_WORKER_URL=http://worker-python:9091 \
DATASHEET_JS_WORKER_URL=http://worker-js:9092 \
  docker compose -f deploy/docker-compose.yml --profile workers up --build
```

Tier 3 routes and MCP tools return HTTP `403 CORE_ONLY_MODE` (or JSON-RPC `-32003 CORE_ONLY_MODE`) while Tier 1 (Site Engine, REST, MCP, `ds://`, polyglot workers, IAM) and Tier 2 (Grid inspector, SQL, Code Workbench, `site:system`, `Pending_Changes` review) remain active.

On shared or multi-tenant servers, run untrusted or custom Java, Python, and Node.js plugin code in isolated worker containers instead of inside the Site Engine process:

```bash
# Build worker images from the repository root
docker build -t ds-runtime-jvm:latest worker
docker build -t ds-runtime-python:latest worker-python
docker build -t ds-runtime-js:latest worker-js

# Run workers (ports 9090, 9091, 9092) sharing DATASHEET_WORKER_SECRET
export WORKER_SECRET="replace-with-a-shared-worker-secret"

docker run -d --name ds-worker-jvm -p 127.0.0.1:9090:9090 \
  -e DATASHEET_SITE_ID=ops-prod-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  -e DATASHEET_WORKER_SECRET="$WORKER_SECRET" \
  -v /var/lib/datasheet/datasheets/default/code/.built:/plugins:ro \
  ds-runtime-jvm:latest

docker run -d --name ds-worker-python -p 127.0.0.1:9091:9091 \
  -e DATASHEET_SITE_ID=ops-prod-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  -e DATASHEET_WORKER_SECRET="$WORKER_SECRET" \
  ds-runtime-python:latest

docker run -d --name ds-worker-js -p 127.0.0.1:9092:9092 \
  -e DATASHEET_SITE_ID=ops-prod-site \
  -e DATASHEET_SITE_API_URL=http://host.docker.internal:8080 \
  -e DATASHEET_WORKER_SECRET="$WORKER_SECRET" \
  ds-runtime-js:latest
```

Add the worker URLs and matching secret to `/etc/datasheet/datasheet.env`:

```bash
DATASHEET_WORKER_URL=http://127.0.0.1:9090
DATASHEET_PYTHON_WORKER_URL=http://127.0.0.1:9091
DATASHEET_JS_WORKER_URL=http://127.0.0.1:9092
DATASHEET_WORKER_SECRET=replace-with-a-shared-worker-secret
```

Every call between the engine and worker verifies `X-Worker-Secret`, and worker callbacks into the Site API forward the caller's Bearer JWT so IAM policies continue to apply end-to-end.

---

## Step 7 - Hosting Form-Only Applications and Federating Sites

### Standalone Form-Only Application Mode

To dedicate a hosted Site to a single end-user application (blocking workbench, design, and MCP endpoints with HTTP **`403 STANDALONE_APP_MODE`**), pass `--app <appId>` (and optionally `--datasheet <dsId>` / `DATASHEET_STANDALONE_DATASHEET` to target a non-default datasheet) plus `--deploy-app <bundle.dsapp.zip>`:

```bash
java -cp "/opt/datasheet/datasheet-<version>-all.jar:/opt/datasheet/lib/*" \
  org.reldb.datasheet.Datasheet \
  --noopen --daemon --no-splash \
  --data-dir /var/lib/datasheet-kiosk \
  --deploy-app /opt/apps/equipment-tracker.dsapp.zip \
  --app equipment-tracker
```

End users land directly in the **Application Player** at **`/`**.

### Hosting Multiple Datasheets Concurrently

A single Site can host multiple **Datasheets** at once — loaded on demand under `/datasheets/:dsId/...` — each with its own peer list and live event stream, while every browser tab independently chooses which Datasheet to view.

You can also run separate Sites (each with its own `--site-id`, `--port`, and `--data-dir`) sharing a single external IAM database (`--iam-db-url`) and exchanging live data via `ds://` feeds.

### Sharing and Linking Across Datasheets and Sites (`ds://`)

To connect datasheets on the same Site or across multiple hosted Sites:

1. On the source datasheet/Site, open a datasource (or click **+ Share** under **APIs & Sharing → Shared via `ds://`**) to expose it as `ds://<site-id>/datasheets/<dsId>/resources/<name>`, selecting which tables to include.
2. On the consuming datasheet/Site, click **+ Link** under **Datasources → Linked `ds://`**, enter the source URL/URI, and supply a scoped Bearer token (`dsat_...` or JWT) when connecting remotely with IAM enabled.
3. Exposed tables appear as live `ds:<id>` grids and can be joined in Views, referenced by Forms, or queried by Reports.

For coordinated multi-branch writes across local XA/JDBC databases and remote peer Sites, The Datasheet includes a **2PC / XA transaction coordinator** (`/api/v1/transactions`, header `X-Datasheet-Tx`) backed by a CRC32-verified Write-Ahead Recovery Log at `<dataDir>/tx-wal/2pc-wal.log`.

---

## Step 8 - Backups, Restore, and Site-to-Site Migration

Every Datasheet can be exported as a single checksum-verified **`.dsbackup.zip`** archive containing its manifest, live SQLite (`VACUUM INTO`) and managed H2 (`BACKUP TO`) snapshots, portable snapshots of external SQL databases, local and external files, materialized Views, Updates, Liquibase migrations, and the `code/` Git repository (with per-entry SHA-256 verification in `backup.json`). Site-level IAM storage (`iam.db` or your external IAM database) is **not** inside `.dsbackup.zip` — back up and migrate IAM separately via `/api/v1/iam/export`, `/api/v1/iam/import`, or `--migrate-iam-db`.

- **From the UI:** Open **Manage** in the sidebar's **Datasheet** section and use the **Backup & Restore** or **Site Migration / Copy** tabs.
- **Automated / Scheduled Backups:** Use `scripts/datasheet-backup.sh` (Linux/macOS) or `scripts/datasheet-backup.ps1` (Windows) — included in `StandAloneServer` archives under `scripts/` — with `--all`, `--verify`, and `--retain <N>`. See `scripts/README.md` for `cron`, `systemd timer`, `launchd`, and Task Scheduler templates.
- **Offline Backup & Restore:** Stop the server and pass `--offline --data-dir /var/lib/datasheet` to the scripts (or invoke `Datasheet` directly with `--backup-datasheet`, `--backup-all-datasheets`, `--inspect-backup`, or `--restore-datasheet`).
- **Copy or Migrate Between Sites:** Use **Site Migration / Copy** in the UI (Push or Pull, `COPY` or `MIGRATE`), `POST /api/v1/datasheets/:id/transfer`, `POST /api/v1/datasheets/pull`, or `scripts/datasheet-migrate.sh` / `.ps1` (including `--relay` when source and target Sites cannot reach each other directly).

---

## Production Security Checklist

1. **`DATASHEET_AUTH_ENABLED=true`** on every Site reachable beyond localhost.
2. **HTTPS reverse proxy** terminating TLS with WebSocket upgrade and unbuffered SSE enabled.
3. **`DATASHEET_PUBLIC_BASE_URL`** set to the exact external HTTPS URL for OAuth/OIDC callbacks.
4. **`DATASHEET_IAM_SESSION_SECRET`** set to a strong, stable random value across restarts.
5. **`DATASHEET_WORKER_SECRET`** set whenever connecting external or Dockerized workers.
6. **`DATASHEET_DISABLE_IDE_LAUNCH=true`** set on hosted servers so **Open in IDE** is disabled (and keep **`DATASHEET_ALLOW_REMOTE_DEBUG=false`** so live debugging remains restricted to loopback/disabled).
7. **`DATASHEET_BLOCK_PRIVATE_NETWORKS=true`** when external REST/peer integrations should not reach private or loopback network targets.
8. **`${ENV_VAR}` placeholders** used for all JDBC passwords and external REST tokens instead of plaintext values.
9. **Backups** scheduled for `<dataDir>` (including `datasheets/`, `tx-wal/`, and `iam.db` or your external IAM database).

---

## Next Steps

- Write validation hooks, REST endpoints, and plugins in [Datasheet Code, Plugins and Hosted APIs](logic-and-apis.md).
- Keep the complete CLI, environment variable, and `ds://` URI tables handy in [Reference: CLI, Config, URIs and Shortcuts](reference.md).
