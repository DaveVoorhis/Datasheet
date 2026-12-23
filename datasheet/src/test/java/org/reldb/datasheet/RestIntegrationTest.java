package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.CellResponse;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.sdk.http.RestCellContext;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end integration tests covering all four REST phases:
 * <ol>
 *     <li>Phase 1: Hosted PLUGIN REST endpoints &amp; Endpoints virtual grid.</li>
 *     <li>Phase 2: Declarative SQL endpoints, hook-guarded TABLE_RESOURCE CRUD, and RestCellContext verb-aware calls.</li>
 *     <li>Phase 3: External REST-as-a-Datasheet mounting, JSON columns, query params, actions, hooks, proxy, &amp; OpenAPI import.</li>
 *     <li>Phase 4: Git-backed {@code endpoints.json} hot-reload &amp; OpenAPI 3.1.0 export.</li>
 * </ol>
 */
class RestIntegrationTest {

    @Test
    void phase1And2HostedPluginSqlTableResourceAndRestCellContext(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("test-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // --- Phase 1: Hosted PLUGIN endpoint (GET quote) ---
            HttpResponse<String> quoteRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001?qty=4&discount=0.10"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, quoteRes.statusCode(), quoteRes.body());
            assertEquals("test-cell", quoteRes.headers().firstValue("X-Datasheet-Cell").orElse(""));
            JsonNode quoteBody = JsonSupport.MAPPER.readTree(quoteRes.body());
            assertEquals("SKU-1001", quoteBody.get("sku").asText());
            assertEquals(4, quoteBody.get("quantity").asInt());
            assertEquals(45.0, quoteBody.get("unitPrice").asDouble(), 0.001);
            assertEquals(162.0, quoteBody.get("total").asDouble(), 0.001);

            // --- Phase 1: Hosted PLUGIN endpoint enforces PriceGuardPlugin via CellContext.updateRow ---
            HttpResponse<String> badPrice = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001/price"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 99.99}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(422, badPrice.statusCode(), badPrice.body());
            assertTrue(badPrice.body().contains("20%"));

            HttpResponse<String> okPrice = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001/price"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 50.00}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okPrice.statusCode(), okPrice.body());
            assertEquals(50.0, JsonSupport.MAPPER.readTree(okPrice.body()).path("row").path("price").asDouble(), 0.001);

            // --- Phase 1: Endpoints virtual grid & live toggle ---
            HttpResponse<String> epSchemaRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/schema")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, epSchemaRes.statusCode(), epSchemaRes.body());
            TableMetadata epSchema = JsonSupport.MAPPER.readValue(epSchemaRes.body(), TableMetadata.class);
            assertEquals("Endpoints", epSchema.tableName());

            HttpResponse<String> epRowsRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/rows")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, epRowsRes.statusCode(), epRowsRes.body());
            QueryResult epRows = JsonSupport.MAPPER.readValue(epRowsRes.body(), QueryResult.class);
            assertEquals(8, epRows.rowCount());

            // Disable ep-get-quote -> 404, then re-enable -> 200
            HttpResponse<String> disableRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/ep-get-quote"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"enabled\": false}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, disableRes.statusCode(), disableRes.body());

            HttpResponse<String> disabledCall = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/quotes/SKU-1001")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, disabledCall.statusCode(), disabledCall.body());

            http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/ep-get-quote"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"enabled\": true}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            // --- Phase 2: Declarative SQL endpoint ---
            HttpResponse<String> lowStockRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/low-stock?threshold=50"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, lowStockRes.statusCode(), lowStockRes.body());
            JsonNode lowStockBody = JsonSupport.MAPPER.readTree(lowStockRes.body());
            assertEquals(2, lowStockBody.get("count").asInt()); // stock 15 and stock 48

            // --- Phase 2: Hook-guarded TABLE_RESOURCE full CRUD ---
            HttpResponse<String> createRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/items"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("""
                                    {"sku":"SKU-9001","name":"Laser Level","category":"Hardware","price":100.0,"stock":12,"status":"Active"}
                                    """))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, createRes.statusCode(), createRes.body());
            String createdId = JsonSupport.MAPPER.readTree(createRes.body()).path("row").path("id").asText();
            assertFalse(createdId.isBlank());

            HttpResponse<String> getItemRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/items/" + createdId))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, getItemRes.statusCode(), getItemRes.body());
            assertEquals("SKU-9001", JsonSupport.MAPPER.readTree(getItemRes.body()).get("sku").asText());

            // PUT > 20% price jump rejected by PriceGuardPlugin
            HttpResponse<String> badPutRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/items/" + createdId))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString("{\"price\": 180.0}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(422, badPutRes.statusCode(), badPutRes.body());

            // PUT within 20% approved
            HttpResponse<String> goodPutRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/items/" + createdId))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString("{\"price\": 115.0}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, goodPutRes.statusCode(), goodPutRes.body());

            // DELETE item
            HttpResponse<String> delRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/items/" + createdId))
                            .DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, delRes.statusCode(), delRes.body());

            // --- Phase 2: RestCellContext verb-aware callEndpoint & guarded CRUD ---
            RestCellContext restCtx = new RestCellContext("test-cell", baseUrl + "/datasheets/default", "inventory");
            CellResponse epCall = restCtx.callEndpoint(
                    "GET", "ds://test-cell/datasheets/default/endpoints/quotes/SKU-1001", Map.of("qty", "2"), null);
            assertTrue(epCall.success(), String.valueOf(epCall.error()));
            JsonNode epCallBody = JsonSupport.MAPPER.valueToTree(epCall.body());
            assertEquals(100.0, epCallBody.get("total").asDouble(), 0.001);

            ActionResponse ctxRejected = restCtx.updateRow("inventory", "Inventory", "1", Map.of("price", 200.0));
            assertFalse(ctxRejected.isApproved());

            ActionResponse ctxApproved = restCtx.updateRow("inventory", "Inventory", "1", Map.of("price", 55.0));
            assertTrue(ctxApproved.isApproved(), String.valueOf(ctxApproved.getReason()));
        }
    }

    @Test
    void phase3ExternalRestAsADatasheetHooksActionsProxyAndOpenApiImport(@TempDir Path tempDir) throws Exception {
        MockUpstreamApi upstream = new MockUpstreamApi("secret-api-key");
        upstream.start();

        CellConfig config = new CellConfig("test-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Mount external REST API with API key auth, envelope pointer, query params, and custom action
            String mountPayload = """
                    {
                      "id": "ext-api",
                      "baseUrl": "%s",
                      "authType": "API_KEY",
                      "authHeader": "X-API-Key",
                      "authToken": "secret-api-key",
                      "resources": [
                        {
                          "name": "Products",
                          "listPath": "/products",
                          "itemPath": "/products/{id}",
                          "primaryKeyField": "id",
                          "itemsPointer": "$.data",
                          "itemPointer": "$.item",
                          "createMethod": "POST",
                          "updateMethod": "PATCH",
                          "deleteMethod": "DELETE",
                          "queryParams": [
                            { "name": "category", "description": "Filter by category" }
                          ],
                          "actions": [
                            { "name": "restock", "method": "POST", "pathTemplate": "/products/{id}/restock", "description": "Add stock" }
                          ]
                        }
                      ]
                    }
                    """.formatted(upstream.baseUrl());

            HttpResponse<String> mountRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(mountPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, mountRes.statusCode());

            // 2. Inspect schema -> infers columns including DatasheetType.JSON for nested metadata object
            HttpResponse<String> schemaRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/schema"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, schemaRes.statusCode());
            TableMetadata meta = JsonSupport.MAPPER.readValue(schemaRes.body(), TableMetadata.class);
            var metadataCol = meta.columns().stream()
                    .filter(c -> c.name().equals("metadata"))
                    .findFirst()
                    .orElseThrow();
            assertEquals(DatasheetType.JSON, metadataCol.datasheetType());

            // 3. Query rows with query parameter filter (?category=Hardware)
            HttpResponse<String> filteredRowsRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows?category=Hardware"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, filteredRowsRes.statusCode());
            QueryResult filteredRows = JsonSupport.MAPPER.readValue(filteredRowsRes.body(), QueryResult.class);
            assertEquals(1, filteredRows.rowCount());
            assertEquals("Torque Wrench", filteredRows.getValue(0, "name").asString());

            // 4. Attach PriceGuardPlugin hook to external REST datasource rest:ext-api / Products / price
            HttpResponse<String> hookRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/logic/hooks"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("""
                                    {
                                      "hookId": "hook-rest-price-guard",
                                      "datasourceId": "rest:ext-api",
                                      "tableName": "Products",
                                      "columnName": "price",
                                      "pluginName": "PriceGuardPlugin",
                                      "className": "org.reldb.datasheet.workspace.hooks.PriceGuardPlugin",
                                      "gitRepo": "code",
                                      "gitCommitHash": "HEAD",
                                      "runtime": "jvm-inprocess"
                                    }
                                    """))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, hookRes.statusCode(), hookRes.body());

            // 5. Attempt >20% price increase on external REST item -> blocked at 422 BEFORE hitting upstream!
            int writesBefore = upstream.writeCount.get();
            HttpResponse<String> rejectedRestPatch = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows/101"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 200.0}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(422, rejectedRestPatch.statusCode(), rejectedRestPatch.body());
            assertEquals(writesBefore, upstream.writeCount.get(), "Blocked mutation must not hit upstream API");

            // 6. Valid price update (+10%) succeeds via PATCH and updates upstream
            HttpResponse<String> approvedRestPatch = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows/101"))
                            .header("Content-Type", "application/json")
                            .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\": 88.0}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, approvedRestPatch.statusCode(), approvedRestPatch.body());
            assertEquals(writesBefore + 1, upstream.writeCount.get());

            // 7. POST insert, PUT full-row merge, custom action, and DELETE on external REST datasource
            HttpResponse<String> insertRestRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("""
                                    {"name":"Oscilloscope","category":"Electronics","price":300.0,"stock":5,"metadata":{"warranty":"2y"}}
                                    """))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, insertRestRes.statusCode(), insertRestRes.body());
            String newId = JsonSupport.MAPPER.readTree(insertRestRes.body()).path("row").path("id").asText();
            assertFalse(newId.isBlank());

            HttpResponse<String> putRestRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows/" + newId))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString("{\"price\": 330.0}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, putRestRes.statusCode());

            // Non-CRUD imperative action (POST /products/{id}/restock)
            HttpResponse<String> actionRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/actions/restock"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("""
                                    {"pathParams":{"id":"%s"},"body":{"delta":15}}
                                    """.formatted(newId)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, actionRes.statusCode());
            JsonNode actionBody = JsonSupport.MAPPER.readTree(actionRes.body());
            assertEquals(20, actionBody.path("body").path("stock").asInt());

            // Delete created item
            HttpResponse<String> deleteRestRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/ext-api/resources/Products/rows/" + newId))
                            .DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deleteRestRes.statusCode());

            // 8. RestCellContext proxies ds://test-cell/rest:ext-api/... with Cell-managed API key
            RestCellContext restCtx = new RestCellContext("test-cell", baseUrl + "/datasheets/default", "inventory");
            CellResponse proxyCall = restCtx.callEndpoint(
                    "GET", "ds://test-cell/datasheets/default/rest:ext-api/products", Map.of("category", "Hardware"), null);
            assertTrue(proxyCall.success());
            JsonNode proxyData = JsonSupport.MAPPER.valueToTree(proxyCall.body()).path("data");
            assertEquals(1, proxyData.size());

            // 9. OpenAPI 3.1 import: import THIS Cell's own OpenAPI spec as a REST datasource and query it!
            HttpResponse<String> openApiRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/openapi.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, openApiRes.statusCode());
            JsonNode openApiSpec = JsonSupport.MAPPER.readTree(openApiRes.body());

            Map<String, Object> importReq = new LinkedHashMap<>();
            importReq.put("id", "self-api");
            importReq.put("spec", openApiSpec);
            HttpResponse<String> importRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/rest/import-openapi"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(importReq)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, importRes.statusCode());
            JsonNode importBody = JsonSupport.MAPPER.readTree(importRes.body());
            assertEquals("rest:self-api", importBody.get("datasourceId").asText());
            assertFalse(importBody.get("resources").isEmpty());
        } finally {
            upstream.stop();
        }
    }

    @Test
    void phase4OpenApiExportAndGitManifestHotReload(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("test-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Verify OpenAPI 3.1.0 export
            HttpResponse<String> openApiRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/openapi.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, openApiRes.statusCode());
            JsonNode spec = JsonSupport.MAPPER.readTree(openApiRes.body());
            assertEquals("3.1.0", spec.get("openapi").asText());
            assertTrue(spec.path("paths").has("/quotes/{sku}"));
            assertTrue(spec.path("paths").has("/inventory/low-stock"));
            assertTrue(spec.path("paths").has("/inventory/items"));
            assertTrue(spec.path("paths").path("/quotes/{sku}/price").path("patch").has("requestBody"));
            assertEquals("PLUGIN", spec.path("paths").path("/quotes/{sku}").path("get")
                    .path("x-datasheet").path("handlerKind").asText());

            // 2. Commit an updated endpoints.json via Git REST API -> hot-reloads new SQL route immediately
            String updatedManifest = """
                    {
                      "endpoints": [
                        {
                          "endpointId": "ep-categories-summary",
                          "method": "GET",
                          "pathTemplate": "/inventory/categories",
                          "handlerKind": "SQL",
                          "datasourceId": "inventory",
                          "sqlTemplate": "SELECT category, COUNT(*) AS item_count FROM Inventory GROUP BY category ORDER BY category ASC",
                          "description": "Category counts hot-reloaded from Git"
                        }
                      ]
                    }
                    """;
            Map<String, Object> gitPutBody = Map.of(
                    "content", updatedManifest,
                    "message", "Add /inventory/categories SQL endpoint");
            HttpResponse<String> gitCommitRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/logic/repos/code/files/endpoints.json"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(gitPutBody)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, gitCommitRes.statusCode());
            JsonNode commitJson = JsonSupport.MAPPER.readTree(gitCommitRes.body());
            assertEquals(1, commitJson.get("endpointsReloaded").asInt());

            // 3. Call the hot-reloaded endpoint immediately
            HttpResponse<String> catRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/endpoints/inventory/categories")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, catRes.statusCode());
            JsonNode catBody = JsonSupport.MAPPER.readTree(catRes.body());
            assertEquals(3, catBody.get("count").asInt()); // Chassis, Electronics, Hardware

            // 4. Verify OpenAPI reflects the newly hot-reloaded manifest
            HttpResponse<String> openApiAfter = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/endpoints/openapi.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertTrue(JsonSupport.MAPPER.readTree(openApiAfter.body()).path("paths").has("/inventory/categories"));
        }
    }

    /**
     * Minimal embedded upstream JSON REST server for Phase 3 testing.
     */
    private static final class MockUpstreamApi {
        private final String requiredApiKey;
        private final Map<String, Map<String, Object>> store = new ConcurrentHashMap<>();
        private final AtomicInteger idSeq = new AtomicInteger(102);
        final AtomicInteger writeCount = new AtomicInteger(0);
        private HttpServer server;

        MockUpstreamApi(String requiredApiKey) {
            this.requiredApiKey = requiredApiKey;
            Map<String, Object> item1 = new LinkedHashMap<>();
            item1.put("id", "101");
            item1.put("name", "Torque Wrench");
            item1.put("category", "Hardware");
            item1.put("price", 80.0);
            item1.put("stock", 30);
            item1.put("metadata", Map.of("vendor", "Acme", "calibrated", true));
            store.put("101", item1);

            Map<String, Object> item2 = new LinkedHashMap<>();
            item2.put("id", "102");
            item2.put("name", "Logic Analyzer");
            item2.put("category", "Electronics");
            item2.put("price", 150.0);
            item2.put("stock", 12);
            item2.put("metadata", Map.of("vendor", "Tek", "channels", 16));
            store.put("102", item2);
        }

        void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/products", this::handleProducts);
            server.start();
        }

        void stop() {
            if (server != null) {
                server.stop(0);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handleProducts(HttpExchange ex) throws IOException {
            String apiKey = ex.getRequestHeaders().getFirst("X-API-Key");
            if (!requiredApiKey.equals(apiKey)) {
                sendJson(ex, 401, Map.of("error", "Unauthorized"));
                return;
            }
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getRawQuery();

            if ("/products".equals(path)) {
                if ("GET".equals(method)) {
                    String category = extractCategoryParam(query);
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (Map<String, Object> item : store.values()) {
                        if (category == null || category.equalsIgnoreCase(String.valueOf(item.get("category")))) {
                            items.add(item);
                        }
                    }
                    sendJson(ex, 200, Map.of("data", items));
                    return;
                }
                if ("POST".equals(method)) {
                    writeCount.incrementAndGet();
                    Map<String, Object> body = readJsonMap(ex);
                    String id = String.valueOf(idSeq.incrementAndGet());
                    Map<String, Object> record = new LinkedHashMap<>(body);
                    record.put("id", id);
                    store.put(id, record);
                    sendJson(ex, 201, Map.of("item", record));
                    return;
                }
            }

            if (path.startsWith("/products/") && path.endsWith("/restock") && "POST".equals(method)) {
                String id = path.substring("/products/".length(), path.length() - "/restock".length());
                Map<String, Object> existing = store.get(id);
                if (existing == null) {
                    sendJson(ex, 404, Map.of("error", "Not found"));
                    return;
                }
                Map<String, Object> body = readJsonMap(ex);
                int delta = ((Number) body.getOrDefault("delta", 0)).intValue();
                int currentStock = ((Number) existing.getOrDefault("stock", 0)).intValue();
                existing.put("stock", currentStock + delta);
                sendJson(ex, 200, existing);
                return;
            }

            if (path.startsWith("/products/")) {
                String id = path.substring("/products/".length());
                Map<String, Object> existing = store.get(id);
                if (existing == null) {
                    sendJson(ex, 404, Map.of("error", "Not found"));
                    return;
                }
                if ("GET".equals(method)) {
                    sendJson(ex, 200, Map.of("item", existing));
                    return;
                }
                if ("PATCH".equals(method) || "PUT".equals(method)) {
                    writeCount.incrementAndGet();
                    Map<String, Object> body = readJsonMap(ex);
                    if ("PUT".equals(method)) {
                        Map<String, Object> replaced = new LinkedHashMap<>(body);
                        replaced.put("id", id);
                        store.put(id, replaced);
                        sendJson(ex, 200, Map.of("item", replaced));
                    } else {
                        existing.putAll(body);
                        existing.put("id", id);
                        sendJson(ex, 200, Map.of("item", existing));
                    }
                    return;
                }
                if ("DELETE".equals(method)) {
                    writeCount.incrementAndGet();
                    store.remove(id);
                    sendJson(ex, 200, Map.of("deleted", id));
                    return;
                }
            }
            sendJson(ex, 404, Map.of("error", "Unknown path: " + path));
        }

        private static String extractCategoryParam(String rawQuery) {
            if (rawQuery == null || rawQuery.isBlank()) {
                return null;
            }
            for (String pair : rawQuery.split("&")) {
                int idx = pair.indexOf('=');
                if (idx > 0 && "category".equals(pair.substring(0, idx))) {
                    return pair.substring(idx + 1);
                }
            }
            return null;
        }

        private static Map<String, Object> readJsonMap(HttpExchange ex) throws IOException {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                return new LinkedHashMap<>();
            }
            return JsonSupport.MAPPER.readValue(raw, new TypeReference<>() {});
        }

        private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(payload);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
    }
}
