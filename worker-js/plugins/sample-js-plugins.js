"use strict";

/**
 * Sample JavaScript Cell Logic plugins for ds-runtime-js.
 */

class JsSkuGuardPlugin {
    getName() {
        return "JsSkuGuardPlugin";
    }

    onAttach(context) {
        this.ctx = context;
    }

    handleTrigger(event) {
        const col = String(event.columnName || "").toLowerCase();
        if (col === "sku" && event.newValue !== null && event.newValue !== undefined) {
            const sku = String(event.newValue).trim();
            if (!/^SKU-\d+/.test(sku)) {
                return {
                    status: "REJECTED",
                    reason: "SKU must match format SKU-<digits> (enforced by JsSkuGuardPlugin)."
                };
            }
        }
        return { status: "APPROVED" };
    }
}

class JsCatalogStatsPlugin {
    getName() {
        return "JsCatalogStatsPlugin";
    }

    onAttach(context) {
        this.ctx = context;
    }

    async handleRequest(request) {
        const table = (request.queryParams && request.queryParams.table) || "Inventory";
        const qr = await this.ctx.executeQuery(`SELECT COUNT(*) AS row_count, AVG(price) AS avg_price FROM ${table}`);
        const stats = (qr.rows && qr.rows[0]) || {};
        return {
            statusCode: 200,
            headers: { "X-Datasheet-Runtime": "js" },
            body: {
                runtime: "js",
                cellId: this.ctx.getCellId(),
                stats
            }
        };
    }
}

class JsBuildInfoDatasourcePlugin {
    getName() {
        return "JsBuildInfoDatasourcePlugin";
    }

    isReadOnly() {
        return true;
    }

    onAttach(context) {
        this.ctx = context;
    }

    handleDatasource(request) {
        const op = String(request.operation || "LIST_TABLES").toUpperCase();
        const table = request.tableName || "RuntimeEnv";
        const dsId = request.datasourceId || "prog:js-env";
        if (op === "LIST_TABLES") {
            return { tables: ["RuntimeEnv"], readOnly: true, supportsQuery: false };
        }
        if (String(table).toLowerCase() !== "runtimeenv") {
            return { statusCode: 404, error: `Unknown table: ${table}` };
        }
        if (op === "INSPECT_TABLE") {
            return {
                readOnly: true,
                tableMetadata: {
                    datasourceId: dsId,
                    tableName: "RuntimeEnv",
                    tableType: "PROGRAMMATIC_VIRTUAL",
                    primaryKeyColumns: ["key"],
                    columns: [
                        { name: "key", nativeType: "STRING", datasheetType: "STRING", nullable: false, primaryKey: true, editable: false },
                        { name: "value", nativeType: "STRING", datasheetType: "STRING", nullable: false, primaryKey: false, editable: false }
                    ]
                }
            };
        }
        if (op === "LIST_ROWS") {
            const label = (request.config && request.config.envLabel) || "node-worker";
            return {
                columns: ["key", "value"],
                rows: [
                    { key: "runtime", value: "nodejs" },
                    { key: "node_version", value: process.version },
                    { key: "label", value: String(label) }
                ]
            };
        }
        return { statusCode: 403, error: "JsBuildInfoDatasourcePlugin is read-only" };
    }
}

class JsTodoDatasourcePlugin {
    constructor() {
        this.stores = new Map();
        this.seqs = new Map();
    }

    getName() {
        return "JsTodoDatasourcePlugin";
    }

    isReadOnly() {
        return false;
    }

    onAttach(context) {
        this.ctx = context;
    }

    _store(dsId) {
        if (!this.stores.has(dsId)) {
            this.seqs.set(dsId, 1);
            this.stores.set(dsId, new Map([
                ["1", { id: 1, task: "Initial JS Task", done: false }]
            ]));
        }
        return this.stores.get(dsId);
    }

