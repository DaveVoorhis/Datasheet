package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.iam.JwtVerifier;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

class SqlSessionAndHeartbeatTest {

    @TempDir
    Path tempDir;

    @Test
    void splitsSqlStatementsRespectingQuotesCommentsAndDollarBlocks() {
        String script = """
                -- leading comment with ; semicolon
                SELECT 'hello; world' AS msg, "col;name" FROM "T";
                /* block comment ;
                   with semicolon */
                SELECT $$a;b$$ AS dollar_txt;
                UPDATE Items SET name = 'it''s; ok' WHERE id = 1;
                -- trailing comment only;
                """;
        List<String> stmts = SqlSessionManager.splitSqlStatements(script);
        assertEquals(3, stmts.size());
        assertTrue(stmts.get(0).contains("SELECT 'hello; world'"));
        assertTrue(stmts.get(1).contains("SELECT $$a;b$$"));
        assertTrue(stmts.get(2).contains("UPDATE Items SET name = 'it''s; ok'"));
    }

    @Test
    void heartbeatEndpointIsLowBandwidthPublicAndReturns204() throws Exception {
        CellConfig authConfig = new CellConfig("hb-cell", "127.0.0.1", 0, tempDir, false, null)
                .withAuth(true, "heartbeat-test-secret-key-at-least-32-bytes", null, null, null, null);
        try (CellEngineServer server = new CellEngineServer(authConfig);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // GET /api/v1/heartbeat requires no auth and returns 204 with empty body
            HttpResponse<String> getResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/heartbeat")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(204, getResp.statusCode());
            assertEquals("", getResp.body());
            assertEquals("no-store", getResp.headers().firstValue("Cache-Control").orElse(""));

            // HEAD /api/v1/heartbeat also returns 204
            HttpResponse<Void> headResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/heartbeat"))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(204, headResp.statusCode());
        }
    }

