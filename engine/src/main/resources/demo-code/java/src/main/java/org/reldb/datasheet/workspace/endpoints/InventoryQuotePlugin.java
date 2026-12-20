package org.reldb.datasheet.workspace.endpoints;

import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.EndpointRequest;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.RestEndpointPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sample {@link RestEndpointPlugin} demonstrating RESTful {@code GET}, {@code POST},
 * {@code PUT}, and {@code PATCH} endpoints backed by the {@link CellContext} membrane.
 *
 * <p>Supported operations:</p>
 * <ul>
 *     <li>{@code GET} with path parameter {@code sku} and optional query parameters {@code qty}, {@code discount}:
 *         computes an itemized price quote from the {@code Inventory} table.</li>
 *     <li>{@code PATCH} or {@code PUT} with path parameter {@code sku} and JSON body {@code {"price": ...}}:
 *         updates the item's price via {@link CellContext#updateRow}, ensuring hooks such as
 *         {@code PriceGuardPlugin} are enforced identically to Grid UI edits.</li>
 *     <li>{@code POST} with JSON body {@code {"sku": ..., "name": ..., ...}}:
 *         inserts a new item via {@link CellContext#insertRow} and returns HTTP {@code 201}.</li>
 * </ul>
 */
public class InventoryQuotePlugin implements RestEndpointPlugin {

    private volatile CellContext context;

    @Override
    public String getName() {
        return "InventoryQuotePlugin";
    }

    @Override
    public void onAttach(CellContext context) {
        this.context = context;
    }

    @Override
    public EndpointResponse handleRequest(EndpointRequest request) {
        if (context == null) {
            return EndpointResponse.error(500, "Plugin not attached to a CellContext");
        }
        String method = request.getMethod();
        return switch (method) {
            case "GET" -> handleGetQuote(request);
            case "PATCH", "PUT" -> handleUpdatePrice(request);
            case "POST" -> handleCreateItem(request);
            default -> EndpointResponse.error(405, "Unsupported method: " + method);
        };
    }

    private EndpointResponse handleGetQuote(EndpointRequest request) {
        String sku = request.pathParam("sku");
        if (sku == null || sku.isBlank()) {
            sku = request.queryParam("sku");
        }
        if (sku == null || sku.isBlank()) {
            return EndpointResponse.error(400, "Missing 'sku' parameter");
        }

        int qty;
        double discount;
        try {
            qty = Integer.parseInt(request.queryParam("qty", "1"));
            discount = Double.parseDouble(request.queryParam("discount", "0"));
        } catch (NumberFormatException e) {
            return EndpointResponse.error(400, "Invalid numeric query parameter: " + e.getMessage());
        }
        if (qty <= 0 || qty > 1_000_000) {
            return EndpointResponse.error(400, "qty must be between 1 and 1000000");
        }
        if (!Double.isFinite(discount) || discount < 0 || discount > 0.50) {
            return EndpointResponse.error(400, "discount must be between 0 and 0.50");
        }

        QueryResult qr = context.executeQuery(
                "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE sku = ?",
                (Object) sku);
        if (qr.isEmpty()) {
            return EndpointResponse.error(404, "SKU not found: " + sku);
        }

        double unitPrice = qr.getValue(0, "price").asDouble();
        long stock = qr.getValue(0, "stock").asLong();
        double subtotal = round2(unitPrice * qty);
        double total = round2(subtotal * (1.0 - discount));

        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("cellId", context.getCellId());
        quote.put("sku", qr.getValue(0, "sku").asString());
        quote.put("name", qr.getValue(0, "name").asString());
        quote.put("unitPrice", unitPrice);
        quote.put("quantity", qty);
        quote.put("discountRate", discount);
        quote.put("subtotal", subtotal);
        quote.put("total", total);
        quote.put("inStock", stock >= qty);
        quote.put("availableStock", stock);
        return EndpointResponse.ok(quote).withHeader("X-Datasheet-Cell", context.getCellId());
    }

    private EndpointResponse handleUpdatePrice(EndpointRequest request) {
        String sku = request.pathParam("sku");
        Map<String, Object> body = request.bodyAsMap();
        if (sku == null || sku.isBlank()) {
            Object bodySku = body.get("sku");
            sku = bodySku == null ? null : String.valueOf(bodySku);
        }
        if (sku == null || sku.isBlank()) {
            return EndpointResponse.error(400, "Missing 'sku' parameter");
        }
        if (!body.containsKey("price")) {
            return EndpointResponse.error(400, "JSON body must contain 'price'");
        }

        QueryResult qr = context.executeQuery("SELECT id, sku, price FROM Inventory WHERE sku = ?", (Object) sku);
        if (qr.isEmpty()) {
            return EndpointResponse.error(404, "SKU not found: " + sku);
        }
        String rowId = String.valueOf(qr.getValue(0, "id").raw());

        ActionResponse verdict = context.updateRow("Inventory", rowId, Map.of("price", body.get("price")));
        if (verdict.isRejected()) {
            return EndpointResponse.status(422, Map.of(
                    "status", "REJECTED",
                    "sku", sku,
                    "reason", verdict.getReason() != null ? verdict.getReason() : "Update rejected"));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UPDATED");
        result.put("sku", sku);
        result.put("row", verdict.getModifiedValue() != null ? verdict.getModifiedValue() : verdict.getMetadata().get("row"));
        return EndpointResponse.ok(result);
    }

    private EndpointResponse handleCreateItem(EndpointRequest request) {
        Map<String, Object> body = request.bodyAsMap();
        if (body.isEmpty()) {
            return EndpointResponse.error(400, "JSON body required");
        }
        ActionResponse verdict = context.insertRow("Inventory", body);
        if (verdict.isRejected()) {
            return EndpointResponse.status(422, Map.of(
                    "status", "REJECTED",
                    "reason", verdict.getReason() != null ? verdict.getReason() : "Insert rejected"));
        }
        return EndpointResponse.created(Map.of(
                "status", "CREATED",
                "row", verdict.getModifiedValue() != null ? verdict.getModifiedValue() : verdict.getMetadata().get("row")));
    }

    @Override
    public List<LookupOption> provideLookupOptions(
            String datasourceId,
            String tableName,
            String columnName,
            Map<String, Object> params) {
        if ("status".equalsIgnoreCase(columnName)) {
            return List.of(
                    new LookupOption("ACTIVE", "ACTIVE — Available for sale"),
                    new LookupOption("BACKORDER", "BACKORDER — Restock pending"),
                    new LookupOption("DISCONTINUED", "DISCONTINUED — End of life"));
        }
        if ("category".equalsIgnoreCase(columnName)) {
            return List.of(
                    new LookupOption("Hardware", "Hardware"),
                    new LookupOption("Software", "Software"),
                    new LookupOption("Peripherals", "Peripherals"),
                    new LookupOption("Accessories", "Accessories"));
        }
        if (context != null) {
            try {
                QueryResult qr = context.executeQuery("SELECT sku, name FROM Inventory ORDER BY sku LIMIT 100");
                List<LookupOption> out = new ArrayList<>();
                for (Map<String, Object> row : qr.getRows()) {
                    Object sku = row.get("sku");
                    Object name = row.get("name");
                    if (sku != null) {
                        out.add(new LookupOption(sku, name != null ? sku + " — " + name : String.valueOf(sku)));
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (Exception ignored) {
                // Fall back to empty if Inventory table is not present in this datasource
            }
        }
        return List.of();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
