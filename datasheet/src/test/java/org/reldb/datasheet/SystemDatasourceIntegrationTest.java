package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class SystemDatasourceIntegrationTest {

    @Test
    void exposesAllSystemStructuresAndSupportsCrudPaginationHooksSharingAndMcp(@TempDir Path tempDir) throws Exception {
        HttpServer mockRest = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockRest.createContext("/items", ex -> {
            byte[] body = "[{\"id\":1,\"name\":\"Widget\"}]".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockRest.start();
        String mockBaseUrl = "http://127.0.0.1:" + mockRest.getAddress().getPort();

        try (SiteEngineServer cellA = new SiteEngineServer(new SiteConfig("sys-site-a", "127.0.0.1", 0, tempDir.resolve("a"), true, null));
             SiteEngineServer cellB = new SiteEngineServer(new SiteConfig("sys-site-b", "127.0.0.1", 0, tempDir.resolve("b"), false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // Seed a REST datasource (with authToken + operation) and a 2PC transaction
            HttpResponse<String> restReg = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/rest", Map.of(
                    "id", "ext-api",
                    "baseUrl", mockBaseUrl,
                    "authType", "BEARER",
                    "authToken", "super-secret-token-value",
                    "resources", List.of(Map.of(
                            "name", "Items",
                            "listPath", "/items",
                            "primaryKeyField", "id",
                            "readOnly", true)),
                    "operations", List.of(Map.of(
                            "name", "createItem",
                            "method", "POST",
                            "pathTemplate", "/items",
                            "description", "Create an external item"))));
            assertEquals(201, restReg.statusCode());

            HttpResponse<String> txRes = sendJson(http, "POST", baseA + "/api/v1/transactions", Map.of());
            assertEquals(201, txRes.statusCode());
            String txId = JsonSupport.MAPPER.readTree(txRes.body()).path("txId").asText();

            // 1. /datasheets/default/api/v1/info exposes systemDatasource and unified systemDatasources metadata
            HttpResponse<String> infoRes = sendGet(http, baseA + "/datasheets/default/api/v1/info");
            assertEquals(200, infoRes.statusCode());
            JsonNode infoJson = JsonSupport.MAPPER.readTree(infoRes.body());
            JsonNode sysSummary = infoJson.path("systemDatasource");
            assertEquals("site:system", sysSummary.path("id").asText());
            assertEquals("SYSTEM", sysSummary.path("kind").asText());
            assertTrue(sysSummary.path("system").asBoolean());
            int expectedSysTables = org.reldb.datasheet.system.SystemSchemas.virtualTables().size();
            assertEquals(expectedSysTables, sysSummary.path("tables").size());

            JsonNode sysList = infoJson.path("systemDatasources");
            assertEquals(4, sysList.size(), "Expected site:system, forms, applications, and reports under systemDatasources");
            Map<String, JsonNode> sysById = new java.util.LinkedHashMap<>();
            sysList.forEach(node -> sysById.put(node.path("id").asText(), node));
            assertTrue(sysById.containsKey("site:system"));
            assertTrue(sysById.containsKey("forms"));
            assertTrue(sysById.containsKey("applications"));
            assertTrue(sysById.containsKey("reports"));
            assertTrue(sysById.get("forms").path("system").asBoolean());
            assertEquals(4, sysById.get("forms").path("tables").size());
            assertFalse(sysById.get("forms").path("children").isEmpty());
            assertTrue(sysById.get("applications").path("system").asBoolean());
            assertEquals(4, sysById.get("applications").path("tables").size());
            assertFalse(sysById.get("applications").path("children").isEmpty());
            assertTrue(sysById.get("reports").path("system").asBoolean());
            assertEquals(5, sysById.get("reports").path("tables").size());
            assertFalse(sysById.get("reports").path("children").isEmpty());

            // 2. /api/v1/system/tables lists all virtual tables
            HttpResponse<String> tablesRes = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables");
            assertEquals(200, tablesRes.statusCode());
            JsonNode tablesJson = JsonSupport.MAPPER.readTree(tablesRes.body());
            assertEquals("site:system", tablesJson.path("datasourceId").asText());
            assertEquals("SYSTEM", tablesJson.path("sourceKind").asText());
            assertEquals(expectedSysTables, tablesJson.path("tables").size());
            assertTrue(tablesRes.body().contains("\"Types\""), tablesRes.body());
            assertTrue(tablesRes.body().contains("\"Mcp_Audit\""), tablesRes.body());

            // 3. Read virtual tables via uniform REST grid API and verify secret redaction
            String dsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Datasources/rows").body();
            assertTrue(dsBody.contains("inventory"));
            assertTrue(dsBody.contains("rest:ext-api"));
            assertTrue(dsBody.contains("git:code"));
            assertTrue(dsBody.contains("site:system"));
            assertFalse(dsBody.contains("super-secret-token-value"), "Secrets must never appear in Datasources table");
            Map<String, JsonNode> dsRowsById = new java.util.LinkedHashMap<>();
            JsonSupport.MAPPER.readTree(dsBody).path("rows").forEach(r -> dsRowsById.put(r.path("id").asText(), r));
            assertTrue(dsRowsById.get("site:system").path("system").asBoolean());
            assertTrue(dsRowsById.get("forms").path("system").asBoolean());
            assertTrue(dsRowsById.get("applications").path("system").asBoolean());
            assertTrue(dsRowsById.get("reports").path("system").asBoolean());

            String datasheetsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows").body();
            assertTrue(datasheetsBody.contains("\"id\":\"default\""));
            assertTrue(datasheetsBody.contains("\"isDefault\":true"));
            assertTrue(datasheetsBody.contains("\"loaded\":true"));
            assertTrue(datasheetsBody.contains("\"uri\":\"ds://"));
            assertFalse(datasheetsBody.contains("super-secret-token-value"), "Secrets must never appear in Datasheets table");

            String opsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Rest_Operations/rows").body();
            assertTrue(opsBody.contains("rest:ext-api:POST:createItem"));
            assertFalse(opsBody.contains("super-secret-token-value"), "Secrets must never appear in Rest_Operations table");

            String pluginsBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Plugins/rows").body();
            assertTrue(pluginsBody.contains("PriceGuardPlugin"));
            assertTrue(pluginsBody.contains("InventoryQuotePlugin"));

            String hooksBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Hooks/rows").body();
            assertTrue(hooksBody.contains("PriceGuardPlugin"));
            assertTrue(hooksBody.contains("Inventory"));

            String txTableBody = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Transactions/rows").body();
            assertTrue(txTableBody.contains(txId));

            // 4. Read-only system tables reject mutations with 403 Forbidden
            for (String roTable : List.of("Plugins", "Datasources", "Rest_Operations", "Transactions", "Mcp_Audit", "Pending_Changes")) {
                HttpResponse<String> rej = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/" + roTable + "/rows",
                        Map.of("id", "x"));
                assertEquals(403, rej.statusCode(), "Expected 403 for read-only table " + roTable);
            }

            // 5. Server-side pagination & filtering on Endpoints system table
            HttpResponse<String> page1Res = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Endpoints/rows?limit=3");
            assertEquals(200, page1Res.statusCode());
            QueryResult page1 = JsonSupport.MAPPER.readValue(page1Res.body(), QueryResult.class);
            assertEquals(3, page1.rowCount());
            assertTrue(page1.getPageInfo().hasMore());
            assertEquals(9L, page1.getPageInfo().totalCount());

            HttpResponse<String> page2Res = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Endpoints/rows?limit=3&cursor="
                    + page1.getPageInfo().nextCursor());
            assertEquals(200, page2Res.statusCode());
            QueryResult page2 = JsonSupport.MAPPER.readValue(page2Res.body(), QueryResult.class);
            assertEquals(3, page2.rowCount());
            assertTrue(page2.getPageInfo().hasPrev());

            HttpResponse<String> filteredRes = sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Endpoints/rows?filter=quotes&sortBy=endpointId&sortDir=DESC");
            assertEquals(200, filteredRes.statusCode());
            QueryResult filtered = JsonSupport.MAPPER.readValue(filteredRes.body(), QueryResult.class);
            assertTrue(filtered.rowCount() >= 1);
            assertTrue(filtered.getRows().stream().allMatch(r -> r.toString().toLowerCase().contains("quotes")));

            // 6. CRUD on writable system tables: Peers, Hooks, Exposed_Resources, Endpoints, Datasheets
            HttpResponse<String> addPeer = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/Peers/rows", Map.of(
                    "siteId", "peer-alpha",
                    "baseUrl", "http://127.0.0.1:18080"));
            assertEquals(201, addPeer.statusCode());
            assertEquals("APPROVED", JsonSupport.MAPPER.readTree(addPeer.body()).path("status").asText());

            HttpResponse<String> updPeer = sendJson(http, "PATCH", baseA + "/datasheets/default/api/v1/system/tables/Peers/rows/peer-alpha", Map.of(
                    "baseUrl", "http://127.0.0.1:18081"));
            assertEquals(200, updPeer.statusCode());
            assertEquals("http://127.0.0.1:18081",
                    cellA.getSiteRegistry().resolveBaseUrl("peer-alpha").orElse(null));

            // Self cell removal must be rejected
            HttpResponse<String> delSelf = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Peers/rows/sys-site-a");
            assertTrue(delSelf.statusCode() >= 400);

            HttpResponse<String> delPeer = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Peers/rows/peer-alpha");
            assertEquals(200, delPeer.statusCode());
            assertTrue(cellA.getSiteRegistry().resolveBaseUrl("peer-alpha").isEmpty());

            // Datasheets CRUD via site:system
            HttpResponse<String> addSheet = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows", Map.of(
                    "id", "sys-sheet",
                    "name", "System Created Sheet",
                    "description", "Created through site:system/Datasheets",
                    "isDefault", false));
            assertEquals(201, addSheet.statusCode());

            HttpResponse<String> updSheet = sendJson(http, "PATCH", baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows/sys-sheet", Map.of(
                    "name", "Renamed Sheet",
                    "isDefault", true));
            assertEquals(200, updSheet.statusCode());
            assertEquals("Renamed Sheet",
                    JsonSupport.MAPPER.readTree(updSheet.body()).path("row").path("name").asText());
            assertTrue(JsonSupport.MAPPER.readTree(updSheet.body()).path("row").path("isDefault").asBoolean());
            assertEquals("sys-sheet", cellA.getDatasheetManager().getDefaultDatasheetId());

            // Switch default back to 'default' so 'sys-sheet' can be deleted
            HttpResponse<String> switchBack = sendJson(http, "PATCH", baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows/default", Map.of(
                    "isDefault", true));
            assertEquals(200, switchBack.statusCode());
            assertEquals("default", cellA.getDatasheetManager().getDefaultDatasheetId());

            HttpResponse<String> delSheet = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows/sys-sheet");
            assertEquals(200, delSheet.statusCode());

            HttpResponse<String> delSoleSheet = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Datasheets/rows/default");
            assertTrue(delSoleSheet.statusCode() >= 400);

            // Hooks CRUD via site:system + verify schema reflects attachedPlugins on site:system!
            HttpResponse<String> addHook = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/Hooks/rows", Map.of(
                    "hookId", "sys-peer-guard",
                    "datasourceId", "site:system",
                    "tableName", "Peers",
                    "columnName", "baseUrl",
                    "pluginName", "PriceGuardPlugin"));
            assertEquals(201, addHook.statusCode());

            TableMetadata peersSchema = JsonSupport.MAPPER.readValue(
                    sendGet(http, baseA + "/datasheets/default/api/v1/system/tables/Peers/schema").body(),
                    TableMetadata.class);
            assertEquals(1, peersSchema.attachedPlugins().size());
            assertEquals("PriceGuardPlugin", peersSchema.attachedPlugins().getFirst().pluginId());

            HttpResponse<String> delHook = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Hooks/rows/sys-peer-guard");
            assertEquals(200, delHook.statusCode());

            // Exposed_Resources CRUD via site:system (expose site:system itself!)
            HttpResponse<String> addExp = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/Exposed_Resources/rows", Map.of(
                    "resourceName", "cell-system-feed",
                    "datasourceId", "site:system",
                    "description", "System metadata feed",
                    "includedTables", List.of("Datasources", "Datasheets", "Endpoints", "Peers"),
                    "readOnly", true,
                    "enabled", true));
            assertEquals(201, addExp.statusCode());

            // Endpoints CRUD via site:system
            HttpResponse<String> addEp = sendJson(http, "POST", baseA + "/datasheets/default/api/v1/system/tables/Endpoints/rows", Map.of(
                    "endpointId", "ep-sys-test",
                    "method", "GET",
                    "pathTemplate", "/sys-test/items",
                    "handlerKind", "SQL",
                    "datasourceId", "inventory",
                    "sqlTemplate", "SELECT sku, name FROM Inventory"));
            assertEquals(201, addEp.statusCode());
            assertTrue(cellA.getEndpointRegistry().findById("ep-sys-test").isPresent());
            HttpResponse<String> delEp = sendDelete(http, baseA + "/datasheets/default/api/v1/system/tables/Endpoints/rows/ep-sys-test");
            assertEquals(200, delEp.statusCode());
            assertTrue(cellA.getEndpointRegistry().findById("ep-sys-test").isEmpty());

            // 7. Cross-cell ds:// sharing of site:system! Cell B links ds://sys-site-a/datasheets/default/resources/cell-system-feed
            HttpResponse<String> linkRes = sendJson(http, "POST", baseB + "/datasheets/default/api/v1/ds", Map.of(
                    "id", "site-a-sys",
                    "resourceUri", "ds://sys-site-a/datasheets/default/resources/cell-system-feed",
                    "peerBaseUrl", baseA));
            assertEquals(201, linkRes.statusCode());

            HttpResponse<String> remoteRows = sendGet(http, baseB + "/datasheets/default/api/v1/ds/site-a-sys/tables/Datasources/rows");
            assertEquals(200, remoteRows.statusCode());
            assertTrue(remoteRows.body().contains("inventory"));
            assertTrue(remoteRows.body().contains("site:system"));

            // 8. MCP uniform tool + resource access on site:system
            String mcpUrl = baseA + "/mcp";
            HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-03-26",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "sys-test", "version", "1.0"))));
            assertEquals(200, initRes.statusCode());
            String sessionId = initRes.headers().firstValue("Mcp-Session-Id").orElse(null);
            assertNotNull(sessionId);
            postMcp(http, mcpUrl, sessionId, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

            JsonNode listedDs = callTool(http, mcpUrl, sessionId, 2, "list_datasources", Map.of());
            assertFalse(listedDs.path("isError").asBoolean());
            Map<String, JsonNode> mcpDsById = new java.util.LinkedHashMap<>();
            for (JsonNode item : listedDs.path("structuredContent").path("datasources")) {
                mcpDsById.put(item.path("id").asText(), item);
            }
            JsonNode sysEntry = mcpDsById.get("site:system");
            assertNotNull(sysEntry, "list_datasources must include site:system");
            assertTrue(sysEntry.path("system").asBoolean());
            assertEquals(expectedSysTables, sysEntry.path("tables").size());
            assertNotNull(mcpDsById.get("forms"), "list_datasources must include forms");
            assertTrue(mcpDsById.get("forms").path("system").asBoolean());
            assertNotNull(mcpDsById.get("applications"), "list_datasources must include applications");
            assertTrue(mcpDsById.get("applications").path("system").asBoolean());

            JsonNode listTables = callTool(http, mcpUrl, sessionId, 3, "list_tables", Map.of("datasourceId", "site:system"));
            assertFalse(listTables.path("isError").asBoolean());
            assertEquals(expectedSysTables, listTables.path("structuredContent").path("tables").size());

            JsonNode mcpInsPeer = callTool(http, mcpUrl, sessionId, 4, "insert_row", Map.of(
                    "datasourceId", "site:system",
                    "tableName", "Peers",
                    "values", Map.of("siteId", "mcp-peer", "baseUrl", "http://127.0.0.1:19000")));
            assertFalse(mcpInsPeer.path("isError").asBoolean());

            JsonNode mcpListPeers = callTool(http, mcpUrl, sessionId, 5, "list_rows", Map.of(
                    "datasourceId", "site:system",
                    "tableName", "Peers",
                    "filter", "mcp-peer"));
            assertEquals(1, mcpListPeers.path("structuredContent").path("rowCount").asInt());

            JsonNode mcpUpdPeer = callTool(http, mcpUrl, sessionId, 6, "update_row", Map.of(
                    "datasourceId", "site:system",
                    "tableName", "Peers",
                    "primaryKey", "mcp-peer",
                    "updates", Map.of("baseUrl", "http://127.0.0.1:19001")));
            assertFalse(mcpUpdPeer.path("isError").asBoolean());
            assertEquals("http://127.0.0.1:19001",
                    mcpUpdPeer.path("structuredContent").path("row").path("baseUrl").asText());

            JsonNode mcpDelPeer = callTool(http, mcpUrl, sessionId, 7, "delete_row", Map.of(
                    "datasourceId", "site:system",
                    "tableName", "Peers",
                    "primaryKey", "mcp-peer"));
            assertEquals(1, mcpDelPeer.path("structuredContent").path("deleted").asInt());

            JsonNode resList = rpcCall(http, mcpUrl, sessionId, 8, "resources/list", Map.of());
            String resListStr = resList.path("result").path("resources").toString();
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/site:system/Datasources/schema"));
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/site:system/Datasources/rows"));
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/site:system/Datasheets/schema"));
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/site:system/Datasheets/rows"));
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/forms/Forms/schema"));
            assertTrue(resListStr.contains("ds://sys-site-a/datasheets/default/applications/Applications/schema"));

            JsonNode readSysRows = rpcCall(http, mcpUrl, sessionId, 9, "resources/read", Map.of(
                    "uri", "ds://sys-site-a/datasheets/default/site:system/Datasources/rows"));
            String sysRowsText = readSysRows.path("result").path("contents").get(0).path("text").asText();
            assertTrue(sysRowsText.contains("site:system"));
            assertTrue(sysRowsText.contains("inventory"));

            // 9. Backward-compat alias: legacy cell:system resolves to site:system
            JsonNode legacyTables = callTool(http, mcpUrl, sessionId, 10, "list_tables", Map.of("datasourceId", "cell:system"));
            assertFalse(legacyTables.path("isError").asBoolean());
            assertEquals(expectedSysTables, legacyTables.path("structuredContent").path("tables").size());

            JsonNode legacyRows = callTool(http, mcpUrl, sessionId, 11, "list_rows", Map.of(
                    "datasourceId", "cell:system",
                    "tableName", "Datasources"));
            assertFalse(legacyRows.path("isError").asBoolean());
            assertTrue(legacyRows.path("structuredContent").path("rows").toString().contains("site:system"));
        } finally {
            mockRest.stop(0);
        }
    }

    private static HttpResponse<String> sendGet(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> sendDelete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> sendJson(HttpClient http, String method, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postMcp(HttpClient http, String url, String sessionId, Map<String, Object> payload) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (sessionId != null) {
            b.header("Mcp-Session-Id", sessionId);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode rpcCall(HttpClient http, String url, String sessionId, int id, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> res = postMcp(http, url, sessionId, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params));
        assertEquals(200, res.statusCode());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static JsonNode callTool(HttpClient http, String url, String sessionId, int id, String name, Map<String, Object> args) throws Exception {
        JsonNode rpc = rpcCall(http, url, sessionId, id, "tools/call", Map.of(
                "name", name,
                "arguments", args));
        return rpc.path("result");
    }
}
