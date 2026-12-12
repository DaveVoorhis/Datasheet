package org.reldb.datasheet.plugins;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PriceGuardPluginTest {

    @Test
    void approvesIncreaseWithinTwentyPercent() {
        PriceGuardPlugin plugin = new PriceGuardPlugin();
        TriggerEvent event = TriggerEvent.builder()
                .tableName("Inventory")
                .columnName("Price")
                .oldValue(100.00)
                .newValue(119.50)
                .build();

        ActionResponse response = plugin.handleTrigger(event);
        assertTrue(response.isApproved());
    }

    @Test
    void rejectsIncreaseAboveTwentyPercent() {
        PriceGuardPlugin plugin = new PriceGuardPlugin();
        TriggerEvent event = TriggerEvent.builder()
                .tableName("Inventory")
                .columnName("Price")
                .oldValue(100.00)
                .newValue(125.00)
                .build();

        ActionResponse response = plugin.handleTrigger(event);
        assertTrue(response.isRejected());
        assertFalse(response.isApproved());
        assertTrue(response.getReason().contains("20%"));
    }

    @Test
    void ignoresUnrelatedColumns() {
        PriceGuardPlugin plugin = new PriceGuardPlugin();
        TriggerEvent event = TriggerEvent.builder()
                .tableName("Inventory")
                .columnName("Name")
                .oldValue("Widget")
                .newValue("Mega Widget")
                .build();

        assertTrue(plugin.handleTrigger(event).isApproved());
    }
}
