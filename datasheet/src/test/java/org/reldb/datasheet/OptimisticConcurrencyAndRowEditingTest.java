package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.CellEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptimisticConcurrencyAndRowEditingTest {

    private static final String SHARED_SECRET = "occ-iam-super-secret-key-at-least-32-bytes-long";
    private static final String ISSUER = "https://idp.occ.local";
    private static final String AUDIENCE = "datasheet-occ";

    private static Playwright playwright;
    private static Browser browser;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) {
            browser.close();
        }
        if (playwright != null) {
            playwright.close();
        }
    }

    @Test
    void restRowEtagsConditionalUpdatesDeletesAndAllTypesCas(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("occ-rest-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String invRowsUrl = base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows";

            // 1. list_rows returns rowEtags matching GET .../rows/:pk ETag & etag body
            HttpResponse<String> listResp = send(http, "GET", invRowsUrl, null, null);
            assertEquals(200, listResp.statusCode(), listResp.body());
            JsonNode listJson = JsonSupport.MAPPER.readTree(listResp.body());
            JsonNode rows = listJson.path("rows");
            JsonNode rowEtags = listJson.path("rowEtags");
            assertTrue(rows.size() >= 2, "Expected seeded rows");
            assertEquals(rows.size(), rowEtags.size(), "rowEtags length must match rows length");

            String row1Id = rows.get(0).path("id").asText();
            String listEtag1 = rowEtags.get(0).asText();
            assertTrue(HttpEtagSupport.isStrongEtag(listEtag1), "Expected strong ETag, got: " + listEtag1);

            HttpResponse<String> getRow1 = send(http, "GET", invRowsUrl + "/" + row1Id, null, null);
            assertEquals(200, getRow1.statusCode(), getRow1.body());
            String getEtag1 = getRow1.headers().firstValue("ETag").orElse("");
            JsonNode getRow1Json = JsonSupport.MAPPER.readTree(getRow1.body());
            assertEquals(listEtag1, getEtag1);
            assertEquals(listEtag1, getRow1Json.path("etag").asText());

            // 2. If-None-Match returns 304 with empty body
            HttpResponse<String> get304 = send(http, "GET", invRowsUrl + "/" + row1Id,
                    Map.of("If-None-Match", getEtag1), null);
            assertEquals(304, get304.statusCode());
            assertTrue(get304.body().isEmpty());

            // 3. PATCH with matching If-Match succeeds and returns new ETag
            HttpResponse<String> patchOk = send(http, "PATCH", invRowsUrl + "/" + row1Id,
                    Map.of("If-Match", getEtag1),
                    Map.of("stock", 77));
            assertEquals(200, patchOk.statusCode(), patchOk.body());
            String newEtag1 = patchOk.headers().firstValue("ETag").orElse("");
            JsonNode patchOkJson = JsonSupport.MAPPER.readTree(patchOk.body());
            assertTrue(HttpEtagSupport.isStrongEtag(newEtag1), newEtag1);
            assertEquals(newEtag1, patchOkJson.path("etag").asText());
            assertNotEquals(getEtag1, newEtag1);
            assertEquals(77, patchOkJson.path("row").path("stock").asInt());

            // 4. PATCH with stale If-Match returns 412 with full conflict details and leaves DB unchanged
            HttpResponse<String> patchStale = send(http, "PATCH", invRowsUrl + "/" + row1Id,
                    Map.of("If-Match", getEtag1),
                    Map.of("stock", 999));
            assertEquals(412, patchStale.statusCode(), patchStale.body());
            assertEquals(newEtag1, patchStale.headers().firstValue("ETag").orElse(""));
            JsonNode staleJson = JsonSupport.MAPPER.readTree(patchStale.body());
            assertEquals("PRECONDITION_FAILED", staleJson.path("code").asText());
            assertEquals(newEtag1, staleJson.path("currentEtag").asText());
            assertFalse(staleJson.path("rowDeleted").asBoolean(true));
            assertEquals(77, staleJson.path("currentRow").path("stock").asInt());

            // Verify DB still has 77
            JsonNode checkAfterStale = JsonSupport.MAPPER.readTree(
                    send(http, "GET", invRowsUrl + "/" + row1Id, null, null).body());
            assertEquals(77, checkAfterStale.path("row").path("stock").asInt());

            // 5. Unconditional PATCH (no If-Match) still succeeds for backwards compatibility
            HttpResponse<String> patchUncond = send(http, "PATCH", invRowsUrl + "/" + row1Id,
                    null, Map.of("stock", 88));
            assertEquals(200, patchUncond.statusCode(), patchUncond.body());
            String etagAfterUncond = patchUncond.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(etagAfterUncond), etagAfterUncond);
            assertNotEquals(newEtag1, etagAfterUncond);
            assertEquals(88, JsonSupport.MAPPER.readTree(patchUncond.body()).path("row").path("stock").asInt());

            // 6. DELETE with stale If-Match returns 412 and keeps row
            HttpResponse<String> delStale = send(http, "DELETE", invRowsUrl + "/" + row1Id,
                    Map.of("If-Match", newEtag1), null);
            assertEquals(412, delStale.statusCode(), delStale.body());
            JsonNode delStaleJson = JsonSupport.MAPPER.readTree(delStale.body());
            assertFalse(delStaleJson.path("rowDeleted").asBoolean(true));
            assertEquals(88, delStaleJson.path("currentRow").path("stock").asInt());
            assertEquals(200, send(http, "GET", invRowsUrl + "/" + row1Id, null, null).statusCode());

            // 7. Insert a temp row, delete unconditionally, then delete with stale If-Match -> 412 rowDeleted:true
            HttpResponse<String> tempIns = send(http, "POST", invRowsUrl, null, Map.of(
                    "sku", "SKU-OCC-DEL",
                    "name", "Temp Delete Item",
                    "category", "Hardware",
                    "price", 50.0,
                    "stock", 5,
                    "status", "Active"));
            assertEquals(201, tempIns.statusCode(), tempIns.body());
            String tempEtag = tempIns.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(tempEtag), tempEtag);
            String tempId = JsonSupport.MAPPER.readTree(tempIns.body()).path("row").path("id").asText();

            HttpResponse<String> delOk = send(http, "DELETE", invRowsUrl + "/" + tempId, null, null);
            assertEquals(200, delOk.statusCode(), delOk.body());

            HttpResponse<String> delGone = send(http, "DELETE", invRowsUrl + "/" + tempId,
                    Map.of("If-Match", tempEtag), null);
            assertEquals(412, delGone.statusCode(), delGone.body());
            assertTrue(JsonSupport.MAPPER.readTree(delGone.body()).path("rowDeleted").asBoolean(false));

            // 8. SQLite all-types CAS (INTEGER, DECIMAL, STRING, BOOLEAN, UUID, JSON, NULL)
            HttpResponse<String> createTable = send(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/tables", null,
                    Map.of(
                            "tableName", "AllTypesOcc",
                            "columns", List.of(
                                    Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                                    Map.of("name", "amount", "datasheetType", "DECIMAL", "nullable", false),
                                    Map.of("name", "title", "datasheetType", "STRING", "nullable", false),
                                    Map.of("name", "active", "datasheetType", "BOOLEAN", "nullable", false),
                                    Map.of("name", "ref_id", "datasheetType", "UUID", "nullable", false),
                                    Map.of("name", "meta", "datasheetType", "JSON", "nullable", true),
                                    Map.of("name", "optional_note", "datasheetType", "STRING", "nullable", true))));
            assertEquals(201, createTable.statusCode(), createTable.body());

            String allTypesUrl = base + "/datasheets/default/api/v1/datasources/inventory/tables/AllTypesOcc/rows";
            Map<String, Object> allTypesRow = new LinkedHashMap<>();
            allTypesRow.put("amount", 123.45);
            allTypesRow.put("title", "Typed Row");
            allTypesRow.put("active", true);
            allTypesRow.put("ref_id", UUID.randomUUID().toString());
            allTypesRow.put("meta", Map.of("k", "v", "n", 3));
            allTypesRow.put("optional_note", null);

            HttpResponse<String> insTyped = send(http, "POST", allTypesUrl, null, allTypesRow);
            assertEquals(201, insTyped.statusCode(), insTyped.body());
            String typedId = JsonSupport.MAPPER.readTree(insTyped.body()).path("row").path("id").asText();
            String typedEtag = insTyped.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(typedEtag), typedEtag);

            // POST ETag must match GET ETag so clients can chain POST -> PATCH If-Match
            String getTypedEtag = send(http, "GET", allTypesUrl + "/" + typedId, null, null)
                    .headers().firstValue("ETag").orElse("");
            assertEquals(getTypedEtag, typedEtag, "POST ETag should match persisted GET ETag");

            // Fresh If-Match must succeed (no false 412 from appendSnapshotWherePredicates)
            HttpResponse<String> patchTyped = send(http, "PATCH", allTypesUrl + "/" + typedId,
                    Map.of("If-Match", typedEtag),
                    Map.of("title", "Typed Row Updated", "active", false));
            assertEquals(200, patchTyped.statusCode(), patchTyped.body());
            String typedEtag2 = patchTyped.headers().firstValue("ETag").orElse("");
            assertNotEquals(typedEtag, typedEtag2);

            // Stale If-Match must fail with 412
            HttpResponse<String> patchTypedStale = send(http, "PATCH", allTypesUrl + "/" + typedId,
                    Map.of("If-Match", typedEtag),
                    Map.of("title", "Should Fail"));
            assertEquals(412, patchTypedStale.statusCode(), patchTypedStale.body());
        }
    }

    @Test
    void concurrentHookGuardedUpdatesPreventLostUpdateAndBypass(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("occ-race-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient();
             ExecutorService pool = Executors.newFixedThreadPool(2)) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String row1Url = base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1";

            HttpResponse<String> initial = send(http, "GET", row1Url, null, null);
            assertEquals(200, initial.statusCode(), initial.body());
            String baseEtag = initial.headers().firstValue("ETag").orElse("");
            double basePrice = JsonSupport.MAPPER.readTree(initial.body()).path("row").path("price").asDouble();
            double priceA = Math.round(basePrice * 1.10 * 100.0) / 100.0;
            double priceB = Math.round(basePrice * 0.90 * 100.0) / 100.0;

            // Both updates are within PriceGuardPlugin's 20% limit against basePrice,
            // so racing against the same baseline ETag must result in exactly one 200 and one 412.
            CountDownLatch gate = new CountDownLatch(1);
            CompletableFuture<HttpResponse<String>> f1 = CompletableFuture.supplyAsync(() -> {
                try {
                    assertTrue(gate.await(5, TimeUnit.SECONDS), "Timed out waiting on race gate");
                    return send(http, "PATCH", row1Url, Map.of("If-Match", baseEtag), Map.of("price", priceA));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, pool);
            CompletableFuture<HttpResponse<String>> f2 = CompletableFuture.supplyAsync(() -> {
                try {
                    assertTrue(gate.await(5, TimeUnit.SECONDS), "Timed out waiting on race gate");
                    return send(http, "PATCH", row1Url, Map.of("If-Match", baseEtag), Map.of("price", priceB));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, pool);

            gate.countDown();
            HttpResponse<String> r1 = f1.get(10, TimeUnit.SECONDS);
            HttpResponse<String> r2 = f2.get(10, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(r1.statusCode(), r2.statusCode());
            assertTrue(statuses.contains(200) && statuses.contains(412),
                    "Expected one 200 and one 412, got " + statuses + " (" + r1.body() + " | " + r2.body() + ")");
        }
    }

    @Test
    void formsAndMcpEnforceOptimisticConcurrency(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("occ-forms-mcp", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String row1Url = base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1";

            // 1. Direct bound form (inventory-manager-cb) save with stale/fresh ifMatch
            HttpResponse<String> getRow1 = send(http, "GET", row1Url, null, null);
            assertEquals(200, getRow1.statusCode());
            JsonNode row1Node = JsonSupport.MAPPER.readTree(getRow1.body()).path("row");
            String etag1 = getRow1.headers().firstValue("ETag").orElse("");
            Map<String, Object> origRow1 = JsonSupport.MAPPER.convertValue(row1Node, new TypeReference<>() {});
            Map<String, Object> updatedRow1 = new LinkedHashMap<>(origRow1);
            updatedRow1.put("category", "Robotics");

            // Mutate row 1 once to make etag1 stale
            HttpResponse<String> otherEdit = send(http, "PATCH", row1Url, null, Map.of("name", "Renamed Outside Form"));
            assertEquals(200, otherEdit.statusCode(), otherEdit.body());
            String etag2 = otherEdit.headers().firstValue("ETag").orElse("");

            HttpResponse<String> formStale = send(http, "POST",
                    base + "/datasheets/default/api/v1/forms/inventory-manager-cb/records/save",
                    null,
                    Map.of(
                            "isNewRecord", false,
                            "primaryKey", "1",
                            "ifMatch", etag1,
                            "originalValues", origRow1,
                            "values", updatedRow1));
            assertEquals(412, formStale.statusCode(), formStale.body());
            JsonNode formStaleJson = JsonSupport.MAPPER.readTree(formStale.body());
            assertEquals("Renamed Outside Form", formStaleJson.path("currentRow").path("name").asText());

            HttpResponse<String> formFresh = send(http, "POST",
                    base + "/datasheets/default/api/v1/forms/inventory-manager-cb/records/save",
                    null,
                    Map.of(
                            "isNewRecord", false,
                            "primaryKey", "1",
                            "ifMatch", etag2,
                            "originalValues", origRow1,
                            "values", updatedRow1));
            assertEquals(200, formFresh.statusCode(), formFresh.body());
            String etag3 = formFresh.headers().firstValue("ETag").orElse("");
            assertTrue(HttpEtagSupport.isStrongEtag(etag3), etag3);
            assertEquals(etag3, JsonSupport.MAPPER.readTree(formFresh.body()).path("etag").asText());

            // 2. View-backed form (stock-search-view-form) save with optimisticLock: true
            JsonNode rowAfterForm = JsonSupport.MAPPER.readTree(send(http, "GET", row1Url, null, null).body()).path("row");
            Map<String, Object> freshOrig = JsonSupport.MAPPER.convertValue(rowAfterForm, new TypeReference<>() {});
            Map<String, Object> viewSaveVals = new LinkedHashMap<>(freshOrig);
            viewSaveVals.put("stock", rowAfterForm.path("stock").asInt() + 10);

            HttpResponse<String> viewStale = send(http, "POST",
                    base + "/datasheets/default/api/v1/forms/stock-search-view-form/records/save",
                    null,
                    Map.of(
                            "isNewRecord", false,
                            "primaryKey", "1",
                            "optimisticLock", true,
                            "viewParams", Map.of("min_stock", "0"),
                            "originalValues", origRow1,
                            "values", viewSaveVals));
            assertEquals(412, viewStale.statusCode(), viewStale.body());
            JsonNode viewStaleJson = JsonSupport.MAPPER.readTree(viewStale.body());
            assertFalse(viewStaleJson.path("conflicts").isEmpty(), "Expected conflicts list: " + viewStale.body());

            HttpResponse<String> viewFresh = send(http, "POST",
                    base + "/datasheets/default/api/v1/forms/stock-search-view-form/records/save",
                    null,
                    Map.of(
                            "isNewRecord", false,
                            "primaryKey", "1",
                            "optimisticLock", true,
                            "viewParams", Map.of("min_stock", "0"),
                            "originalValues", freshOrig,
                            "values", viewSaveVals));
            assertEquals(200, viewFresh.statusCode(), viewFresh.body());

            // 3. MCP Streamable HTTP OCC (list_rows, get_row, update_row, delete_row)
            String mcpUrl = base + "/mcp";
            HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-03-26",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "occ-mcp-test", "version", "1.0"))));
            assertEquals(200, initRes.statusCode());
            String sessionId = initRes.headers().firstValue("Mcp-Session-Id").orElseThrow();
            assertEquals(202, postMcp(http, mcpUrl, sessionId, Map.of(
                    "jsonrpc", "2.0",
                    "method", "notifications/initialized")).statusCode());

            JsonNode mcpList = callTool(http, mcpUrl, sessionId, 2, "list_rows", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory"));
            assertFalse(mcpList.path("isError").asBoolean());
            assertEquals(
                    mcpList.path("structuredContent").path("rows").size(),
                    mcpList.path("structuredContent").path("rowEtags").size());

            JsonNode mcpGet = callTool(http, mcpUrl, sessionId, 3, "get_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1"));
            assertFalse(mcpGet.path("isError").asBoolean());
            String mcpEtag1 = mcpGet.path("structuredContent").path("etag").asText();
            assertTrue(HttpEtagSupport.isStrongEtag(mcpEtag1), mcpEtag1);

            JsonNode mcpStaleUpdate = callTool(http, mcpUrl, sessionId, 4, "update_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1",
                    "ifMatch", etag1,
                    "updates", Map.of("stock", 333)));
            assertTrue(mcpStaleUpdate.path("isError").asBoolean(), mcpStaleUpdate.toString());
            assertTrue(mcpStaleUpdate.toString().contains("PRECONDITION_FAILED"), mcpStaleUpdate.toString());

            JsonNode mcpStaleExpected = callTool(http, mcpUrl, sessionId, 5, "update_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1",
                    "expectedValues", Map.of("stock", 999999),
                    "updates", Map.of("stock", 444)));
            assertTrue(mcpStaleExpected.path("isError").asBoolean(), mcpStaleExpected.toString());
            assertTrue(mcpStaleExpected.toString().contains("PRECONDITION_FAILED"), mcpStaleExpected.toString());

            JsonNode mcpFreshUpdate = callTool(http, mcpUrl, sessionId, 6, "update_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1",
                    "ifMatch", mcpEtag1,
                    "updates", Map.of("stock", 123)));
            assertFalse(mcpFreshUpdate.path("isError").asBoolean(), mcpFreshUpdate.toString());
            String mcpEtag2 = mcpFreshUpdate.path("structuredContent").path("etag").asText();
            assertNotEquals(mcpEtag1, mcpEtag2);

            JsonNode mcpStaleDelete = callTool(http, mcpUrl, sessionId, 7, "delete_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1",
                    "ifMatch", mcpEtag1));
            assertTrue(mcpStaleDelete.path("isError").asBoolean(), mcpStaleDelete.toString());
            assertTrue(mcpStaleDelete.toString().contains("PRECONDITION_FAILED"), mcpStaleDelete.toString());
        }
    }

    @Test
    void rowEditingRegistryWebSocketDisconnectDeleteAndIamRbac(@TempDir Path tempDir) throws Exception {
        // Part A: WS editing broadcast, HTTP snapshot, disconnect cleanup, and row DELETE cleanup
        CellConfig openCfg = new CellConfig("occ-edit-open", "127.0.0.1", 0, tempDir.resolve("open"), true, null);
        try (CellEngineServer server = new CellEngineServer(openCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsBase = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/ws/grid";

            BlockingQueue<JsonNode> ws2Events = new LinkedBlockingQueue<>();
            WebSocket ws1 = null;
            WebSocket ws2 = null;
            try {
                ws1 = openWs(http, wsBase + "?clientId=c1", new LinkedBlockingQueue<>());
                ws2 = openWs(http, wsBase + "?clientId=c2", ws2Events);
                ws2.sendText("{\"type\":\"subscribe\",\"datasourceId\":\"inventory\",\"tableName\":\"Inventory\"}", true)
                        .get(5, TimeUnit.SECONDS);

                ws1.sendText("{\"type\":\"editing\",\"datasourceId\":\"inventory\",\"tableName\":\"Inventory\",\"rowKeys\":[\"1\"],\"surface\":\"grid\"}", true)
                        .get(5, TimeUnit.SECONDS);

                JsonNode editEvt = pollRowEditingEvent(ws2Events, 5);
                assertNotNull(editEvt, "Expected ROW_EDITING broadcast to ws2");
                assertEquals("c1", editEvt.path("row").path("editingRows").path("1").get(0).path("clientId").asText());

                JsonNode snap = JsonSupport.MAPPER.readTree(
                        send(http, "GET", base + "/datasheets/default/stream/editing?datasourceId=inventory&tableName=Inventory", null, null).body());
                assertEquals("c1", snap.path("editingRows").path("1").get(0).path("clientId").asText());

                // Disconnecting ws1 must clear its editing state and broadcast empty editingRows
                ws1.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(5, TimeUnit.SECONDS);
                JsonNode clearEvt = pollRowEditingEvent(ws2Events, 5);
                assertNotNull(clearEvt, "Expected ROW_EDITING clear event on ws1 disconnect");
                assertTrue(clearEvt.path("row").path("editingRows").isEmpty(), clearEvt.toString());

                // Deleting a row clears active editing entry for that row
                HttpResponse<String> ins = send(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows",
                        null, Map.of(
                                "sku", "SKU-EDIT-DEL", "name", "Edit Del", "category", "Hardware",
                                "price", 40.0, "stock", 3, "status", "Active"));
                assertEquals(201, ins.statusCode(), ins.body());
                String delPk = JsonSupport.MAPPER.readTree(ins.body()).path("row").path("id").asText();

                HttpResponse<String> claim = send(http, "POST", base + "/datasheets/default/stream/editing", null, Map.of(
                        "clientId", "http-editor",
                        "datasourceId", "inventory",
                        "tableName", "Inventory",
                        "rowKeys", List.of(delPk),
                        "surface", "form"));
                assertEquals(200, claim.statusCode(), claim.body());
                JsonNode claimedEvt = pollRowEditingEvent(ws2Events, 5);
                assertNotNull(claimedEvt);
                assertTrue(claimedEvt.path("row").path("editingRows").has(delPk), claimedEvt.toString());

                assertEquals(200, send(http, "DELETE",
                        base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/" + delPk, null, null).statusCode());

                JsonNode afterDelEvt = pollRowEditingEvent(ws2Events, 5);
                assertNotNull(afterDelEvt, "Expected ROW_EDITING clear event on row DELETE");
                assertFalse(afterDelEvt.path("row").path("editingRows").has(delPk), afterDelEvt.toString());
            } finally {
                if (ws1 != null) { try { ws1.abort(); } catch (Exception ignored) {} }
                if (ws2 != null) { try { ws2.abort(); } catch (Exception ignored) {} }
            }
        }

        // Part B: IAM RBAC checks for editing snapshot, editing claim, and WS ROW_EDITING filtering
        CellConfig iamCfg = new CellConfig("occ-edit-iam", "127.0.0.1", 0, tempDir.resolve("iam"), true, null)
                .withAuth(true, SHARED_SECRET, null, null, ISSUER, AUDIENCE);
        long now = Instant.now().getEpochSecond();
        String adminToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "admin", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("admin")));
        String readerToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "reader", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("inv-reader")));
        String outsiderToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "outsider", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("none")));

        try (CellEngineServer server = new CellEngineServer(iamCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String wsBase = "ws://127.0.0.1:" + server.getActualPort() + "/datasheets/default/ws/grid";

            assertEquals(201, send(http, "POST", base + "/api/v1/iam/policies",
                    Map.of("Authorization", "Bearer " + adminToken),
                    Map.of(
                            "principal", "role:inv-reader",
                            "targetType", "TABLE",
                            "targetPattern", "inventory:Inventory",
                            "actions", List.of("read"),
                            "effect", "ALLOW")).statusCode());

            // Reader cannot claim editing (needs update)
            HttpResponse<String> readerClaim = send(http, "POST", base + "/datasheets/default/stream/editing",
                    Map.of("Authorization", "Bearer " + readerToken),
                    Map.of(
                            "clientId", "r1",
                            "datasourceId", "inventory",
                            "tableName", "Inventory",
                            "rowKeys", List.of("1"),
                            "surface", "grid"));
            assertEquals(403, readerClaim.statusCode(), readerClaim.body());

            // Reader can read editing snapshot
            assertEquals(200, send(http, "GET",
                    base + "/datasheets/default/stream/editing?datasourceId=inventory&tableName=Inventory",
                    Map.of("Authorization", "Bearer " + readerToken), null).statusCode());

            // Outsider without read permission gets 403 on GET /api/v1/stream/editing
            assertEquals(403, send(http, "GET",
                    base + "/datasheets/default/stream/editing?datasourceId=inventory&tableName=Inventory",
                    Map.of("Authorization", "Bearer " + outsiderToken), null).statusCode());

            // Outsider WS does not receive ROW_EDITING for inventory/Inventory
            BlockingQueue<JsonNode> outsiderEvents = new LinkedBlockingQueue<>();
            BlockingQueue<JsonNode> readerEvents = new LinkedBlockingQueue<>();
            WebSocket outsiderWs = null;
            WebSocket readerWs = null;
            try {
                outsiderWs = openWs(http, wsBase + "?clientId=out&token=" + outsiderToken, outsiderEvents);
                readerWs = openWs(http, wsBase + "?clientId=rdr&token=" + readerToken, readerEvents);
                assertEquals(200, send(http, "POST", base + "/datasheets/default/stream/editing",
                        Map.of("Authorization", "Bearer " + adminToken),
                        Map.of(
                                "clientId", "adm1",
                                "datasourceId", "inventory",
                                "tableName", "Inventory",
                                "rowKeys", List.of("1"),
                                "surface", "grid")).statusCode());

                assertNotNull(pollRowEditingEvent(readerEvents, 5),
                        "Reader should receive ROW_EDITING for Inventory");
                JsonNode leaked = pollRowEditingEvent(outsiderEvents, 1);
                assertNull(leaked, "Outsider must not receive ROW_EDITING for Inventory");
            } finally {
                if (outsiderWs != null) { try { outsiderWs.abort(); } catch (Exception ignored) {} }
                if (readerWs != null) { try { readerWs.abort(); } catch (Exception ignored) {} }
            }
        }
    }

    @Test
    void multiSessionPlaywrightGridAndStandaloneAppConflictResolution(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("occ-pw-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext ctx1 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
             BrowserContext ctx2 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            Page p1 = ctx1.newPage();
            Page p2 = ctx2.newPage();
            List<String> errors = new ArrayList<>();
            attachErrorCollector(p1, "p1", errors);
            attachErrorCollector(p2, "p2", errors);

            // --- Part 1: Grid UI ---
            p1.navigate(base + "/");
            p2.navigate(base + "/");
            assertThat(p1.locator("#stream-status-pill")).containsText(Pattern.compile("Live: (WS|SSE)"));
            assertThat(p2.locator("#stream-status-pill")).containsText(Pattern.compile("Live: (WS|SSE)"));

            p1.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            p2.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            assertThat(p1.locator("tr[data-pk-key=\"1\"]")).isVisible();
            assertThat(p2.locator("tr[data-pk-key=\"1\"]")).isVisible();

            // Page 1 edits row 1 (uncommitted) -> Page 2 sees coarse row-level editing indicator (no cell cursor overlays)
            Locator p1Row1Stock = p1.locator("tr[data-pk-key=\"1\"] input[data-col-name=\"stock\"]");
            p1Row1Stock.fill("111");
            assertThat(p2.locator("tr[data-pk-key=\"1\"]")).hasClass(Pattern.compile(".*row-remote-editing.*"));
            assertThat(p2.locator("tr[data-pk-key=\"1\"] .row-editing-dot")).isVisible();
            assertThat(p2.locator("#grid-editing-pill")).isVisible();
            assertThat(p2.locator("#grid-editing-pill")).containsText("1 row");

            // Page 2 edits & commits row 1 -> Page 1 sees stale row highlight + banner
            Locator p2Row1Stock = p2.locator("tr[data-pk-key=\"1\"] input[data-col-name=\"stock\"]");
            p2Row1Stock.fill("222");
            p2.locator("#commit-btn").click();
            assertThat(p2.locator("#banner")).containsText("Committed");
            assertThat(p1.locator("tr[data-pk-key=\"1\"]")).hasClass(Pattern.compile(".*row-stale.*"));
            assertThat(p1.locator("#banner")).containsText("updated remotely");

            // Page 1 commits -> #row-conflict-modal opens -> Overwrite succeeds & clears Page 2's pill
            p1.locator("#commit-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isVisible();
            p1.locator("#conflict-overwrite-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isHidden();
            assertThat(p1.locator("#banner")).containsText("Committed");
            assertThat(p2.locator("#grid-editing-pill")).hasClass(Pattern.compile(".*hidden.*"));
            assertThat(p2.locator("tr[data-pk-key=\"1\"] input[data-col-name=\"stock\"]")).hasValue("111");

            // Conflict flow on row 2 -> Reload Server Values reverts cell & clears dirty state
            p1.locator("tr[data-pk-key=\"2\"] input[data-col-name=\"stock\"]").fill("301");
            assertThat(p2.locator("tr[data-pk-key=\"2\"]")).hasClass(Pattern.compile(".*row-remote-editing.*"));
            p2.locator("tr[data-pk-key=\"2\"] input[data-col-name=\"stock\"]").fill("302");
            p2.locator("#commit-btn").click();
            assertThat(p1.locator("tr[data-pk-key=\"2\"]")).hasClass(Pattern.compile(".*row-stale.*"));
            p1.locator("#commit-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isVisible();
            p1.locator("#conflict-reload-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isHidden();
            assertThat(p1.locator("tr[data-pk-key=\"2\"] input[data-col-name=\"stock\"]")).hasValue("302");
            assertThat(p1.locator("#commit-btn")).isDisabled();

            // --- Part 2: Standalone Application Player (/apps/operations-portal) ---
            String appFormUrl = base + "/datasheets/default/apps/operations-portal/forms/inventory-manager-cb";
            p1.navigate(appFormUrl);
            p2.navigate(appFormUrl);
            Locator p1NameInput = p1.locator(".form-widget-wrap[data-field-name=\"name\"] input");
            Locator p2SkuInput = p2.locator(".form-widget-wrap[data-field-name=\"sku\"] input");
            assertThat(p1NameInput).isVisible();
            assertThat(p2SkuInput).isVisible();

            // Wait briefly for app runner WebSocket connections to open
            p1.waitForTimeout(400);
            p2.waitForTimeout(400);

            String originalName = p1NameInput.inputValue();
            String originalSku = p2SkuInput.inputValue();
            String p1NewName = originalName + " (P1 Draft)";
            String p2NewSku = originalSku + "-P2";
            p1NameInput.fill(p1NewName);
            p1NameInput.dispatchEvent("input");

            // Page 2 sees coarse remote editing pill for record 1
            assertThat(p2.locator("#form-remote-editing-pill")).isVisible();
            assertThat(p2.locator("#form-remote-editing-pill")).containsText("Editing:");

            // Page 2 edits a different field (sku) and saves -> leaves name unchanged, Page 1 sees stale pill
            p2SkuInput.fill(p2NewSku);
            p2SkuInput.dispatchEvent("input");
            p2.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                    new Page.GetByRoleOptions().setName("Save Record")).click();
            assertThat(p2.locator("#form-runtime-status")).containsText("Record saved.");
            assertThat(p1.locator("#form-stale-pill")).isVisible();

            // Page 1 clicks Save Record -> conflict modal opens -> Reload Server Values resolves cleanly
            p1.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                    new Page.GetByRoleOptions().setName("Save Record")).click();
            assertThat(p1.locator("#row-conflict-modal")).isVisible();
            p1.locator("#conflict-reload-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isHidden();
            assertThat(p1.locator(".form-widget-wrap[data-field-name=\"name\"] input")).hasValue(originalName);
            assertThat(p1.locator(".form-widget-wrap[data-field-name=\"sku\"] input")).hasValue(p2NewSku);

            assertTrue(errors.isEmpty(), "Unexpected browser errors: " + errors);
        }
    }

    private static void attachErrorCollector(Page page, String tag, List<String> errors) {
        page.onPageError(err -> errors.add(tag + " pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                String text = msg.text();
                if (!text.contains("412") && !text.contains("Precondition Failed")) {
                    errors.add(tag + " console.error: " + text);
                }
            }
        });
    }

    private static WebSocket openWs(HttpClient http, String url, BlockingQueue<JsonNode> incoming) throws Exception {
        BlockingQueue<String> connected = new LinkedBlockingQueue<>();
        WebSocket ws = http.newWebSocketBuilder()
                .buildAsync(URI.create(url), new WebSocket.Listener() {
                    private final StringBuilder buf = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buf.append(data);
                        if (last) {
                            String text = buf.toString();
                            buf.setLength(0);
                            try {
                                JsonNode node = JsonSupport.MAPPER.readTree(text);
                                if ("CONNECTED".equalsIgnoreCase(node.path("eventType").asText())) {
                                    connected.add(text);
                                } else {
                                    incoming.add(node);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        webSocket.request(1);
                        return null;
                    }
                })
                .get(5, TimeUnit.SECONDS);
        assertNotNull(connected.poll(5, TimeUnit.SECONDS), "Expected WS CONNECTED frame for " + url);
        return ws;
    }

    private static JsonNode pollRowEditingEvent(BlockingQueue<JsonNode> queue, long timeoutSec)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
        while (System.nanoTime() < deadline) {
            long remMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
            JsonNode evt = queue.poll(remMs, TimeUnit.MILLISECONDS);
            if (evt == null) {
                return null;
            }
            if ("ROW_EDITING".equalsIgnoreCase(evt.path("eventType").asText())) {
                return evt;
            }
        }
        return null;
    }

    private static HttpResponse<String> send(
            HttpClient http, String method, String url, Map<String, String> headers, Object jsonBody) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url));
        if (headers != null) {
            headers.forEach(req::header);
        }
        if (jsonBody != null) {
            req.header("Content-Type", "application/json");
            req.method(method, HttpRequest.BodyPublishers.ofString(
                    JsonSupport.MAPPER.writeValueAsString(jsonBody), StandardCharsets.UTF_8));
        } else {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callTool(
            HttpClient http, String mcpUrl, String sessionId, int id, String toolName, Map<String, Object> args)
            throws Exception {
        HttpResponse<String> resp = postMcp(http, mcpUrl, sessionId, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", "tools/call",
                "params", Map.of("name", toolName, "arguments", args)));
        assertEquals(200, resp.statusCode(), "Unexpected MCP HTTP status: " + resp.body());
        JsonNode res = JsonSupport.MAPPER.readTree(resp.body());
        assertFalse(res.has("error"), "Unexpected JSON-RPC error: " + res);
        return res.path("result");
    }

    private static HttpResponse<String> postMcp(
            HttpClient http, String mcpUrl, String sessionId, Map<String, Object> payload) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(mcpUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (sessionId != null) {
            req.header("Mcp-Session-Id", sessionId);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }
}
