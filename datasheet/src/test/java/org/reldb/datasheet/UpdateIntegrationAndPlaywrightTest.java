package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.mcp.McpServerService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class UpdateIntegrationAndPlaywrightTest {

    private static final String SHARED_SECRET = "update-test-jwt-secret-key-at-least-32-bytes-long";
    private static final String ISSUER = "https://idp.update.local";
    private static final String AUDIENCE = "datasheet-cells";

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

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> send(
            String baseUrl, String method, String path, Object body, String token, Map<String, String> extraHeaders)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .header("Accept", "application/json");
        if (token != null && !token.isBlank()) {
            b.header("Authorization", "Bearer " + token);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(b::header);
        }
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json");
            String json = body instanceof String s ? s : JsonSupport.MAPPER.writeValueAsString(body);
            b.method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String baseUrl, String path) throws Exception {
        return send(baseUrl, "GET", path, null, null, null);
    }

    private HttpResponse<String> post(String baseUrl, String path, Object body) throws Exception {
        return send(baseUrl, "POST", path, body, null, null);
    }

    private JsonNode json(HttpResponse<String> res) throws Exception {
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private JsonNode rpc(SiteEngineServer server, String method, Map<String, Object> params) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", 1);
        req.put("method", method);
        req.put("params", params == null ? Map.of() : params);
        McpServerService.DispatchResult dr = server.getMcpService().handleJsonRpc(JsonSupport.MAPPER.writeValueAsString(req));
        return JsonSupport.MAPPER.readTree(dr.responseJson());
    }

    private void createInventorySqlView(String base, String id, String sql, List<Map<String, Object>> parameters)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("kind", "SQL_QUERY");
        body.put("sourceDatasourceId", "inventory");
        body.put("sql", sql);
        body.put("materialized", false);
        body.put("readOnly", true);
        if (parameters != null && !parameters.isEmpty()) {
            body.put("parameters", parameters);
        }
        HttpResponse<String> res = post(base, "/datasheets/default/api/v1/views", body);
        assertEquals(201, res.statusCode(), "Failed to create view " + id + ": " + res.body());
    }

    @Test
    void seededDemoUpdatesTranslateRemovedInsertMergeDeleteCompositePkAndDryRun(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("upd-demo", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();

            // 1. Seeded demo updates exist in /datasheets/default/api/v1/info and /updates and were NOT auto-executed
            JsonNode info = json(get(base, "/datasheets/default/api/v1/info"));
            List<String> seededIds = new ArrayList<>();
            info.path("updates").forEach(u -> seededIds.add(u.path("id").asText()));
            assertTrue(seededIds.contains("log-low-stock-work-notes"), "seeded=" + seededIds);
            assertTrue(seededIds.contains("sync-inventory-from-search"), "seeded=" + seededIds);
            assertTrue(seededIds.contains("delete-orders-from-pipeline"), "seeded=" + seededIds);
            for (JsonNode u : info.path("updates")) {
                assertTrue(u.path("lastExecutedAt").isMissingNode() || u.path("lastExecutedAt").isNull(),
                        "Demo update should not auto-execute: " + u);
                assertTrue(u.path("sql").isMissingNode(), "Update must not embed SQL: " + u);
                assertTrue(u.path("definitionMode").isMissingNode(), "Update must not carry definitionMode: " + u);
            }

            // 2. Removed translation endpoint returns 404
            HttpResponse<String> trRes = post(base, "/datasheets/default/api/v1/updates/translate", Map.of(
                    "sourceMode", "SQL",
                    "targetMode", "QBE"));
            assertEquals(404, trRes.statusCode(), trRes.body());

            // 3. Dry-run preview of log-low-stock-work-notes leaves WorkNotes untouched (2 seed rows)
            JsonNode notesBefore = json(get(base, "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows"));
            assertEquals(2, notesBefore.path("rows").size());

            HttpResponse<String> dryRes = post(base, "/datasheets/default/api/v1/updates/log-low-stock-work-notes/preview", Map.of());
            assertEquals(200, dryRes.statusCode(), dryRes.body());
            JsonNode dryJson = json(dryRes);
            assertTrue(dryJson.path("dryRun").asBoolean());
            assertEquals("views", dryJson.path("sourceDatasourceId").asText());
            assertEquals("low-stock-alerts", dryJson.path("sourceTableName").asText());
            assertEquals(4, dryJson.path("insertedCount").asInt(), dryRes.body());
            assertTrue(dryJson.path("sampleOutcomes").isArray() && dryJson.path("sampleOutcomes").size() == 4, dryRes.body());
            for (JsonNode outcome : dryJson.path("sampleOutcomes")) {
                assertTrue(outcome.path("existingValues").isMissingNode(),
                        "INSERT dry-run should omit existingValues: " + outcome);
            }
            assertEquals(2, json(get(base, "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows")).path("rows").size());

            // 4. Live execute INSERT View -> Programmatic WorkNotes
            HttpResponse<String> insRes = post(base, "/datasheets/default/api/v1/updates/log-low-stock-work-notes/execute", Map.of());
            assertEquals(200, insRes.statusCode(), insRes.body());
            assertEquals(4, json(insRes).path("insertedCount").asInt(), insRes.body());
            assertEquals(6, json(get(base, "/datasheets/default/api/v1/programmatic/work-notes/tables/WorkNotes/rows")).path("rows").size());

            // 5. Seeded parameterized View-backed MERGE (sync-inventory-from-search) with query param
            HttpResponse<String> syncPreview = post(base,
                    "/datasheets/default/api/v1/updates/sync-inventory-from-search/preview?param.min_stock=100", Map.of());
            assertEquals(200, syncPreview.statusCode(), syncPreview.body());
            JsonNode syncPreviewJson = json(syncPreview);
            assertEquals(2, syncPreviewJson.path("updatedCount").asInt(), syncPreview.body());
            assertEquals("Active", syncPreviewJson.path("sampleOutcomes").get(0).path("existingValues").path("status").asText(), syncPreview.body());
            assertEquals("Active", syncPreviewJson.path("sampleOutcomes").get(0).path("mappedValues").path("status").asText(), syncPreview.body());
            assertEquals("Review", syncPreviewJson.path("sampleOutcomes").get(1).path("existingValues").path("status").asText(), syncPreview.body());
            assertEquals("Active", syncPreviewJson.path("sampleOutcomes").get(1).path("mappedValues").path("status").asText(), syncPreview.body());

            // 6. Seeded Graph View-backed DELETE preview leaves Orders untouched
            HttpResponse<String> delOrdersPreview = post(base, "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/preview", Map.of());
            assertEquals(200, delOrdersPreview.statusCode(), delOrdersPreview.body());
            assertEquals(4, json(delOrdersPreview).path("deletedCount").asInt(), delOrdersPreview.body());
            assertEquals(4L, server.getDataService().executeQuery("inventory", "SELECT COUNT(*) AS cnt FROM Orders").getValue(0, "cnt").asLong());

            // 7. Self-referential MERGE via parameterized View updates matching Inventory rows without deadlock
            createInventorySqlView(base, "restock-view",
                    "SELECT id, stock + :add_qty AS stock FROM Inventory WHERE stock <= :max_stock",
                    List.of(
                            Map.of("name", "max_stock", "type", "INTEGER", "required", true),
                            Map.of("name", "add_qty", "type", "INTEGER", "required", true)));
            HttpResponse<String> createRestock = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "restock-low-inventory",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "restock-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory"));
            assertEquals(201, createRestock.statusCode(), createRestock.body());
            assertEquals(2, json(createRestock).path("parameters").size(), createRestock.body());

            HttpResponse<String> mergePreview = post(base, "/datasheets/default/api/v1/updates/restock-low-inventory/preview",
                    Map.of("paramValues", Map.of("max_stock", 50, "add_qty", 10)));
            assertEquals(200, mergePreview.statusCode(), mergePreview.body());
            JsonNode mergePreviewJson = json(mergePreview);
            assertEquals(2, mergePreviewJson.path("updatedCount").asInt(), mergePreview.body());
            assertEquals(48, mergePreviewJson.path("sampleOutcomes").get(0).path("existingValues").path("stock").asInt(), mergePreview.body());
            assertEquals(58, mergePreviewJson.path("sampleOutcomes").get(0).path("mappedValues").path("stock").asInt(), mergePreview.body());
            assertEquals(15, mergePreviewJson.path("sampleOutcomes").get(1).path("existingValues").path("stock").asInt(), mergePreview.body());
            assertEquals(25, mergePreviewJson.path("sampleOutcomes").get(1).path("mappedValues").path("stock").asInt(), mergePreview.body());

            HttpResponse<String> mergeExec = post(base, "/datasheets/default/api/v1/updates/restock-low-inventory/execute",
                    Map.of("paramValues", Map.of("max_stock", 50, "add_qty", 10)));
            assertEquals(200, mergeExec.statusCode(), mergeExec.body());
            assertEquals(2, json(mergeExec).path("updatedCount").asInt(), mergeExec.body());
            assertEquals(58L, server.getDataService().executeQuery("inventory", "SELECT stock FROM Inventory WHERE id = 2").getValue(0, "stock").asLong());
            assertEquals(25L, server.getDataService().executeQuery("inventory", "SELECT stock FROM Inventory WHERE id = 3").getValue(0, "stock").asLong());

            // 8. MERGE with composite PK on StockLevels (update existing + insert new)
            createInventorySqlView(base, "stock-levels-upsert-view",
                    "SELECT 1 AS location_id, 1 AS inventory_id, 99 AS quantity, 25 AS reorder_point, 'A1-99' AS bin_code "
                            + "UNION ALL SELECT 1, 4, 42, 10, 'Z9-01'",
                    null);
            HttpResponse<String> createComp = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "upsert-stock-levels",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "stock-levels-upsert-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "StockLevels"));
            assertEquals(201, createComp.statusCode(), createComp.body());
            HttpResponse<String> previewComp = post(base, "/datasheets/default/api/v1/updates/upsert-stock-levels/preview", Map.of());
            assertEquals(200, previewComp.statusCode(), previewComp.body());
            JsonNode compPreviewJson = json(previewComp);
            assertEquals(1, compPreviewJson.path("updatedCount").asInt(), previewComp.body());
            assertEquals(1, compPreviewJson.path("insertedCount").asInt(), previewComp.body());
            for (JsonNode o : compPreviewJson.path("sampleOutcomes")) {
                if ("UPDATE".equals(o.path("action").asText())) {
                    assertEquals(80, o.path("existingValues").path("quantity").asInt(), o.toString());
                    assertEquals(25, o.path("existingValues").path("reorder_point").asInt(), o.toString());
                    assertEquals("A1-04", o.path("existingValues").path("bin_code").asText(), o.toString());
                    assertEquals(99, o.path("mappedValues").path("quantity").asInt(), o.toString());
                } else if ("INSERT".equals(o.path("action").asText())) {
                    assertTrue(o.path("existingValues").isMissingNode(),
                            "MERGE INSERT outcome should omit existingValues: " + o);
                }
            }
            HttpResponse<String> execComp = post(base, "/datasheets/default/api/v1/updates/upsert-stock-levels/execute", Map.of());
            assertEquals(200, execComp.statusCode(), execComp.body());
            JsonNode compJson = json(execComp);
            assertEquals(1, compJson.path("updatedCount").asInt(), execComp.body());
            assertEquals(1, compJson.path("insertedCount").asInt(), execComp.body());
            assertEquals(99L, server.getDataService()
                    .executeQuery("inventory", "SELECT quantity FROM StockLevels WHERE location_id = 1 AND inventory_id = 1")
                    .getValue(0, "quantity").asLong());
            assertEquals(42L, server.getDataService()
                    .executeQuery("inventory", "SELECT quantity FROM StockLevels WHERE location_id = 1 AND inventory_id = 4")
                    .getValue(0, "quantity").asLong());

            // 9. DELETE with composite PK, duplicate dedup warning, and unmatched count
            createInventorySqlView(base, "stock-levels-del-view",
                    "SELECT 1 AS location_id, 4 AS inventory_id "
                            + "UNION ALL SELECT 1, 4 "
                            + "UNION ALL SELECT 99, 99",
                    null);
            HttpResponse<String> createDelComp = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "delete-stock-levels",
                    "operation", "DELETE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "stock-levels-del-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "StockLevels"));
            assertEquals(201, createDelComp.statusCode(), createDelComp.body());
            HttpResponse<String> execDelComp = post(base, "/datasheets/default/api/v1/updates/delete-stock-levels/execute", Map.of());
            assertEquals(200, execDelComp.statusCode(), execDelComp.body());
            JsonNode delCompJson = json(execDelComp);
            assertEquals(1, delCompJson.path("deletedCount").asInt(), execDelComp.body());
            assertEquals(1, delCompJson.path("unmatchedCount").asInt(), execDelComp.body());
            assertEquals(1, delCompJson.path("unchangedCount").asInt(), execDelComp.body());
            assertTrue(delCompJson.path("warnings").toString().toLowerCase().contains("deduplicated"), execDelComp.body());

            // 10. Parameterized single-column DELETE on Orders
            createInventorySqlView(base, "orders-by-status-view",
                    "SELECT id FROM Orders WHERE status = :order_status",
                    List.of(Map.of("name", "order_status", "type", "STRING", "required", true, "defaultValue", "CLOSED")));
            HttpResponse<String> createDelOrders = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "purge-orders-by-status",
                    "operation", "DELETE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "orders-by-status-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Orders"));
            assertEquals(201, createDelOrders.statusCode(), createDelOrders.body());
            HttpResponse<String> delOrders = post(base, "/datasheets/default/api/v1/updates/purge-orders-by-status/execute",
                    Map.of("paramValues", Map.of("order_status", "CLOSED")));
            assertEquals(200, delOrders.statusCode(), delOrders.body());
            assertEquals(1, json(delOrders).path("deletedCount").asInt(), delOrders.body());
            assertEquals(3L, server.getDataService().executeQuery("inventory", "SELECT COUNT(*) AS cnt FROM Orders").getValue(0, "cnt").asLong());

            // 11. Column mappings + keyColumns on MERGE into Programmatic WorkNotes
            createInventorySqlView(base, "mapped-work-notes-view",
                    "SELECT 1 AS note_key, 'Updated via mapping' AS note_title, 'ops' AS note_owner",
                    null);
            HttpResponse<String> createMap = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "merge-work-notes-mapped",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "mapped-work-notes-view",
                    "columnMappings", Map.of("note_key", "id", "note_title", "title", "note_owner", "owner"),
                    "keyColumns", List.of("note_key"),
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, createMap.statusCode(), createMap.body());
            HttpResponse<String> execMap = post(base, "/datasheets/default/api/v1/updates/merge-work-notes-mapped/execute", Map.of());
            assertEquals(200, execMap.statusCode(), execMap.body());
            assertEquals(1, json(execMap).path("updatedCount").asInt(), execMap.body());

            // 12. Single-column auto-match DELETE even when source column name differs from PK
            createInventorySqlView(base, "single-note-id-view",
                    "SELECT 1 AS target_note_id",
                    null);
            HttpResponse<String> autoDel = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "auto-match-delete",
                    "operation", "DELETE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "single-note-id-view",
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, autoDel.statusCode(), autoDel.body());
            HttpResponse<String> execAutoDel = post(base, "/datasheets/default/api/v1/updates/auto-match-delete/execute", Map.of());
            assertEquals(200, execAutoDel.statusCode(), execAutoDel.body());
            assertEquals(1, json(execAutoDel).path("deletedCount").asInt(), execAutoDel.body());
        }
    }

    @Test
    void directTableUpdatesCsvAndMaterializedViewTargetsParamsAndChainedInheritance(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("upd-targets", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();

            // Mount a writable CSV file with primary key column 'id'
            Path csvFile = tempDir.resolve("staging.csv");
            Files.writeString(csvFile, "id,sku,qty\n1,SKU-A,10\n2,SKU-B,20\n", StandardCharsets.UTF_8);
            HttpResponse<String> mountCsv = post(base, "/datasheets/default/api/v1/files", Map.of(
                    "id", "staging",
                    "filePath", csvFile.toString(),
                    "format", "CSV",
                    "primaryKeyColumn", "id",
                    "readOnly", false));
            assertEquals(201, mountCsv.statusCode(), mountCsv.body());

            // Mount a read-only CSV file
            Path roCsv = tempDir.resolve("readonly.csv");
            Files.writeString(roCsv, "id,name\n1,locked\n", StandardCharsets.UTF_8);
            HttpResponse<String> mountRoCsv = post(base, "/datasheets/default/api/v1/files", Map.of(
                    "id", "ro-file",
                    "filePath", roCsv.toString(),
                    "format", "CSV",
                    "primaryKeyColumn", "id",
                    "readOnly", true));
            assertEquals(201, mountRoCsv.statusCode(), mountRoCsv.body());

            // Create SQL tables for direct table-to-table CSV <-> SQL and parameter coercion tests
            server.getDataService().executeUpdate("inventory", """
                    CREATE TABLE IF NOT EXISTS CsvStagingCopy (
                        id INTEGER PRIMARY KEY,
                        sku TEXT NOT NULL,
                        qty INTEGER NOT NULL
                    )
                    """);
            server.getDataService().executeUpdate("inventory", """
                    CREATE TABLE IF NOT EXISTS CsvDelta (
                        id TEXT PRIMARY KEY,
                        sku TEXT NOT NULL,
                        qty TEXT NOT NULL
                    )
                    """);
            server.getDataService().executeUpdate("inventory",
                    "INSERT INTO CsvDelta (id, sku, qty) VALUES ('2', 'SKU-B', '55'), ('3', 'SKU-C', '77')");
            server.getDataService().executeUpdate("inventory", """
                    CREATE TABLE IF NOT EXISTS AuditLog (
                        id INTEGER PRIMARY KEY,
                        ref_uuid TEXT NOT NULL,
                        label TEXT NOT NULL,
                        amount REAL NOT NULL,
                        flagged INTEGER NOT NULL
                    )
                    """);

            // 1. Direct table-to-table CSV -> SQL INSERT (no View needed)
            HttpResponse<String> csvToSql = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "csv-to-sql-direct",
                    "operation", "INSERT",
                    "sourceDatasourceId", "file:staging",
                    "sourceTableName", "staging",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "CsvStagingCopy"));
            assertEquals(201, csvToSql.statusCode(), csvToSql.body());
            assertEquals(2, json(post(base, "/datasheets/default/api/v1/updates/csv-to-sql-direct/execute", Map.of())).path("insertedCount").asInt());

            // 2. Direct table-to-table SQL -> writable CSV MERGE (no View needed)
            HttpResponse<String> sqlToCsv = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "sql-to-csv-direct",
                    "operation", "MERGE",
                    "sourceDatasourceId", "inventory",
                    "sourceTableName", "CsvDelta",
                    "targetDatasourceId", "file:staging",
                    "targetTableName", "staging"));
            assertEquals(201, sqlToCsv.statusCode(), sqlToCsv.body());
            JsonNode csvUpsertJson = json(post(base, "/datasheets/default/api/v1/updates/sql-to-csv-direct/execute", Map.of()));
            assertEquals(1, csvUpsertJson.path("updatedCount").asInt(), csvUpsertJson.toString());
            assertEquals(1, csvUpsertJson.path("insertedCount").asInt(), csvUpsertJson.toString());

            // 3. Direct table-to-table SQL -> Programmatic WorkNotes with columnMappings
            HttpResponse<String> sqlToProg = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "orders-to-notes-direct",
                    "operation", "INSERT",
                    "sourceDatasourceId", "inventory",
                    "sourceTableName", "Orders",
                    "columnMappings", Map.of("order_number", "title", "status", "priority"),
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, sqlToProg.statusCode(), sqlToProg.body());
            assertEquals(4, json(post(base, "/datasheets/default/api/v1/updates/orders-to-notes-direct/execute", Map.of())).path("insertedCount").asInt());

            // 3b. Any registered datasource works as a source (Programmatic, Git, System, Forms, linked ds://)
            List<Map<String, Object>> diverseSources = List.of(
                    Map.of("sourceDs", "prog:fx-rates", "sourceTable", "ExchangeRates", "srcCol", "pair"),
                    Map.of("sourceDs", "git:ops-policies", "sourceTable", "Source_Files", "srcCol", "path"),
                    Map.of("sourceDs", "site:system", "sourceTable", "Datasources", "srcCol", "id"),
                    Map.of("sourceDs", "forms", "sourceTable", "Forms", "srcCol", "id"),
                    Map.of("sourceDs", "ds:shared-finance", "sourceTable", "CostCenters", "srcCol", "name"));
            for (int i = 0; i < diverseSources.size(); i++) {
                Map<String, Object> spec = diverseSources.get(i);
                HttpResponse<String> pRes = post(base, "/datasheets/default/api/v1/updates/preview", Map.of(
                        "id", "src-kind-" + i,
                        "operation", "INSERT",
                        "sourceDatasourceId", spec.get("sourceDs"),
                        "sourceTableName", spec.get("sourceTable"),
                        "columnMappings", Map.of(spec.get("srcCol"), "title"),
                        "targetDatasourceId", "prog:work-notes",
                        "targetTableName", "WorkNotes"));
                assertEquals(200, pRes.statusCode(), spec + " -> " + pRes.body());
                assertTrue(json(pRes).path("insertedCount").asInt() > 0, spec + " -> " + pRes.body());
            }

            // 4. Materialized editable View target INSERT
            HttpResponse<String> createMatView = post(base, "/datasheets/default/api/v1/views", Map.of(
                    "id", "editable-mat-items",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, stock FROM Inventory",
                    "primaryKeyColumn", "id",
                    "materialized", true,
                    "editable", true,
                    "readOnly", false));
            assertEquals(201, createMatView.statusCode(), createMatView.body());

            createInventorySqlView(base, "new-mat-row",
                    "SELECT 999 AS id, 'SKU-MAT' AS sku, 12 AS stock", null);
            HttpResponse<String> insMatView = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "insert-mat-view",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "new-mat-row",
                    "targetDatasourceId", "views",
                    "targetTableName", "editable-mat-items"));
            assertEquals(201, insMatView.statusCode(), insMatView.body());
            assertEquals(1, json(post(base, "/datasheets/default/api/v1/updates/insert-mat-view/execute", Map.of())).path("insertedCount").asInt());

            // 5. Parameter coercion (STRING, INTEGER, DECIMAL, BOOLEAN, UUID) + missing param 400
            createInventorySqlView(base, "audit-param-view",
                    "SELECT :row_id AS id, :ref_id AS ref_uuid, :label AS label, :amt AS amount, :flag AS flagged",
                    List.of(
                            Map.of("name", "row_id", "type", "INTEGER", "required", true),
                            Map.of("name", "ref_id", "type", "UUID", "required", true),
                            Map.of("name", "label", "type", "STRING", "required", true),
                            Map.of("name", "amt", "type", "DECIMAL", "required", true),
                            Map.of("name", "flag", "type", "BOOLEAN", "required", false, "defaultValue", "true")));
            HttpResponse<String> createParamUpd = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "audit-param-insert",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "audit-param-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "AuditLog"));
            assertEquals(201, createParamUpd.statusCode(), createParamUpd.body());

            HttpResponse<String> missingRes = post(base, "/datasheets/default/api/v1/updates/audit-param-insert/execute", Map.of());
            assertEquals(400, missingRes.statusCode(), missingRes.body());
            JsonNode missingJson = json(missingRes);
            assertEquals("MISSING_UPDATE_PARAMETERS", missingJson.path("code").asText());
            assertTrue(missingJson.path("missingParameters").size() >= 4, missingRes.body());

            String sampleUuid = UUID.randomUUID().toString();
            HttpResponse<String> okParam = post(base, "/datasheets/default/api/v1/updates/audit-param-insert/execute", Map.of(
                    "paramValues", Map.of(
                            "row_id", "7",
                            "ref_id", sampleUuid,
                            "label", "Verified",
                            "amt", "19.95")));
            assertEquals(200, okParam.statusCode(), okParam.body());
            assertEquals(1, json(okParam).path("insertedCount").asInt());
            assertEquals("Verified", server.getDataService().executeQuery("inventory", "SELECT label FROM AuditLog WHERE id = 7").getValue(0, "label").asString());

            // 6. sourceParams pre-bound default + runtime caller override
            HttpResponse<String> boundUpd = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bound-stock-notes",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "inventory-stock-search",
                    "sourceParams", Map.of("min_stock", "200"),
                    "columnMappings", Map.of("sku", "title"),
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, boundUpd.statusCode(), boundUpd.body());
            assertEquals("200", json(boundUpd).path("sourceParams").path("min_stock").asText(), boundUpd.body());
            assertEquals("200", json(boundUpd).path("parameters").get(0).path("defaultValue").asText(), boundUpd.body());
            // Default bound min_stock=200 matches only id=4 (stock 210)
            JsonNode boundDefaultPreview = json(post(base, "/datasheets/default/api/v1/updates/bound-stock-notes/preview", Map.of()));
            assertEquals(1, boundDefaultPreview.path("insertedCount").asInt(), boundDefaultPreview.toString());
            // Caller override min_stock=20 matches 3 rows (120, 48, 210)
            JsonNode boundOverridePreview = json(post(base, "/datasheets/default/api/v1/updates/bound-stock-notes/preview",
                    Map.of("paramValues", Map.of("min_stock", 20))));
            assertEquals(3, boundOverridePreview.path("insertedCount").asInt(), boundOverridePreview.toString());

            // 7. Chained View parameter inheritance (outer-stock-view -> views/inventory-stock-search)
            HttpResponse<String> outerView = post(base, "/datasheets/default/api/v1/views", Map.of(
                    "id", "outer-stock-view",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of("alias", "src", "datasourceId", "views", "tableName", "inventory-stock-search")),
                    "sql", "SELECT sku AS title, 'ops' AS owner, 'LOW' AS priority, 0 AS completed FROM src",
                    "materialized", false,
                    "readOnly", true));
            assertEquals(201, outerView.statusCode(), outerView.body());

            HttpResponse<String> chainedUpd = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "chained-param-update",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "outer-stock-view",
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, chainedUpd.statusCode(), chainedUpd.body());
            assertTrue(json(chainedUpd).path("parameters").toString().contains("min_stock"), chainedUpd.body());
            JsonNode inhPreview = json(post(base, "/datasheets/default/api/v1/updates/chained-param-update/preview",
                    Map.of("paramValues", Map.of("min_stock", 200))));
            assertEquals(1, inhPreview.path("insertedCount").asInt(), inhPreview.toString());

            // 8. Writeability guards
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-ro-prog", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "prog:fx-rates", "targetTableName", "ExchangeRates")).statusCode());
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-ro-file", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "file:ro-file", "targetTableName", "ro-file")).statusCode());
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-ro-view", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "views", "targetTableName", "low-stock-alerts")).statusCode());
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-git-del", "operation", "DELETE",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Orders",
                    "targetDatasourceId", "git:ops-policies", "targetTableName", "Source_Files")).statusCode());

            // SQL VIEW target rejected
            server.getDataService().executeUpdate("inventory", "CREATE VIEW IF NOT EXISTS InvSummary AS SELECT id, sku FROM Inventory");
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-sql-view", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "inventory", "targetTableName", "InvSummary")).statusCode());

            // Read-only SQL datasource rejected
            Path roDb = tempDir.resolve("ro.db");
            try (var conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + roDb);
                 var st = conn.createStatement()) {
                st.execute("CREATE TABLE T (id INTEGER PRIMARY KEY, name TEXT)");
            }
            post(base, "/datasheets/default/api/v1/datasources", Map.of("id", "ro-sql", "jdbcUrl", "jdbc:sqlite:" + roDb, "readOnly", true));
            assertEquals(400, post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "bad-ro-sql", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "ro-sql", "targetTableName", "T")).statusCode());
        }
    }

    @Test
    void hookRejectionRollbackVsContinueOnError(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("upd-tx", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();

            // PriceGuardPlugin rejects >20% price increase on Inventory.price
            // Row 1: id=1 price 45 -> 50 (approved), Row 2: id=2 price 120 -> 500 (rejected!)
            createInventorySqlView(base, "price-batch-view",
                    "SELECT 1 AS id, 50.0 AS price UNION ALL SELECT 2, 500.0", null);
            HttpResponse<String> createAtomic = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "price-batch-atomic",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "price-batch-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory",
                    "continueOnError", false));
            assertEquals(201, createAtomic.statusCode(), createAtomic.body());

            HttpResponse<String> atomicRes = post(base, "/datasheets/default/api/v1/updates/price-batch-atomic/execute", Map.of());
            assertEquals(422, atomicRes.statusCode(), atomicRes.body());
            JsonNode atomicJson = json(atomicRes);
            assertTrue(atomicJson.path("rolledBack").asBoolean(), atomicRes.body());
            assertEquals(1, atomicJson.path("rejectedCount").asInt(), atomicRes.body());
            assertEquals(0, atomicJson.path("updatedCount").asInt(), atomicRes.body());
            // Verify id=1 was rolled back to 45.0!
            assertEquals(45.0, server.getDataService().executeQuery("inventory", "SELECT price FROM Inventory WHERE id = 1").getValue(0, "price").asDouble(), 0.001);

            // Now continueOnError=true -> HTTP 200, id=1 updated to 50.0, id=2 rejected
            HttpResponse<String> contRes = post(base, "/datasheets/default/api/v1/updates/price-batch-atomic/execute",
                    Map.of("continueOnError", true));
            assertEquals(200, contRes.statusCode(), contRes.body());
            JsonNode contJson = json(contRes);
            assertFalse(contJson.path("rolledBack").asBoolean(), contRes.body());
            assertEquals(1, contJson.path("updatedCount").asInt(), contRes.body());
            assertEquals(1, contJson.path("rejectedCount").asInt(), contRes.body());
            assertEquals(50.0, server.getDataService().executeQuery("inventory", "SELECT price FROM Inventory WHERE id = 1").getValue(0, "price").asDouble(), 0.001);
            assertEquals(120.0, server.getDataService().executeQuery("inventory", "SELECT price FROM Inventory WHERE id = 2").getValue(0, "price").asDouble(), 0.001);
        }
    }

    @Test
    void renameRefRewritingEtagClonePersistenceAndMcp(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        SiteConfig cfg = new SiteConfig("upd-mgmt", "127.0.0.1", 0, cellDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();

            // Create Update referencing views/low-stock-alerts -> prog:work-notes/WorkNotes
            HttpResponse<String> created = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "mgmt-upd",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "low-stock-alerts",
                    "columnMappings", Map.of("name", "title", "location_code", "owner"),
                    "targetDatasourceId", "prog:work-notes",
                    "targetTableName", "WorkNotes"));
            assertEquals(201, created.statusCode(), created.body());
            String etag = created.headers().firstValue("ETag").orElse(null);
            assertNotNull(etag);

            // ETag If-Match precondition check
            HttpResponse<String> badEtag = send(base, "PUT", "/datasheets/default/api/v1/updates/mgmt-upd",
                    Map.of("description", "stale"), null, Map.of("If-Match", "\"wrong-etag\""));
            assertEquals(412, badEtag.statusCode(), badEtag.body());
            HttpResponse<String> goodEtag = send(base, "PUT", "/datasheets/default/api/v1/updates/mgmt-upd",
                    Map.of("description", "fresh"), null, Map.of("If-Match", etag));
            assertEquals(200, goodEtag.statusCode(), goodEtag.body());

            // Rename Update -> 410 Gone advisory on old ID
            HttpResponse<String> renUpd = post(base, "/datasheets/default/api/v1/updates/mgmt-upd/rename", Map.of("newId", "mgmt-upd-v2"));
            assertEquals(200, renUpd.statusCode(), renUpd.body());
            HttpResponse<String> goneRes = get(base, "/datasheets/default/api/v1/updates/mgmt-upd");
            assertEquals(410, goneRes.statusCode(), goneRes.body());
            assertEquals("updates/mgmt-upd-v2", json(goneRes).path("newId").asText());

            // Rename referenced View -> updates sourceTableName rewritten
            HttpResponse<String> renView = post(base, "/datasheets/default/api/v1/datasources/rename",
                    Map.of("kind", "VIEW", "oldId", "low-stock-alerts", "newId", "low-stock-v2"));
            assertEquals(200, renView.statusCode(), renView.body());
            assertTrue(json(renView).path("updatedReferences").path("updates").asInt() >= 2, renView.body());
            JsonNode afterViewRen = json(get(base, "/datasheets/default/api/v1/updates/mgmt-upd-v2"));
            assertEquals("views", afterViewRen.path("sourceDatasourceId").asText());
            assertEquals("low-stock-v2", afterViewRen.path("sourceTableName").asText());

            // Rename referenced SQL datasource -> updates targetDatasourceId rewritten
            HttpResponse<String> renSql = post(base, "/datasheets/default/api/v1/datasources/inventory/rename",
                    Map.of("newId", "inv-main"));
            assertEquals(200, renSql.statusCode(), renSql.body());
            assertTrue(json(renSql).path("updatedReferences").path("updates").asInt() >= 2, renSql.body());
            assertEquals("inv-main", json(get(base, "/datasheets/default/api/v1/updates/sync-inventory-from-search")).path("targetDatasourceId").asText());

            // Clone Datasheet preserves updates
            HttpResponse<String> cloneRes = post(base, "/api/v1/datasheets", Map.of(
                    "id", "cloned-ws",
                    "name", "Cloned WS",
                    "cloneFromId", "default"));
            assertEquals(201, cloneRes.statusCode(), cloneRes.body());
            assertTrue(json(cloneRes).path("datasheet").path("updates").size() >= 4, cloneRes.body());

            // MCP tools & resources
            JsonNode listRes = rpc(server, "tools/call", Map.of("name", "list_updates", "arguments", Map.of()));
            assertFalse(listRes.path("result").path("isError").asBoolean(), listRes.toString());
            assertTrue(listRes.toString().contains("mgmt-upd-v2"));

            JsonNode createMcp = rpc(server, "tools/call", Map.of(
                    "name", "create_update",
                    "arguments", Map.of(
                            "id", "mcp-upd",
                            "operation", "INSERT",
                            "sourceDatasourceId", "views",
                            "sourceTableName", "inventory-stock-search",
                            "sourceParams", Map.of("min_stock", "200"),
                            "columnMappings", Map.of("sku", "title"),
                            "targetDatasourceId", "prog:work-notes",
                            "targetTableName", "WorkNotes",
                            "previewOnly", false)));
            assertFalse(createMcp.path("result").path("isError").asBoolean(), createMcp.toString());

            JsonNode execMcp = rpc(server, "tools/call", Map.of(
                    "name", "execute_update",
                    "arguments", Map.of("id", "mcp-upd", "dryRun", true)));
            assertFalse(execMcp.path("result").path("isError").asBoolean(), execMcp.toString());
            assertTrue(execMcp.toString().contains("\"insertedCount\" : 1") || execMcp.toString().contains("\"insertedCount\":1"), execMcp.toString());

            JsonNode updMcp = rpc(server, "tools/call", Map.of(
                    "name", "update_update",
                    "arguments", Map.of("id", "mcp-upd", "newId", "mcp-upd-renamed")));
            assertFalse(updMcp.path("result").path("isError").asBoolean(), updMcp.toString());

            JsonNode listResource = rpc(server, "resources/read", Map.of("uri", "ds://upd-mgmt/datasheets/default/updates"));
            assertTrue(listResource.toString().contains("mcp-upd-renamed"), listResource.toString());
            JsonNode readResource = rpc(server, "resources/read", Map.of("uri", "ds://upd-mgmt/datasheets/default/updates/mcp-upd-renamed"));
            assertTrue(readResource.toString().contains("mcp-upd-renamed"), readResource.toString());

            JsonNode delMcp = rpc(server, "tools/call", Map.of(
                    "name", "delete_update",
                    "arguments", Map.of("id", "mcp-upd-renamed")));
            assertFalse(delMcp.path("result").path("isError").asBoolean(), delMcp.toString());
        }

        // Restart persistence check
        try (SiteEngineServer restarted = new SiteEngineServer(cfg)) {
            restarted.start();
            HttpResponse<String> getAfterRestart = get(restarted.getSelfUrl(), "/datasheets/default/api/v1/updates/mgmt-upd-v2");
            assertEquals(200, getAfterRestart.statusCode(), getAfterRestart.body());
            assertEquals("fresh", json(getAfterRestart).path("description").asText());
        }
    }

    @Test
    void iamRbacEnforcesSourceReadAndTargetPermissions(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("upd-iam", "127.0.0.1", 0, tempDir.resolve("cell"), true, null)
                .withAuth(true, SHARED_SECRET, null, null, ISSUER, AUDIENCE);
        long now = Instant.now().getEpochSecond();
        String adminToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "admin", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600, "roles", List.of("admin")));
        String noSourceReadToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "nosrc", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600,
                "roles", List.of("editor"),
                "permissions", List.of(
                        "table:inventory:*:read",
                        "table:inventory:*:insert",
                        "table:inventory:*:update",
                        "table:inventory:*:delete")));
        String rwToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "editor", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600,
                "roles", List.of("editor"),
                "permissions", List.of(
                        "table:views:*:read",
                        "table:inventory:*:read",
                        "table:inventory:*:insert",
                        "table:inventory:*:update",
                        "table:inventory:*:delete")));
        String roToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "reader", "iss", ISSUER, "aud", AUDIENCE, "exp", now + 600,
                "roles", List.of("reader"),
                "permissions", List.of(
                        "table:views:*:read",
                        "table:inventory:*:read")));

        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();

            // User without read permission on source View is denied even on dry-run preview
            assertEquals(403, send(base, "POST", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/preview",
                    Map.of(), noSourceReadToken, null).statusCode());

            // RO user can dry-run preview but cannot execute or create/delete
            assertEquals(200, send(base, "POST", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/preview",
                    Map.of(), roToken, null).statusCode());
            assertEquals(403, send(base, "POST", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/execute",
                    Map.of(), roToken, null).statusCode());
            assertEquals(403, send(base, "POST", "/datasheets/default/api/v1/updates", Map.of(
                    "id", "unauth-upd", "operation", "INSERT",
                    "sourceDatasourceId", "inventory", "sourceTableName", "Inventory",
                    "targetDatasourceId", "inventory", "targetTableName", "Inventory"), roToken, null).statusCode());
            assertEquals(403, send(base, "DELETE", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline", null, roToken, null).statusCode());

            // RW user (editor) with source read + target delete can execute but cannot delete definitions
            assertEquals(200, send(base, "POST", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline/execute",
                    Map.of(), rwToken, null).statusCode());
            assertEquals(403, send(base, "DELETE", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline", null, rwToken, null).statusCode());

            // Admin can delete
            assertEquals(200, send(base, "DELETE", "/datasheets/default/api/v1/updates/delete-orders-from-pipeline", null, adminToken, null).statusCode());
        }
    }

    @Test
    void playwrightSidebarCreatePreviewExecuteOpenSourceTargetNavigateRenameAndDelete(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("upd-ui", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg);
             BrowserContext ctx = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            server.start();
            String base = server.getSelfUrl();
            Page page = ctx.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(pageErrors::add);
            page.onDialog(Dialog::accept);

            page.navigate(base);
            assertThat(page.locator("#updates-nav")).isVisible();

            // Sidebar ordering: Updates right after Views and before System
            assertEquals(
                    List.of("sql", "rest", "ds", "prog", "file", "git", "derived", "updates", "system"),
                    page.locator("#datasources-nav > .nav-section").evaluateAll("els => els.map(el => el.dataset.sectionKey)"));
            assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:sync-inventory-from-search\"]")).isVisible();
            assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:log-low-stock-work-notes\"]")).isVisible();
            assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:delete-orders-from-pipeline\"]")).isVisible();
            assertThat(page.locator("#create-update-btn")).isVisible();

            // Click + Update -> simplified source-datastore editor (no SQL/Graph/QBE tabs), target excludes RO prog:fx-rates
            page.locator("#create-update-btn").click();
            assertThat(page.locator("#update-modal")).isVisible();
            assertThat(page.locator("#update-mode-btn-sql")).hasCount(0);
            assertThat(page.locator("#update-sql")).hasCount(0);
            assertThat(page.locator("#update-detect-params-btn")).hasCount(0);
            assertThat(page.locator("#update-new-view-btn")).isVisible();

            List<String> sourceValues = page.locator("#update-source-ds option").evaluateAll("els => els.map(o => o.value)")
                    instanceof List<?> sList ? sList.stream().map(String::valueOf).toList() : List.of();
            assertFalse(sourceValues.isEmpty(), "sources=" + sourceValues);
            assertEquals("views", sourceValues.getFirst(), "Views should be listed first: " + sourceValues);
            for (String expectedSource : List.of(
                    "views", "inventory", "rest:inventory-api", "ds:shared-finance",
                    "prog:fx-rates", "git:ops-policies", "site:system",
                    "forms", "reports", "applications")) {
                assertTrue(sourceValues.contains(expectedSource),
                        "Missing source '" + expectedSource + "' in " + sourceValues);
            }

            List<String> targetValues = page.locator("#update-target-ds option").evaluateAll("els => els.map(o => o.value)")
                    instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
            assertTrue(targetValues.contains("inventory"), "targets=" + targetValues);
            assertTrue(targetValues.contains("prog:work-notes"), "targets=" + targetValues);
            assertFalse(targetValues.contains("prog:fx-rates"), "RO target must be excluded: " + targetValues);

            // Verify schema inspection works for System child datasource (forms/Forms)
            page.locator("#update-source-ds").selectOption("forms");
            page.locator("#update-source-table").selectOption("Forms");
            assertThat(page.locator("#update-source-schema-strip .table-chip").first()).isVisible();

            // Author a View-backed MERGE Update referencing parameterized inventory-stock-search
            page.locator("#update-id").fill("ui-sync-merge");
            page.locator("#update-operation").selectOption("MERGE");
            page.locator("#update-source-ds").selectOption("views");
            page.locator("#update-source-table").selectOption("inventory-stock-search");
            assertThat(page.locator("#update-source-params-wrap")).isVisible();
            assertThat(page.locator("#update-source-params-list .update-src-param-name")).hasCount(1);
            assertThat(page.locator("#update-source-params-list .update-src-param-name").first()).hasValue("min_stock");
            assertThat(page.locator("#update-source-schema-strip .table-chip").first()).isVisible();

            page.locator("#update-target-ds").selectOption("inventory");
            page.locator("#update-target-table").selectOption("Inventory");
            assertThat(page.locator("#update-target-schema-strip .table-chip").first()).isVisible();

            page.locator("#update-submit").click();
            assertThat(page.locator("#update-detail-view")).isVisible();
            assertThat(page.locator("#update-detail-name")).hasText("ui-sync-merge");
            assertThat(page.locator("#update-detail-sql")).hasCount(0);
            assertThat(page.locator("#update-detail-source")).containsText("views/inventory-stock-search");

            // Navigate via location bar with query param pre-populating #params-bar
            page.locator("#ds-location-input").fill("ds://upd-ui/datasheets/default/updates/ui-sync-merge?min_stock=100");
            page.locator("#ds-location-input").press("Enter");
            assertThat(page.locator("#params-bar input[data-update-param=\"min_stock\"]")).hasValue("100");

            // Dry-run preview renders columnar grid + Grid | JSON toggle + explicit all-noop UPDATE cues
            page.locator("#update-params-bar-preview-btn").click();
            assertThat(page.locator("#update-result-section")).isVisible();
            assertThat(page.locator("#update-result-section")).containsText("Dry-Run Preview Result");
            assertThat(page.locator("#update-result-section .update-result-grid")).isVisible();
            var updateViewBox = page.locator("#update-detail-view").boundingBox();
            var updateResultBox = page.locator("#update-result-section").boundingBox();
            assertNotNull(updateViewBox);
            assertNotNull(updateResultBox);
            assertTrue(updateResultBox.width >= updateViewBox.width - 90.0,
                    "Expected #update-result-section width (" + updateResultBox.width
                            + ") to fill #update-detail-view (" + updateViewBox.width + ")");
            assertThat(page.locator("#update-result-section [data-update-diff-summary=\"all-noop\"]")).isVisible();
            assertThat(page.locator("#update-result-section [data-update-diff-summary=\"all-noop\"]")).containsText("no field values will change");
            assertThat(page.locator("#update-result-section .update-result-grid tbody tr.is-noop-update")).hasCount(2);
            assertThat(page.locator("#update-result-section .update-action-note.is-noop").first()).hasText("No changes");
            List<String> previewHeaders = page.locator("#update-result-section .update-result-grid thead th")
                    .allInnerTexts().stream().map(String::trim).toList();
            assertTrue(previewHeaders.contains("sku"), "headers=" + previewHeaders);
            assertTrue(previewHeaders.contains("stock"), "headers=" + previewHeaders);
            assertFalse(previewHeaders.contains("Values"), "Unexpected JSON Values column in " + previewHeaders);

            page.locator("#update-result-section [data-update-result-mode=\"json\"]").click();
            assertThat(page.locator("#update-result-section [data-update-result-pane=\"json\"]")).isVisible();
            assertThat(page.locator("#update-result-section [data-update-result-pane=\"json\"]")).containsText("\"dryRun\": true");
            assertThat(page.locator("#update-result-section [data-update-result-pane=\"grid\"]")).not().isVisible();
            page.locator("#update-result-section [data-update-result-mode=\"grid\"]").click();
            assertThat(page.locator("#update-result-section [data-update-result-pane=\"grid\"]")).isVisible();

            // Seeded demo MERGE update shows mixed changed + unchanged UPDATE rows out of the box
            page.locator("#updates-nav .nav-item[data-nav-key=\"updates:sync-inventory-from-search\"]").click();
            page.locator("#update-params-bar-preview-btn").click();
            assertThat(page.locator("#update-result-section [data-update-diff-summary=\"mixed\"]")).isVisible();
            assertThat(page.locator("#update-result-section .update-result-grid tbody tr.is-noop-update")).hasCount(2);
            assertThat(page.locator("#update-result-section .update-result-grid tbody tr.is-changed-update")).hasCount(1);
            assertThat(page.locator("#update-result-section .update-result-grid tbody tr.is-changed-update .update-action-note.is-changed")).hasText("1 change");
            assertThat(page.locator("#update-result-section .update-result-grid td.is-diff-changed")).hasCount(1);
            assertThat(page.locator("#update-result-section .update-result-grid td.is-diff-changed .update-diff-old")).hasText("Review");
            assertThat(page.locator("#update-result-section .update-result-grid td.is-diff-changed .update-diff-new")).hasText("Active");
            page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ui-sync-merge\"]").click();

            // Run Update (auto-accepted confirm dialog)
            page.locator("#update-params-bar-run-btn").click();
            assertThat(page.locator("#update-result-section")).containsText("Execution Result");

            // Open Source opens views/inventory-stock-search
            page.locator("#open-update-source-btn").click();
            assertThat(page.locator("#grid-title")).containsText("inventory-stock-search");

            // Re-open and click Open Target -> opens inventory/Inventory grid
            page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ui-sync-merge\"]").click();
            page.locator("#open-update-target-btn").click();
            assertThat(page.locator("#grid-title")).containsText("Inventory");

            // Re-open, edit layout check, rename, and delete
            page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ui-sync-merge\"]").click();
            page.locator("#edit-update-btn").click();
            assertThat(page.locator("#update-modal")).isVisible();
            assertThat(page.locator("#update-detail-view")).not().isVisible();
            var wsBox = page.locator(".workspace").boundingBox();
            var locBox = page.locator(".location-bar").boundingBox();
            var modalBox = page.locator("#update-modal").boundingBox();
            assertNotNull(wsBox);
            assertNotNull(locBox);
            assertNotNull(modalBox);
            double expectedTop = locBox.y + locBox.height;
            assertTrue(Math.abs(modalBox.y - expectedTop) <= 2.0,
                    "Expected #update-modal top (" + modalBox.y + ") to match .location-bar bottom (" + expectedTop + ")");
            double modalBottom = modalBox.y + modalBox.height;
            double wsBottom = wsBox.y + wsBox.height;
            assertTrue(Math.abs(modalBottom - wsBottom) <= 4.0,
                    "Expected #update-modal bottom (" + modalBottom + ") to match .workspace bottom (" + wsBottom + ")");
            page.locator("#update-rename-input").fill("ui-sync-v2");
            page.locator("#update-rename-btn").click();
            assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ui-sync-v2\"]")).isVisible();
            page.locator("#delete-update-btn").click();
            assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ui-sync-v2\"]")).hasCount(0);

            // Verify MERGE dry-run renders old -> new cell diffs and muted unchanged cells
            createInventorySqlView(base, "restock-ui-view",
                    "SELECT id, sku, stock + 10 AS stock FROM Inventory WHERE id IN (2, 3) ORDER BY id",
                    null);
            HttpResponse<String> createRestockUi = post(base, "/datasheets/default/api/v1/updates", Map.of(
                    "id", "restock-ui",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "restock-ui-view",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory"));
            assertEquals(201, createRestockUi.statusCode(), createRestockUi.body());

            page.reload();
            page.locator("#updates-nav .nav-item[data-nav-key=\"updates:restock-ui\"]").click();
            page.locator("#preview-update-btn").click();
            assertThat(page.locator("#update-result-section .update-result-grid")).isVisible();
            var diffCells = page.locator("#update-result-section .update-result-grid td.is-diff-changed");
            assertThat(diffCells).hasCount(2);
            assertThat(diffCells.nth(0).locator(".update-diff-old")).hasText("48");
            assertThat(diffCells.nth(0).locator(".update-diff-new")).hasText("58");
            assertThat(diffCells.nth(1).locator(".update-diff-old")).hasText("15");
            assertThat(diffCells.nth(1).locator(".update-diff-new")).hasText("25");
            var sameCells = page.locator("#update-result-section .update-result-grid td.is-diff-same");
            assertThat(sameCells).hasCount(2);
            assertThat(sameCells.locator(".update-diff-arrow")).hasCount(0);

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void legacyDemoSyncUpdateUpgradesOnRestartOnlyWhenUntouched(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        SiteConfig cfg = new SiteConfig("upd-upgrade", "127.0.0.1", 0, cellDir, true, null);

        // 1. Seed a legacy untouched inventory-stock-search + sync-inventory-from-search and restart
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            String base = server.getSelfUrl();
            assertEquals(200, send(base, "PUT", "/datasheets/default/api/v1/views/inventory-stock-search", Map.of(
                    "id", "inventory-stock-search",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC",
                    "primaryKeyColumn", "id",
                    "materialized", false,
                    "readOnly", true,
                    "description", "Parameterized live SQL View filtering Inventory by minimum stock level",
                    "parameters", List.of(Map.of(
                            "name", "min_stock", "type", "INTEGER", "label", "Min Stock",
                            "description", "Minimum units in stock", "required", true, "defaultValue", "20"))),
                    null, null).statusCode());
            assertEquals(200, send(base, "PUT", "/datasheets/default/api/v1/updates/sync-inventory-from-search", Map.of(
                    "id", "sync-inventory-from-search",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "inventory-stock-search",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory",
                    "columnMappings", Map.of(),
                    "description", "Merge matching rows from the parameterized inventory-stock-search View (:min_stock) back into Inventory."),
                    null, null).statusCode());
        }

        try (SiteEngineServer restarted = new SiteEngineServer(cfg)) {
            restarted.start();
            String base = restarted.getSelfUrl();
            JsonNode upgraded = json(get(base, "/datasheets/default/api/v1/updates/sync-inventory-from-search"));
            assertEquals("status", upgraded.path("columnMappings").path("synced_status").asText(), upgraded.toString());
            HttpResponse<String> previewRes = post(base, "/datasheets/default/api/v1/updates/sync-inventory-from-search/preview?param.min_stock=100", Map.of());
            assertEquals(200, previewRes.statusCode(), previewRes.body());
            JsonNode preview = json(previewRes);
            assertEquals("Review", preview.path("sampleOutcomes").get(1).path("existingValues").path("status").asText(), preview.toString());
            assertEquals("Active", preview.path("sampleOutcomes").get(1).path("mappedValues").path("status").asText(), preview.toString());

            // 2. Customize the update description -> subsequent restart must NOT overwrite it
            assertEquals(200, send(base, "PUT", "/datasheets/default/api/v1/updates/sync-inventory-from-search", Map.of(
                    "id", "sync-inventory-from-search",
                    "operation", "MERGE",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "inventory-stock-search",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory",
                    "columnMappings", Map.of(),
                    "description", "User-customized sync"),
                    null, null).statusCode());
            assertEquals(200, send(base, "PUT", "/datasheets/default/api/v1/views/inventory-stock-search", Map.of(
                    "id", "inventory-stock-search",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, category, price, stock, status FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC",
                    "primaryKeyColumn", "id",
                    "materialized", false,
                    "readOnly", true,
                    "parameters", List.of(Map.of(
                            "name", "min_stock", "type", "INTEGER", "label", "Min Stock",
                            "description", "Minimum units in stock", "required", true, "defaultValue", "20"))),
                    null, null).statusCode());
        }

        try (SiteEngineServer restartedAgain = new SiteEngineServer(cfg)) {
            restartedAgain.start();
            String base = restartedAgain.getSelfUrl();
            JsonNode kept = json(get(base, "/datasheets/default/api/v1/updates/sync-inventory-from-search"));
            assertEquals("User-customized sync", kept.path("description").asText(), kept.toString());
            assertTrue(kept.path("columnMappings").isEmpty(), kept.toString());
        }
    }
}
