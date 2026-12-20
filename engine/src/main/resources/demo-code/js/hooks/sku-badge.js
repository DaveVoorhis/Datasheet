"use strict";

class SkuBadgeRule {
    getName() {
        return "SkuBadgeRule";
    }

    handleTrigger() {
        return { status: "APPROVED" };
    }
}

module.exports = { SkuBadgeRule };