    @Test
    void interactiveSqlSessionsSupportRowsetsTransactionsTempTablesReadOnlyAndIam() throws Exception {
        CellConfig config = new CellConfig("sql-sess-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Open session on inventory
            HttpResponse<String> openResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, openResp.statusCode(), openResp.body());
            JsonNode sessionJson = JsonSupport.MAPPER.readTree(openResp.body());
            String sessionId = sessionJson.path("sessionId").asText();
            assertFalse(sessionId.isBlank());
            assertEquals("inventory", sessionJson.path("datasourceId").asText());
            assertFalse(sessionJson.path("readOnly").asBoolean());

            // 2. Execute SELECT with maxRows truncation, and PRAGMA table_info rowset query
            HttpResponse<String> selectResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "SELECT sku, price FROM Inventory ORDER BY price DESC;",
                                    "maxRows", 2))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, selectResp.statusCode(), selectResp.body());
            JsonNode execJson = JsonSupport.MAPPER.readTree(selectResp.body());
            assertEquals(1, execJson.path("executedCount").asInt());
            JsonNode r0 = execJson.path("results").get(0);
            assertEquals("RESULT_SET", r0.path("kind").asText());
            assertEquals(2, r0.path("rowCount").asInt());
            assertTrue(r0.path("truncated").asBoolean());
            assertEquals("sku", r0.path("columns").get(0).asText());
            assertEquals("price", r0.path("columns").get(1).asText());

            HttpResponse<String> pragmaResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "PRAGMA table_info(Inventory);"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pragmaResp.statusCode(), pragmaResp.body());
            JsonNode r1 = JsonSupport.MAPPER.readTree(pragmaResp.body()).path("lastResultSet");
            assertEquals("RESULT_SET", r1.path("kind").asText());
            assertTrue(r1.path("rowCount").asInt() >= 6);
            assertEquals("PRAGMA table_info(Inventory)", r1.path("sql").asText());

            // 3. Session state persistence: CREATE TEMP TABLE + query it in a subsequent request
            HttpResponse<String> tempCreateResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "CREATE TEMP TABLE session_scratch (id INTEGER, label TEXT); INSERT INTO session_scratch VALUES (42, 'kept');"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tempCreateResp.statusCode(), tempCreateResp.body());

            HttpResponse<String> tempQueryResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "SELECT * FROM session_scratch"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tempQueryResp.statusCode(), tempQueryResp.body());
            JsonNode tempRows = JsonSupport.MAPPER.readTree(tempQueryResp.body())
                    .path("lastResultSet").path("rows");
            assertEquals(1, tempRows.size());
            assertEquals("kept", tempRows.get(0).path("label").asText());

            // 4. Interactive transaction: BEGIN -> INSERT -> rollback -> verify not persisted; then BEGIN -> INSERT -> commit
            HttpResponse<String> txBeginResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "BEGIN; INSERT INTO Locations (code, name, region, kind) VALUES ('LOC-TMP', 'Temp Hub', 'North', 'Hub');"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, txBeginResp.statusCode(), txBeginResp.body());
            assertTrue(JsonSupport.MAPPER.readTree(txBeginResp.body()).path("inTransaction").asBoolean());

            HttpResponse<String> rollbackResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/rollback"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rollbackResp.statusCode(), rollbackResp.body());
            assertFalse(JsonSupport.MAPPER.readTree(rollbackResp.body()).path("inTransaction").asBoolean());

            HttpResponse<String> verifyRolledBack = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "SELECT COUNT(*) AS cnt FROM Locations WHERE code = 'LOC-TMP'"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(0, JsonSupport.MAPPER.readTree(verifyRolledBack.body())
                    .path("lastResultSet").path("rows").get(0).path("cnt").asInt());

            HttpResponse<String> txCommitSetup = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "BEGIN; INSERT INTO Locations (code, name, region, kind) VALUES ('LOC-CMT', 'Committed Hub', 'West', 'Hub');"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, txCommitSetup.statusCode(), txCommitSetup.body());
            HttpResponse<String> commitResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/commit"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, commitResp.statusCode(), commitResp.body());
            assertFalse(JsonSupport.MAPPER.readTree(commitResp.body()).path("inTransaction").asBoolean());
            HttpResponse<String> verifyCommitted = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "sql", "SELECT COUNT(*) AS cnt FROM Locations WHERE code = 'LOC-CMT'"))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(1, JsonSupport.MAPPER.readTree(verifyCommitted.body())
                    .path("lastResultSet").path("rows").get(0).path("cnt").asInt());

            // 5. Read-only datasource allows SELECT but rejects INSERT/CREATE with 403
            DatasourceConfig roCfg = new DatasourceConfig(
                    "ro-inv",
                    "jdbc:sqlite:" + tempDir.resolve("datasheets/default/db/inventory.db"),
                    null, null, "org.sqlite.JDBC", true, 2);
            server.getCatalog().register(roCfg);
            HttpResponse<String> roOpenResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/ro-inv/sql-sessions"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, roOpenResp.statusCode(), roOpenResp.body());
            String roSessionId = JsonSupport.MAPPER.readTree(roOpenResp.body()).path("sessionId").asText();

            HttpResponse<String> roSelect = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/ro-inv/sql-sessions/" + roSessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"sql\":\"SELECT COUNT(*) AS cnt FROM Inventory\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, roSelect.statusCode(), roSelect.body());

            HttpResponse<String> roWrite = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/ro-inv/sql-sessions/" + roSessionId + "/execute"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"sql\":\"DELETE FROM Inventory\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, roWrite.statusCode(), roWrite.body());

            // 6. Close session
            HttpResponse<String> closeResp = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessionId))
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, closeResp.statusCode(), closeResp.body());
            assertTrue(server.getSqlSessionManager().listSessions("inventory").isEmpty());
        }

        // 7. IAM enforcement: reader can execute SELECT, cannot execute INSERT/CREATE; admin can execute both
        Path authDir = tempDir.resolve("auth-sql");
        String secret = "sql-session-iam-secret-at-least-32-bytes";
        CellConfig authConfig = new CellConfig("sql-auth", "127.0.0.1", 0, authDir, true, null)
                .withAuth(true, secret, null, null, null, null);
        try (CellEngineServer authServer = new CellEngineServer(authConfig);
             HttpClient http = HttpClient.newHttpClient()) {
            authServer.start();
            String baseUrl = "http://127.0.0.1:" + authServer.getActualPort();

            String readerToken = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "reader",
                    "exp", Instant.now().getEpochSecond() + 600,
                    "permissions", List.of("table:inventory:*:read")));

            HttpResponse<String> openReader = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions"))
                            .header("Authorization", "Bearer " + readerToken)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, openReader.statusCode(), openReader.body());
            String sid = JsonSupport.MAPPER.readTree(openReader.body()).path("sessionId").asText();

            HttpResponse<String> readerSelect = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sid + "/execute"))
                            .header("Authorization", "Bearer " + readerToken)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"sql\":\"SELECT sku FROM Inventory\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, readerSelect.statusCode(), readerSelect.body());

            HttpResponse<String> readerDml = http.send(
                    HttpRequest.newBuilder(URI.create(
                                    baseUrl + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sid + "/execute"))
                            .header("Authorization", "Bearer " + readerToken)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"sql\":\"CREATE TABLE Blocked (id INTEGER)\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, readerDml.statusCode(), readerDml.body());
            assertEquals(1, authServer.getSqlSessionManager().listSessions("inventory").size());
        }
    }
}
