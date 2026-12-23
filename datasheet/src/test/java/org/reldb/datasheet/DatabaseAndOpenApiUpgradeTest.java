package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;

import java.io.IOException;
import java.io.OutputStream;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * End-to-end integration tests for connecting additional SQL databases, creating SQL tables,
 * and importing/calling YAML/URL OpenAPI specs (including OpenAI-style Bearer + envelope + RPC endpoints).
 */
class DatabaseAndOpenApiUpgradeTest {

    @TempDir
    Path tempDir;

    @Test
    void connectAdditionalDatabaseCreateTableAndCrudRows() throws Exception {
        CellConfig config = new CellConfig("upgrade-cell", "127.0.0.1", 0, tempDir.resolve("cell-data"), true, null);
        Path extraDbPath = tempDir.resolve("extra-analytics.db");

        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient client = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            Map<String, Object> dsPayload = Map.of(
                    "id", "analytics-db",
                    "jdbcUrl", "jdbc:sqlite:" + extraDbPath.toAbsolutePath(),
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false);

            // 1. Test connection before registering
            HttpResponse<String> testResp = sendJson(client, "POST", base + "/datasheets/default/api/v1/datasources/test", dsPayload);
            assertEquals(200, testResp.statusCode());
            JsonNode testJson = JsonSupport.MAPPER.readTree(testResp.body());
            assertTrue(testJson.get("ok").asBoolean());
            assertEquals("SQLite", testJson.get("databaseProduct").asText());
            assertEquals(0, testJson.get("tableCount").asInt());

            // 2. Register the additional SQL database
            HttpResponse<String> regResp = sendJson(client, "POST", base + "/datasheets/default/api/v1/datasources", dsPayload);
            assertEquals(201, regResp.statusCode());

            // 3. Create a brand-new table via declarative DDL endpoint
            Map<String, Object> tableReq = Map.of(
                    "tableName", "Customers",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                            Map.of("name", "email", "datasheetType", "STRING", "primaryKey", false, "nullable", false),
                            Map.of("name", "tier", "datasheetType", "STRING", "primaryKey", false, "nullable", false, "defaultValue", "standard"),
                            Map.of("name", "credit_limit", "datasheetType", "DECIMAL", "primaryKey", false, "nullable", true)
                    ));
            HttpResponse<String> createResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/analytics-db/tables", tableReq);
            assertEquals(201, createResp.statusCode(), createResp.body());
            JsonNode meta = JsonSupport.MAPPER.readTree(createResp.body());
            assertEquals("Customers", meta.get("tableName").asText());
            assertEquals(4, meta.get("columns").size());

            // Duplicate table creation returns 400
            HttpResponse<String> dupResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/analytics-db/tables", tableReq);
            assertEquals(400, dupResp.statusCode());

