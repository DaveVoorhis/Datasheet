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

module.exports = { JsSkuGuardPlugin, JsCatalogStatsPlugin };
