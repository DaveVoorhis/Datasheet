---
layout: default
title: Code & APIs
nav_order: 5
---

# Datasheet Code, Plugins and Hosted APIs

The Datasheet lets you attach real, version-controlled code — in **Java**, **Python**, or **Node.js** — directly to tables, forms, reports, custom column types, programmatic datasources, and hosted REST endpoints.

> **Note on examples:** Code and endpoint examples on this page (such as `PriceGuardPlugin` and `InventoryQuotePlugin`) are drawn from the built-in instructional demo datasheet (a sample inventory, finance, and fulfillment workspace provided for demonstration only). You can write plugins, hooks, and endpoints for any domain.

---

## Everything Lives in `code/` (`git:code`)

Every workspace owns one canonical, IDE-buildable Git repository at `<dataDir>/datasheets/<id>/code/` (projected inside the workbench as **`git:code`**):

```text
code/
├── .sdk/           # Offline-materialized SDK artifacts for IDE builds
├── java/           # Java plugins + unit tests (org.reldb.datasheet.sdk)
├── python/         # Python hooks, endpoints, datasources, types + tests
├── js/             # Node.js hooks, endpoints, datasources, types + tests
└── endpoints.json  # Hosted /endpoints/* route manifest
```

You can work in three seamless ways:

- **Inline Code Workbench:** Click **Edit** in the sidebar's **Code** section for a browser editor with syntax highlighting, search, scaffolding, Git controls, and built-in Java builds (fast incremental compiles for SDK-only plugins, or full Maven builds when external dependencies are needed).
- **Your Own IDE:** Click **IDE** to open `code/` directly on loopback in IntelliJ IDEA, VS Code, or your file manager (disable on hosted servers with `DATASHEET_DISABLE_IDE_LAUNCH=true`).
- **Live Hot-Reload & Commit Pinning:** File changes hot-reload automatically during development. When ready to lock a release, commit your changes to Git and pin execution to that exact commit (`code@<commitHash>`).

Use the **Debug** button for the live multi-language Code Debugger panel and **Runtimes** to inspect workers and loaded artifacts.

---

## Live Multi-Language Code Debugger

Click **Debug** in the sidebar's **Code** section (admin + loopback only unless `DATASHEET_ALLOW_REMOTE_DEBUG=true`; disabled in standalone app and strict container modes) to debug plugins in all three languages directly inside the Code Workbench:

- **Java (`jdk.jdi`):** Launches a dedicated loopback debug JVM worker with `DATASHEET_WORKER_PLATFORM_THREADS=true` and attaches over JDI.
- **Node.js (`node:inspector`):** Connects over V8 Inspector CDP WebSocket when `worker-js` runs with `DATASHEET_WORKER_DEBUG_ALLOWED=true`.
- **Python (`sys.settrace`):** Communicates with the `WorkerDebugger` inside `worker-python` via `/_debug/*` when `DATASHEET_WORKER_DEBUG_ALLOWED=true`.

Supported capabilities:

- Line breakpoints, **conditional breakpoints**, **logpoints**, **mute breakpoints**, and **break on uncaught exceptions**
- **Start / Stop / Restart** session, stepping (`Continue`, `Step Over`, `Step Into`, `Step Out`, `Pause`, and `Run to Cursor`)
- Live **Call Stack**, expandable **Variables** tree, persisted **Watch** expressions, and interactive **Debug Console** evaluation
- **In-Workbench Plugin Runner** to invoke any `HOOK`, `ENDPOINT`, `DATASOURCE`, `TYPE`, `FORM`, `REPORT`, or `LOOKUP` plugin (or replay the last live payload)

Try setting breakpoints in `PriceGuardPlugin.java`, `python/hooks/promo_guard.py`, or `js/hooks/sku-badge.js` in the demo workspace to step through real validation and normalization branches.

![Inline Code Workbench editing PriceGuardPlugin.java](assets/screenshots/code-workbench.png)

