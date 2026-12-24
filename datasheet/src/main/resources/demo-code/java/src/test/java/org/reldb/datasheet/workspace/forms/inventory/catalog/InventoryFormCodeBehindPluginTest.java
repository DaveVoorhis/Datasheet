package org.reldb.datasheet.workspace.forms.inventory.catalog;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.FormEventResponse;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryFormCodeBehindPluginTest {

    @Test
    void rejectsNegativePrice() {
        var plugin = new InventoryFormCodeBehindPlugin();
        var req = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.FIELD_CHANGE)
                .fieldName("price")
                .newValue(-5.0)
                .build();
        FormEventResponse resp = plugin.price_Change(req);
        assertTrue(resp.isCancel());
        assertTrue(resp.getFieldErrors().containsKey("price"));
    }

    @Test
    void appliesConfiguredDiscount() {
        var plugin = new InventoryFormCodeBehindPlugin();
        var req = FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.WIDGET_CLICK)
                .values(Map.of("price", 100.0))
                .config(Map.of("discountPct", 15))
                .build();
        FormEventResponse resp = plugin.btnApplyDiscount_Click(req);
        assertEquals(85.0, resp.getSetValues().get("price"));
    }
}