    handleDatasource(request) {
        const op = String(request.operation || "LIST_TABLES").toUpperCase();
        const table = request.tableName || "Todos";
        const dsId = request.datasourceId || "prog:js-todos";
        if (op === "LIST_TABLES") {
            return { tables: ["Todos"], readOnly: false, supportsQuery: false };
        }
        if (String(table).toLowerCase() !== "todos") {
            return { statusCode: 404, error: `Unknown table: ${table}` };
        }
        const store = this._store(dsId);
        if (op === "INSPECT_TABLE") {
            return {
                readOnly: false,
                tableMetadata: {
                    datasourceId: dsId,
                    tableName: "Todos",
                    tableType: "PROGRAMMATIC_VIRTUAL",
                    primaryKeyColumns: ["id"],
                    columns: [
                        { name: "id", nativeType: "INTEGER", datasheetType: "INTEGER", nullable: false, primaryKey: true, editable: false },
                        { name: "task", nativeType: "STRING", datasheetType: "STRING", nullable: false, primaryKey: false, editable: true },
                        { name: "done", nativeType: "BOOLEAN", datasheetType: "BOOLEAN", nullable: false, primaryKey: false, editable: true }
                    ]
                }
            };
        }
        if (op === "LIST_ROWS") {
            return { columns: ["id", "task", "done"], rows: [...store.values()].map((r) => ({ ...r })) };
        }
        if (op === "GET_ROW") {
            const pk = String(request.primaryKey || "");
            const row = store.get(pk);
            return row ? { row: { ...row } } : { statusCode: 404, error: `Not found: ${pk}` };
        }
        if (op === "INSERT_ROW") {
            const vals = request.values || {};
            const nextId = (this.seqs.get(dsId) || 0) + 1;
            this.seqs.set(dsId, nextId);
            const row = { id: nextId, task: String(vals.task || ""), done: Boolean(vals.done) };
            store.set(String(nextId), row);
            return { statusCode: 201, row: { ...row }, affected: 1 };
        }
        if (op === "UPDATE_ROW") {
            const pk = String(request.primaryKey || "");
            const row = store.get(pk);
            if (!row) return { statusCode: 404, error: `Not found: ${pk}` };
            const vals = request.values || {};
            for (const [k, v] of Object.entries(vals)) {
                if (k !== "id") row[k] = v;
            }
            return { affected: 1, row: { ...row } };
        }
        if (op === "DELETE_ROW") {
            const pk = String(request.primaryKey || "");
            if (!store.has(pk)) return { statusCode: 404, error: `Not found: ${pk}` };
            store.delete(pk);
            return { affected: 1 };
        }
        return { statusCode: 400, error: `Unsupported operation: ${op}` };
    }
}

class JsHexColorTypePlugin {
    getName() {
        return "JsHexColorTypePlugin";
    }

    onAttach(context) {
        this.ctx = context;
    }

    handleType(request) {
        const op = String(request.operation || "DESCRIBE").toUpperCase();
        const definition = {
            name: "HEX_COLOR",
            baseType: "STRING",
            description: "Normalized CSS hex color (#RRGGBB) backed by Node.js plugin",
            defaultSqlType: "VARCHAR(16)",
            maxLength: 16,
            pattern: "^#[0-9A-Fa-f]{6}$",
            placeholder: "#3B82F6",
            inputHint: "color",
            align: "left"
        };
        if (op === "DESCRIBE") {
            return { definition, definitions: [definition] };
        }
        const raw = request.value;
        if (op === "VALIDATE" || op === "PARSE") {
            if (raw === null || raw === undefined || String(raw).trim() === "") {
                return { valid: true, normalizedValue: null };
            }
            let s = String(raw).trim();
            if (/^#[0-9A-Fa-f]{3}$/.test(s)) {
                s = "#" + s[1] + s[1] + s[2] + s[2] + s[3] + s[3];
            }
            if (!/^#[0-9A-Fa-f]{6}$/.test(s)) {
                return { statusCode: 422, valid: false, error: `Invalid HEX_COLOR value: '${raw}'` };
            }
            return { valid: true, normalizedValue: s.toUpperCase() };
        }
        if (op === "FORMAT") {
            return { valid: true, formattedValue: raw == null ? "" : String(raw).trim().toUpperCase() };
        }
        return { statusCode: 400, valid: false, error: `Unsupported operation: ${op}` };
    }
}

module.exports = {
    JsSkuGuardPlugin,
    JsCatalogStatsPlugin,
    JsBuildInfoDatasourcePlugin,
    JsTodoDatasourcePlugin,
    JsHexColorTypePlugin
};
