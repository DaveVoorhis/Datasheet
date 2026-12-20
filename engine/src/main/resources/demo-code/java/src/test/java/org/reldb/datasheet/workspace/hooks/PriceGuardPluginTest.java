package org.reldb.datasheet.workspace.hooks;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellValue;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import static org.junit.jupiter.api.Assertions.assertTrue;

class PriceGuardPluginTest {

    @Test
    void approvesIncreaseWithinTwentyPercent() {
        var plugin = new PriceGuardPlugin();
        var event = TriggerEvent.builder()
                .eventType(TriggerEvent.EventType.UPDATE)
                .datasourceId("inventory")
                .tableName("Inventory")
                .columnName("price")
                .oldValue(100.0)
                .newValue(115.0)
                .build();
        ActionResponse resp = plugin.handleTrigger(event);
        assertTrue(resp.isApproved());
    }

    @Test
    void rejectsIncreaseAboveTwentyPercent() {
        var plugin = new PriceGuardPlugin();
        var event = TriggerEvent.builder()
                .eventType(TriggerEvent.EventType.UPDATE)
                .datasourceId("inventory")
                .tableName("Inventory")
                .columnName("price")
                .oldValue(100.0)
                .newValue(125.0)
                .build();
        ActionResponse resp = plugin.handleTrigger(event);
        assertTrue(resp.isRejected());
    }

    @Test
    void rejectsNegativePrice() {
        var plugin = new PriceGuardPlugin();
        var event = TriggerEvent.builder()
                .eventType(TriggerEvent.EventType.INSERT)
                .datasourceId("inventory")
                .tableName("Inventory")
                .columnName("price")
                .newValue(-1.0)
                .build();
        ActionResponse resp = plugin.handleTrigger(event);
        assertTrue(resp.isRejected());
    }

    @Test
    void handlesNonFiniteAndNonNumericOldPrice() {
        var plugin = new PriceGuardPlugin();
        var nanEvent = TriggerEvent.builder()
                .datasourceId("inv")
                .tableName("Inventory")
                .rowKey("1")
                .columnName("Price")
                .oldValue(CellValue.of(10.0))
                .newValue(CellValue.of(Double.NaN))
                .build();
        assertTrue(plugin.handleTrigger(nanEvent).isRejected());

        var badOldEvent = TriggerEvent.builder()
                .datasourceId("inv")
                .tableName("Inventory")
                .rowKey("1")
                .columnName("Price")
                .oldValue(CellValue.of("not-a-number"))
                .newValue(CellValue.of(12.0))
                .build();
        assertTrue(plugin.handleTrigger(badOldEvent).isApproved());

        var tooHighEvent = TriggerEvent.builder()
                .datasourceId("inv")
                .tableName("Inventory")
                .rowKey("1")
                .columnName("Price")
                .oldValue(CellValue.of(10.0))
                .newValue(CellValue.of(15.0))
                .build();
        assertTrue(plugin.handleTrigger(tooHighEvent).isRejected());
    }
}