*The inline Code Workbench powered by CodeMirror 6, showing `PriceGuardPlugin.java`, the multi-language Components browser (`Java OK · Python OK · JS OK`), live reload, build, and Git controls.*

![git:code Source_Files Git-as-a-Database grid](assets/screenshots/git-code-repo.png)

*The workspace `code/` repository projected as the `git:code / Source_Files` grid, tracking `endpoints.json`, `java/`, `python/`, and `js/` sources with their commit hashes.*

---

## Writing a Validation Hook (`SitePlugin`)

Hooks intercept writes uniformly across the Grid UI, Forms, Hosted REST endpoints, and MCP tools. If a hook rejects a mutation, The Datasheet aborts the write and returns **HTTP `422`** with the rejection reason.

### Java (`SitePlugin`)

Java plugins depend only on the minimal **`datasheet-sdk`** library (`org.reldb.datasheet.sdk`) — never on Vert.x, JDBC, or JGit:

```java
package org.reldb.datasheet.workspace.hooks;

import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.TriggerEvent;

public class PriceGuardPlugin implements SitePlugin {
    private static final double MAX_INCREASE_FACTOR = 1.20;
    private volatile SiteContext ctx;

    @Override
    public String getName() {
        return "PriceGuardPlugin";
    }

    @Override
    public void onAttach(SiteContext context) {
        this.ctx = context;
    }

    @Override
    public ActionResponse handleTrigger(TriggerEvent event) {
        if (event == null || !"Price".equalsIgnoreCase(event.getColumnName())) {
            return ActionResponse.approve();
        }
        if (event.getNewValue() == null || event.getNewValue().isNull()) {
            return ActionResponse.reject("Price must not be null.");
        }
        double newPrice = event.getNewValue().asDouble();
        if (newPrice < 0) {
            return ActionResponse.reject("Price cannot be negative.");
        }
        if (event.getOldValue() != null && !event.getOldValue().isNull()) {
            double oldPrice = event.getOldValue().asDouble();
            if (oldPrice > 0 && newPrice > oldPrice * MAX_INCREASE_FACTOR) {
                return ActionResponse.reject("Price increase exceeds 20% limit.");
            }
        }
        return ActionResponse.approve();
    }
}
```

### Python

Python plugins run in `ds-runtime-python` (auto-spawned locally when Python 3 is installed, or run via Docker):

```python
import math
from typing import Any, Dict


class PythonStockGuardPlugin:
    def __init__(self):
        self.ctx = None

    def get_name(self) -> str:
        return "PythonStockGuardPlugin"

    def on_attach(self, context: Any) -> None:
        self.ctx = context

    def handle_trigger(self, event: Dict[str, Any]) -> Dict[str, Any]:
        if (event.get("columnName") or "").lower() == "stock":
            new_val = event.get("newValue")
            if new_val is not None:
                numeric = float(new_val)
                if not math.isfinite(numeric) or numeric < 0:
                    return {"status": "REJECTED", "reason": "Stock cannot be negative."}
        return {"status": "APPROVED"}
```

### Node.js

JavaScript plugins run in `ds-runtime-js` (auto-spawned locally when Node.js is installed, or run via Docker):

```javascript
"use strict";

class JsSkuGuardPlugin {
    getName() {
        return "JsSkuGuardPlugin";
    }

    onAttach(context) {
        this.ctx = context;
    }

    handleTrigger(event) {
        if (String(event.columnName || "").toLowerCase() === "sku" && event.newValue != null) {
            const sku = String(event.newValue).trim();
            if (!/^SKU-\d+$/.test(sku)) {
                return { status: "REJECTED", reason: "SKU must match format SKU-<digits>." };
            }
        }
        return { status: "APPROVED" };
    }
}

module.exports = { JsSkuGuardPlugin };
```

Attach hooks from the **Hooks** section (**+ Hook**) or inspect all active hooks in **`site:system` → `Hooks`**.

---

## Exposing Hosted REST Endpoints (`endpoints.json`)

