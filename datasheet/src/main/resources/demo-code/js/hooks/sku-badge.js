"use strict";

class SkuBadgeRule {
    getName() {
        return "SkuBadgeRule";
    }

    handleTrigger(event) {
        if (!event || !event.columnName) {
            return { status: "APPROVED" };
        }
        const col = String(event.columnName).trim().toLowerCase();
        if (col !== "sku" || event.newValue == null) {
            return { status: "APPROVED" };
        }
        const raw = String(event.newValue);
        const normalized = raw.trim().toUpperCase();
        if (!/^SKU-\d{4,}$/.test(normalized)) {
            return {
                status: "REJECTED",
                reason: `SKU '${normalized}' must match format SKU-<4+ digits>.`
            };
        }
        if (normalized !== raw) {
            return { status: "MODIFIED", modifiedValue: normalized };
        }
        return { status: "APPROVED" };
    }
}

module.exports = { SkuBadgeRule };
