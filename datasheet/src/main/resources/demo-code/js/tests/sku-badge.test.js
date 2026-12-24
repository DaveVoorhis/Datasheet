"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { SkuBadgeRule } = require("../hooks/sku-badge");

test("SkuBadgeRule approves by default", () => {
    const rule = new SkuBadgeRule();
    assert.equal(rule.handleTrigger().status, "APPROVED");
});

test("SkuBadgeRule approves valid normalized SKU", () => {
    const rule = new SkuBadgeRule();
    assert.equal(rule.handleTrigger({ columnName: "sku", newValue: "SKU-1001" }).status, "APPROVED");
});

test("SkuBadgeRule normalizes lowercase and whitespace SKU", () => {
    const rule = new SkuBadgeRule();
    const res = rule.handleTrigger({ columnName: "sku", newValue: " sku-2048 " });
    assert.equal(res.status, "MODIFIED");
    assert.equal(res.modifiedValue, "SKU-2048");
});

test("SkuBadgeRule rejects invalid SKU format", () => {
    const rule = new SkuBadgeRule();
    const res = rule.handleTrigger({ columnName: "sku", newValue: "BAD-12" });
    assert.equal(res.status, "REJECTED");
});
