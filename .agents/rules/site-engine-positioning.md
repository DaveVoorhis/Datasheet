---
trigger: always_on
description: Enforces The Datasheet three-tier Site Engine boundaries, MCP security defaults, module isolation, terminology hygiene, and verification standards.
---
# The Datasheet — Site Engine Architecture & Engineering Rules

## 1. Three-Tier Product Boundaries
- **Tier 1 — Site Engine Core (Primary Investment):** Vert.x Site Engine, `GridDataProviders` (SQL, CSV/TXT/XLSX, REST, Git, `ds://`), `SiteContext`/`SitePlugin` Git-pinned multi-language workers, IAM/RBAC/OIDC/OAuth 2.1, Liquibase migrations, 2PC/XA, Hosted REST/OpenAPI, `Pending_Changes`, `Mcp_Audit`, and the MCP server.
- **Tier 2 — Operator Workbench (Control Plane):** Live Grid UI, interactive SQL/ERD views, Code Workbench & Debugger, `site:system` tables, and the Pending changeset review panel. Keep UI changes here focused on observability, hook debugging, audit review, and staged-write approval.
- **Tier 3 — Optional Presentation Pack (Maintenance Mode):** Forms, subforms, QBE/Graph builders, 2D/3D Summary Reports, and standalone Application Player.
  - **Do not expand** Tier 3 with new chart types, report formats, form widgets, or desktop splash chrome unless explicitly requested.
  - **Do not break** Tier 3 workloads, `.dsapp.zip`, `.dsbackup.zip`, or `manifest.json` backward compatibility.
  - Keep `--core-only` (`DATASHEET_CORE_ONLY=true`) fail-closed across Tier 3 REST routes, virtual datasources, MCP tools, and MCP resources.

## 2. Security, Governance & MCP Invariants
- **Uniform Policy Path:** Every mutation—from Grid UI, Forms, Hosted REST `/endpoints/*`, or MCP (`--mcp-stdio`, Streamable HTTP, and legacy SSE)—must traverse the exact same IAM/RBAC checks, `DatasheetTypePlugin` validation, and `SitePlugin` hooks. Never bypass hooks or RBAC for convenience.
- **Least-Privilege MCP:** Filter both `tools/list` and `tools/call` by the intersection of the resolved Site profile ceiling, per-Datasheet `mcpPolicy`, and the caller's RBAC permissions. Never allow a manifest or `allowTools` entry to widen the Site ceiling, bypass RBAC, or skip action/argument guards.
- **Dry-Run & Staged-Write Safety:** Parse `dryRun` and `stage` flags strictly (fail closed on non-booleans), prohibit mutating side effects during dry-run across both in-process hooks and worker HTTP callbacks (`X-Datasheet-Dry-Run`), and enforce per-operation RBAC, in-flight locking, and optimistic concurrency/digest checks on `Pending_Changes`.
- **Audit & Secret Hygiene:** Record MCP invocations in `site:system/Mcp_Audit` (scoped to the active Datasheet for non-admins), never log or persist raw credentials, tokens, or passwords, and support `${ENV_VAR}` placeholders for workspace secrets.

## 3. Module, Dependency & Terminology Discipline
- **`sdk/` (`org.reldb.datasheet.sdk`):** Keep minimal and completely free of engine internals (no Vert.x, JDBC, or JGit dependencies).
- **Multi-Language Workers:** Keep `worker-python/` and `worker-js/` zero-dependency.
- **Licensing:** Introduce no pure GPL or AGPL dependencies.
- **Terminology:** Use **Site Engine**, **Uniform Site Architecture**, **Datasheet Code**, `SitePlugin`, `SiteContext`, and `site:system` in all new code, docs, and UI text. Keep `Cell` naming strictly limited to explicit legacy compatibility aliases (`--cell-id`, `DATASHEET_CELL_ID`, `DATASHEET_CELL_API_URL`, `X-Cell-Api-Url`, `/api/v1/cell/info`) and their legacy-alias tests.

## 4. Frontend & Code Hygiene
- Enforce strict separation of concerns in web assets: keep HTML structure, CSS stylesheets, and JavaScript event bindings completely separate (no inline `style=""` attributes or inline `on*` handlers).
- Use fixed-width layouts and `font-variant-numeric: tabular-nums` for live counters, durations, telemetry, and audit timestamps so updates never shift layout.

## 5. Planning & Verification Contract
- **Planning:** Inspect live classes, routes, schemas, and tests read-only before proposing changes; explicitly flag schema, concurrency, or test-compatibility risks before editing.
- **Execution:** Run targeted tests while iterating, then verify completion with full `mvn test` (never finish on `-DskipTests`).
- **UI Verification:** Any Grid, sidebar, or operator-panel change requires a passing headless Playwright test (`mvn -pl datasheet test -Dtest=<Suite>`) plus zero regressions in `FormsIntegrationAndPlaywrightTest`, `ReportsIntegrationAndPlaywrightTest`, and `ApplicationsIntegrationAndPlaywrightTest`.