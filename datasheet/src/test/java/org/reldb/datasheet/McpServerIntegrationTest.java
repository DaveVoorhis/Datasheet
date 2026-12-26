package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.mcp.McpStdioTransport;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class McpServerIntegrationTest {

    @Test
    void mcpStreamableHttpCreatesManagesAndUsesDatasheets(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("mcp-cell", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            // 0. Cell info advertises MCP endpoints
            HttpResponse<String> cellInfoRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/site/info")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cellInfoRes.statusCode());
            JsonNode cellInfo = JsonSupport.MAPPER.readTree(cellInfoRes.body());
            assertEquals("/mcp", cellInfo.path("mcp").path("streamableHttp").asText());
            assertEquals("/mcp/sse", cellInfo.path("mcp").path("sse").asText());

            // 1. Initialize MCP session
            HttpResponse<String> initRes = postMcp(http, mcpUrl, null, Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-03-26",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "junit-ai-client", "version", "1.0"))));
            assertEquals(200, initRes.statusCode());
            String sessionId = initRes.headers().firstValue("Mcp-Session-Id").orElse(null);
            assertNotNull(sessionId);
            assertFalse(sessionId.isBlank());

            JsonNode initJson = JsonSupport.MAPPER.readTree(initRes.body());
            assertEquals("2025-03-26", initJson.path("result").path("protocolVersion").asText());
            assertTrue(initJson.path("result").path("capabilities").has("tools"));
            assertTrue(initJson.path("result").path("capabilities").has("resources"));
            assertTrue(initJson.path("result").path("capabilities").has("prompts"));

            // 2. Send notifications/initialized -> 202 Accepted
            HttpResponse<String> notifRes = postMcp(http, mcpUrl, sessionId, Map.of(
                    "jsonrpc", "2.0",
                    "method", "notifications/initialized"));
            assertEquals(202, notifRes.statusCode());

            // 3. List tools
            JsonNode toolsList = rpcCall(http, mcpUrl, sessionId, 2, "tools/list", Map.of());
            assertTrue(toolsList.path("result").path("tools").size() >= 20);

            // 4. Create a new SQLite datasource via MCP
            JsonNode createDs = callTool(http, mcpUrl, sessionId, 3, "create_sqlite_datasource", Map.of(
                    "id", "crm"));
            assertFalse(createDs.path("isError").asBoolean());
            assertEquals("created", createDs.path("structuredContent").path("status").asText());
            assertEquals("crm", createDs.path("structuredContent").path("id").asText());

            // 5. Create a new datasheet table via MCP
            JsonNode createTable = callTool(http, mcpUrl, sessionId, 4, "create_table", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "name", "datasheetType", "STRING", "nullable", false),
                            Map.of("name", "tier", "datasheetType", "STRING", "defaultValue", "standard"),
                            Map.of("name", "credit_limit", "datasheetType", "DECIMAL", "nullable", false)
                    )));
            assertFalse(createTable.path("isError").asBoolean());
            assertEquals("Customers", createTable.path("structuredContent").path("tableName").asText());

            // 6. Evolve schema by adding a column
            JsonNode addCol = callTool(http, mcpUrl, sessionId, 5, "add_column", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "name", "active",
                    "datasheetType", "BOOLEAN",
                    "nullable", false,
                    "defaultValue", "true"));
            assertFalse(addCol.path("isError").asBoolean());
            assertTrue(addCol.path("structuredContent").path("columns").size() >= 5);

            // 7. Insert, list (filter/sort), get, update, query, and delete rows
            JsonNode ins1 = callTool(http, mcpUrl, sessionId, 6, "insert_row", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "values", Map.of("name", "Acme Corp", "tier", "enterprise", "credit_limit", 50000.0)));
            assertFalse(ins1.path("isError").asBoolean());
            assertEquals("APPROVED", ins1.path("structuredContent").path("status").asText());

            JsonNode ins2 = callTool(http, mcpUrl, sessionId, 7, "insert_row", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "values", Map.of("name", "Beta Labs", "tier", "starter", "credit_limit", 5000.0)));
            assertFalse(ins2.path("isError").asBoolean());

            JsonNode listed = callTool(http, mcpUrl, sessionId, 8, "list_rows", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "filter", "enterprise",
                    "filterColumn", "tier"));
            assertFalse(listed.path("isError").asBoolean());
            assertEquals(1, listed.path("structuredContent").path("rowCount").asInt());
            assertEquals("Acme Corp", listed.path("structuredContent").path("rows").get(0).path("name").asText());

            JsonNode updated = callTool(http, mcpUrl, sessionId, 9, "update_row", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "primaryKey", "1",
                    "updates", Map.of("credit_limit", 75000.0)));
            assertFalse(updated.path("isError").asBoolean());
            assertEquals(75000.0, updated.path("structuredContent").path("row").path("credit_limit").asDouble(), 0.001);

            JsonNode sqlRes = callTool(http, mcpUrl, sessionId, 10, "query_sql", Map.of(
                    "datasourceId", "crm",
                    "sql", "SELECT name, credit_limit FROM Customers WHERE tier = ?",
                    "params", List.of("enterprise")));
            assertFalse(sqlRes.path("isError").asBoolean());
            assertEquals(1, sqlRes.path("structuredContent").path("rowCount").asInt());

            // 8. Verify hook guardrails on inventory / Inventory via MCP
            JsonNode rejectedPrice = callTool(http, mcpUrl, sessionId, 11, "update_row", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "1",
                    "updates", Map.of("price", 99.99)));
            assertTrue(rejectedPrice.path("isError").asBoolean());
            assertTrue(rejectedPrice.path("content").get(0).path("text").asText().contains("20%"));

            // 9. Register a hosted REST endpoint for Customers and invoke it via MCP
            JsonNode regEp = callTool(http, mcpUrl, sessionId, 12, "manage_endpoint", Map.of(
                    "action", "register",
                    "endpointId", "ep-crm-customers",
                    "method", "GET",
                    "pathTemplate", "/crm/customers",
                    "handlerKind", "TABLE_RESOURCE",
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "description", "List CRM customers"));
            assertFalse(regEp.path("isError").asBoolean());

            JsonNode invokedEp = callTool(http, mcpUrl, sessionId, 13, "invoke_endpoint", Map.of(
                    "method", "GET",
                    "path", "/crm/customers"));
            assertFalse(invokedEp.path("isError").asBoolean());
            assertEquals(200, invokedEp.path("structuredContent").path("statusCode").asInt());
            assertEquals(2, invokedEp.path("structuredContent").path("body").path("count").asInt());

            // 10. Expose resource & read MCP resources + templates + prompts
            JsonNode exposed = callTool(http, mcpUrl, sessionId, 14, "expose_resource", Map.of(
                    "action", "expose",
                    "datasourceId", "crm",
                    "resourceName", "crm-feed",
                    "description", "CRM customers feed"));
            assertFalse(exposed.path("isError").asBoolean());
            assertEquals("ds://mcp-cell/datasheets/default/resources/crm-feed", exposed.path("structuredContent").path("resourceUri").asText());

            JsonNode resList = rpcCall(http, mcpUrl, sessionId, 15, "resources/list", Map.of());
            assertTrue(resList.path("result").path("resources").toString().contains("ds://mcp-cell/datasheets/default/crm/Customers/schema"));

            JsonNode readSchema = rpcCall(http, mcpUrl, sessionId, 16, "resources/read", Map.of(
                    "uri", "ds://mcp-cell/datasheets/default/crm/Customers/schema"));
            String schemaText = readSchema.path("result").path("contents").get(0).path("text").asText();
            assertTrue(schemaText.contains("Customers"));

            JsonNode readOpenApi = rpcCall(http, mcpUrl, sessionId, 17, "resources/read", Map.of(
                    "uri", "ds://mcp-cell/datasheets/default/endpoints/openapi.json"));
            String openApiText = readOpenApi.path("result").path("contents").get(0).path("text").asText();
            assertTrue(openApiText.contains("/crm/customers"));

            JsonNode promptsList = rpcCall(http, mcpUrl, sessionId, 18, "prompts/list", Map.of());
            assertEquals(3, promptsList.path("result").path("prompts").size());

            JsonNode promptGet = rpcCall(http, mcpUrl, sessionId, 19, "prompts/get", Map.of(
                    "name", "design-datasheet",
                    "arguments", Map.of("purpose", "Order tracking")));
            assertTrue(promptGet.path("result").path("messages").get(0)
                    .path("content").path("text").asText().contains("Order tracking"));

            // 11. Delete row & unregister datasource
            JsonNode delRow = callTool(http, mcpUrl, sessionId, 20, "delete_row", Map.of(
                    "datasourceId", "crm",
                    "tableName", "Customers",
                    "primaryKey", "2"));
            assertFalse(delRow.path("isError").asBoolean());
            assertEquals(1, delRow.path("structuredContent").path("deleted").asInt());

            // 12. Terminate MCP session with DELETE /mcp
            HttpResponse<String> delSession = http.send(
                    HttpRequest.newBuilder(URI.create(mcpUrl))
                            .header("Mcp-Session-Id", sessionId)
                            .DELETE().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(204, delSession.statusCode());

            // Subsequent call with terminated session ID returns 404
            HttpResponse<String> afterTerm = postMcp(http, mcpUrl, sessionId, Map.of(
                    "jsonrpc", "2.0", "id", 21, "method", "ping"));
            assertEquals(404, afterTerm.statusCode());
        }
    }

    @Test
    void mcpSupportsOpenApiRestImportPeerDsSharingGitAndLegacySseAndStdio(@TempDir Path tempDir) throws Exception {
        // Start a mock external REST API
        HttpServer mockApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockApi.createContext("/tasks", ex -> {
            byte[] body = "[{\"id\":1,\"title\":\"Ship MCP\",\"done\":false}]".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockApi.start();
        String mockBaseUrl = "http://127.0.0.1:" + mockApi.getAddress().getPort();

        try (SiteEngineServer cellA = new SiteEngineServer(new SiteConfig("site-a", "127.0.0.1", 0, tempDir.resolve("a"), true, null));
             SiteEngineServer cellB = new SiteEngineServer(new SiteConfig("site-b", "127.0.0.1", 0, tempDir.resolve("b"), false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();

            String mcpA = "http://127.0.0.1:" + cellA.getActualPort() + "/mcp";
            String mcpB = "http://127.0.0.1:" + cellB.getActualPort() + "/mcp";

            // 1. Import OpenAPI spec on Cell A via MCP
            String openApiSpec = """
                    {
                      "openapi": "3.1.0",
                      "info": { "title": "Tasks API", "version": "1.0" },
                      "servers": [{ "url": "%s" }],
                      "paths": {
                        "/tasks": {
                          "get": { "summary": "List tasks" }
                        }
                      }
                    }
                    """.formatted(mockBaseUrl);
            JsonNode imported = callTool(http, mcpA, null, 1, "import_openapi_datasource", Map.of(
                    "id", "tasks",
                    "specText", openApiSpec));
            assertFalse(imported.path("isError").asBoolean());
            assertEquals("rest:tasks", imported.path("structuredContent").path("datasourceId").asText());

            JsonNode restRows = callTool(http, mcpA, null, 2, "list_rows", Map.of(
                    "datasourceId", "rest:tasks",
                    "tableName", "Tasks"));
            assertFalse(restRows.path("isError").asBoolean());
            assertEquals("Ship MCP", restRows.path("structuredContent").path("rows").get(0).path("title").asText());

            // 2. Expose inventory on Cell A, then discover & link it on Cell B via MCP
            callTool(http, mcpA, null, 3, "expose_resource", Map.of(
                    "action", "expose",
                    "datasourceId", "inventory",
                    "resourceName", "inv-share"));

            JsonNode discovered = callTool(http, mcpB, null, 4, "discover_peer_resources", Map.of(
                    "target", "http://127.0.0.1:" + cellA.getActualPort()));
            assertFalse(discovered.path("isError").asBoolean());
            assertEquals("site-a", discovered.path("structuredContent").path("siteId").asText());

            JsonNode linked = callTool(http, mcpB, null, 5, "link_ds_resource", Map.of(
                    "id", "shared-inv",
                    "resourceUri", "ds://site-a/datasheets/default/resources/inv-share",
                    "peerBaseUrl", "http://127.0.0.1:" + cellA.getActualPort()));
            assertFalse(linked.path("isError").asBoolean());
            assertEquals("ds:shared-inv", linked.path("structuredContent").path("datasourceId").asText());

            JsonNode sharedRows = callTool(http, mcpB, null, 6, "list_rows", Map.of(
                    "datasourceId", "ds:shared-inv",
                    "tableName", "Inventory"));
            assertFalse(sharedRows.path("isError").asBoolean());
            assertEquals(4, sharedRows.path("structuredContent").path("rowCount").asInt());

            // 3. Git-as-a-Database file commit on Cell A via MCP
            JsonNode gitCommit = callTool(http, mcpA, null, 7, "git_file", Map.of(
                    "action", "commit",
                    "repo", "code",
                    "path", "notes/ai-readme.md",
                    "content", "# Managed by AI",
                    "message", "Add AI note"));
            assertFalse(gitCommit.path("isError").asBoolean());
            assertEquals("COMMITTED", gitCommit.path("structuredContent").path("status").asText());

            // 3b. Manage Forms via MCP (generate_from_table, list, get, duplicate, delete)
            JsonNode genForm = callTool(http, mcpA, null, 701, "manage_form", Map.of(
                    "action", "generate_from_table",
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "id", "mcp-orders-form",
                    "layout", "COMPACT_2COL",
                    "save", true));
            assertFalse(genForm.path("isError").asBoolean(), genForm.toPrettyString());
            assertEquals("created", genForm.path("structuredContent").path("status").asText());
            assertEquals("mcp-orders-form", genForm.path("structuredContent").path("form").path("id").asText());

            JsonNode dupForm = callTool(http, mcpA, null, 702, "manage_form", Map.of(
                    "action", "duplicate",
                    "id", "mcp-orders-form",
                    "newId", "mcp-orders-copy",
                    "title", "Copied Orders Form"));
            assertFalse(dupForm.path("isError").asBoolean());
            assertEquals("mcp-orders-copy", dupForm.path("structuredContent").path("form").path("id").asText());

            JsonNode dsWithForms = callTool(http, mcpA, null, 703, "list_datasources", Map.of());
            assertTrue(dsWithForms.path("structuredContent").path("forms").size() >= 2);

            JsonNode delForm = callTool(http, mcpA, null, 704, "manage_form", Map.of(
                    "action", "delete",
                    "id", "mcp-orders-copy"));
            assertFalse(delForm.path("isError").asBoolean());

            JsonNode cbPlugins = callTool(http, mcpA, null, 705, "manage_form", Map.of(
                    "action", "list_code_behind_plugins"));
            assertFalse(cbPlugins.path("isError").asBoolean(), cbPlugins.toPrettyString());
            assertTrue(cbPlugins.path("structuredContent").path("plugins").toString().contains("InventoryFormCodeBehindPlugin"));

            JsonNode suggested = callTool(http, mcpA, null, 706, "manage_form", Map.of(
                    "action", "suggest_write_targets",
                    "tableName", "low-stock-alerts"));
            assertFalse(suggested.path("isError").asBoolean(), suggested.toPrettyString());
            assertTrue(suggested.path("structuredContent").path("targets").toString().contains("Inventory"));

            JsonNode createViewForm = callTool(http, mcpA, null, 707, "manage_form", Map.of(
                    "action", "create",
                    "definition", Map.of(
                            "id", "mcp-inv-view-form",
                            "title", "MCP Inventory View Form",
                            "datasourceId", "views",
                            "tableName", "low-stock-alerts",
                            "writeTargets", java.util.List.of(Map.of(
                                    "datasourceId", "inventory",
                                    "tableName", "Inventory",
                                    "primaryKeyField", "id",
                                    "primaryKeyColumn", "id",
                                    "allowInsert", true,
                                    "allowUpdate", true,
                                    "allowDelete", true,
                                    "enabled", true)),
                            "codeBehind", Map.of(
                                    "enabled", true,
                                    "pluginName", "InventoryFormCodeBehindPlugin",
                                    "runtime", "jvm-inprocess"),
                            "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                            "rows", java.util.List.of(Map.of("unit", "AUTO")),
                            "cells", java.util.List.of())));
            assertFalse(createViewForm.path("isError").asBoolean(), createViewForm.toPrettyString());

            JsonNode invoked = callTool(http, mcpA, null, 708, "manage_form", Map.of(
                    "action", "invoke_event",
                    "id", "mcp-inv-view-form",
                    "eventType", "WIDGET_CLICK",
                    "widgetId", "btnApplyDiscount",
                    "values", Map.of("price", 100.0)));
            assertFalse(invoked.path("isError").asBoolean(), invoked.toPrettyString());
            assertEquals(90.0, invoked.path("structuredContent").path("response").path("setValues").path("price").asDouble(), 0.01);

            JsonNode savedRec = callTool(http, mcpA, null, 709, "manage_form", Map.of(
                    "action", "save_record",
                    "id", "mcp-inv-view-form",
                    "isNewRecord", true,
                    "values", Map.of(
                            "sku", "  SKU-MCP-1 ",
                            "name", "MCP Widget",
                            "category", "Hardware",
                            "price", 25.0,
                            "stock", 5,
                            "status", "Active")));
            assertFalse(savedRec.path("isError").asBoolean(), savedRec.toPrettyString());
            assertEquals("saved", savedRec.path("structuredContent").path("status").asText());
            String insertedId = savedRec.path("structuredContent").path("values").path("id").asText();
            assertEquals("SKU-MCP-1", savedRec.path("structuredContent").path("values").path("sku").asText());

            JsonNode deletedRec = callTool(http, mcpA, null, 710, "manage_form", Map.of(
                    "action", "delete_record",
                    "id", "mcp-inv-view-form",
                    "primaryKey", insertedId,
                    "values", Map.of("id", insertedId)));
            assertFalse(deletedRec.path("isError").asBoolean(), deletedRec.toPrettyString());
            assertEquals("deleted", deletedRec.path("structuredContent").path("status").asText());

            JsonNode relTables = callTool(http, mcpA, null, 711, "manage_form", Map.of(
                    "action", "related_tables",
                    "datasourceId", "inventory",
                    "tableName", "Orders"));
            assertFalse(relTables.path("isError").asBoolean(), relTables.toPrettyString());
            assertTrue(relTables.path("structuredContent").path("relatedTables").toString().contains("OrderItems"));
            assertTrue(relTables.path("structuredContent").path("referencedTables").toString().contains("Locations"));

            JsonNode createSubForm = callTool(http, mcpA, null, 712, "manage_form", Map.of(
                    "action", "create",
                    "definition", Map.of(
                            "id", "mcp-orderitems-sub",
                            "title", "MCP OrderItems",
                            "datasourceId", "inventory",
                            "tableName", "OrderItems",
                            "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                            "rows", java.util.List.of(Map.of("unit", "AUTO")),
                            "cells", java.util.List.of())));
            assertFalse(createSubForm.path("isError").asBoolean(), createSubForm.toPrettyString());

            JsonNode qFk = callTool(http, mcpA, null, 713, "manage_form", Map.of(
                    "action", "query_subform",
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "mcp-orderitems-sub",
                            "linkMode", "FOREIGN_KEY",
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of("id", 1)));
            assertFalse(qFk.path("isError").asBoolean(), qFk.toPrettyString());
            assertEquals("FOREIGN_KEY", qFk.path("structuredContent").path("linkMode").asText());
            assertEquals(2, qFk.path("structuredContent").path("rows").size());

            JsonNode qPred = callTool(http, mcpA, null, 714, "manage_form", Map.of(
                    "action", "query_subform",
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "mcp-orderitems-sub",
                            "linkMode", "PREDICATE",
                            "predicate", "order_id == $parent.id && quantity >= 25",
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of("id", 1)));
            assertFalse(qPred.path("isError").asBoolean(), qPred.toPrettyString());
            assertEquals("PREDICATE", qPred.path("structuredContent").path("linkMode").asText());
            assertEquals(1, qPred.path("structuredContent").path("rows").size());
            assertEquals(50, qPred.path("structuredContent").path("rows").get(0).path("quantity").asInt());

            JsonNode createLocSubForm = callTool(http, mcpA, null, 715, "manage_form", Map.of(
                    "action", "create",
                    "definition", Map.of(
                            "id", "mcp-locations-sub",
                            "title", "MCP Locations",
                            "datasourceId", "inventory",
                            "tableName", "Locations",
                            "columns", java.util.List.of(Map.of("width", 1, "unit", "FR")),
                            "rows", java.util.List.of(Map.of("unit", "AUTO")),
                            "cells", java.util.List.of())));
            assertFalse(createLocSubForm.path("isError").asBoolean(), createLocSubForm.toPrettyString());

            JsonNode qMap = callTool(http, mcpA, null, 716, "manage_form", Map.of(
                    "action", "query_subform",
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "mcp-locations-sub",
                            "linkMode", "FIELD_MAPPING",
                            "fieldMappings", Map.of("location_id", "id"),
                            "displayMode", "SINGLE"),
                    "parentValues", Map.of("location_id", 2)));
            assertFalse(qMap.path("isError").asBoolean(), qMap.toPrettyString());
            assertEquals("FIELD_MAPPING", qMap.path("structuredContent").path("linkMode").asText());
            assertEquals(1, qMap.path("structuredContent").path("rows").size());
            assertEquals(2, qMap.path("structuredContent").path("rows").get(0).path("id").asInt());

            // 4. Legacy HTTP+SSE transport (/mcp/sse + /mcp/messages)
            CompletableFuture<String> endpointFuture = new CompletableFuture<>();
            CompletableFuture<String> messageFuture = new CompletableFuture<>();
            http.sendAsync(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + cellA.getActualPort() + "/mcp/sse"))
                            .header("Accept", "text/event-stream").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream())
                    .thenAccept(resp -> Thread.startVirtualThread(() -> {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                            String currentEvent = null;
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (line.startsWith("event:")) {
                                    currentEvent = line.substring("event:".length()).trim();
                                } else if (line.startsWith("data:")) {
                                    String data = line.substring("data:".length()).trim();
                                    if ("endpoint".equals(currentEvent)) {
                                        endpointFuture.complete(data);
                                    } else if ("message".equals(currentEvent)) {
                                        messageFuture.complete(data);
                                        break;
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }));

            String postPath = endpointFuture.get(5, TimeUnit.SECONDS);
            assertTrue(postPath.startsWith("/mcp/messages?sessionId="));
            HttpResponse<String> msgPost = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + cellA.getActualPort() + postPath))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":77,\"method\":\"ping\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(202, msgPost.statusCode());
            String sseMsg = messageFuture.get(5, TimeUnit.SECONDS);
            JsonNode sseJson = JsonSupport.MAPPER.readTree(sseMsg);
            assertEquals(77, sseJson.path("id").asInt());

            // 5. Stdio transport test
            String stdioInput = """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}
                    {"jsonrpc":"2.0","method":"notifications/initialized"}
                    {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_datasources","arguments":{}}}
                    {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_site_info","arguments":{}}}
                    {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_cell_info","arguments":{}}}
                    """;
            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            McpStdioTransport stdio = new McpStdioTransport(
                    cellA.getMcpService(),
                    new ByteArrayInputStream(stdioInput.getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(outBuf, true, StandardCharsets.UTF_8));
            stdio.run();

            String[] lines = outBuf.toString(StandardCharsets.UTF_8).trim().split("\\R");
            assertEquals(4, lines.length); // notification produces no output
            assertEquals("site-a", JsonSupport.MAPPER.readTree(lines[1])
                    .path("result").path("structuredContent").path("siteId").asText());
            assertEquals("site-a", JsonSupport.MAPPER.readTree(lines[2])
                    .path("result").path("structuredContent").path("siteId").asText());
            assertEquals("site-a", JsonSupport.MAPPER.readTree(lines[3])
                    .path("result").path("structuredContent").path("siteId").asText());
        } finally {
            mockApi.stop(0);
        }
    }

    private static JsonNode callTool(
            HttpClient http, String mcpUrl, String sessionId, int id, String toolName, Map<String, Object> args)
            throws Exception {
        JsonNode res = rpcCall(http, mcpUrl, sessionId, id, "tools/call", Map.of(
                "name", toolName,
                "arguments", args));
        assertFalse(res.has("error"), "Unexpected JSON-RPC error: " + res);
        return res.path("result");
    }

    private static JsonNode rpcCall(
            HttpClient http, String mcpUrl, String sessionId, int id, String method, Map<String, Object> params)
            throws Exception {
        HttpResponse<String> resp = postMcp(http, mcpUrl, sessionId, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params));
        assertEquals(200, resp.statusCode(), "Unexpected HTTP status: " + resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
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
