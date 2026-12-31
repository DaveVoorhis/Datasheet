package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.mcp.McpAuditRedactor;
import org.reldb.datasheet.mcp.McpProfile;
import org.reldb.datasheet.mcp.McpStdioTransport;
import org.reldb.datasheet.server.SiteEngineServer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpAuditAndOAuthIntegrationTest {

    private static final String SECRET = "phase2-audit-oauth-secret-key-at-least-32-bytes!";

    @Test
    void recordsImmediateRedactedAuditAndEnforcesAuditRbacAndOAuthDiscovery(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("audit-site", "127.0.0.1", 0, tempDir, true, null)
                .withAuth(true, SECRET, null, null, "https://issuer.example.test", "aud")
                .withMcpProfile(McpProfile.OPERATOR);

        long now = Instant.now().getEpochSecond();
        String adminTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "admin-user", "iss", "https://issuer.example.test", "aud", "aud",
                "exp", now + 600, "roles", List.of("site-admin")));
        String readerTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "reader-user", "iss", "https://issuer.example.test", "aud", "aud",
                "exp", now + 600, "roles", List.of("audit-viewer-candidate")));

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // 1. OAuth 2.1 RFC 9728 Protected Resource Metadata challenge on HTTP 401
            HttpResponse<String> unauthRoot = postMcp(http, base + "/mcp", null, null,
                    Map.of("jsonrpc", "2.0", "id", 1, "method", "ping", "params", Map.of()));
            assertEquals(401, unauthRoot.statusCode());
            String wwwAuthRoot = unauthRoot.headers().firstValue("WWW-Authenticate").orElse("");
            assertTrue(wwwAuthRoot.startsWith("Bearer resource_metadata=\""), wwwAuthRoot);
            String metaUrlRoot = wwwAuthRoot.substring(wwwAuthRoot.indexOf('"') + 1, wwwAuthRoot.lastIndexOf('"'));
            assertEquals(base + "/.well-known/oauth-protected-resource/mcp", metaUrlRoot);
            HttpResponse<String> metaRes = http.send(
                    HttpRequest.newBuilder(URI.create(metaUrlRoot)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metaRes.statusCode());
            JsonNode metaJson = JsonSupport.MAPPER.readTree(metaRes.body());
            assertEquals(base + "/mcp", metaJson.path("resource").asText());
            assertEquals("https://issuer.example.test", metaJson.path("authorization_servers").get(0).asText());
            assertTrue(metaJson.path("scopes_supported").toString().contains("openid"));
            assertTrue(metaJson.path("bearer_methods_supported").toString().contains("header"));

            // Pinned datasheet endpoint emits datasheet-scoped resource_metadata URL
            HttpResponse<String> unauthDs = postMcp(http, base + "/datasheets/default/mcp", null, null,
                    Map.of("jsonrpc", "2.0", "id", 1, "method", "ping", "params", Map.of()));
            assertEquals(401, unauthDs.statusCode());
            String wwwAuthDs = unauthDs.headers().firstValue("WWW-Authenticate").orElse("");
            String metaUrlDs = wwwAuthDs.substring(wwwAuthDs.indexOf('"') + 1, wwwAuthDs.lastIndexOf('"'));
            assertEquals(base + "/.well-known/oauth-protected-resource/datasheets/default/mcp", metaUrlDs);
            HttpResponse<String> metaDsRes = http.send(
                    HttpRequest.newBuilder(URI.create(metaUrlDs)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metaDsRes.statusCode());
            assertEquals(base + "/datasheets/default/mcp",
                    JsonSupport.MAPPER.readTree(metaDsRes.body()).path("resource").asText());

            // 2. Grant reader broad DATASOURCE:site:system:read — must STILL be blocked on Mcp_Audit
            postJsonBearer(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "audit-viewer-candidate", "datasheetId", "*",
                    "resourceType", "DATASOURCE", "resourceId", "site:system",
                    "actions", List.of("read"), "effect", "ALLOW"));
            HttpResponse<String> blockedAuditRead = getBearer(http,
                    base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows", readerTok);
            assertEquals(403, blockedAuditRead.statusCode(), blockedAuditRead.body());

            // Explicit TABLE:site:system:Mcp_Audit:read grants access
            postJsonBearer(http, base + "/api/v1/iam/permissions", adminTok, Map.of(
                    "principalType", "ROLE", "principalId", "audit-viewer-candidate", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "site:system:Mcp_Audit",
                    "actions", List.of("read"), "effect", "ALLOW"));
            HttpResponse<String> allowedAuditRead = getBearer(http,
                    base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows", readerTok);
            assertEquals(200, allowedAuditRead.statusCode(), allowedAuditRead.body());

            // 3. Initialize HTTP MCP session with clientInfo.name and run approved, rejected, denied, secret, and resource error calls
            HttpResponse<String> initResp = postMcp(http, base + "/mcp", adminTok, null, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "initialize",
                    "params", Map.of(
                            "protocolVersion", "2025-06-18",
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", "audit-http-agent", "version", "1.0"))));
            assertEquals(200, initResp.statusCode());
            String sid = initResp.headers().firstValue("Mcp-Session-Id").orElse(null);
            assertNotNull(sid);

            // Approved mutation (small price update within 20% guard)
            JsonNode getRow = rpc(http, base + "/mcp", adminTok, sid, 2, "tools/call", Map.of(
                    "name", "get_row",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1")));
            double origPrice = getRow.path("result").path("structuredContent").path("row").path("price").asDouble();
            JsonNode approved = rpc(http, base + "/mcp", adminTok, sid, 3, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of(
                            "datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", origPrice + 0.5))));
            assertFalse(approved.path("result").path("isError").asBoolean(), approved.toPrettyString());

            // Hook-rejected mutation (>20% jump rejected by PriceGuardPlugin)
            JsonNode rejected = rpc(http, base + "/mcp", adminTok, sid, 4, "tools/call", Map.of(
                    "name", "update_row",
                    "arguments", Map.of(
                            "datasourceId", "inventory", "tableName", "Inventory", "primaryKey", "1",
                            "updates", Map.of("price", origPrice * 5.0))));
            assertTrue(rejected.path("result").path("isError").asBoolean(), rejected.toPrettyString());

            // Denied by profile (operator cannot run create_table)
            JsonNode denied = rpc(http, base + "/mcp", adminTok, sid, 5, "tools/call", Map.of(
                    "name", "create_table",
                    "arguments", Map.of("datasourceId", "inventory", "tableName", "Blocked")));
            assertEquals(-32003, denied.path("error").path("code").asInt());

            // Secret redaction check via insert/query call (fails validation/error, still audited!)
            rpc(http, base + "/mcp", adminTok, sid, 6, "tools/call", Map.of(
                    "name", "list_rows",
                    "arguments", Map.of(
                            "datasourceId", "inventory",
                            "tableName", "Inventory",
                            "password", "ultra-secret-pw-99",
                            "apiKey", "my-api-key-88",
                            "filter", "Bearer super-bearer-tok eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTYifQ.sigXYZ123 dsat_secret999 jdbc:postgresql://u:dbpass123@host/db")));

            // Failed resources/read
            JsonNode badRes = rpc(http, base + "/mcp", adminTok, sid, 7, "resources/read", Map.of(
                    "uri", "ds://audit-site/datasheets/default/inventory/NoSuchTable/rows"));
            assertTrue(badRes.has("error"));

            // 4. Immediately query site:system/Mcp_Audit (no sleep / flush wait!)
            HttpResponse<String> auditResp = getBearer(http,
                    base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows", adminTok);
            assertEquals(200, auditResp.statusCode());
            String auditBody = auditResp.body();
            JsonNode rows = JsonSupport.MAPPER.readTree(auditBody).path("rows");
            assertTrue(rows.size() >= 6, auditBody);

            // Verify zero secrets leaked anywhere
            assertFalse(auditBody.contains("ultra-secret-pw-99"), auditBody);
            assertFalse(auditBody.contains("my-api-key-88"), auditBody);
            assertFalse(auditBody.contains("super-bearer-tok"), auditBody);
            assertFalse(auditBody.contains("sigXYZ123"), auditBody);
            assertFalse(auditBody.contains("dsat_secret999"), auditBody);
            assertFalse(auditBody.contains("dbpass123"), auditBody);

            boolean sawApproved = false;
            boolean sawRejected = false;
            boolean sawDenied = false;
            boolean sawResError = false;
            for (JsonNode r : rows) {
                assertEquals("audit-http-agent", r.path("client_name").asText());
                assertEquals("HTTP", r.path("transport").asText());
                assertEquals("admin-user", r.path("principal").asText());
                String tool = r.path("tool_name").asText();
                String hookStatus = r.path("hook_status").asText();
                String outcome = r.path("outcome").asText();
                if ("update_row".equals(tool) && "APPROVED".equals(hookStatus) && "OK".equals(outcome)) {
                    sawApproved = true;
                }
                if ("update_row".equals(tool) && "REJECTED".equals(hookStatus) && "DENIED".equals(outcome)) {
                    sawRejected = true;
                    assertFalse(r.path("hook_message").asText("").isBlank());
                }
                if ("create_table".equals(tool) && "DENIED".equals(outcome)) {
                    sawDenied = true;
                }
                if ("resources/read".equals(tool) && "ERROR".equals(outcome)) {
                    sawResError = true;
                }
            }
            assertTrue(sawApproved, auditBody);
            assertTrue(sawRejected, auditBody);
            assertTrue(sawDenied, auditBody);
            assertTrue(sawResError, auditBody);

            // 4b. Cross-datasheet Mcp_Audit isolation: non-admin in 'default' must NOT see 'ds-beta' records
            postJsonBearer(http, base + "/api/v1/datasheets", adminTok, Map.of("id", "ds-beta", "name", "Beta"));
            JsonNode betaCall = rpc(http, base + "/datasheets/ds-beta/mcp", adminTok, null, 20, "tools/call", Map.of(
                    "name", "list_datasources", "arguments", Map.of("betaMarker", "BETA-ONLY-SECRET-MARKER")));
            assertFalse(betaCall.path("result").path("isError").asBoolean(), betaCall.toPrettyString());

            // Admin sees both default and ds-beta records
            String adminAuditBody = getBearer(http,
                    base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows", adminTok).body();
            assertTrue(adminAuditBody.contains("BETA-ONLY-SECRET-MARKER"), "Admin should see site-wide audit records");

            // Non-admin reader sees only 'default' records
            String readerAuditBody = getBearer(http,
                    base + "/datasheets/default/api/v1/system/tables/Mcp_Audit/rows", readerTok).body();
            assertFalse(readerAuditBody.contains("BETA-ONLY-SECRET-MARKER"),
                    "Non-admin must NOT see Mcp_Audit rows from another datasheet: " + readerAuditBody);
            assertTrue(readerAuditBody.contains("\"datasheet_id\":\"default\""), readerAuditBody);
        }

        // 4c. McpAuditRedactor scrubs Basic auth and URL query secrets while preserving harmless params
        String scrubbed = McpAuditRedactor.scrubString(
                "Authorization: Basic dXNlcjpzdXBlcnNlY3JldA== https://example.test/api?page=2&token=tok_abc123&secret=sec_xyz&client_secret=csec_99&auth_token=atok_77&custom_token=ctok_55");
        assertFalse(scrubbed.contains("dXNlcjpzdXBlcnNlY3JldA=="), scrubbed);
        assertFalse(scrubbed.contains("tok_abc123"), scrubbed);
        assertFalse(scrubbed.contains("sec_xyz"), scrubbed);
        assertFalse(scrubbed.contains("csec_99"), scrubbed);
        assertFalse(scrubbed.contains("atok_77"), scrubbed);
        assertFalse(scrubbed.contains("ctok_55"), scrubbed);
        assertTrue(scrubbed.contains("page=2"), scrubbed);
        assertTrue(scrubbed.contains("Authorization: ***"), scrubbed);
        assertEquals("Basic ***", McpAuditRedactor.scrubString("Basic dXNlcjpzdXBlcnNlY3JldA=="));

        String scrubbedArgs = McpAuditRedactor.redactArguments(JsonSupport.MAPPER.readTree(
                "{\"url\":\"https://api.test/data?ok=1&token=qtok1&secret=qsec1\",\"header\":\"Basic YWxhZGRpbjpvcGVuc2VzYW1l\"}"));
        assertFalse(scrubbedArgs.contains("qtok1"), scrubbedArgs);
        assertFalse(scrubbedArgs.contains("qsec1"), scrubbedArgs);
        assertFalse(scrubbedArgs.contains("YWxhZGRpbjpvcGVuc2VzYW1l"), scrubbedArgs);
        assertTrue(scrubbedArgs.contains("ok=1"), scrubbedArgs);

        // 5. Stdio transport captures client_name and transport=STDIO
        SiteConfig stdioCfg = new SiteConfig("audit-stdio", "127.0.0.1", 0, tempDir.resolve("stdio"), true, null);
        try (SiteEngineServer server = new SiteEngineServer(stdioCfg)) {
            server.start();
            String input = """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"audit-stdio-agent","version":"2.0"}}}
                    {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_datasources","arguments":{}}}
                    """;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            new McpStdioTransport(
                    server.getMcpService(),
                    new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8)).run();

            var records = server.getIamService().getRepository().listMcpAuditRecords(20);
            assertFalse(records.isEmpty());
            assertEquals("STDIO", records.getFirst().transport());
            assertEquals("audit-stdio-agent", records.getFirst().clientName());
            assertEquals("list_datasources", records.getFirst().toolName());
            assertEquals("OK", records.getFirst().outcome());
        }
    }

    private static JsonNode rpc(HttpClient http, String url, String bearer, String sessionId, int id,
                                String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> resp = postMcp(http, url, bearer, sessionId,
                Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> postMcp(HttpClient http, String url, String bearer, String sessionId,
                                                Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (sessionId != null) b.header("Mcp-Session-Id", sessionId);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void postJsonBearer(HttpClient http, String url, String bearer, Object body) throws Exception {
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(resp.statusCode() >= 200 && resp.statusCode() < 300, resp.body());
    }

    private static HttpResponse<String> getBearer(HttpClient http, String url, String bearer) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + bearer)
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
