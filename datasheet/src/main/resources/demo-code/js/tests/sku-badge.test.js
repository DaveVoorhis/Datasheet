"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { SkuBadgeRule } = require("../hooks/sku-badge");

test("SkuBadgeRule approves by default", () => {
    const rule = new SkuBadgeRule();
    assert.equal(rule.handleTrigger().status, "APPROVED");
});
