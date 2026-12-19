package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.mcp.McpArgs;
import org.reldb.datasheet.cell.engine.util.SqlReadOnlyGuard;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityAuditHardeningTest {

    @Test
    void sqlReadOnlyGuardAllowsSafeQueriesAndBlocksMutations() {
        assertTrue(SqlReadOnlyGuard.isReadOnly("SELECT id, name FROM Inventory WHERE id = 1"));
        assertTrue(SqlReadOnlyGuard.isReadOnly("WITH cte AS (SELECT 1 AS n) SELECT * FROM cte;"));
        assertTrue(SqlReadOnlyGuard.isReadOnly("EXPLAIN SELECT * FROM Inventory"));
        assertTrue(SqlReadOnlyGuard.isReadOnly("SELECT 'DROP TABLE Inventory; -- literal' AS msg"));

        assertFalse(SqlReadOnlyGuard.isReadOnly("DELETE FROM Inventory"));
        assertFalse(SqlReadOnlyGuard.isReadOnly("WITH x AS (DELETE FROM Inventory RETURNING *) SELECT * FROM x"));
        assertFalse(SqlReadOnlyGuard.isReadOnly("SELECT 1; DROP TABLE Inventory"));
        assertFalse(SqlReadOnlyGuard.isReadOnly("PRAGMA writable_schema = ON"));
        assertFalse(SqlReadOnlyGuard.isReadOnly("EXPLAIN ANALYZE SELECT * FROM Inventory"));
        assertFalse(SqlReadOnlyGuard.isReadOnly("ATTACH DATABASE '/tmp/x.db' AS x"));
        assertThrows(SecurityException.class,
                () -> SqlReadOnlyGuard.assertReadOnly("INSERT INTO Inventory VALUES (1)", "Test"));
    }

    @Test
    void mcpArgsConfinesExportWritesAndFileReads(@TempDir Path tempDir) throws Exception {
        byte[] payload = "safe-export-data".getBytes(StandardCharsets.UTF_8);
        Path written = McpArgs.safeWriteExportFile(tempDir, "reports/summary.txt", payload);
        assertTrue(written.startsWith(tempDir.toRealPath().resolve(McpArgs.EXPORTS_DIR_NAME)));
        assertArrayEquals(payload, Files.readAllBytes(written));

        byte[] readBack = McpArgs.safeReadConfinedFile(tempDir, "exports/reports/summary.txt", 1024);
        assertArrayEquals(payload, readBack);

        assertThrows(SecurityException.class,
                () -> McpArgs.safeWriteExportFile(tempDir, "../escape.txt", payload));
        assertThrows(SecurityException.class,
                () -> McpArgs.safeWriteExportFile(tempDir, tempDir.resolve("outside.txt").toString(), payload));
        assertThrows(SecurityException.class,
                () -> McpArgs.safeReadConfinedFile(tempDir, "../../etc/passwd", 1024));

        Path outsideFile = tempDir.getParent().resolve("symlink-outside-" + System.nanoTime() + ".txt");
        Files.writeString(outsideFile, "secret", StandardCharsets.UTF_8);
        try {
            Path link = tempDir.resolve("evil-link.txt");
            Files.createSymbolicLink(link, outsideFile);
            assertThrows(SecurityException.class,
                    () -> McpArgs.safeReadConfinedFile(tempDir, "evil-link.txt", 1024));
            Path exportLink = tempDir.resolve(McpArgs.EXPORTS_DIR_NAME).resolve("evil-out.txt");
            Files.createSymbolicLink(exportLink, outsideFile);
            assertThrows(SecurityException.class,
                    () -> McpArgs.safeWriteExportFile(tempDir, "evil-out.txt", payload));
        } finally {
            Files.deleteIfExists(outsideFile);
        }
    }

    @Test
    void cellConfigDefaultsHostToLoopbackAndLoadsJwksFile(@TempDir Path tempDir) throws Exception {
        Path jwksPath = tempDir.resolve("jwks.json");
        String jwks = "{\"keys\":[]}";
        Files.writeString(jwksPath, jwks, StandardCharsets.UTF_8);

        CellConfig config = CellConfig.from(
                new String[0],
                Map.of(
                        "DATASHEET_DATA_DIR", tempDir.toString(),
                        "DATASHEET_JWKS_FILE", jwksPath.toString()),
                new Properties());
        assertEquals("127.0.0.1", config.host());
        assertEquals(jwks, config.jwksJson());
    }

    @Test
    void urlPathSupportBlocksMetadataAndPrivateNetworksWhenRequested() {
        assertThrows(SecurityException.class,
                () -> UrlPathSupport.assertSafeOutboundUrl("http://169.254.169.254/latest/meta-data/", false));
        assertThrows(SecurityException.class,
                () -> UrlPathSupport.assertSafeOutboundUrl("http://127.0.0.1:8080/api", true));
        assertThrows(IllegalArgumentException.class,
                () -> UrlPathSupport.assertSafeOutboundUrl("file:///etc/passwd", false));
        assertEquals("a%20b%2Bc", UrlPathSupport.encodePathSegment("a b+c"));
        assertEquals("a b+c", UrlPathSupport.decodePathSegment("a%20b%2Bc"));
        assertEquals("a b+c", UrlPathSupport.decodePathSegment("a%20b+c"));
    }

    @Test
    void mcpHttpMintsFreshSessionIdsRejectsDisallowedOriginsAndServesOpenApi(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig(
                "sec-mcp-cell", "127.0.0.1", 0, tempDir, true,
                null, null, null, false, null, null, null, null, null,
                null, "https://trusted.example", null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            String initBody = JsonSupport.MAPPER.writeValueAsString(Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "sec-test", "version", "1.0"))));

            // Disallowed Origin rejected with 403
            HttpResponse<String> badOrigin = http.send(
                    HttpRequest.newBuilder(URI.create(mcpUrl))
                            .header("Content-Type", "application/json")
                            .header("Origin", "https://evil.example")
                            .POST(HttpRequest.BodyPublishers.ofString(initBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, badOrigin.statusCode());

            // Client-supplied Mcp-Session-Id on initialize is replaced by a fresh server UUID
            String attackerSession = "attacker-fixed-session-id";
            HttpResponse<String> initRes = http.send(
                    HttpRequest.newBuilder(URI.create(mcpUrl))
                            .header("Content-Type", "application/json")
                            .header("Origin", "https://trusted.example")
                            .header("Mcp-Session-Id", attackerSession)
                            .POST(HttpRequest.BodyPublishers.ofString(initBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, initRes.statusCode());
            String issuedSession = initRes.headers().firstValue("Mcp-Session-Id").orElse(null);
            assertNotNull(issuedSession);
            assertNotEquals(attackerSession, issuedSession);

            // Reading endpoints/openapi.json MCP resource succeeds without false 403
            String readBody = JsonSupport.MAPPER.writeValueAsString(Map.of(
                    "jsonrpc", "2.0",
                    "id", 2,
                    "method", "resources/read",
                    "params", Map.of("uri", "ds://sec-mcp-cell/endpoints/openapi.json")));
            HttpResponse<String> readRes = http.send(
                    HttpRequest.newBuilder(URI.create(mcpUrl))
                            .header("Content-Type", "application/json")
                            .header("Origin", "https://trusted.example")
                            .header("Mcp-Session-Id", issuedSession)
                            .POST(HttpRequest.BodyPublishers.ofString(readBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, readRes.statusCode());
            JsonNode readJson = JsonSupport.MAPPER.readTree(readRes.body());
            assertFalse(readJson.has("error"), "Unexpected MCP error reading openapi.json: " + readRes.body());
            assertTrue(readJson.path("result").path("contents").isArray());
            assertFalse(readJson.path("result").path("contents").isEmpty());
        }
    }
}
