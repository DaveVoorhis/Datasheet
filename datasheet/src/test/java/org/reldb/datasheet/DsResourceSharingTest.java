package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.git.GitGridSchemas;
import org.reldb.datasheet.peer.CellRegistry;
import org.reldb.datasheet.peer.PeerCellClient;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.rest.RestResourceMapping;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.CellResponse;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end tests for exposing datasources as named {@code ds://} URI resources
 * and bringing external {@code ds://} resources into a Datasheet Cell.
 */
class DsResourceSharingTest {

    @Test
    void exposesSqlRestGitResourcesWithPolicyControlsAndMountsAcrossCells(@TempDir Path tempDir) throws Exception {
        Path cellADir = tempDir.resolve("cell-a");
        Path cellBDir = tempDir.resolve("cell-b");

        CellConfig configA = new CellConfig("cell-a", "127.0.0.1", 0, cellADir, true, null);
        CellConfig configB = new CellConfig("cell-b", "127.0.0.1", 0, cellBDir, false, null);

        try (MockOrdersServer mockOrders = new MockOrdersServer();
             CellEngineServer cellA = new CellEngineServer(configA);
             CellEngineServer cellB = new CellEngineServer(configB);
             HttpClient http = HttpClient.newHttpClient()) {

            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // 1. Mount an external REST datasource on cell-a as well, so we can expose SQL, REST, and Git
            RestDatasourceConfig restCfg = new RestDatasourceConfig(
                    "mock-crm",
                    mockOrders.baseUrl(),
                    "NONE",
                    null,
                    null,
                    Map.of(),
                    List.of(new RestResourceMapping(
                            "Orders",
                            "/orders",
                            "/orders/{id}",
                            "id",
                            "$.items",
                            null,
                            "POST",
                            "PATCH",
                            "DELETE",
                            List.of(),
                            List.of(),
                            List.of(),
                            false)),
                    List.of(),
                    false);
            HttpResponse<String> restReg = postJson(http, baseA + "/datasheets/default/api/v1/rest", restCfg);
            assertEquals(201, restReg.statusCode(), restReg.body());

            // 2. Expose inventory on cell-a with table whitelist [Inventory]
            HttpResponse<String> exposeSql = postJson(http, baseA + "/datasheets/default/api/v1/resources", Map.of(
                    "datasourceId", "inventory",
                    "resourceName", "inventory-feed",
                    "description", "Curated inventory feed",
                    "includedTables", List.of("Inventory"),
                    "readOnly", false,
                    "allowQuery", true,
                    "enabled", true));
            assertEquals(201, exposeSql.statusCode(), exposeSql.body());
            JsonNode exposeSqlJson = JsonSupport.MAPPER.readTree(exposeSql.body());
            assertEquals("ds://cell-a/datasheets/default/resources/inventory-feed", exposeSqlJson.get("resourceUri").asText());
            assertEquals("SQL", exposeSqlJson.get("sourceKind").asText());
            assertFalse(exposeSqlJson.get("readOnly").asBoolean());
            assertTrue(exposeSqlJson.get("allowQuery").asBoolean());

            // Verify table whitelist blocks non-included tables (if another table existed) & /tables returns Inventory
            HttpResponse<String> exposedTables = get(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed/tables");
            assertEquals(200, exposedTables.statusCode(), exposedTables.body());
            assertEquals(List.of("Inventory"),
                    JsonSupport.MAPPER.convertValue(
                            JsonSupport.MAPPER.readTree(exposedTables.body()).get("tables"), List.class));
            HttpResponse<String> missingTable = get(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed/tables/SecretTable/schema");
            assertEquals(404, missingTable.statusCode(), missingTable.body());

            // 3. Expose rest:mock-crm and git:code on cell-a
            HttpResponse<String> exposeRest = postJson(http, baseA + "/datasheets/default/api/v1/resources", Map.of(
                    "datasourceId", "rest:mock-crm",
                    "resourceName", "crm-orders",
                    "readOnly", false));
            assertEquals(201, exposeRest.statusCode(), exposeRest.body());
            assertEquals("ds://cell-a/datasheets/default/resources/crm-orders",
                    JsonSupport.MAPPER.readTree(exposeRest.body()).get("resourceUri").asText());

            HttpResponse<String> exposeGit = postJson(http, baseA + "/datasheets/default/api/v1/resources", Map.of(
                    "datasourceId", "git:code",
                    "resourceName", "logic-repo"));
            assertEquals(201, exposeGit.statusCode(), exposeGit.body());
            assertEquals("ds://cell-a/datasheets/default/resources/logic-repo",
                    JsonSupport.MAPPER.readTree(exposeGit.body()).get("resourceUri").asText());

            // Git defaults allowQuery=false (403) and Commits table is read-only (403)
            HttpResponse<String> gitQueryRes = postJson(http, baseA + "/datasheets/default/api/v1/resources/logic-repo/query",
                    Map.of("sql", "SELECT 1"));
            assertEquals(403, gitQueryRes.statusCode(), gitQueryRes.body());
            HttpResponse<String> gitAllowQueryPatch = patchJson(http, baseA + "/datasheets/default/api/v1/resources/logic-repo",
                    Map.of("allowQuery", true));
            assertEquals(200, gitAllowQueryPatch.statusCode());
            HttpResponse<String> gitUnsupportedQuery = postJson(http, baseA + "/datasheets/default/api/v1/resources/logic-repo/query",
                    Map.of("sql", "SELECT 1"));
            assertEquals(400, gitUnsupportedQuery.statusCode(), gitUnsupportedQuery.body());
            HttpResponse<String> gitWriteRes = postJson(http,
                    baseA + "/datasheets/default/api/v1/resources/logic-repo/tables/" + GitGridSchemas.TABLE_COMMITS + "/rows",
                    Map.of("hash", "abc"));
            assertEquals(400, gitWriteRes.statusCode(), gitWriteRes.body());
            assertTrue(gitWriteRes.body().contains("read-only"), gitWriteRes.body());

            // 4. Verify enabled/disabled lifecycle (409 when disabled, PATCH re-enables)
            HttpResponse<String> disableRes = patchJson(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed",
                    Map.of("enabled", false));
            assertEquals(200, disableRes.statusCode(), disableRes.body());
            assertFalse(JsonSupport.MAPPER.readTree(disableRes.body()).get("enabled").asBoolean());

            HttpResponse<String> disabledGet = get(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed");
            assertEquals(409, disabledGet.statusCode(), disabledGet.body());
            HttpResponse<String> disabledRows = get(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed/tables/Inventory/rows");
            assertEquals(409, disabledRows.statusCode(), disabledRows.body());

            // Still appears in list so owner can re-enable
            HttpResponse<String> listRes = get(http, baseA + "/datasheets/default/api/v1/resources");
            assertEquals(200, listRes.statusCode(), listRes.body());
            assertTrue(listRes.body().contains("inventory-feed"));

            HttpResponse<String> reenableRes = patchJson(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed",
                    Map.of("enabled", true));
            assertEquals(200, reenableRes.statusCode(), reenableRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(reenableRes.body()).get("enabled").asBoolean());

            // 4b. Peer discovery: cell-b discovers cell-a's exposed ds:// resources by baseUrl
            HttpResponse<String> discoverByUrl = postJson(http, baseB + "/datasheets/default/api/v1/ds/discover", Map.of(
                    "peerBaseUrl", baseA));
            assertEquals(200, discoverByUrl.statusCode(), discoverByUrl.body());
            JsonNode discoverJson = JsonSupport.MAPPER.readTree(discoverByUrl.body());
            assertEquals("cell-a", discoverJson.get("cellId").asText());
            assertEquals(baseA, discoverJson.get("baseUrl").asText());
            assertTrue(discoverJson.get("exposedResources").size() >= 3);
            assertTrue(discoverByUrl.body().contains("ds://cell-a/datasheets/default/resources/inventory-feed"));
            assertTrue(discoverByUrl.body().contains("ds://cell-a/datasheets/default/resources/crm-orders"));
            assertTrue(discoverByUrl.body().contains("ds://cell-a/datasheets/default/resources/logic-repo"));

            // Discovery also learned cell-a in CellRegistry, so discovery by cellId and ds:// URI works too
            HttpResponse<String> discoverById = postJson(http, baseB + "/datasheets/default/api/v1/ds/discover", Map.of(
                    "peer", "cell-a"));
            assertEquals(200, discoverById.statusCode(), discoverById.body());
            assertTrue(JsonSupport.MAPPER.readTree(discoverById.body()).get("exposedResources").size() >= 3);

            HttpResponse<String> discoverByUri = postJson(http, baseB + "/datasheets/default/api/v1/ds/discover", Map.of(
                    "peer", "ds://cell-a/datasheets/default/resources/inventory-feed"));
            assertEquals(200, discoverByUri.statusCode(), discoverByUri.body());
            assertEquals("cell-a", JsonSupport.MAPPER.readTree(discoverByUri.body()).get("cellId").asText());

            // 5. Consumer cell-b previews and mounts ds://cell-a/resources/inventory-feed with peerBaseUrl
            HttpResponse<String> previewRes = postJson(http, baseB + "/datasheets/default/api/v1/ds/preview", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/resources/inventory-feed",
                    "peerBaseUrl", baseA));
            assertEquals(200, previewRes.statusCode(), previewRes.body());
            JsonNode previewJson = JsonSupport.MAPPER.readTree(previewRes.body());
            assertEquals("RESOURCE", previewJson.get("targetKind").asText());
            assertEquals("inventory-feed", previewJson.get("suggestedId").asText());
            assertEquals("Inventory", previewJson.get("tables").get(0).asText());

            HttpResponse<String> linkRes = postJson(http, baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/resources/inventory-feed",
                    "peerBaseUrl", baseA));
            assertEquals(201, linkRes.statusCode(), linkRes.body());
            JsonNode linkJson = JsonSupport.MAPPER.readTree(linkRes.body());
            assertEquals("linked", linkJson.get("status").asText());
            assertEquals("ds:inventory-feed", linkJson.get("datasourceId").asText());

            // Subsequent mounts to cell-a omit peerBaseUrl because CellRegistry learned cell-a's baseUrl
            HttpResponse<String> mountRestRes = postJson(http, baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/resources/crm-orders",
                    "id", "remote-crm"));
            assertEquals(201, mountRestRes.statusCode(), mountRestRes.body());
            HttpResponse<String> mountGitRes = postJson(http, baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/resources/logic-repo",
                    "id", "remote-logic"));
            assertEquals(201, mountGitRes.statusCode(), mountGitRes.body());

            // Direct unexposed ds:// URIs (table-level & rest: level) also work cleanly
            HttpResponse<String> mountDirectTable = postJson(http, baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/inventory/Inventory",
                    "id", "direct-inv"));
            assertEquals(201, mountDirectTable.statusCode(), mountDirectTable.body());
            HttpResponse<String> mountDirectRest = postJson(http, baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "resourceUri", "ds://cell-a/datasheets/default/rest:mock-crm/Orders",
                    "id", "direct-crm"));
            assertEquals(201, mountDirectRest.statusCode(), mountDirectRest.body());

            // Check /datasheets/default/api/v1/info reflects dsDatasources on cell-b
            JsonNode infoB = JsonSupport.MAPPER.readTree(get(http, baseB + "/datasheets/default/api/v1/info").body());
            assertEquals(5, infoB.get("dsDatasources").size());

            // 6. Schema introspection, pagination/sorting/filtering, and CRUD on cell-b's ds:inventory-feed
            HttpResponse<String> schemaBRes = get(http, baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/schema");
            assertEquals(200, schemaBRes.statusCode(), schemaBRes.body());
            TableMetadata schemaB = JsonSupport.MAPPER.readValue(schemaBRes.body(), TableMetadata.class);
            assertEquals("DS_VIRTUAL", schemaB.tableType());
            assertTrue(schemaB.attachedPlugins().stream().anyMatch(p -> "PriceGuardPlugin".equals(p.pluginId())));

            HttpResponse<String> sortedRowsRes = get(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/rows?limit=2&sortBy=price&sortDir=DESC");
            assertEquals(200, sortedRowsRes.statusCode(), sortedRowsRes.body());
            QueryResult sortedRows = JsonSupport.MAPPER.readValue(sortedRowsRes.body(), QueryResult.class);
            assertEquals(2, sortedRows.rowCount());
            assertEquals(250.0, ((Number) sortedRows.getRows().getFirst().get("price")).doubleValue(), 0.001);
            assertTrue(sortedRows.getPageInfo().hasMore());

            // Remote PriceGuardPlugin validation rejection (422) propagates cleanly through consumer cell-b
            HttpResponse<String> badPatch = patchJson(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/rows/1",
                    Map.of("price", 120.0));
            assertEquals(422, badPatch.statusCode(), badPatch.body());
            assertTrue(badPatch.body().contains("20%"), badPatch.body());

            // Valid update propagates through cell-b -> cell-a SQLite
            HttpResponse<String> okPatch = patchJson(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/rows/1",
                    Map.of("stock", 88));
            assertEquals(200, okPatch.statusCode(), okPatch.body());

            // Insert and delete via cell-b ds:inventory-feed
            HttpResponse<String> inserted = postJson(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/rows",
                    Map.of("sku", "SKU-777", "name", "Remote Sensor", "category", "IoT", "price", 30.0, "stock", 10, "status", "Active"));
            assertEquals(201, inserted.statusCode(), inserted.body());
            String insertedId = JsonSupport.MAPPER.readTree(inserted.body()).path("row").path("id").asText();
            assertFalse(insertedId.isBlank());

            // Install PriceGuardPlugin into blank consumer cell-b's code/ workspace before registering local hook
            String pgSource;
            try (var in = DsResourceSharingTest.class.getResourceAsStream(
                    "/demo-code/java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java")) {
                assertNotNull(in);
                pgSource = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            HttpResponse<String> putPg = http.send(
                    HttpRequest.newBuilder(URI.create(baseB + "/datasheets/default/api/v1/code/files/java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java"))
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "content", pgSource,
                                    "autoBuild", true))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, putPg.statusCode(), putPg.body());

            // Register a local hook on cell-b targeting "ds:inventory-feed"
            // to prove consumer Cell hooks also guard ds: mutations (and appear in schema attachedPlugins)
            PluginHook consumerHook = new PluginHook(
                    "hook-local-price-guard",
                    "ds:inventory-feed",
                    "Inventory",
                    "price",
                    "PriceGuardPlugin",
                    "org.reldb.datasheet.workspace.hooks.PriceGuardPlugin",
                    null,
                    null,
                    "IN_PROCESS");
            HttpResponse<String> hookReg = postJson(http, baseB + "/datasheets/default/api/v1/logic/hooks", consumerHook);
            assertEquals(201, hookReg.statusCode(), hookReg.body());

            // SQL query forwarding over ds:inventory-feed
            HttpResponse<String> queryB = postJson(http, baseB + "/datasheets/default/api/v1/ds/inventory-feed/query",
                    Map.of("sql", "SELECT sku, stock FROM Inventory WHERE sku = ?", "params", List.of("SKU-777")));
            assertEquals(200, queryB.statusCode(), queryB.body());
            QueryResult queryResult = JsonSupport.MAPPER.readValue(queryB.body(), QueryResult.class);
            assertEquals(1, queryResult.rowCount());
            assertEquals(10, ((Number) queryResult.getRows().getFirst().get("stock")).intValue());

            // RestCellContext targeting "ds:inventory-feed" on cell-b
            RestCellContext sdkCtx = new RestCellContext("sdk-worker", baseB + "/datasheets/default", "ds:inventory-feed");
            TableMetadata ctxMeta = sdkCtx.getTableMetadata("Inventory");
            assertEquals("Inventory", ctxMeta.tableName());
            QueryResult ctxQueryDefault = sdkCtx.executeQuery("SELECT sku, stock FROM Inventory WHERE sku = ?", new Object[]{"SKU-1001"});
            assertEquals(88, ((Number) ctxQueryDefault.getRows().getFirst().get("stock")).intValue());
            QueryResult ctxQueryExplicit = sdkCtx.executeQuery("ds:inventory-feed", "SELECT sku, stock FROM Inventory WHERE sku = ?", "SKU-1001");
            assertEquals(88, ((Number) ctxQueryExplicit.getRows().getFirst().get("stock")).intValue());

            ActionResponse rejectedViaSdk = sdkCtx.updateRow("Inventory", insertedId, Map.of("price", 99.0));
            assertEquals(ActionResponse.Status.REJECTED, rejectedViaSdk.getStatus());
            assertTrue(rejectedViaSdk.getReason().contains("20%"));

            ActionResponse approvedViaSdk = sdkCtx.updateRow("Inventory", insertedId, Map.of("stock", 19));
            assertEquals(ActionResponse.Status.APPROVED, approvedViaSdk.getStatus());

            ActionResponse deletedViaSdk = sdkCtx.deleteRow("Inventory", insertedId);
            assertEquals(ActionResponse.Status.APPROVED, deletedViaSdk.getStatus());

            // Consumer reading REST-backed exposed resource & updating REST row via ds://
            HttpResponse<String> crmRowsRes = get(http, baseB + "/datasheets/default/api/v1/ds/remote-crm/tables/Orders/rows");
            assertEquals(200, crmRowsRes.statusCode(), crmRowsRes.body());
            assertTrue(crmRowsRes.body().contains("ORD-101"), crmRowsRes.body());

            HttpResponse<String> crmInsertRes = postJson(http, baseB + "/datasheets/default/api/v1/ds/remote-crm/tables/Orders/rows",
                    Map.of("id", "ORD-202", "customer", "Globex", "total", 550.0));
            assertEquals(201, crmInsertRes.statusCode(), crmInsertRes.body());

            // Consumer reading Git-backed exposed resource
            HttpResponse<String> gitRowsRes = get(http,
                    baseB + "/datasheets/default/api/v1/ds/remote-logic/tables/" + GitGridSchemas.TABLE_SOURCE_FILES + "/rows");
            assertEquals(200, gitRowsRes.statusCode(), gitRowsRes.body());
            assertTrue(gitRowsRes.body().contains("PriceGuardPlugin.java"));
            assertTrue(gitRowsRes.body().contains("endpoints.json"));

            // PeerCellClient direct ds://<cell>/resources/... routing
            CellRegistry adHocRegistry = new CellRegistry();
            adHocRegistry.register("cell-a", baseA);
            try (PeerCellClient peerClient = new PeerCellClient(adHocRegistry, "test-client", null)) {
                CellResponse peerRows = peerClient.callEndpoint("GET", "ds://cell-a/datasheets/default/resources/inventory-feed/Inventory", Map.of(), null, null);
                assertTrue(peerRows.success(), "Expected PeerCellClient resource GET to succeed: " + peerRows.error());
                assertNotNull(peerRows.body());

                CellResponse peerQuery = peerClient.callEndpoint(
                        "POST",
                        "ds://cell-a/datasheets/default/resources/inventory-feed/query",
                        Map.of(),
                        Map.of("sql", "SELECT COUNT(*) AS cnt FROM Inventory"),
                        null);
                assertTrue(peerQuery.success(), "Expected PeerCellClient resource query to succeed: " + peerQuery.error());
            }

            // Producer switches inventory-feed to readOnly -> consumer refreshes & sees readOnly=true, writes blocked (403)
            HttpResponse<String> makeRo = patchJson(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed",
                    Map.of("readOnly", true, "allowQuery", false));
            assertEquals(200, makeRo.statusCode(), makeRo.body());
            HttpResponse<String> refreshB = postJson(http, baseB + "/datasheets/default/api/v1/ds/inventory-feed/refresh", Map.of());
            assertEquals(200, refreshB.statusCode(), refreshB.body());
            assertTrue(JsonSupport.MAPPER.readTree(refreshB.body()).get("readOnly").asBoolean());

            HttpResponse<String> blockedWrite = patchJson(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/tables/Inventory/rows/1",
                    Map.of("stock", 90));
            assertEquals(403, blockedWrite.statusCode(), blockedWrite.body());

            HttpResponse<String> blockedQuery = postJson(http,
                    baseB + "/datasheets/default/api/v1/ds/inventory-feed/query",
                    Map.of("sql", "SELECT 1"));
            assertEquals(403, blockedQuery.statusCode(), blockedQuery.body());

            // Cleanup: unmount and unexpose
            HttpResponse<String> unmount = delete(http, baseB + "/datasheets/default/api/v1/ds/inventory-feed");
            assertEquals(200, unmount.statusCode(), unmount.body());
            HttpResponse<String> unexpose = delete(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed");
            assertEquals(200, unexpose.statusCode(), unexpose.body());
            assertEquals(404, get(http, baseA + "/datasheets/default/api/v1/resources/inventory-feed").statusCode());
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object payload) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(payload);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object payload) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(payload);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static final class MockOrdersServer implements AutoCloseable {
        private final HttpServer server;
        private final Map<String, Map<String, Object>> orders = new ConcurrentHashMap<>();
        private final AtomicInteger seq = new AtomicInteger(102);

        MockOrdersServer() throws IOException {
            Map<String, Object> seed = new LinkedHashMap<>();
            seed.put("id", "ORD-101");
            seed.put("customer", "Acme Corp");
            seed.put("total", 240.0);
            orders.put("ORD-101", seed);

            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/orders", this::handleOrders);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handleOrders(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("/orders".equals(path) && "GET".equals(method)) {
                sendJson(exchange, 200, Map.of("items", new ArrayList<>(orders.values())));
                return;
            }
            if ("/orders".equals(path) && "POST".equals(method)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, Object> item = new LinkedHashMap<>(
                        JsonSupport.MAPPER.readValue(body, new TypeReference<>() {}));
                String id = String.valueOf(item.computeIfAbsent("id", _ -> "ORD-" + seq.incrementAndGet()));
                orders.put(id, item);
                sendJson(exchange, 201, item);
                return;
            }
            if (path.startsWith("/orders/")) {
                String id = path.substring("/orders/".length());
                Map<String, Object> existing = orders.get(id);
                if (existing == null) {
                    sendJson(exchange, 404, Map.of("error", "Not found"));
                    return;
                }
                if ("PATCH".equals(method) || "PUT".equals(method)) {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    Map<String, Object> patch = JsonSupport.MAPPER.readValue(body, new TypeReference<>() {});
                    existing.putAll(patch);
                    sendJson(exchange, 200, existing);
                    return;
                }
                if ("DELETE".equals(method)) {
                    orders.remove(id);
                    sendJson(exchange, 200, Map.of("deleted", id));
                    return;
                }
            }
            sendJson(exchange, 404, Map.of("error", "Unsupported"));
        }

        private void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
            byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(payload);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
