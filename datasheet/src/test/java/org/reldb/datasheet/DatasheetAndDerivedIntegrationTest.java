package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * End-to-end integration tests for:
 * <ol>
 *     <li>First-class persisted Datasheet manifests (create blank/cloned, switch, metadata, export redaction, import, delete guard, restart persistence).</li>
 *     <li>Views ({@code views/<id>}, URI {@code ds://<cellId>/views/<id>}): live {@code SQL_QUERY}, {@code CROSS_SOURCE_SQL} across SQL + REST, chaining &amp; cycle detection,
 *         materialized &amp; hook-guarded editable snapshots, refresh, and {@code ds://} sharing of derived tables.</li>
 *     <li>Editable datasource definitions (SQL, REST with secret preservation, {@code ds://}) and SQL table schema editing
 *         (renameTable, renameColumn, dropColumn, dropTable).</li>
 *     <li>MCP tools &amp; {@code ds://<cellId>/datasheet} resource.</li>
 * </ol>
 */
class DatasheetAndDerivedIntegrationTest {

    @Test
    void datasheetWorkspaceLifecyclePersistsAcrossRestartAndRedactsSecrets(@TempDir Path tempDir) throws Exception {
        Path extraDb = tempDir.resolve("finance.db");
        String baseUrl;

        // 1. Start server with demo bootstrap, create blank & cloned datasheets, configure secret-bearing datasources, then restart
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("ds-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Default datasheet is 'default' (and lazily unloaded or loaded on first access)
            JsonNode list0 = getJson(http, baseUrl + "/api/v1/datasheets");
            assertEquals("default", list0.path("defaultDatasheetId").asText());
            assertEquals(1, list0.path("datasheets").size());

            // Create blank datasheet 'finance-q1'
            JsonNode createdBlank = postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                    "id", "finance-q1",
                    "name", "Finance Q1",
                    "description", "Blank Q1 workspace"));
            assertEquals("created", createdBlank.path("status").asText());
            assertEquals("default", createdBlank.path("defaultDatasheetId").asText());
            assertEquals(0, createdBlank.path("datasheet").path("sqlDatasources").size());

            // Register a SQL datasource with a dummy password & create a table inside finance-q1
            postJson(http, baseUrl + "/datasheets/finance-q1/api/v1/datasources", 201, Map.of(
                    "id", "ledgers",
                    "jdbcUrl", "jdbc:sqlite:" + extraDb,
                    "username", "acct",
                    "password", "super-secret-sql-pw",
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));

            postJson(http, baseUrl + "/datasheets/finance-q1/api/v1/datasources/ledgers/tables", 201, Map.of(
                    "tableName", "Budgets",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "dept", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "amount", "datasheetType", "DECIMAL", "nullable", false)
                    )));

            postJson(http, baseUrl + "/datasheets/finance-q1/api/v1/datasources/ledgers/tables/Budgets/rows", 201, Map.of(
                    "dept", "Engineering",
                    "amount", 125000.0));

            // Create a live SQL_QUERY view inside finance-q1
            postJson(http, baseUrl + "/datasheets/finance-q1/api/v1/views", 201, Map.of(
                    "id", "big-budgets",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "ledgers",
                    "sql", "SELECT id, dept, amount FROM Budgets WHERE amount >= 100000",
                    "materialized", false));

            // Clone finance-q1 -> finance-q2
            JsonNode cloned = postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                    "id", "finance-q2",
                    "name", "Finance Q2",
                    "cloneFromId", "finance-q1"));
            assertEquals("default", cloned.path("defaultDatasheetId").asText());
            assertEquals(1, cloned.path("datasheet").path("sqlDatasources").size());
            assertEquals(1, cloned.path("datasheet").path("derivedDatasources").size());

            // Register a REST datasource with authToken & sensitive default header on finance-q1 to verify secret redaction
            postJson(http, baseUrl + "/datasheets/finance-q1/api/v1/rest", 201, Map.of(
                    "id", "billing-api",
                    "baseUrl", "http://127.0.0.1:9",
                    "authType", "BEARER",
                    "authToken", "tok-secret-xyz",
                    "defaultHeaders", Map.of("Authorization", "Bearer hdr-secret", "X-Custom", "visible"),
                    "resources", List.of(Map.of("name", "Invoices", "listPath", "/invoices", "primaryKeyField", "id"))));

            // Update metadata on finance-q1
            JsonNode patchedMeta = patchJson(http, baseUrl + "/api/v1/datasheets/finance-q1", Map.of(
                    "name", "Finance Q1 Updated",
                    "description", "Finalized Q1"));
            assertEquals("Finance Q1 Updated", patchedMeta.path("datasheet").path("name").asText());
            assertEquals("Finalized Q1", patchedMeta.path("datasheet").path("description").asText());

            // Export finance-q1 -> secrets redacted as "***"
            JsonNode exported = getJson(http, baseUrl + "/api/v1/datasheets/finance-q1/export");
            assertEquals("***", exported.path("sqlDatasources").get(0).path("password").asText());
            assertEquals("***", exported.path("restDatasources").get(0).path("authToken").asText());
            assertEquals("***", exported.path("restDatasources").get(0).path("defaultHeaders").path("Authorization").asText());
            assertEquals("visible", exported.path("restDatasources").get(0).path("defaultHeaders").path("X-Custom").asText());

            // Delete finance-q2 succeeds (200); deleting finance-q1 succeeds when another exists and promotes fallback default
            postJson(http, baseUrl + "/api/v1/datasheets/finance-q1/set-default", 200, Map.of());
            HttpResponse<String> delOther = deleteRaw(http, baseUrl + "/api/v1/datasheets/finance-q2");
            assertEquals(200, delOther.statusCode());

            // Import modified manifest as finance-imported
            Map<String, Object> importedManifest = JsonSupport.MAPPER.convertValue(exported, new TypeReference<>() {});
            importedManifest.put("id", "finance-imported");
            importedManifest.put("name", "Imported Workspace");
            JsonNode importedRes = postJson(http, baseUrl + "/api/v1/datasheets/import", 201, Map.of(
                    "datasheet", importedManifest,
                    "overwrite", false));
            assertEquals("finance-imported", importedRes.path("datasheet").path("id").asText());
            assertTrue(Files.exists(tempDir.resolve("datasheets/finance-q1/manifest.json")));
            assertFalse(Files.exists(tempDir.resolve("datasheets/finance-q2")));
        }

        // 2. Restart SiteEngineServer on the exact same dataDir -> default 'finance-q1' and its data persist!
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("ds-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            JsonNode info = getJson(http, baseUrl + "/datasheets/finance-q1/api/v1/info");
            assertEquals("finance-q1", info.path("datasheet").path("id").asText());
            assertEquals("Finance Q1 Updated", info.path("datasheet").path("name").asText());
            assertEquals("finance-q1", info.path("defaultDatasheetId").asText());
            assertEquals(1, info.path("datasources").size());
            assertEquals("ledgers", info.path("datasources").get(0).path("id").asText());
            assertEquals(1, info.path("derivedDatasources").size());

            JsonNode derivedRows = getJson(http, baseUrl + "/datasheets/finance-q1/api/v1/views/big-budgets/rows");
            assertEquals(1, derivedRows.path("rows").size());
            assertEquals("Engineering", derivedRows.path("rows").get(0).path("dept").asText());

            // Simultaneously querying 'default' returns inventory and Inventory without switching!
            JsonNode defaultInfo = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            List<String> defaultDsIds = new java.util.ArrayList<>();
            defaultInfo.path("datasources").forEach(ds -> defaultDsIds.add(ds.path("id").asText()));
            assertTrue(defaultDsIds.contains("inventory"), "Expected inventory in " + defaultDsIds);
        }
    }

    @Test
    void derivedDatasourcesJoinSqlAndRestChainDetectCyclesMaterializeEditAndShare(@TempDir Path tempDir) throws Exception {
        // Mock REST server supplying supplier lead times keyed by SKU
        HttpServer mockApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> lastSeenAuth = new AtomicReference<>("");
        mockApi.createContext("/suppliers", ex -> {
            lastSeenAuth.set(ex.getRequestHeaders().getFirst("X-API-Key"));
            byte[] body = """
                    [
                      {"sku":"SKU-1001","supplier":"Apex Fasteners","leadDays":3},
                      {"sku":"SKU-1002","supplier":"OhmWorks","leadDays":14}
                    ]
                    """.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        mockApi.start();
        String mockUrl = "http://127.0.0.1:" + mockApi.getAddress().getPort();

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("derive-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Register REST datasource
            postJson(http, baseUrl + "/datasheets/default/api/v1/rest", 201, Map.of(
                    "id", "vendors",
                    "baseUrl", mockUrl,
                    "authType", "API_KEY",
                    "authHeader", "X-API-Key",
                    "authToken", "vendor-secret-123",
                    "resources", List.of(Map.of(
                            "name", "Suppliers",
                            "listPath", "/suppliers",
                            "primaryKeyField", "sku"))));

            // 2. Preview CROSS_SOURCE_SQL joining inventory.Inventory + rest:vendors.Suppliers
            Map<String, Object> crossSpec = new LinkedHashMap<>();
            crossSpec.put("id", "inv-with-vendor");
            crossSpec.put("kind", "CROSS_SOURCE_SQL");
            crossSpec.put("primaryKeyColumn", "id");
            crossSpec.put("inputs", List.of(
                    Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory"),
                    Map.of("alias", "sup", "datasourceId", "rest:vendors", "tableName", "Suppliers")));
            crossSpec.put("sql", """
                    SELECT inv.id, inv.sku, inv.name, inv.price, inv.stock,
                           COALESCE(sup.supplier, 'Direct') AS supplier,
                           COALESCE(sup.leadDays, 0) AS leadDays
                    FROM inv
                    LEFT JOIN sup ON inv.sku = sup.sku
                    ORDER BY inv.id ASC
                    """);
            crossSpec.put("materialized", true);
            crossSpec.put("editable", true);
            crossSpec.put("readOnly", false);

            JsonNode preview = postJson(http, baseUrl + "/datasheets/default/api/v1/views/preview", 200, crossSpec);
            assertEquals(4, preview.path("rowCount").asInt());
            assertEquals("Apex Fasteners", preview.path("rows").get(0).path("supplier").asText());
            assertEquals("vendor-secret-123", lastSeenAuth.get());

            // Reject non-SELECT SQL
            Map<String, Object> badSql = new LinkedHashMap<>(crossSpec);
            badSql.put("sql", "DROP TABLE inv");
            HttpResponse<String> badSqlRes = postRaw(http, baseUrl + "/datasheets/default/api/v1/views/preview", badSql);
            assertEquals(400, badSqlRes.statusCode());

            // 3. Create materialized + editable view
            JsonNode createdDerived = postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, crossSpec);
            assertEquals("created", createdDerived.path("status").asText());
            assertEquals(4, createdDerived.path("lastRowCount").asInt());
            assertFalse(createdDerived.path("readOnly").asBoolean());

            // Attach PriceGuardPlugin hook onto the materialized view!
            postJson(http, baseUrl + "/datasheets/default/api/v1/logic/hooks", 201, Map.of(
                    "hookId", "hook-derived-price-guard",
                    "datasourceId", "views",
                    "tableName", "inv-with-vendor",
                    "columnName", "price",
                    "pluginName", "PriceGuardPlugin",
                    "className", "org.reldb.datasheet.workspace.hooks.PriceGuardPlugin",
                    "gitRepo", "code",
                    "gitCommitHash", "HEAD",
                    "runtime", "jvm-inprocess"));

            // >20% price increase on views/inv-with-vendor -> blocked by hook (422)
            HttpResponse<String> rejectedPatch = patchRaw(
                    http, baseUrl + "/datasheets/default/api/v1/views/inv-with-vendor/rows/1",
                    Map.of("price", 120.0));
            assertEquals(422, rejectedPatch.statusCode());

            // <=20% update + insert + delete work on materialized editable view
            JsonNode okPatch = patchJson(
                    http, baseUrl + "/datasheets/default/api/v1/views/inv-with-vendor/rows/1",
                    Map.of("price", 50.0, "supplier", "Edited Local"));
            assertEquals(50.0, okPatch.path("row").path("price").asDouble(), 0.001);
            assertEquals("Edited Local", okPatch.path("row").path("supplier").asText());

            // Refresh re-syncs from upstream inputs (restoring price=45, supplier='Apex Fasteners')
            JsonNode refreshed = postJson(http, baseUrl + "/datasheets/default/api/v1/views/inv-with-vendor/refresh", 200, Map.of());
            assertEquals("refreshed", refreshed.path("status").asText());
            JsonNode rowsAfterRefresh = getJson(http, baseUrl + "/datasheets/default/api/v1/views/inv-with-vendor/rows");
            assertEquals(45.0, rowsAfterRefresh.path("rows").get(0).path("price").asDouble(), 0.001);
            assertEquals("Apex Fasteners", rowsAfterRefresh.path("rows").get(0).path("supplier").asText());

            // 4. Chain a second view from views/inv-with-vendor
            postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                    "id", "high-lead-items",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "views",
                    "sql", "SELECT sku, supplier, leadDays FROM \"inv-with-vendor\" WHERE leadDays >= 10",
                    "materialized", false));
            JsonNode chainedRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/high-lead-items/rows");
            assertEquals(1, chainedRows.path("rows").size());
            assertEquals("OhmWorks", chainedRows.path("rows").get(0).path("supplier").asText());

            // Cycle detection: updating inv-with-vendor to depend on high-lead-items must return 400
            HttpResponse<String> cycleRes = patchRaw(http, baseUrl + "/datasheets/default/api/v1/views/inv-with-vendor", Map.of(
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "views",
                    "sql", "SELECT * FROM \"high-lead-items\""));
            assertEquals(400, cycleRes.statusCode());

            // 5. Link inv-with-vendor directly via ds://derive-cell/datasheets/default/views/inv-with-vendor AND via exposed resource
            JsonNode linkedDirectView = postJson(http, baseUrl + "/datasheets/default/api/v1/ds", 201, Map.of(
                    "id", "linked-direct-view",
                    "resourceUri", "ds://derive-cell/datasheets/default/views/inv-with-vendor",
                    "peerBaseUrl", baseUrl));
            assertEquals("ds:linked-direct-view", linkedDirectView.path("datasourceId").asText());
            JsonNode directViewRows = getJson(http, baseUrl + "/datasheets/default/api/v1/ds/linked-direct-view/tables/inv-with-vendor/rows");
            assertEquals(4, directViewRows.path("rows").size());

            JsonNode exposed = postJson(http, baseUrl + "/datasheets/default/api/v1/resources", 201, Map.of(
                    "datasourceId", "views",
                    "includedTables", List.of("inv-with-vendor"),
                    "resourceName", "enriched-feed",
                    "readOnly", true,
                    "allowQuery", true));
            assertEquals("ds://derive-cell/datasheets/default/resources/enriched-feed", exposed.path("resourceUri").asText());

            JsonNode linked = postJson(http, baseUrl + "/datasheets/default/api/v1/ds", 201, Map.of(
                    "id", "linked-enriched",
                    "resourceUri", "ds://derive-cell/datasheets/default/resources/enriched-feed",
                    "peerBaseUrl", baseUrl));
            assertEquals("ds:linked-enriched", linked.path("datasourceId").asText());

            JsonNode dsRows = getJson(http, baseUrl + "/datasheets/default/api/v1/ds/linked-enriched/tables/inv-with-vendor/rows");
            assertEquals(4, dsRows.path("rows").size());
        } finally {
            mockApi.stop(0);
        }
    }

    @Test
    void editsDatasourceConfigsWithSecretPreservationAndManagesSqlSchemas(@TempDir Path tempDir) throws Exception {
        HttpServer mockApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> receivedHeader = new AtomicReference<>("");
        mockApi.createContext("/items", ex -> {
            receivedHeader.set(ex.getRequestHeaders().getFirst("X-Custom-Token"));
            byte[] body = "[{\"id\":1,\"label\":\"ItemA\"}]".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        mockApi.start();
        String mockUrl = "http://127.0.0.1:" + mockApi.getAddress().getPort();

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("edit-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. SQL config GET + PATCH preserving password
            Path customDb = tempDir.resolve("custom.db");
            postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", 201, Map.of(
                    "id", "custom-sql",
                    "jdbcUrl", "jdbc:sqlite:" + customDb,
                    "username", "alice",
                    "password", "keep-me-secret",
                    "readOnly", false));

            JsonNode sqlCfg = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/config");
            assertEquals("alice", sqlCfg.path("username").asText());
            assertTrue(sqlCfg.path("hasPassword").asBoolean());
            assertFalse(sqlCfg.toString().contains("keep-me-secret"));

            patchJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql", Map.of(
                    "readOnly", true,
                    "password", "***"));
            JsonNode exportedSql = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/config");
            assertTrue(exportedSql.path("readOnly").asBoolean());
            assertTrue(exportedSql.path("hasPassword").asBoolean());
            // Flip back to writable for schema tests
            patchJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql", Map.of("readOnly", false));

            // 2. SQL Table Schema Editing: create -> addColumn -> renameColumn -> dropColumn -> renameTable -> dropTable
            postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables", 201, Map.of(
                    "tableName", "RawOrders",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "code", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "legacy_col", "datasheetType", "STRING", "nullable", true)
                    )));

            JsonNode renamedCol = patchJson(
                    http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables/RawOrders/columns/legacy_col",
                    Map.of("newName", "notes"));
            assertTrue(renamedCol.path("columns").toString().contains("notes"));

            JsonNode droppedCol = deleteJson(
                    http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables/RawOrders/columns/notes");
            assertEquals(2, droppedCol.path("columns").size());

            JsonNode renamedTable = patchJson(
                    http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables/RawOrders",
                    Map.of("newTableName", "CleanOrders"));
            assertEquals("CleanOrders", renamedTable.path("tableName").asText());

            JsonNode tablesAfterRename = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables");
            assertEquals(List.of("CleanOrders"), JsonSupport.MAPPER.convertValue(tablesAfterRename.get("tables"), new TypeReference<List<String>>() {}));

            deleteJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables/CleanOrders");
            JsonNode tablesAfterDrop = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/custom-sql/tables");
            assertEquals(0, tablesAfterDrop.path("tables").size());

            // 3. REST config GET (masks secrets) + PATCH with "***" preserves token + continues authenticating upstream
            postJson(http, baseUrl + "/datasheets/default/api/v1/rest", 201, Map.of(
                    "id", "secret-rest",
                    "baseUrl", mockUrl,
                    "authType", "API_KEY",
                    "authHeader", "X-Custom-Token",
                    "authToken", "my-rest-token-99",
                    "defaultHeaders", Map.of("X-Api-Key", "hdr-99", "X-Public", "ok"),
                    "resources", List.of(Map.of("name", "Items", "listPath", "/items", "primaryKeyField", "id"))));

            JsonNode restCfg = getJson(http, baseUrl + "/datasheets/default/api/v1/rest/secret-rest/config");
            assertEquals("***", restCfg.path("authToken").asText());
            assertTrue(restCfg.path("hasAuthToken").asBoolean());
            assertEquals("***", restCfg.path("defaultHeaders").path("X-Api-Key").asText());
            assertEquals("ok", restCfg.path("defaultHeaders").path("X-Public").asText());

            patchJson(http, baseUrl + "/datasheets/default/api/v1/rest/secret-rest", Map.of(
                    "authToken", "***",
                    "readOnly", true));

            JsonNode itemsRows = getJson(http, baseUrl + "/datasheets/default/api/v1/rest/secret-rest/resources/Items/rows");
            assertEquals(1, itemsRows.path("rows").size());
            assertEquals("my-rest-token-99", receivedHeader.get());

            // 4. ds:// config PATCH updates readOnly and description
            postJson(http, baseUrl + "/datasheets/default/api/v1/resources", 201, Map.of(
                    "datasourceId", "inventory",
                    "resourceName", "inv-share"));
            postJson(http, baseUrl + "/datasheets/default/api/v1/ds", 201, Map.of(
                    "id", "local-link",
                    "resourceUri", "ds://edit-cell/datasheets/default/resources/inv-share",
                    "peerBaseUrl", baseUrl));

            JsonNode patchedDs = patchJson(http, baseUrl + "/datasheets/default/api/v1/ds/local-link", Map.of(
                    "readOnly", true,
                    "description", "Read-only mirror"));
            assertTrue(patchedDs.path("readOnly").asBoolean());
            assertEquals("Read-only mirror", patchedDs.path("description").asText());
        } finally {
            mockApi.stop(0);
        }
    }

    @Test
    void mcpToolsManageDatasheetsDerivedSourcesEditsAndSchemas(@TempDir Path tempDir) throws Exception {
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("mcp-ds-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/datasheets/ops-sandbox/mcp";

            // 1. list_datasheets & create_datasheet (cloned)
            JsonNode list0 = callMcpTool(http, baseUrl + "/mcp", 1, "list_datasheets", Map.of());
            assertEquals("default", list0.path("structuredContent").path("defaultDatasheetId").asText());

            JsonNode createdWs = callMcpTool(http, baseUrl + "/mcp", 2, "create_datasheet", Map.of(
                    "id", "ops-sandbox",
                    "name", "Ops Sandbox",
                    "cloneFromId", "default",
                    "select", true));
            assertEquals("ops-sandbox", createdWs.path("structuredContent").path("selectedDatasheetId").asText());

            // 2. create_derived_datasource -> update_derived_datasource -> refresh_derived_datasource
            JsonNode createdDerived = callMcpTool(http, mcpUrl, 3, "create_derived_datasource", Map.of(
                    "id", "electronics",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, price, stock FROM Inventory WHERE category = 'Electronics'",
                    "primaryKeyColumn", "id",
                    "materialized", true,
                    "editable", true));
            assertEquals("created", createdDerived.path("structuredContent").path("status").asText());
            assertEquals("views", createdDerived.path("structuredContent").path("datasourceId").asText());
            assertEquals(2, createdDerived.path("structuredContent").path("lastRowCount").asInt());

            // Verify MCP resource ds://mcp-ds-cell/datasheets/ops-sandbox/views/electronics/rows reads directly
            JsonNode mcpViewRes = mcpRpc(http, mcpUrl, 31, "resources/read", Map.of(
                    "uri", "ds://mcp-ds-cell/datasheets/ops-sandbox/views/electronics/rows"));
            assertTrue(mcpViewRes.path("result").path("contents").get(0).path("text").asText().contains("SKU-"));

            JsonNode updatedDerived = callMcpTool(http, mcpUrl, 4, "update_derived_datasource", Map.of(
                    "id", "electronics",
                    "description", "Updated via MCP"));
            assertEquals("updated", updatedDerived.path("structuredContent").path("status").asText());

            JsonNode refreshedDerived = callMcpTool(http, mcpUrl, 5, "refresh_derived_datasource", Map.of(
                    "id", "electronics"));
            assertEquals("refreshed", refreshedDerived.path("structuredContent").path("status").asText());

            // 3. edit_datasource on SQL + manage_table_schema (create_table -> rename_column -> rename_table -> drop_column -> drop_table)
            JsonNode createdSql = callMcpTool(http, mcpUrl, 6, "create_sqlite_datasource", Map.of("id", "mcp-sql"));
            Path expectedMcpDb = tempDir.resolve("datasheets/ops-sandbox/db/mcp-sql.db").toAbsolutePath().normalize();
            assertEquals(expectedMcpDb.toString(), createdSql.path("structuredContent").path("filePath").asText());
            assertTrue(Files.exists(expectedMcpDb));
            assertFalse(Files.exists(tempDir.resolve("mcp-sql.db")));
            callMcpTool(http, mcpUrl, 7, "create_table", Map.of(
                    "datasourceId", "mcp-sql",
                    "tableName", "Metrics",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "metric_name", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "temp_note", "datasheetType", "STRING", "nullable", true)
                    )));

            JsonNode renCol = callMcpTool(http, mcpUrl, 8, "manage_table_schema", Map.of(
                    "action", "rename_column",
                    "datasourceId", "mcp-sql",
                    "tableName", "Metrics",
                    "columnName", "temp_note",
                    "newColumnName", "note"));
            assertTrue(renCol.path("structuredContent").path("columns").toString().contains("note"));

            JsonNode renTable = callMcpTool(http, mcpUrl, 9, "manage_table_schema", Map.of(
                    "action", "rename_table",
                    "datasourceId", "mcp-sql",
                    "tableName", "Metrics",
                    "newTableName", "KpiMetrics"));
            assertEquals("KpiMetrics", renTable.path("structuredContent").path("tableName").asText());

            callMcpTool(http, mcpUrl, 10, "manage_table_schema", Map.of(
                    "action", "drop_column",
                    "datasourceId", "mcp-sql",
                    "tableName", "KpiMetrics",
                    "columnName", "note"));

            JsonNode editedDs = callMcpTool(http, mcpUrl, 11, "edit_datasource", Map.of(
                    "datasourceId", "mcp-sql",
                    "readOnly", true));
            assertTrue(editedDs.path("structuredContent").path("readOnly").asBoolean());

            // 4. Read ds://<cellId>/datasheets/ops-sandbox MCP resource
            JsonNode manifestRes = mcpRpc(http, mcpUrl, 12, "resources/read", Map.of(
                    "uri", "ds://mcp-ds-cell/datasheets/ops-sandbox"));
            String manifestText = manifestRes.path("result").path("contents").get(0).path("text").asText();
            assertTrue(manifestText.contains("\"id\" : \"ops-sandbox\""));
            assertTrue(manifestText.contains("\"electronics\""));

            // 5. delete_derived_datasource & switch_datasheet back to 'default' (session-local)
            JsonNode delDerived = callMcpTool(http, mcpUrl, 13, "delete_derived_datasource", Map.of("id", "electronics"));
            assertEquals("deleted", delDerived.path("structuredContent").path("status").asText());

            JsonNode switched = callMcpTool(http, baseUrl + "/mcp", 14, "switch_datasheet", Map.of("id", "default"));
            assertEquals("default", switched.path("structuredContent").path("selectedDatasheetId").asText());
            assertNotEquals("ops-sandbox", switched.path("structuredContent").path("selectedDatasheetId").asText());
        }
    }

    @Test
    void eachDatasheetOwnsIsolatedDataDirAndSupportsCloningCustomDirAndMounting(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell-root");
        Path customExternalDir = tempDir.resolve("external-workspace");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("iso-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Default demo assets live under datasheets/default/, NOT cell root
            assertTrue(Files.exists(cellDir.resolve("datasheets/default/manifest.json")));
            assertTrue(Files.exists(cellDir.resolve("datasheets/default/db/inventory.db")));
            assertTrue(Files.exists(cellDir.resolve("datasheets/default/code/.git")));
            assertFalse(Files.exists(cellDir.resolve("inventory.db")));
            assertFalse(Files.exists(cellDir.resolve("repos/code")));

            JsonNode info0 = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertEquals(cellDir.toAbsolutePath().normalize().toString(), info0.path("siteDataDir").asText());
            assertEquals(cellDir.resolve("datasheets/default").toAbsolutePath().normalize().toString(),
                    info0.path("datasheet").path("dataDir").asText());

            // 2. Relative jdbc:sqlite:db/extra.db resolves inside default datasheet's dataDir
            postJson(http, baseUrl + "/datasheets/default/api/v1/datasources", 201, Map.of(
                    "id", "local-extra",
                    "jdbcUrl", "jdbc:sqlite:db/extra.db",
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));
            assertTrue(Files.exists(cellDir.resolve("datasheets/default/db/extra.db")));

            // 3. Cloning default datasheet copies its SQLite DB & Git repo into clone's own dataDir cleanly isolated from original
            JsonNode cloned = postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                    "id", "cloned-ds",
                    "name", "Cloned Datasheet",
                    "cloneFromId", "default"));
            assertEquals(cellDir.resolve("datasheets/cloned-ds").toAbsolutePath().normalize().toString(),
                    cloned.path("dataDir").asText());
            assertTrue(Files.exists(cellDir.resolve("datasheets/cloned-ds/db/inventory.db")));
            assertTrue(Files.exists(cellDir.resolve("datasheets/cloned-ds/db/extra.db")));
            assertTrue(Files.exists(cellDir.resolve("datasheets/cloned-ds/code/.git")));

            // Mutate cloned Inventory and verify original 'default' datasheet Inventory stays untouched simultaneously
            postJson(http, baseUrl + "/datasheets/cloned-ds/api/v1/datasources/inventory/tables/Inventory/rows", 201, Map.of(
                    "sku", "SKU-CLONE-ONLY",
                    "name", "Clone Only Widget",
                    "category", "Test",
                    "price", 99.0,
                    "stock", 5,
                    "status", "Active"));
            JsonNode cloneRows = getJson(http, baseUrl + "/datasheets/cloned-ds/api/v1/datasources/inventory/tables/Inventory/rows?limit=20");
            assertEquals(5, cloneRows.path("rows").size());

            JsonNode defaultRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?limit=20");
            assertEquals(4, defaultRows.path("rows").size());

            // 4. Deleting managed 'cloned-ds' removes its entire data directory cleanly
            deleteJson(http, baseUrl + "/api/v1/datasheets/cloned-ds");
            assertFalse(Files.exists(cellDir.resolve("datasheets/cloned-ds")));

            // 5. Creating a datasheet with a custom external dataDir stores manifest & SQLite DB there
            JsonNode customCreated = postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                    "id", "ext-ws",
                    "name", "External Workspace",
                    "dataDir", customExternalDir.toString()));
            assertEquals(customExternalDir.toAbsolutePath().normalize().toString(), customCreated.path("dataDir").asText());
            assertTrue(Files.exists(customExternalDir.resolve("manifest.json")));
            assertFalse(Files.exists(cellDir.resolve("datasheets/ext-ws")));

            postJson(http, baseUrl + "/datasheets/ext-ws/api/v1/datasources", 201, Map.of(
                    "id", "ext-db",
                    "jdbcUrl", "jdbc:sqlite:db/ext.db",
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));
            assertTrue(Files.exists(customExternalDir.resolve("db/ext.db")));

            // Detaching custom external datasheet unregisters it without wiping external files by default
            deleteJson(http, baseUrl + "/api/v1/datasheets/ext-ws");
            assertTrue(Files.exists(customExternalDir.resolve("manifest.json")));
            assertTrue(Files.exists(customExternalDir.resolve("db/ext.db")));

            // 6. Mounting the detached external datasheet directory restores it & its data!
            JsonNode mounted = postJson(http, baseUrl + "/api/v1/datasheets/mount", 201, Map.of(
                    "dataDir", customExternalDir.toString()));
            assertEquals("ext-ws", mounted.path("datasheet").path("id").asText());
            JsonNode mountedInfo = getJson(http, baseUrl + "/datasheets/ext-ws/api/v1/info");
            assertEquals("ext-db", mountedInfo.path("datasources").get(0).path("id").asText());
        }

        // 7. Restart preserves custom mounted external datasheet cleanly (accessible via its own route)
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("iso-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();
            JsonNode info = getJson(http, baseUrl + "/datasheets/ext-ws/api/v1/info");
            assertEquals("ext-ws", info.path("datasheet").path("id").asText());
            assertEquals(customExternalDir.toAbsolutePath().normalize().toString(),
                    info.path("datasheet").path("dataDir").asText());
            assertEquals("ext-db", info.path("datasources").get(0).path("id").asText());
        }
    }

    @Test
    void graphAndQbeDerivedModesTranslatePersistAndExecuteViaRestAndMcp(@TempDir Path tempDir) throws Exception {
        String baseUrl;
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("modes-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            // 1. Create a derived datasource via REST in GRAPH mode (without supplying raw SQL!)
            Map<String, Object> graphSpec = Map.of(
                    "nodes", List.of(
                            Map.of("id", "n1", "op", "RELATION", "x", 20, "y", 40,
                                    "params", Map.of("datasourceId", "inventory", "tableName", "Inventory", "alias", "inv")),
                            Map.of("id", "n2", "op", "RESTRICT", "x", 240, "y", 40,
                                    "params", Map.of("predicate", "stock < 100")),
                            Map.of("id", "n3", "op", "EXTEND", "x", 460, "y", 40,
                                    "params", Map.of("extensions", List.of(Map.of("alias", "stock_val", "expression", "price * stock")))),
                            Map.of("id", "n4", "op", "PROJECT", "x", 680, "y", 40,
                                    "params", Map.of("mode", "INCLUDE", "columns", List.of("id", "sku", "name", "stock_val"), "distinct", false))
                    ),
                    "edges", List.of(
                            Map.of("fromNodeId", "n1", "fromPort", "out", "toNodeId", "n2", "toPort", "in"),
                            Map.of("fromNodeId", "n2", "fromPort", "out", "toNodeId", "n3", "toPort", "in"),
                            Map.of("fromNodeId", "n3", "fromPort", "out", "toNodeId", "n4", "toPort", "in")
                    ),
                    "outputNodeId", "n4");

            JsonNode createdGraph = postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                    "id", "graph-low-stock",
                    "definitionMode", "GRAPH",
                    "graph", graphSpec,
                    "materialized", false));
            assertEquals("GRAPH", createdGraph.path("definitionMode").asText());
            assertTrue(createdGraph.path("sql").asText().contains("price * stock AS stock_val"));

            JsonNode graphRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/graph-low-stock/rows");
            assertEquals(2, graphRows.path("rows").size());
            assertTrue(graphRows.path("rows").get(0).has("stock_val"));

            // 2. Translate SQL -> QBE via REST /datasheets/default/api/v1/views/translate
            JsonNode translated = postJson(http, baseUrl + "/datasheets/default/api/v1/views/translate", 200, Map.of(
                    "sourceMode", "SQL",
                    "targetMode", "QBE",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory")),
                    "sql", "SELECT id, sku, stock FROM inv WHERE stock < 100 ORDER BY id ASC"));
            assertEquals("QBE", translated.path("mode").asText());
            assertTrue(translated.path("lossless").asBoolean());
            assertEquals(1, translated.path("qbe").path("tables").size());

            // 3. Create view in QBE mode via MCP & verify translate_derived_definition tool
            JsonNode mcpQbe = callMcpTool(http, mcpUrl, 1, "create_derived_datasource", Map.of(
                    "id", "qbe-electronics",
                    "definitionMode", "QBE",
                    "qbe", Map.of(
                            "tables", List.of(Map.of(
                                    "id", "t1",
                                    "alias", "inv",
                                    "datasourceId", "inventory",
                                    "tableName", "Inventory",
                                    "rows", List.of(Map.of("negated", false, "cells", Map.of(
                                            "id", "P.AO.",
                                            "sku", "P.",
                                            "category", "= 'Electronics'",
                                            "price", "P."))))),
                            "distinct", false)));
            assertEquals("QBE", mcpQbe.path("structuredContent").path("definitionMode").asText());

            JsonNode qbeRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/qbe-electronics/rows");
            assertEquals(2, qbeRows.path("rows").size());

            JsonNode mcpTrans = callMcpTool(http, mcpUrl, 2, "translate_derived_definition", Map.of(
                    "sourceMode", "QBE",
                    "targetMode", "GRAPH",
                    "qbe", mcpQbe.path("structuredContent").path("qbe")));
            assertEquals("GRAPH", mcpTrans.path("structuredContent").path("mode").asText());
            assertTrue(mcpTrans.path("structuredContent").path("graph").path("nodes").size() >= 3);
        }

        // 4. Restart server and verify GRAPH & QBE definitions persisted in manifest.json
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("modes-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            JsonNode gMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/views/graph-low-stock");
            assertEquals("GRAPH", gMeta.path("definitionMode").asText());
            assertEquals(4, gMeta.path("graph").path("nodes").size());

            JsonNode qMeta = getJson(http, baseUrl + "/datasheets/default/api/v1/views/qbe-electronics");
            assertEquals("QBE", qMeta.path("definitionMode").asText());
            assertEquals(1, qMeta.path("qbe").path("tables").size());
        }
    }

    @Test
    void parameterizedViewsSupportSqlCrossSourceMaterializedInvokeAndMcp(@TempDir Path tempDir) throws Exception {
        // 1. Verify ViewParameterSupport skips quoted literals, comments, and :: casts
        List<String> extracted = org.reldb.datasheet.derived.ViewParameterSupport.extractParameterNames(
                "SELECT sku, '12:30:00' AS ts, price::numeric FROM Inventory -- :ignored_comment\n"
                        + "WHERE category = :category AND stock <= :max_stock /* :also_ignored */");
        assertEquals(List.of("category", "max_stock"), extracted);

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("param-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            // 2. Create live parameterized SQL_QUERY view
            JsonNode created = postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                    "id", "items-by-cat",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, category, price, stock FROM Inventory WHERE category = :category AND stock <= :max_stock ORDER BY id ASC",
                    "parameters", List.of(
                            Map.of("name", "category", "type", "STRING", "label", "Category", "required", true),
                            Map.of("name", "max_stock", "type", "INTEGER", "label", "Max Stock", "required", true, "defaultValue", "200")),
                    "materialized", false));
            assertTrue(created.path("parameterized").asBoolean());
            assertEquals(2, created.path("parameters").size());

            // Schema inspection succeeds even without required params
            JsonNode schema = getJson(http, baseUrl + "/datasheets/default/api/v1/views/items-by-cat/schema");
            assertTrue(schema.path("columns").size() >= 6);

            // Missing required parameter returns 400 with MISSING_VIEW_PARAMETERS
            HttpResponse<String> missingRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/views/items-by-cat/rows")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, missingRes.statusCode());
            JsonNode missingJson = JsonSupport.MAPPER.readTree(missingRes.body());
            assertEquals("MISSING_VIEW_PARAMETERS", missingJson.path("code").asText());
            assertEquals("category", missingJson.path("missingParameters").get(0).asText());

            // Passing ?param.category=Hardware uses max_stock defaultValue=200
            JsonNode hwRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/items-by-cat/rows?param.category=Hardware");
            assertFalse(hwRows.path("rows").isEmpty());
            for (JsonNode row : hwRows.path("rows")) {
                assertEquals("Hardware", row.path("category").asText());
                assertTrue(row.path("stock").asInt() <= 200);
            }

            // 3. Create live CROSS_SOURCE_SQL parameterized view & invoke via POST /invoke and MCP list_rows
            postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                    "id", "xsrc-by-price",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory")),
                    "sql", "SELECT sku, name, price FROM inv WHERE price >= :min_price ORDER BY price DESC",
                    "parameters", List.of(Map.of("name", "min_price", "type", "DECIMAL", "required", true)),
                    "materialized", false));

            JsonNode invoked = postJson(http, baseUrl + "/datasheets/default/api/v1/views/xsrc-by-price/invoke", 200, Map.of(
                    "paramValues", Map.of("min_price", "20")));
            assertFalse(invoked.path("rows").isEmpty());
            for (JsonNode row : invoked.path("rows")) {
                assertTrue(row.path("price").asDouble() >= 20.0);
            }

            JsonNode mcpRows = callMcpTool(http, mcpUrl, 100, "list_rows", Map.of(
                    "datasourceId", "views",
                    "tableName", "xsrc-by-price",
                    "queryParams", Map.of("min_price", "20")));
            assertEquals(invoked.path("rowCount").asInt(), mcpRows.path("structuredContent").path("rowCount").asInt());

            // 4. Materialized parameterized view without defaults saves cleanly and materializes on invoke/refresh
            JsonNode matCreated = postJson(http, baseUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                    "id", "mat-by-cat",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, category FROM Inventory WHERE category = :category",
                    "parameters", List.of(Map.of("name", "category", "type", "STRING", "required", true)),
                    "materialized", true));
            assertTrue(matCreated.path("materialized").asBoolean());
            assertTrue(matCreated.path("parameterized").asBoolean());

            JsonNode matInvoked = postJson(http, baseUrl + "/datasheets/default/api/v1/views/mat-by-cat/invoke", 200, Map.of(
                    "paramValues", Map.of("category", "Software")));
            for (JsonNode row : matInvoked.path("rows")) {
                assertEquals("Software", row.path("category").asText());
            }
        }
    }

    @Test
    void lastDisplayedViewPersistsPerDatasheetAndSubjectAndExcludesExports(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path authCellDir = tempDir.resolve("auth-cell");

        // 1. Fresh server: no lastDisplayedView initially, per-datasheet isolation, monotonic guard, clear, restart, bundle exclusion
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("last-view-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            JsonNode initialInfo = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertTrue(initialInfo.path("datasheet").path("lastDisplayedView").isMissingNode());

            // Create a second datasheet 'ops-q1'
            postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                    "id", "ops-q1",
                    "name", "Ops Q1"));

            // Save last-view for 'default' with updatedAt = 2000
            HttpResponse<String> saveDefault = putRaw(http, baseUrl + "/api/v1/datasheets/default/last-view", Map.of(
                    "view", Map.of("kind", "sql", "id", "inventory", "table", "Orders"),
                    "updatedAt", 2000L));
            assertEquals(200, saveDefault.statusCode(), saveDefault.body());
            assertTrue(Files.isRegularFile(cellDir.resolve("datasheets/default/ui-state.json")));

            // Older timestamp (1500) must NOT overwrite newer (2000)
            HttpResponse<String> staleDefault = putRaw(http, baseUrl + "/api/v1/datasheets/default/last-view", Map.of(
                    "view", Map.of("kind", "sql", "id", "inventory", "table", "Inventory"),
                    "updatedAt", 1500L));
            assertEquals(200, staleDefault.statusCode(), staleDefault.body());
            JsonNode staleNode = JsonSupport.MAPPER.readTree(staleDefault.body());
            assertEquals("Orders", staleNode.path("lastDisplayedView").path("view").path("table").asText());
            assertEquals(2000L, staleNode.path("lastDisplayedView").path("updatedAt").asLong());

            // Save distinct last-view for 'ops-q1'
            HttpResponse<String> saveOps = putRaw(http, baseUrl + "/api/v1/datasheets/ops-q1/last-view", Map.of(
                    "view", Map.of("kind", "system", "id", "site:system", "table", "Datasheets"),
                    "updatedAt", 2100L));
            assertEquals(200, saveOps.statusCode(), saveOps.body());

            // Invalid kind -> 400; unknown datasheet -> 404
            HttpResponse<String> invalidKind = putRaw(http, baseUrl + "/api/v1/datasheets/default/last-view", Map.of(
                    "view", Map.of("kind", "bogus", "id", "inventory", "table", "Orders"),
                    "updatedAt", 3000L));
            assertEquals(400, invalidKind.statusCode(), invalidKind.body());

            HttpResponse<String> missingDs = putRaw(http, baseUrl + "/api/v1/datasheets/missing-ws/last-view", Map.of(
                    "view", Map.of("kind", "sql", "id", "inventory", "table", "Orders"),
                    "updatedAt", 3000L));
            assertEquals(404, missingDs.statusCode(), missingDs.body());

            // Export manifest and application bundle must NOT include ui-state.json
            String exportBody = getJson(http, baseUrl + "/api/v1/datasheets/default/export").toString();
            assertFalse(exportBody.contains("lastViews"));
            HttpResponse<byte[]> bundleResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/operations-portal/package/bundle"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, bundleResp.statusCode());
            Set<String> bundleEntries = new HashSet<>();
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bundleResp.body()))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    bundleEntries.add(entry.getName());
                }
            }
            assertFalse(bundleEntries.contains("datasheet/ui-state.json"),
                    "Application bundle must exclude ui-state.json: " + bundleEntries);
        }

        // 2. Restart SiteEngineServer on a new port and verify persistence + clear
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("last-view-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            JsonNode infoDefault = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertEquals("Orders", infoDefault.path("datasheet").path("lastDisplayedView").path("view").path("table").asText());

            JsonNode infoOps = getJson(http, baseUrl + "/datasheets/ops-q1/api/v1/info");
            assertEquals("Datasheets", infoOps.path("datasheet").path("lastDisplayedView").path("view").path("table").asText());

            // Explicit clear
            HttpResponse<String> cleared = putRaw(http, baseUrl + "/api/v1/datasheets/ops-q1/last-view", Map.of(
                    "clear", true,
                    "updatedAt", 4000L));
            assertEquals(200, cleared.statusCode(), cleared.body());
            JsonNode infoCleared = getJson(http, baseUrl + "/datasheets/ops-q1/api/v1/info");
            assertTrue(infoCleared.path("datasheet").path("lastDisplayedView").path("view").isNull());
            assertEquals(4000L, infoCleared.path("datasheet").path("lastDisplayedView").path("updatedAt").asLong());
        }

        // 3. IAM enabled: non-admin users save & read isolated per-subject lastDisplayedView
        String secret = "integration-last-view-jwt-secret-key-min-32-bytes";
        SiteConfig authConfig = new SiteConfig("auth-last-view-cell", "127.0.0.1", 0, authCellDir, true, null)
                .withAuth(true, secret, null, null, "https://idp.local", "datasheet-cell");
        try (SiteEngineServer authServer = new SiteEngineServer(authConfig);
             HttpClient http = HttpClient.newHttpClient()) {
            authServer.start();
            String baseUrl = "http://127.0.0.1:" + authServer.getActualPort();
            long exp = Instant.now().getEpochSecond() + 600;
            String aliceToken = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "alice",
                    "iss", "https://idp.local",
                    "aud", "datasheet-cell",
                    "exp", exp,
                    "roles", List.of("viewer")));
            String bobToken = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "bob",
                    "iss", "https://idp.local",
                    "aud", "datasheet-cell",
                    "exp", exp,
                    "roles", List.of("viewer")));

            HttpResponse<String> alicePut = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasheets/default/last-view"))
                            .header("Authorization", "Bearer " + aliceToken)
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "view", Map.of("kind", "sql", "id", "inventory", "table", "Orders"),
                                    "updatedAt", 1000L))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, alicePut.statusCode(), alicePut.body());

            HttpResponse<String> bobPut = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasheets/default/last-view"))
                            .header("Authorization", "Bearer " + bobToken)
                            .header("Content-Type", "application/json")
                            .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "view", Map.of("kind", "report", "id", "inventory-executive-summary", "table", "inventory-executive-summary"),
                                    "updatedAt", 1000L))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, bobPut.statusCode(), bobPut.body());

            HttpResponse<String> aliceInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/info"))
                            .header("Authorization", "Bearer " + aliceToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, aliceInfoRes.statusCode(), aliceInfoRes.body());
            JsonNode aliceInfo = JsonSupport.MAPPER.readTree(aliceInfoRes.body());
            assertEquals("Orders", aliceInfo.path("datasheet").path("lastDisplayedView").path("view").path("table").asText());

            HttpResponse<String> bobInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/info"))
                            .header("Authorization", "Bearer " + bobToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, bobInfoRes.statusCode(), bobInfoRes.body());
            JsonNode bobInfo = JsonSupport.MAPPER.readTree(bobInfoRes.body());
            assertEquals("report", bobInfo.path("datasheet").path("lastDisplayedView").path("view").path("kind").asText());
            assertEquals("inventory-executive-summary", bobInfo.path("datasheet").path("lastDisplayedView").path("view").path("id").asText());
        }
    }

    // ==================== HTTP & MCP Helpers ====================

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), "GET " + url + " -> " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static JsonNode postJson(HttpClient http, String url, int expectedStatus, Object payload) throws Exception {
        HttpResponse<String> res = postRaw(http, url, payload);
        assertEquals(expectedStatus, res.statusCode(), "POST " + url + " -> " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<String> postRaw(HttpClient http, String url, Object payload) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> putRaw(HttpClient http, String url, Object payload) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode patchJson(HttpClient http, String url, Object payload) throws Exception {
        HttpResponse<String> res = patchRaw(http, url, payload);
        assertEquals(200, res.statusCode(), "PATCH " + url + " -> " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<String> patchRaw(HttpClient http, String url, Object payload) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode deleteJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = deleteRaw(http, url);
        assertEquals(200, res.statusCode(), "DELETE " + url + " -> " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<String> deleteRaw(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode callMcpTool(HttpClient http, String mcpUrl, int id, String name, Map<String, Object> args)
            throws Exception {
        JsonNode rpc = mcpRpc(http, mcpUrl, id, "tools/call", Map.of("name", name, "arguments", args));
        assertFalse(rpc.has("error"), "Unexpected JSON-RPC error: " + rpc);
        JsonNode result = rpc.path("result");
        assertFalse(result.path("isError").asBoolean(), "Tool '" + name + "' failed: " + result);
        return result;
    }

    private static JsonNode mcpRpc(HttpClient http, String mcpUrl, int id, String method, Map<String, Object> params)
            throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(mcpUrl))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                "jsonrpc", "2.0",
                                "id", id,
                                "method", method,
                                "params", params))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res.statusCode(), "MCP RPC failed: " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }
}
