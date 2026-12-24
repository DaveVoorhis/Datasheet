package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end integration tests for renaming all 5 datasource types (SQL, REST, DS, VIEW, GIT),
 * automatic internal reference updates, Datasheet rename history persistence, and HTTP 410 Gone /
 * MCP advisories for stale external references.
 */
class DatasourceRenameIntegrationTest {

    @Test
    void renamesAllDatasourceTypesUpdatesAllReferencesPersistsAndAdvisesExternalCallers(@TempDir Path tempDir)
            throws Exception {
        Path providerDir = tempDir.resolve("provider-cell");
        Path consumerDir = tempDir.resolve("consumer-cell");
        Files.createDirectories(providerDir);
        Files.createDirectories(consumerDir);

        HttpServer mockRest = startMockRestServer();
        String mockRestUrl = "http://127.0.0.1:" + mockRest.getAddress().getPort();
        String providerUrl;

        try {
            try (CellEngineServer provider = new CellEngineServer(
                    new CellConfig("provider-cell", "127.0.0.1", 0, providerDir, true, null));
                 HttpClient http = HttpClient.newHttpClient()) {
                provider.start();
                providerUrl = "http://127.0.0.1:" + provider.getActualPort();
                String mcpUrl = providerUrl + "/mcp";

                // 1. Register REST datasource 'rest:crm'
                postJson(http, providerUrl + "/datasheets/default/api/v1/rest", 201, Map.of(
                        "id", "crm",
                        "baseUrl", mockRestUrl,
                        "authType", "NONE",
                        "resources", List.of(Map.of(
                                "name", "Orders",
                                "listPath", "/orders",
                                "primaryKeyField", "orderId"))));

                // 2. Create Views referencing SQL (inventory), REST (rest:crm), Graph, QBE, and materialized VIEW
                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "sql-low-stock",
                        "kind", "SQL_QUERY",
                        "sourceDatasourceId", "inventory",
                        "sql", "SELECT id, sku, stock FROM Inventory WHERE stock < 200",
                        "materialized", false,
                        "refresh", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "cross-inv-crm",
                        "kind", "CROSS_SOURCE_SQL",
                        "inputs", List.of(
                                Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory"),
                                Map.of("alias", "ord", "datasourceId", "rest:crm", "tableName", "Orders")),
                        "sql", "SELECT inv.sku, ord.status FROM inv JOIN ord ON inv.sku = ord.sku",
                        "materialized", false,
                        "refresh", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "graph-inv",
                        "kind", "CROSS_SOURCE_SQL",
                        "definitionMode", "GRAPH",
                        "graph", Map.of(
                                "nodes", List.of(
                                        Map.of("id", "n1", "op", "RELATION", "x", 20, "y", 20,
                                                "params", Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory")),
                                        Map.of("id", "n2", "op", "PROJECT", "x", 220, "y", 20,
                                                "params", Map.of("columns", List.of("inv.id", "inv.sku")))),
                                "edges", List.of(Map.of(
                                        "id", "e1",
                                        "fromNodeId", "n1",
                                        "fromPort", "out",
                                        "toNodeId", "n2",
                                        "toPort", "in")),
                                "outputNodeId", "n2"),
                        "inputs", List.of(Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory")),
                        "sql", "SELECT inv.id, inv.sku FROM inv",
                        "materialized", false,
                        "refresh", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "qbe-inv",
                        "kind", "CROSS_SOURCE_SQL",
                        "definitionMode", "QBE",
                        "qbe", Map.of(
                                "tables", List.of(Map.of(
                                        "id", "t1",
                                        "alias", "inv",
                                        "datasourceId", "inventory",
                                        "tableName", "Inventory",
                                        "columns", List.of("id", "sku"),
                                        "outerJoin", false,
                                        "rows", List.of())),
                                "computedColumns", List.of(Map.of(
                                        "alias", "sku",
                                        "expression", "inv.sku",
                                        "include", true)),
                                "conditionBox", List.of(),
                                "distinct", false),
                        "inputs", List.of(Map.of("alias", "inv", "datasourceId", "inventory", "tableName", "Inventory")),
                        "sql", "SELECT inv.sku FROM inv",
                        "materialized", false,
                        "refresh", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "mat-summary",
                        "kind", "SQL_QUERY",
                        "sourceDatasourceId", "inventory",
                        "sql", "SELECT id, sku, stock FROM Inventory",
                        "primaryKeyColumn", "id",
                        "materialized", true,
                        "refresh", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                        "id", "downstream-mat",
                        "kind", "CROSS_SOURCE_SQL",
                        "inputs", List.of(Map.of("alias", "ms", "datasourceId", "views", "tableName", "mat-summary")),
                        "sql", "SELECT sku, stock FROM ms",
                        "materialized", false,
                        "refresh", true));

                // 3. Create Shared resources, Custom Endpoint, Lookup, and Liquibase table migration on inventory
                postJson(http, providerUrl + "/datasheets/default/api/v1/resources", 201, Map.of(
                        "datasourceId", "inventory",
                        "resourceName", "shared-inv",
                        "includedTables", List.of("Inventory"),
                        "readOnly", false,
                        "allowQuery", true,
                        "enabled", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/resources", 201, Map.of(
                        "datasourceId", "views",
                        "resourceName", "shared-mat",
                        "includedTables", List.of("mat-summary"),
                        "readOnly", true,
                        "allowQuery", false,
                        "enabled", true));

                postJson(http, providerUrl + "/datasheets/default/api/v1/endpoints", 201, Map.of(
                        "endpointId", "ep-inv-check",
                        "method", "GET",
                        "pathTemplate", "/custom/inv/:sku",
                        "handlerKind", "SQL",
                        "datasourceId", "inventory",
                        "gitRepo", "ops-policies",
                        "sqlTemplate", "SELECT * FROM Inventory WHERE sku = :sku",
                        "description", "Check by SKU"));

                // Upsert Lookup targeting inventory and referencing git:ops-policies
                HttpResponse<String> lkpRes = http.send(
                        HttpRequest.newBuilder(URI.create(providerUrl + "/datasheets/default/api/v1/lookups"))
                                .header("Content-Type", "application/json")
                                .PUT(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                        "datasourceId", "inventory",
                                        "tableName", "Inventory",
                                        "columnName", "category",
                                        "sourceType", "TABLE",
                                        "allowCustomValue", true,
                                        "targetDatasourceId", "inventory",
                                        "targetTable", "Inventory",
                                        "valueColumn", "category",
                                        "displayColumns", List.of("category"),
                                        "gitRepo", "ops-policies"))))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, lkpRes.statusCode(), lkpRes.body());