The `endpoints.json` manifest in `code/` publishes routes under **`/datasheets/:dsId/endpoints/*`** and hot-reloads whenever you save it. Four handler kinds are supported:

1. **`PLUGIN`** — routes HTTP requests (`GET`, `POST`, `PUT`, `PATCH`, `DELETE`) to a `RestEndpointPlugin` (Java, Python, or Node.js).
2. **`SQL`** — runs a parameterized SQL query template directly against a datasource.
3. **`TABLE_RESOURCE`** — exposes a table as a hook-guarded REST CRUD resource.
4. **`PROCEDURE`** — invokes a SQL stored procedure or user-defined function (`tableName` identifies the routine), returning `returnValue`, `outParameters`, `resultSets`, `updateCounts`, and `executionTimeMs`.

Here is a compact example based on the seeded demo workspace:

```json
{
  "endpoints": [
    {
      "endpointId": "ep-get-quote",
      "method": "GET",
      "pathTemplate": "/quotes/:sku",
      "handlerKind": "PLUGIN",
      "pluginName": "InventoryQuotePlugin",
      "datasourceId": "inventory",
      "defaultParams": { "qty": "1", "discount": "0" },
      "description": "Compute itemized quote for a SKU using InventoryQuotePlugin"
    },
    {
      "endpointId": "ep-low-stock",
      "method": "GET",
      "pathTemplate": "/inventory/low-stock",
      "handlerKind": "SQL",
      "datasourceId": "inventory",
      "sqlTemplate": "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock <= :threshold ORDER BY stock ASC",
      "defaultParams": { "threshold": 50 },
      "description": "Declarative SQL endpoint returning items with stock <= :threshold"
    },
    {
      "endpointId": "ep-inventory-list",
      "method": "GET",
      "pathTemplate": "/inventory/items",
      "handlerKind": "TABLE_RESOURCE",
      "datasourceId": "inventory",
      "tableName": "Inventory",
      "description": "List Inventory rows as a REST collection"
    },
    {
      "endpointId": "ep-quote-freight",
      "method": "GET",
      "pathTemplate": "/fulfillment/freight-quote",
      "handlerKind": "PROCEDURE",
      "datasourceId": "fulfillment",
      "tableName": "CalculateFreightQuote",
      "defaultParams": { "P1": "EXPRESS", "P2": 12.5, "P3": true },
      "description": "Calculate a freight quote using the H2 CalculateFreightQuote stored function"
    }
  ]
}
```

### Calling, Testing and Binary Formats

```bash
# Call PLUGIN, SQL, TABLE_RESOURCE, and PROCEDURE endpoints
curl "http://localhost:8080/datasheets/default/endpoints/quotes/SKU-1001?qty=4&discount=0.10"
curl "http://localhost:8080/datasheets/default/endpoints/inventory/low-stock?threshold=50"
curl http://localhost:8080/datasheets/default/endpoints/inventory/items
curl "http://localhost:8080/datasheets/default/endpoints/fulfillment/freight-quote?P1=EXPRESS&P2=12.5&P3=true"

# Fetch live OpenAPI 3.1 specification
curl http://localhost:8080/datasheets/default/api/v1/endpoints/openapi.json

# Negotiate binary CBOR or MessagePack payloads
curl -s "http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?format=cbor" --output rows.cbor
curl -s -H "Accept: application/msgpack" http://localhost:8080/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows --output rows.mpk
```

In the workbench UI, select any endpoint under **APIs & Sharing → Hosted REST Endpoints** to open **Try Endpoint**, send live requests, inspect responses, or generate an **Endpoint-Calling Form** wired straight to that route.

![Hosted REST Endpoints registry grid in The Datasheet](assets/screenshots/hosted-endpoints.png)

*The `site:system / Endpoints` grid exposing `TABLE_RESOURCE`, `SQL`, and `PLUGIN` routes under `/datasheets/:dsId/endpoints/*` with live OpenAPI 3.1 generation and inline Try buttons.*

---

## Other Plugin Contracts