            // 4. Insert, read, and delete a row in the newly created table
            HttpResponse<String> insResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/analytics-db/tables/Customers/rows",
                    Map.of("email", "ada@example.com", "credit_limit", 2500.0));
            assertEquals(201, insResp.statusCode(), insResp.body());

            HttpResponse<String> rowsResp = sendJson(
                    client, "GET", base + "/datasheets/default/api/v1/datasources/analytics-db/tables/Customers/rows", null);
            assertEquals(200, rowsResp.statusCode());
            JsonNode rows = JsonSupport.MAPPER.readTree(rowsResp.body()).get("rows");
            assertEquals(1, rows.size());
            assertEquals("ada@example.com", rows.get(0).get("email").asText());
            assertEquals("standard", rows.get(0).get("tier").asText());
            String pk = rows.get(0).get("id").asText();

            HttpResponse<String> delResp = sendJson(
                    client, "DELETE", base + "/datasheets/default/api/v1/datasources/analytics-db/tables/Customers/rows/" + pk, null);
            assertEquals(200, delResp.statusCode());
        }
    }

    @Test
    void addColumnsToModifiableTableAndEnforceAlterCapabilities() throws Exception {
        CellConfig config = new CellConfig("alter-cell", "127.0.0.1", 0, tempDir.resolve("alter-data"), true, null);
        Path sharedDbPath = tempDir.resolve("shared.db");

        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient client = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // 1. Writable SQLite datasource + table with initial row
            HttpResponse<String> regRw = sendJson(client, "POST", base + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "rw-db",
                    "jdbcUrl", "jdbc:sqlite:" + sharedDbPath.toAbsolutePath(),
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));
            assertEquals(201, regRw.statusCode());

            HttpResponse<String> createResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables", Map.of(
                            "tableName", "Assets",
                            "columns", List.of(
                                    Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true, "nullable", false),
                                    Map.of("name", "label", "datasheetType", "STRING", "primaryKey", false, "nullable", false))));
            assertEquals(201, createResp.statusCode(), createResp.body());
            assertTrue(JsonSupport.MAPPER.readTree(createResp.body()).get("canAddColumns").asBoolean());

            assertEquals(201, sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/rows",
                    Map.of("label", "Server-01")).statusCode());

            // 2. Add a nullable TEXT column
            HttpResponse<String> addNotesResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/columns",
                    Map.of("name", "notes", "datasheetType", "TEXT", "nullable", true));
            assertEquals(201, addNotesResp.statusCode(), addNotesResp.body());
            JsonNode schemaAfterNotes = JsonSupport.MAPPER.readTree(addNotesResp.body());
            assertEquals(3, schemaAfterNotes.get("columns").size());
            assertTrue(schemaAfterNotes.get("canAddColumns").asBoolean());

            // 3. Add a NOT NULL INTEGER column with default value -> existing rows receive default and can be edited
            HttpResponse<String> addRackResp = sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/columns",
                    Map.of("name", "rack_unit", "datasheetType", "INTEGER", "nullable", false, "defaultValue", "42"));
            assertEquals(201, addRackResp.statusCode(), addRackResp.body());
            assertEquals(4, JsonSupport.MAPPER.readTree(addRackResp.body()).get("columns").size());

            HttpResponse<String> rowsResp = sendJson(
                    client, "GET", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/rows", null);
            JsonNode firstRow = JsonSupport.MAPPER.readTree(rowsResp.body()).get("rows").get(0);
            assertEquals(42, firstRow.get("rack_unit").asInt());

            // Update the newly added column in an existing row via PATCH
            HttpResponse<String> patchResp = sendJson(
                    client, "PATCH",
                    base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/rows/" + firstRow.get("id").asText(),
                    Map.of("notes", "Primary rack", "rack_unit", 12));
            assertEquals(200, patchResp.statusCode(), patchResp.body());

            // 4. Validation errors: duplicate column and NOT NULL without default -> 400
            assertEquals(400, sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/columns",
                    Map.of("name", "notes", "datasheetType", "STRING", "nullable", true)).statusCode());
            assertEquals(400, sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/Assets/columns",
                    Map.of("name", "required_no_default", "datasheetType", "STRING", "nullable", false)).statusCode());

            // 5. SQL VIEW reports canAddColumns=false and rejects ALTER with 403
            server.getDataService().executeUpdate("rw-db", "CREATE VIEW ActiveAssets AS SELECT id, label FROM Assets");
            HttpResponse<String> viewSchemaResp = sendJson(
                    client, "GET", base + "/datasheets/default/api/v1/datasources/rw-db/tables/ActiveAssets/schema", null);
            assertEquals(200, viewSchemaResp.statusCode());
            assertFalse(JsonSupport.MAPPER.readTree(viewSchemaResp.body()).get("canAddColumns").asBoolean());
            assertEquals(403, sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/rw-db/tables/ActiveAssets/columns",
                    Map.of("name", "extra", "datasheetType", "STRING", "nullable", true)).statusCode());

            // 6. Read-only SQL datasource pointing to the same DB reports canAddColumns=false and rejects with 403
            assertEquals(201, sendJson(client, "POST", base + "/datasheets/default/api/v1/datasources", Map.of(
                    "id", "ro-db",
                    "jdbcUrl", "jdbc:sqlite:" + sharedDbPath.toAbsolutePath(),
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", true)).statusCode());
            HttpResponse<String> roSchemaResp = sendJson(
                    client, "GET", base + "/datasheets/default/api/v1/datasources/ro-db/tables/Assets/schema", null);
            assertEquals(200, roSchemaResp.statusCode());
            assertFalse(JsonSupport.MAPPER.readTree(roSchemaResp.body()).get("canAddColumns").asBoolean());
            assertEquals(403, sendJson(
                    client, "POST", base + "/datasheets/default/api/v1/datasources/ro-db/tables/Assets/columns",
                    Map.of("name", "forbidden_col", "datasheetType", "STRING", "nullable", true)).statusCode());

            // 7. Virtual grid (Hosted Endpoints) reports canAddColumns=false
            HttpResponse<String> epSchemaResp = sendJson(client, "GET", base + "/datasheets/default/api/v1/endpoints/schema", null);
            assertEquals(200, epSchemaResp.statusCode());
            assertFalse(JsonSupport.MAPPER.readTree(epSchemaResp.body()).get("canAddColumns").asBoolean());
        }
    }

    @Test
    void importYamlOpenApiSpecFromUrlAndInvokeOpenAiStyleEndpointsWithEnvSecret() throws Exception {
        String secretProp = "DATASHEET_MOCK_OPENAI_KEY";
        System.setProperty(secretProp, "sk-mock-secret-123");

        HttpServer mockApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int mockPort = mockApi.getAddress().getPort();
        String mockBase = "http://127.0.0.1:" + mockPort;

        String yamlSpec = """
                openapi: 3.1.0
                info:
                  title: Mock OpenAI API
                  version: "1.0"
                servers:
                  - url: %s/v1
                paths:
                  /models:
                    get:
                      operationId: listModels
                      summary: List models
                      tags: [Models]
                      responses:
                        "200":
                          description: OK
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  object:
                                    type: string
                                  data:
                                    type: array
                                    items:
                                      type: object
                                      properties:
                                        id:
                                          type: string
                                        owned_by:
                                          type: string
                  /chat/completions:
                    post:
                      operationId: createChatCompletion
                      summary: Create chat completion
                      tags: [Chat]
                      requestBody:
                        content:
                          application/json:
                            example:
                              model: gpt-4o-mini
                              messages:
                                - role: user
                                  content: "Ping"
                            schema:
                              type: object
                              properties:
                                model:
                                  type: string
                      responses:
                        "200":
                          description: OK
                """.formatted(mockBase);

        mockApi.createContext("/openapi.yaml", ex -> sendYaml(ex, yamlSpec));
        mockApi.createContext("/v1/models", ex -> {
            if (!"Bearer sk-mock-secret-123".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                sendJson(ex, 401, Map.of("error", "Missing or invalid Bearer token"));
                return;
            }
            sendJson(ex, 200, Map.of(
                    "object", "list",
                    "data", List.of(
                            Map.of("id", "gpt-4o-mini", "owned_by", "openai"),
                            Map.of("id", "gpt-4.1", "owned_by", "openai"))));
        });
        mockApi.createContext("/v1/chat/completions", ex -> {
            if (!"Bearer sk-mock-secret-123".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                sendJson(ex, 401, Map.of("error", "Missing or invalid Bearer token"));
                return;
            }
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode reqNode = JsonSupport.MAPPER.readTree(reqBody);
            sendJson(ex, 200, Map.of(
                    "id", "chatcmpl-test",
                    "model", reqNode.path("model").asText(),
                    "choices", List.of(Map.of("message", Map.of("role", "assistant", "content", "Pong!")))));
        });
        mockApi.start();

        CellConfig config = new CellConfig("openapi-cell", "127.0.0.1", 0, tempDir.resolve("openapi-data"), true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient client = HttpClient.newHttpClient()) {
            server.start();
            String cellBase = "http://127.0.0.1:" + server.getActualPort();

            // 1. Preview remote YAML spec via specUrl
            HttpResponse<String> previewResp = sendJson(
                    client, "POST", cellBase + "/datasheets/default/api/v1/rest/preview-openapi",
                    Map.of("specUrl", mockBase + "/openapi.yaml"));
            assertEquals(200, previewResp.statusCode(), previewResp.body());
            JsonNode preview = JsonSupport.MAPPER.readTree(previewResp.body());
            assertEquals("Mock OpenAI API", preview.get("title").asText());
            assertEquals(1, preview.get("resources").size());
            assertEquals(2, preview.get("operations").size());

            // 2. Import remote YAML spec with ${ENV_VAR} Bearer auth
            HttpResponse<String> importResp = sendJson(
                    client, "POST", cellBase + "/datasheets/default/api/v1/rest/import-openapi",
                    Map.of(
                            "id", "openai",
                            "specUrl", mockBase + "/openapi.yaml",
                            "authType", "BEARER",
                            "authToken", "${" + secretProp + "}"));
            assertEquals(201, importResp.statusCode(), importResp.body());
            JsonNode imported = JsonSupport.MAPPER.readTree(importResp.body());
            assertEquals("rest:openai", imported.get("datasourceId").asText());
            assertEquals(1, imported.get("resources").size());
            assertEquals(2, imported.get("operations").size());

            // 3. Query Models virtual table — verifies $.data envelope auto-unwrapping + resolved Bearer token
            HttpResponse<String> modelsResp = sendJson(
                    client, "GET", cellBase + "/datasheets/default/api/v1/rest/openai/resources/Models/rows", null);
            assertEquals(200, modelsResp.statusCode(), modelsResp.body());
            JsonNode modelRows = JsonSupport.MAPPER.readTree(modelsResp.body()).get("rows");
            assertEquals(2, modelRows.size());
            assertEquals("gpt-4o-mini", modelRows.get(0).get("id").asText());

            // 4. Call RPC operation POST /chat/completions via Cell proxy
            HttpResponse<String> chatResp = sendJson(
                    client, "POST", cellBase + "/datasheets/default/api/v1/rest/openai/proxy",
                    Map.of(
                            "method", "POST",
                            "path", "/chat/completions",
                            "body", Map.of("model", "gpt-4o-mini", "messages", List.of(Map.of("role", "user", "content", "Ping")))));
            assertEquals(200, chatResp.statusCode(), chatResp.body());
            JsonNode chatJson = JsonSupport.MAPPER.readTree(chatResp.body());
            assertTrue(chatJson.get("success").asBoolean());
            assertEquals("Pong!", chatJson.path("body").path("choices").get(0).path("message").path("content").asText());
        } finally {
            mockApi.stop(0);
            System.clearProperty(secretProp);
        }
    }

    private static HttpResponse<String> sendJson(HttpClient client, String method, String url, Object body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json");
        if (body != null) {
            builder.method(method, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(payload);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendYaml(HttpExchange ex, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/yaml");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