                // Trigger a DDL migration so db/migrations/inventory exists
                postJson(http, providerUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/columns", 201, Map.of(
                        "name", "notes",
                        "datasheetType", "STRING",
                        "nullable", true));
                assertTrue(Files.exists(providerDir.resolve("datasheets/default/migrations/inventory")));

                // 4. Rename SQL: inventory -> warehouse-db, then chained warehouse-db -> core-db (via MCP tool)
                JsonNode sqlRename = postJson(http, providerUrl + "/datasheets/default/api/v1/datasources/inventory/rename", 200,
                        Map.of("newId", "warehouse-db"));
                assertEquals("warehouse-db", sqlRename.path("newId").asText());
                assertTrue(sqlRename.path("updatedReferences").path("total").asInt() >= 6);

                JsonNode mcpSqlRename = callMcpTool(http, mcpUrl, 1, "rename_datasource", Map.of(
                        "oldId", "warehouse-db",
                        "newId", "core-db"));
                assertEquals("core-db", mcpSqlRename.path("structuredContent").path("newId").asText());

                // Verify migration folder moved to core-db
                assertFalse(Files.exists(providerDir.resolve("datasheets/default/migrations/inventory")));
                assertTrue(Files.exists(providerDir.resolve("datasheets/default/migrations/core-db")));

                // Verify SQL queries & views & custom endpoint still work under 'core-db'
                JsonNode coreRows = getJson(http, providerUrl + "/datasheets/default/api/v1/datasources/core-db/tables/Inventory/rows");
                assertEquals(4, coreRows.path("rows").size());
                JsonNode epRows = getJson(http, providerUrl + "/datasheets/default/endpoints/custom/inv/SKU-1001");
                assertEquals(1, epRows.path("rows").size());

                // Verify Graph & QBE views updated their datasourceId to core-db
                JsonNode graphMeta = getJson(http, providerUrl + "/datasheets/default/api/v1/views/graph-inv");
                assertEquals("core-db", graphMeta.path("graph").path("nodes").get(0).path("params").path("datasourceId").asText());
                JsonNode qbeMeta = getJson(http, providerUrl + "/datasheets/default/api/v1/views/qbe-inv");
                assertEquals("core-db", qbeMeta.path("qbe").path("tables").get(0).path("datasourceId").asText());

                // 5. Rename REST: crm -> crm-v2
                JsonNode restRename = postJson(http, providerUrl + "/datasheets/default/api/v1/rest/crm/rename", 200,
                        Map.of("newId", "crm-v2"));
                assertEquals("rest:crm-v2", restRename.path("newId").asText());
                JsonNode crossRows = getJson(http, providerUrl + "/datasheets/default/api/v1/views/cross-inv-crm/rows");
                assertEquals(2, crossRows.path("rows").size());

                // 6. Rename Materialized VIEW: mat-summary -> exec-summary (verifies DB/table rename + downstream view + exposed resource)
                JsonNode viewRename = postJson(http, providerUrl + "/datasheets/default/api/v1/views/mat-summary/rename", 200,
                        Map.of("newId", "exec-summary"));
                assertEquals("views/exec-summary", viewRename.path("newId").asText());
                assertTrue(Files.exists(providerDir.resolve("datasheets/default/derived/exec-summary.db")));
                assertFalse(Files.exists(providerDir.resolve("datasheets/default/derived/mat-summary.db")));

                JsonNode execRows = getJson(http, providerUrl + "/datasheets/default/api/v1/views/exec-summary/rows");
                assertEquals(4, execRows.path("rows").size());
                JsonNode downstreamRows = getJson(http, providerUrl + "/datasheets/default/api/v1/views/downstream-mat/rows");
                assertEquals(4, downstreamRows.path("rows").size());

                JsonNode resInfo = getJson(http, providerUrl + "/datasheets/default/api/v1/resources");
                JsonNode sharedMat = findInArray(resInfo.path("resources"), "resourceName", "shared-mat");
                assertEquals("exec-summary", sharedMat.path("includedTables").get(0).asText());
                JsonNode sharedInv = findInArray(resInfo.path("resources"), "resourceName", "shared-inv");
                assertEquals("core-db", sharedInv.path("datasourceId").asText());

                // 7. Rename GIT: canonical 'code' is rejected; 'ops-policies' -> 'pricing-logic' succeeds
                HttpResponse<String> codeRenameAttempt = http.send(
                        HttpRequest.newBuilder(URI.create(providerUrl + "/datasheets/default/api/v1/logic/repos/code/rename"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of("newId", "code-v2"))))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(400, codeRenameAttempt.statusCode(), codeRenameAttempt.body());

                JsonNode gitRename = postJson(http, providerUrl + "/datasheets/default/api/v1/logic/repos/ops-policies/rename", 200,
                        Map.of("newId", "pricing-logic"));
                assertEquals("git:pricing-logic", gitRename.path("newId").asText());
                JsonNode hooksRes = getJson(http, providerUrl + "/datasheets/default/api/v1/logic/hooks");
                JsonNode priceHook = findInArray(hooksRes.path("hooks"), "hookId", "hook-price-guard");
                assertEquals("core-db", priceHook.path("datasourceId").asText());

                // Verify Lookups updated both datasourceId/targetDatasourceId -> core-db and gitRepo -> pricing-logic
                JsonNode lkpsRes = getJson(http, providerUrl + "/datasheets/default/api/v1/lookups");
                JsonNode firstLkp = null;
                for (JsonNode lkp : lkpsRes.path("lookups")) {
                    if ("pricing-logic".equals(lkp.path("gitRepo").asText())) {
                        firstLkp = lkp;
                        break;
                    }
                }
                assertNotNull(firstLkp, "Expected renamed lookup referencing gitRepo='pricing-logic': " + lkpsRes);
                assertEquals("core-db", firstLkp.path("datasourceId").asText());
                assertEquals("core-db", firstLkp.path("targetDatasourceId").asText());
                assertEquals("pricing-logic", firstLkp.path("gitRepo").asText());

                // Verify datasheet info exposes datasourceRenames (including collapsed inventory -> core-db)
                JsonNode cellInfo = getJson(http, providerUrl + "/datasheets/default/api/v1/info");
                JsonNode updatedEndpoint = findInArray(cellInfo.path("endpoints"), "endpointId", "ep-inv-check");
                assertEquals("core-db", updatedEndpoint.path("datasourceId").asText());
                assertEquals("pricing-logic", updatedEndpoint.path("gitRepo").asText());
                JsonNode renamesArr = cellInfo.path("datasourceRenames");
                assertEquals("core-db", findRenameNewId(renamesArr, "inventory"));
                assertEquals("core-db", findRenameNewId(renamesArr, "warehouse-db"));
                assertEquals("rest:crm-v2", findRenameNewId(renamesArr, "rest:crm"));
                assertEquals("views/exec-summary", findRenameNewId(renamesArr, "views/mat-summary"));
                assertEquals("git:pricing-logic", findRenameNewId(renamesArr, "git:ops-policies"));

                // 8. Verify HTTP 410 Gone external reference advisories on REST endpoints
                assertRenamedGone(http, providerUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", "core-db");
                assertRenamedGone(http, providerUrl + "/datasheets/default/api/v1/datasources/warehouse-db/tables/Inventory/rows", "core-db");
                assertRenamedGone(http, providerUrl + "/datasheets/default/api/v1/rest/crm/resources/Orders/rows", "rest:crm-v2");
                assertRenamedGone(http, providerUrl + "/datasheets/default/api/v1/views/mat-summary/rows", "views/exec-summary");
                assertRenamedGone(http, providerUrl + "/datasheets/default/api/v1/logic/repos/ops-policies/files", "git:pricing-logic");

                // 9. Verify MCP tool & resource advisories for old renamed names
                JsonNode coreTablesTool = callMcpTool(http, mcpUrl, 2, "list_tables", Map.of("datasourceId", "core-db"));
                assertTrue(coreTablesTool.toString().contains("Inventory"));

                JsonNode staleToolRpc = mcpRpc(http, mcpUrl, 3, "tools/call", Map.of(
                        "name", "list_tables",
                        "arguments", Map.of("datasourceId", "inventory")));
                JsonNode staleToolRes = staleToolRpc.path("result");
                assertTrue(staleToolRes.path("isError").asBoolean());
                String staleToolText = staleToolRes.path("content").get(0).path("text").asText();
                assertTrue(staleToolText.contains("DATASOURCE_RENAMED") && staleToolText.contains("core-db"), staleToolText);

                JsonNode staleResRpc = mcpRpc(http, mcpUrl, 4, "resources/read",
                        Map.of("uri", "ds://provider-cell/datasheets/default/views/mat-summary"));
                assertTrue(staleResRpc.has("error"), "Expected MCP resource error: " + staleResRpc);
                assertTrue(staleResRpc.path("error").path("message").asText().contains("exec-summary"),
                        staleResRpc.toString());

                // 10. Consumer peer Cell: 410 advisory over ds://, plus DS (ds:) rename on consumer
                try (CellEngineServer consumer = new CellEngineServer(
                        new CellConfig("consumer-cell", "127.0.0.1", 0, consumerDir, false, null))) {
                    consumer.start();
                    String consumerUrl = "http://127.0.0.1:" + consumer.getActualPort();

                    // Consumer queries stale ds:// URI pointing at old SQL name 'inventory' -> 410 Gone advisory
                    HttpResponse<String> stalePreview = postRaw(http, consumerUrl + "/datasheets/default/api/v1/ds/preview", Map.of(
                            "resourceUri", "ds://provider-cell/datasheets/default/inventory/Inventory",
                            "peerBaseUrl", providerUrl));
                    assertEquals(410, stalePreview.statusCode(), stalePreview.body());
                    JsonNode stalePreviewJson = JsonSupport.MAPPER.readTree(stalePreview.body());
                    assertEquals("DATASOURCE_RENAMED", stalePreviewJson.path("code").asText());
                    assertEquals("core-db", stalePreviewJson.path("newId").asText());

                    // Consumer links valid ds://provider-cell/resources/shared-inv, creates a view, then renames ds:peer-feed -> ds:catalog-feed
                    postJson(http, consumerUrl + "/datasheets/default/api/v1/ds", 201, Map.of(
                            "id", "peer-feed",
                            "resourceUri", "ds://provider-cell/datasheets/default/resources/shared-inv",
                            "peerBaseUrl", providerUrl));
                    postJson(http, consumerUrl + "/datasheets/default/api/v1/views", 201, Map.of(
                            "id", "consumer-view",
                            "kind", "SQL_QUERY",
                            "sourceDatasourceId", "ds:peer-feed",
                            "sql", "SELECT sku FROM Inventory",
                            "materialized", false,
                            "refresh", true));

                    JsonNode dsRename = postJson(http, consumerUrl + "/datasheets/default/api/v1/ds/peer-feed/rename", 200,
                            Map.of("newId", "catalog-feed"));
                    assertEquals("ds:catalog-feed", dsRename.path("newId").asText());
                    JsonNode cvRows = getJson(http, consumerUrl + "/datasheets/default/api/v1/views/consumer-view/rows");
                    assertEquals(4, cvRows.path("rows").size());
                    assertRenamedGone(http, consumerUrl + "/datasheets/default/api/v1/ds/peer-feed/tables/Inventory/rows", "ds:catalog-feed");
                }
            }

            // 11. Restart provider Cell and verify renames, updated references, and advisories survive restart
            try (CellEngineServer restarted = new CellEngineServer(
                    new CellConfig("provider-cell", "127.0.0.1", 0, providerDir, true, null));
                 HttpClient http = HttpClient.newHttpClient()) {
                restarted.start();
                String restartedUrl = "http://127.0.0.1:" + restarted.getActualPort();

                JsonNode infoAfterRestart = getJson(http, restartedUrl + "/datasheets/default/api/v1/info");
                assertEquals("core-db", findRenameNewId(infoAfterRestart.path("datasourceRenames"), "inventory"));
                assertEquals("views/exec-summary", findRenameNewId(infoAfterRestart.path("datasourceRenames"), "views/mat-summary"));
                assertEquals(4, getJson(http, restartedUrl + "/datasheets/default/api/v1/datasources/core-db/tables/Inventory/rows").path("rows").size());
                assertEquals(4, getJson(http, restartedUrl + "/datasheets/default/api/v1/views/exec-summary/rows").path("rows").size());
                assertRenamedGone(http, restartedUrl + "/datasheets/default/api/v1/views/mat-summary/rows", "views/exec-summary");
            }
        } finally {
            mockRest.stop(0);
        }
    }

    private static void assertRenamedGone(HttpClient http, String url, String expectedNewId) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(410, res.statusCode(), "Expected 410 Gone for " + url + " -> " + res.body());
        JsonNode body = JsonSupport.MAPPER.readTree(res.body());
        assertEquals("DATASOURCE_RENAMED", body.path("code").asText());
        assertEquals(expectedNewId, body.path("newId").asText());
        assertTrue(body.path("advice").asText().contains(expectedNewId));
    }

    private static String findRenameNewId(JsonNode renamesArr, String oldId) {
        for (JsonNode n : renamesArr) {
            if (oldId.equalsIgnoreCase(n.path("oldId").asText())) {
                return n.path("newId").asText();
            }
        }
        return null;
    }

    private static JsonNode findInArray(JsonNode arr, String field, String expected) {
        for (JsonNode n : arr) {
            if (expected.equals(n.path(field).asText())) {
                return n;
            }
        }
        throw new AssertionError("Missing entry " + field + "=" + expected + " in " + arr);
    }

    private static HttpServer startMockRestServer() throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/orders", ex -> {
            byte[] bytes = "{\"rows\":[{\"orderId\":1,\"sku\":\"SKU-1001\",\"status\":\"OPEN\"},{\"orderId\":2,\"sku\":\"SKU-1002\",\"status\":\"SHIPPED\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        srv.start();
        return srv;
    }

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
        assertNotEquals("", res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }
}
