package org.reldb.datasheet.workspace.endpoints;

import org.junit.jupiter.api.Test;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryQuotePluginTest {

    @Test
    @SuppressWarnings("unchecked")
    void computesDiscountedQuoteFromInventory() {
        InventoryQuotePlugin plugin = new InventoryQuotePlugin();
        plugin.onAttach(stubContext(
                new QueryResult(
                        List.of("id", "sku", "name", "category", "price", "stock", "status"),
                        List.of(Map.of(
                                "id", 1, "sku", "SKU-1001", "name", "Precision Caliper",
                                "category", "Hardware", "price", 50.0, "stock", 100, "status", "Active"))),
                ActionResponse.approve()));

        EndpointResponse res = plugin.handleRequest(EndpointRequest.builder()
                .method("GET")
                .path("/quotes/SKU-1001")
                .pathParams(Map.of("sku", "SKU-1001"))
                .queryParams(Map.of("qty", "4", "discount", "0.10"))
                .build());

        assertEquals(200, res.getStatusCode());
        Map<String, Object> body = (Map<String, Object>) res.getBody();
        assertEquals(200.0, (Double) body.get("subtotal"), 0.001);
        assertEquals(180.0, (Double) body.get("total"), 0.001);
        assertTrue((Boolean) body.get("inStock"));
    }

    @Test
    void returns422WhenPriceUpdateRejectedByHook() {
        InventoryQuotePlugin plugin = new InventoryQuotePlugin();
        plugin.onAttach(stubContext(
                new QueryResult(List.of("id", "sku", "price"), List.of(Map.of("id", 1, "sku", "SKU-1001", "price", 50.0))),
                ActionResponse.reject("Price increase exceeds 20% limit.")));

        EndpointResponse res = plugin.handleRequest(EndpointRequest.builder()
                .method("PATCH")
                .path("/quotes/SKU-1001/price")
                .pathParams(Map.of("sku", "SKU-1001"))
                .body(Map.of("price", 99.99))
                .build());

        assertEquals(422, res.getStatusCode());
    }

    private static CellContext stubContext(QueryResult queryResult, ActionResponse updateResponse) {
        return new CellContext() {
            @Override
            public String getCellId() {
                return "test-cell";
            }

            @Override
            public QueryResult executeQuery(String sql, Object... params) {
                return queryResult;
            }

            @Override
            public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
                if (datasourceId != null && datasourceId.contains(" ")) {
                    throw new AssertionError("SQL accidentally passed as datasourceId: " + datasourceId);
                }
                return queryResult;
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
            public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
                return updateResponse;
            }

            @Override
            public ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
                return updateResponse;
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
        };
    }
}
