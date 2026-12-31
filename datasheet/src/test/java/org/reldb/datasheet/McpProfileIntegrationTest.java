package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.mcp.McpStdioTransport;
import org.reldb.datasheet.server.SiteEngineServer;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpProfileIntegrationTest {

    private static final String SECRET = "mcp-profile-integration-secret-32-bytes!";

    @Test
    void streamableHttpReadonlyEnforcesProfileSqlGuardAndLegacySse(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("mcp-ro", "127.0.0.1", 0, tempDir, true, null)
                .withMcpPolicy(new McpPolicyConfig(McpProfile.READONLY, List.of(), List.of()));
        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = base + "/mcp";

            JsonNode listRes = rpc(http, mcpUrl, 1, "tools/list", Map.of());
            assertEquals(11, listRes.path("result").path("tools").size());
            String names = listRes.path("result").path("tools").toString();
            assertFalse(names.contains("\"insert_row\""));
            assertFalse(names.contains("\"create_table\""));

            // SELECT succeeds
            JsonNode sel = rpc(http, mcpUrl, 2, "tools/call", Map.of(
                    "name", "query_sql",
                    "arguments", Map.of("datasourceId", "inventory", "sql", "SELECT COUNT(*) AS cnt FROM Inventory")));
            assertFalse(sel.path("result").path("isError").asBoolean(), sel.toPrettyString());

            // Data-modifying SQL, multi-statement, and modifying CTEs are rejected even on writable SQLite
            for (String badSql : List.of(
                    "INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES ('BAD', 'X', 'C', 1, 1, 'Active') RETURNING *",
                    "DELETE FROM Inventory WHERE id = 1 RETURNING *",
                    "SELECT 1; DELETE FROM Inventory",
                    "WITH d AS (DELETE FROM Inventory WHERE id = 1 RETURNING *) SELECT * FROM d")) {
                JsonNode res = rpc(http, mcpUrl, 3, "tools/call", Map.of(
                        "name", "query_sql",
                        "arguments", Map.of("datasourceId", "inventory", "sql", badSql)));
                assertTrue(res.has("error") || res.path("result").path("isError").asBoolean(),
                        "Expected rejection for SQL: " + badSql + " got " + res);
            }

            // Excluded tools return -32003 PROFILE_EXCLUDED
            JsonNode ins = rpc(http, mcpUrl, 4, "tools/call", Map.of(
                    "name", "insert_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "values", Map.of("sku", "NO"))));
            assertEquals(-32003, ins.path("error").path("code").asInt());
            assertEquals("PROFILE_EXCLUDED", ins.path("error").path("data").path("reason").asText());

            // Legacy alias get_cell_info works in readonly
            JsonNode aliasRes = rpc(http, mcpUrl, 5, "tools/call", Map.of(
                    "name", "get_cell_info", "arguments", Map.of()));
            assertFalse(aliasRes.has("error"), aliasRes.toPrettyString());

            // Legacy HTTP+SSE transport enforces readonly profile on tools/list and tools/call
            CompletableFuture<String> endpointFuture = new CompletableFuture<>();
            CompletableFuture<String> listMsgFuture = new CompletableFuture<>();
            CompletableFuture<String> denyMsgFuture = new CompletableFuture<>();
            http.sendAsync(
                    HttpRequest.newBuilder(URI.create(base + "/mcp/sse")).header("Accept", "text/event-stream").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream())
                    .thenAccept(resp -> Thread.startVirtualThread(() -> {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                            String ev = null;
                            String line;
                            while ((line = br.readLine()) != null) {
                                if (line.startsWith("event:")) {
                                    ev = line.substring(6).trim();
                                } else if (line.startsWith("data:")) {
                                    String data = line.substring(5).trim();
                                    if ("endpoint".equals(ev)) {
                                        endpointFuture.complete(data);
                                    } else if ("message".equals(ev)) {
                                        if (!listMsgFuture.isDone()) listMsgFuture.complete(data);
                                        else {
                                            denyMsgFuture.complete(data);
                                            break;
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }));
            String postPath = endpointFuture.get(5, TimeUnit.SECONDS);
            postJson(http, base + postPath, Map.of("jsonrpc", "2.0", "id", 10, "method", "tools/list"));
            JsonNode sseList = JsonSupport.MAPPER.readTree(listMsgFuture.get(5, TimeUnit.SECONDS));
            assertEquals(11, sseList.path("result").path("tools").size());

            postJson(http, base + postPath, Map.of("jsonrpc", "2.0", "id", 11, "method", "tools/call",
                    "params", Map.of("name", "insert_row", "arguments", Map.of())));
            JsonNode sseDeny = JsonSupport.MAPPER.readTree(denyMsgFuture.get(5, TimeUnit.SECONDS));
            assertEquals(-32003, sseDeny.path("error").path("code").asInt());
            assertEquals("PROFILE_EXCLUDED", sseDeny.path("error").path("data").path("reason").asText());
        }
    }

    @Test
    void perDatasheetManifestPolicyPinnedEndpointAndPatchValidation(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("mcp-ds-pol", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            assertEquals(201, postJson(http, base + "/api/v1/datasheets", Map.of("id", "locked-ds", "name", "Locked")).statusCode());

            // Invalid profile returns HTTP 400
            HttpResponse<String> badPatch = patchJson(http, base + "/api/v1/datasheets/locked-ds",
                    Map.of("mcpPolicy", Map.of("profile", "superuser")));
            assertEquals(400, badPatch.statusCode());

            // Valid policy persists across unload/reload
            HttpResponse<String> okPatch = patchJson(http, base + "/api/v1/datasheets/locked-ds",
                    Map.of("mcpPolicy", Map.of("profile", "readonly", "denyTools", List.of("query_sql"))));
            assertEquals(200, okPatch.statusCode(), okPatch.body());
            postJson(http, base + "/api/v1/datasheets/locked-ds/unload", Map.of());

            Path manifestPath = server.getDatasheetManager().getDataDir("locked-ds").resolve("manifest.json");
            assertTrue(Files.readString(manifestPath).contains("\"readonly\""));

            // Pinned /datasheets/locked-ds/mcp hides switch_datasheet, query_sql, and writes (<= 9 tools)
            String pinnedUrl = base + "/datasheets/locked-ds/mcp";
            JsonNode listRes = rpc(http, pinnedUrl, 1, "tools/list", Map.of());
            assertEquals(9, listRes.path("result").path("tools").size());
            assertEquals("TOOL_DENIED",
                    rpc(http, pinnedUrl, 2, "tools/call", Map.of("name", "query_sql", "arguments", Map.of()))
                            .path("error").path("data").path("reason").asText());
            assertEquals("PROFILE_EXCLUDED",
                    rpc(http, pinnedUrl, 3, "tools/call", Map.of("name", "insert_row", "arguments", Map.of()))
                            .path("error").path("data").path("reason").asText());
            assertEquals("ACTION_NOT_PERMITTED",
                    rpc(http, pinnedUrl, 4, "tools/call", Map.of("name", "switch_datasheet", "arguments", Map.of("id", "default")))
                            .path("error").path("data").path("reason").asText());

            // Site-level /mcp targeting locked-ds also honors locked-ds's policy
            JsonNode crossRes = rpc(http, base + "/mcp", 5, "tools/call", Map.of(
                    "name", "insert_row",
                    "arguments", Map.of("datasheetId", "locked-ds", "values", Map.of())));
            assertEquals(-32003, crossRes.path("error").path("code").asInt());
            assertEquals("PROFILE_EXCLUDED", crossRes.path("error").path("data").path("reason").asText());

            // Non-existent datasheetId does not throw in getMcpPolicy
            JsonNode missingRes = rpc(http, base + "/mcp", 6, "tools/call", Map.of(
                    "name", "insert_row",
                    "arguments", Map.of("datasheetId", "does-not-exist", "values", Map.of())));
            assertTrue(missingRes.has("error"));
        }
    }

    @Test
    void stdioDefaultsToOperatorWritesStderrNoticeAndBlocksManifestEscalation(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("mcp-stdio", "127.0.0.1", 0, tempDir, true, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg)) {
            server.start();
            // Manifest tries to escalate to admin — must stay capped at operator!
            server.getDatasheetManager().updateMetadata("default", null, null, null, false,
                    new McpPolicyConfig(McpProfile.ADMIN, List.of("create_table"), List.of()), true);

            String input = """
                    {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}
                    {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"update_row","arguments":{"datasourceId":"inventory","tableName":"Inventory","primaryKey":"1","updates":{"price":999.0}}}}
                    {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"create_table","arguments":{"datasourceId":"inventory","tableName":"Hack","columns":[{"name":"id","datasheetType":"INTEGER","primaryKey":true}]}}}
                    """;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            new McpStdioTransport(
                    server.getMcpService(),
                    new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8)).run();

            String[] errLines = err.toString(StandardCharsets.UTF_8).trim().split("\\R");
            assertEquals(1, errLines.length);
            assertTrue(errLines[0].contains("active profile 'operator'"));
            assertTrue(errLines[0].contains("--mcp-profile readonly"));

            String[] outLines = out.toString(StandardCharsets.UTF_8).trim().split("\\R");
            assertEquals(3, outLines.length);
            JsonNode list = JsonSupport.MAPPER.readTree(outLines[0]);
            assertFalse(list.path("result").path("tools").toString().contains("\"create_table\""));
            JsonNode hookRej = JsonSupport.MAPPER.readTree(outLines[1]);
            assertTrue(hookRej.path("result").path("isError").asBoolean());
            assertTrue(hookRej.path("result").path("content").get(0).path("text").asText().contains("20%"));
            JsonNode blocked = JsonSupport.MAPPER.readTree(outLines[2]);
            assertEquals(-32003, blocked.path("error").path("code").asInt());
            assertEquals("PROFILE_EXCLUDED", blocked.path("error").path("data").path("reason").asText());
        }
    }

    @Test
    void authEnabledRbacIntersectionAndExplicitAdminCap(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("mcp-auth-prof", "127.0.0.1", 0, tempDir, true, null)
                .withAuth(true, SECRET, null, null, "iss", "aud")
                .withMcpProfile(McpProfile.ADMIN);
        long now = Instant.now().getEpochSecond();
        String readerTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "ro-user", "iss", "iss", "aud", "aud", "exp", now + 600, "roles", List.of("ro")));
        String adminTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "root", "iss", "iss", "aud", "aud", "exp", now + 600, "roles", List.of("admin")));

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            postJsonBearer(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "ro", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "inventory:Inventory",
                    "actions", List.of("read"), "effect", "ALLOW"));

            // Read-only user under --mcp-profile admin is STILL blocked by handler RBAC on write actions
            JsonNode createView = rpcBearer(http, base + "/mcp", readerTok, 1, "tools/call", Map.of(
                    "name", "manage_sql_views",
                    "arguments", Map.of("action", "create", "datasourceId", "inventory", "viewName", "v1", "selectSql", "SELECT 1")));
            assertEquals(-32003, createView.path("error").path("code").asInt(), createView.toPrettyString());

            JsonNode revertMig = rpcBearer(http, base + "/mcp", readerTok, 2, "tools/call", Map.of(
                    "name", "manage_schema_migrations",
                    "arguments", Map.of("action", "revert", "datasourceId", "inventory", "changeSetId", "x")));
            assertEquals(-32003, revertMig.path("error").path("code").asInt(), revertMig.toPrettyString());

            // Admin sees full 63-tool surface
            JsonNode adminList = rpcBearer(http, base + "/mcp", adminTok, 3, "tools/list", Map.of());
            assertEquals(63, adminList.path("result").path("tools").size());
        }
    }

    private static JsonNode rpc(HttpClient http, String url, int id, String method, Map<String, Object> params) throws Exception {
        return rpcBearer(http, url, null, id, method, params);
    }

    private static JsonNode rpcBearer(HttpClient http, String url, String bearer, int id, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> resp = postJsonBearer(http, url, bearer, Map.of(
                "jsonrpc", "2.0", "id", id, "method", method, "params", params));
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return postJsonBearer(http, url, null, body);
    }

    private static HttpResponse<String> postJsonBearer(HttpClient http, String url, String bearer, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
