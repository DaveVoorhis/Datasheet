package org.reldb.datasheet.plugins;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryFormCodeBehindPluginTest {

    @Test
    void describesHandlersAndHandlesLifecycleFieldButtonAndBeforeSaveEvents() {
        InventoryFormCodeBehindPlugin plugin = new InventoryFormCodeBehindPlugin();
        List<Map<String, Object>> capturedUpdates = new ArrayList<>();
        plugin.onAttach(new StubContext(capturedUpdates));

        assertEquals("InventoryFormCodeBehindPlugin", plugin.getName());

        FormEventResponse describe = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.DESCRIBE).build());
        assertTrue(describe.isSuccess());
        assertTrue(describe.getHandlers().contains("btnApplyDiscount_Click"));
        assertTrue(describe.getHandlers().contains("btnRestock_Click"));
        assertTrue(describe.getHandlers().contains("price_Change"));

        FormEventResponse opened = plugin.handleFormEvent(
                FormEventRequest.builder().eventType(FormEventRequest.EventType.FORM_OPEN).build());
        assertTrue(opened.getMessage().contains("attached"));

        FormEventResponse lowStock = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.RECORD_CURRENT)
                .values(Map.of("stock", 12))
                .build());
        assertEquals("Restock Now!", lowStock.getWidgetStates().get("btnRestock").label());
        assertTrue(lowStock.getMessage().contains("Low stock"));

        FormEventResponse normalStock = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.RECORD_CURRENT)
                .values(Map.of("stock", 80))
                .build());
        assertEquals("Restock +10", normalStock.getWidgetStates().get("btnRestock").label());

        FormEventResponse badPrice = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.FIELD_CHANGE)
                .fieldName("price")
                .newValue(-5.0)
                .build());
        assertTrue(badPrice.isCancel());
        assertEquals("Price must be >= 0", badPrice.getFieldErrors().get("price"));

        FormEventResponse goodPrice = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.FIELD_CHANGE)
                .fieldName("price")
                .newValue(25.0)
                .build());
        assertFalse(goodPrice.isCancel());
        assertEquals(List.of("price"), goodPrice.getClearFieldErrors());

        FormEventResponse discounted = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.WIDGET_CLICK)
                .widgetId("btnApplyDiscount")
                .values(Map.of("price", 100.0))
                .config(Map.of("discountPct", 15))
                .build());
        assertEquals(85.0, ((Number) discounted.getSetValues().get("price")).doubleValue(), 0.001);

        FormEventResponse restocked = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.WIDGET_CLICK)
                .widgetId("btnRestock")
                .datasourceId("inventory")
                .tableName("Inventory")
                .primaryKey("1")
                .values(Map.of("id", 1, "stock", 20))
                .config(Map.of("restockDelta", 25))
                .build());
        assertEquals(45, ((Number) restocked.getSetValues().get("stock")).intValue());
        assertEquals(1, capturedUpdates.size());
        assertEquals(45, capturedUpdates.getFirst().get("stock"));
        assertNotNull(restocked.getCommands());
        assertEquals("REFRESH", restocked.getCommands().getFirst().type());

        FormEventResponse invalidSave = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.BEFORE_SAVE)
                .values(Map.of("price", -1, "stock", -2))
                .build());
        assertTrue(invalidSave.isCancel());
        assertEquals(2, invalidSave.getFieldErrors().size());

        FormEventResponse trimmedSave = plugin.handleFormEvent(FormEventRequest.builder()
                .eventType(FormEventRequest.EventType.BEFORE_SAVE)
                .values(Map.of("sku", "  SKU-1  ", "name", " Bolt "))
                .build());
        assertFalse(trimmedSave.isCancel());
        assertEquals("SKU-1", trimmedSave.getSetValues().get("sku"));
        assertEquals("Bolt", trimmedSave.getSetValues().get("name"));
    }

    private record StubContext(List<Map<String, Object>> updates) implements CellContext {
        @Override
        public String getCellId() {
            return "test-cell";
        }

        @Override
        public QueryResult executeQuery(String sql, Object... params) {
            return QueryResult.empty();
        }

        @Override
        public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
            return QueryResult.empty();
        }

        @Override
        public TableMetadata getTableMetadata(String tableName) {
            return null;
        }

        @Override
        public TableMetadata getTableMetadata(String datasourceId, String tableName) {
            return null;
        }

        @Override
        public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> rowUpdates) {
            updates.add(rowUpdates);
            return ActionResponse.approve();
        }

        @Override
        public ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> rowUpdates) {
            updates.add(rowUpdates);
            return ActionResponse.approve();
        }

        @Override
        public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
            return CellResponse.ok(Map.of());
        }

        @Override
        public void joinTransaction(String txId) {
        }

        @Override
        public Optional<String> getActiveTransactionId() {
            return Optional.empty();
        }
    }
}