All plugin SPIs live in `org.reldb.datasheet.sdk` (with matching dictionary/object shapes in Python and Node.js):

| Plugin Interface | Role | Typical Hooks / Operations |
| --- | --- | --- |
| **`SitePlugin`** | Row/column validation hooks and dynamic `CODE` lookups | `handleTrigger`, `provideLookupOptions` |
| **`RestEndpointPlugin`** | Hosted `/datasheets/:dsId/endpoints/*` `PLUGIN` handlers | `handleRequest` |
| **`FormCodeBehindPlugin`** | Form lifecycle, field validation, and button actions | `onOpen`, `onCurrent`, `<field>_Change`, `<widget>_Click`, `onBeforeSave` |
| **`ReportCodeBehindPlugin`** | Report query, row transformation, and post-evaluation hooks (e.g., demo `FulfillmentReportCodeBehindPlugin`) | `BEFORE_EXECUTE`, `TRANSFORM_ROWS`, `AFTER_EVALUATE`, `CUSTOM` |
| **`DatasourcePlugin`** | Programmatic virtual datasources (`prog:<id>`, RO or RW, optional `QUERY`) | `LIST_TABLES`, `INSPECT_TABLE`, `LIST_ROWS`, `GET_ROW`, CRUD |
| **`DatasheetTypePlugin`** | Custom validated/formatted column types (shareable via `ds://<site-id>/datasheets/<dsId>/types/<name>`) | `DESCRIBE`, `VALIDATE`, `PARSE`, `FORMAT` |

---

## How Plugins Access Data (`SiteContext`)

Plugins never talk directly to databases or internal engine services. Instead, they interact with the Site through a narrow, safe boundary — **`SiteContext`** — passed to `onAttach(context)`. Your code uses the exact same API whether it runs in-process (`LocalSiteContext`) or inside a remote or Dockerized worker (`RestSiteContext` over HTTP with forwarded credentials and transaction IDs).

- **Available operations:** hook-guarded row CRUD (`insertRow`, `updateRow`, `deleteRow`), query-only `executeQuery`, `getTableMetadata`, `callEndpoint`, `callRemoteSite` (`ds://` URIs), and 2PC enlistment (`joinTransaction`).
- **Intentionally excluded:** managing datasource registrations, running SQL DDL or schema migrations, and arbitrary SQL update statements (`executeUpdate` is not exposed).

> **Note:** In-process `LocalSiteContext` enforces read-only flags, column types, and hooks, while worker `RestSiteContext` also enforces HTTP IAM policies on every callback using the forwarded Bearer token. For stronger multi-user isolation on hosted servers, run plugins in containerized workers (see [Setting Up a Hosted Datasheet](hosted-setup.md)).

### Dry-Run Mode & Callback Protection

During `dryRun: true` previews and `stage: true` pre-validation, plugins execute against a dry-run `SiteContext`:

- **Plugin check:** Inspect `context.isDryRun()` in Java (`context.is_dry_run()` in Python, `context.isDryRun()` in Node.js) to skip optional non-database side effects.
- **Automatic enforcement (in-process & workers):** Both `LocalSiteContext` and worker `RestSiteContext` reject `insertRow`/`updateRow`/`deleteRow`, enforce read-only SQL on `executeQuery` (`SqlReadOnlyGuard`), and reject `callRemoteSite` plus non-`GET`/`HEAD` `callEndpoint` calls with `403`.
- **HTTP callback guard:** Worker invocations receive `X-Datasheet-Dry-Run: true`, `RestSiteContext` forwards `X-Datasheet-Dry-Run: true` on all Site API callbacks, and `SiteRouter` rejects mutating callbacks, non-read-only `/query` requests, and non-`GET`/`HEAD` `/api/v1/peers/request` calls with HTTP `403`.

---

## Next Steps

- Look up CLI options, environment variables, `ds://` URIs, filter syntax, and `site:system` tables in [Reference: CLI, Config, URIs and Shortcuts](reference.md).
