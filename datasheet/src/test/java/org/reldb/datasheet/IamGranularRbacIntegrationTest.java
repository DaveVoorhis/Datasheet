package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.SiteEngineServer;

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

/**
 * End-to-end tests for granular {@code read}/{@code write}/{@code alter}/{@code delete} RBAC
 * across datasources, tables, views, updates, forms, reports, applications, SQL sessions,
 * virtual control-plane tables, rename/delete propagation, MCP tools, and role generation.
 */
class IamGranularRbacIntegrationTest {

    private static final String SECRET = "granular-rbac-secret-key-at-least-32-bytes";

    @Test
    void enforcesGranularPermissionsDenyOverridesFilteringSessionsAndLifecycle(@TempDir Path tempDir) throws Exception {
        SiteConfig cfg = new SiteConfig("cell-rbac", "127.0.0.1", 0, tempDir.resolve("cell"), true, null)
                .withAuth(true, SECRET, null, null, "https://issuer.local", "ds");
        long now = Instant.now().getEpochSecond();
        String adminTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "admin", "iss", "https://issuer.local", "aud", "ds", "exp", now + 600, "roles", List.of("admin")));
        String aliceTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "alice", "iss", "https://issuer.local", "aud", "ds", "exp", now + 600, "roles", List.of("analyst")));
        String builderTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "builder", "iss", "https://issuer.local", "aud", "ds", "exp", now + 600, "roles", List.of("form-builder")));
        String appUserTok = JwtVerifier.signHs256(SECRET, Map.of(
                "sub", "appuser", "iss", "https://issuer.local", "aud", "ds", "exp", now + 600, "roles", List.of("app-ops-app-user")));

        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = "http://127.0.0.1:" + server.getActualPort();

            // Admin creates a view, form, report, update, and application
            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/tables", adminTok,
                    Map.of("tableName", "SecretNotes", "primaryKey", "id",
                            "columns", List.of(Map.of("name", "body", "type", "TEXT")))).statusCode());

            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/views", adminTok, Map.of(
                    "id", "high-value",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT * FROM Inventory WHERE price >= 0")).statusCode());
            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/views", adminTok, Map.of(
                    "id", "hidden-view",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT * FROM Inventory")).statusCode());

            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/forms", adminTok, Map.of(
                    "id", "inv-form",
                    "title", "Inventory Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory")).statusCode());
            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/forms", adminTok, Map.of(
                    "id", "secret-form",
                    "title", "Secret Form",
                    "datasourceId", "inventory",
                    "tableName", "SecretNotes")).statusCode());

            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/reports", adminTok, Map.of(
                    "id", "inv-report",
                    "title", "Inventory Report",
                    "datasourceId", "inventory",
                    "tableName", "Inventory")).statusCode());
            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/reports", adminTok, Map.of(
                    "id", "secret-report",
                    "title", "Secret Report",
                    "datasourceId", "inventory",
                    "tableName", "SecretNotes")).statusCode());

            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/applications", adminTok, Map.of(
                    "id", "ops-app",
                    "name", "Ops App",
                    "homeFormId", "inv-form",
                    "formIds", List.of("inv-form"),
                    "reportIds", List.of("inv-report"))).statusCode());

            assertEquals(201, req(http, "POST", base + "/datasheets/default/api/v1/updates", adminTok, Map.of(
                    "id", "inv-sync",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "high-value",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "Inventory")).statusCode());

            // 1. Grant analyst read+write on inventory datasource, explicit DENY on SecretNotes table,
            //    read on inv-form / inv-report / high-value / ops-app
            grantRole(http, base, adminTok, "analyst", "DATASOURCE", "inventory", List.of("read", "write"), "ALLOW");
            grantRole(http, base, adminTok, "analyst", "TABLE", "inventory:SecretNotes", List.of("read", "write", "delete"), "DENY");
            grantRole(http, base, adminTok, "analyst", "FORM", "inv-form", List.of("read"), "ALLOW");
            grantRole(http, base, adminTok, "analyst", "REPORT", "inv-report", List.of("read"), "ALLOW");
            grantRole(http, base, adminTok, "analyst", "VIEW", "high-value", List.of("read"), "ALLOW");
            grantRole(http, base, adminTok, "analyst", "APPLICATION", "ops-app", List.of("read"), "ALLOW");

            // Verify DENY overrides ALLOW on SecretNotes
            assertEquals(200, req(http, "GET", base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", aliceTok, null).statusCode());
            assertEquals(403, req(http, "GET", base + "/datasheets/default/api/v1/datasources/inventory/tables/SecretNotes/rows", aliceTok, null).statusCode());

            // Verify /datasheets/default/api/v1/info filtering + capabilities
            HttpResponse<String> infoRes = req(http, "GET", base + "/datasheets/default/api/v1/info", aliceTok, null);
            assertEquals(200, infoRes.statusCode(), infoRes.body());
            JsonNode info = JsonSupport.MAPPER.readTree(infoRes.body());
            assertTrue(containsId(info.path("forms"), "inv-form"));
            assertFalse(containsId(info.path("forms"), "secret-form"));
            assertTrue(containsId(info.path("reports"), "inv-report"));
            assertFalse(containsId(info.path("reports"), "secret-report"));
            assertTrue(containsId(info.path("derivedDatasources"), "high-value"));
            assertFalse(containsId(info.path("derivedDatasources"), "hidden-view"));
            assertTrue(containsId(info.path("applications"), "ops-app"));
            assertFalse(info.path("capabilities").path("canCreateForm").asBoolean(true));
            assertTrue(info.path("capabilities").path("datasources").path("inventory").toString().contains("write"));

            // Verify list endpoints filter too
            assertFalse(req(http, "GET", base + "/datasheets/default/api/v1/forms", aliceTok, null).body().contains("secret-form"));
            assertFalse(req(http, "GET", base + "/datasheets/default/api/v1/reports", aliceTok, null).body().contains("secret-report"));
            assertFalse(req(http, "GET", base + "/datasheets/default/api/v1/views", aliceTok, null).body().contains("hidden-view"));
            assertEquals(403, req(http, "GET", base + "/datasheets/default/api/v1/updates/inv-sync", aliceTok, null).statusCode());

            // 2. SQL Session statement-level RBAC for analyst (has DATASOURCE read+write, NOT alter/delete)
            HttpResponse<String> openSess = req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions", aliceTok, Map.of());
            assertEquals(201, openSess.statusCode(), openSess.body());
            String sessId = JsonSupport.MAPPER.readTree(openSess.body()).path("sessionId").asText();
            assertEquals(200, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "SELECT COUNT(*) FROM Inventory")).statusCode());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "CREATE TABLE BlockedTbl (id INTEGER PRIMARY KEY)")).statusCode());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "DROP TABLE Inventory")).statusCode());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "ATTACH DATABASE ':memory:' AS extra")).statusCode());

            // Grant DATASOURCE:ALTER -> CREATE succeeds, DROP still denied
            String alterPermId = grantRole(http, base, adminTok, "analyst", "DATASOURCE", "inventory", List.of("alter"), "ALLOW");
            assertEquals(200, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "CREATE TABLE AllowedTbl (id INTEGER PRIMARY KEY)")).statusCode());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "DROP TABLE AllowedTbl")).statusCode());
            // Grant DATASOURCE:DELETE -> DROP succeeds
            String delPermId = grantRole(http, base, adminTok, "analyst", "DATASOURCE", "inventory", List.of("delete"), "ALLOW");
            assertEquals(200, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "DROP TABLE AllowedTbl")).statusCode());
            // Live revoke immediately denies
            assertEquals(200, req(http, "DELETE", base + "/api/v1/iam/permissions/" + alterPermId, adminTok, null).statusCode());
            assertEquals(200, req(http, "DELETE", base + "/api/v1/iam/permissions/" + delPermId, adminTok, null).statusCode());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/sql-sessions/" + sessId + "/execute",
                    aliceTok, Map.of("sql", "CREATE TABLE BlockedAgain (id INTEGER PRIMARY KEY)")).statusCode());

            // 3. Control-plane virtual table editing (form:inv-form) allowed for delegated FORM:ALTER user, denied for read-only analyst
            String formBuilderPermId = grantRole(http, base, adminTok, "form-builder", "FORM", "inv-form",
                    List.of("read", "alter", "delete"), "ALLOW");
            assertEquals(403, req(http, "PUT", base + "/datasheets/default/api/v1/forms/inv-form/tables/Form/rows/inv-form",
                    aliceTok, Map.of("title", "Unauthorized Title")).statusCode());
            HttpResponse<String> builderUpdate = req(http, "PUT", base + "/datasheets/default/api/v1/forms/inv-form/tables/Form/rows/inv-form",
                    builderTok, Map.of("title", "Delegated Title"));
            assertEquals(200, builderUpdate.statusCode(), builderUpdate.body());

            // 4. Rename & Delete permission propagation
            HttpResponse<String> renRes = req(http, "POST", base + "/datasheets/default/api/v1/forms/inv-form/rename",
                    builderTok, Map.of("newId", "inv-form-v2"));
            assertEquals(200, renRes.statusCode(), renRes.body());
            assertEquals(200, req(http, "GET", base + "/datasheets/default/api/v1/forms/inv-form-v2", builderTok, null).statusCode());
            assertTrue(req(http, "GET", base + "/api/v1/iam/permissions?resourceType=FORM", adminTok, null)
                    .body().contains("inv-form-v2"));
            // Rename back so app stays intact, then test delete cleanup on secret-form
            assertEquals(200, req(http, "POST", base + "/datasheets/default/api/v1/forms/inv-form-v2/rename",
                    builderTok, Map.of("newId", "inv-form")).statusCode());
            String tempPermId = grantRole(http, base, adminTok, "analyst", "FORM", "secret-form", List.of("read"), "ALLOW");
            assertEquals(200, req(http, "DELETE", base + "/datasheets/default/api/v1/forms/secret-form?force=true", adminTok, null).statusCode());
            assertFalse(req(http, "GET", base + "/api/v1/iam/permissions?resourceType=FORM", adminTok, null)
                    .body().contains(tempPermId));
            assertNotNullOrEmpty(formBuilderPermId);

            // 5. MCP JSON-RPC granular enforcement
            HttpResponse<String> mcpListForms = req(http, "POST", base + "/mcp", aliceTok, Map.of(
                    "jsonrpc", "2.0", "id", 1, "method", "tools/call",
                    "params", Map.of("name", "manage_form", "arguments", Map.of("action", "list"))));
            assertEquals(200, mcpListForms.statusCode());
            assertTrue(mcpListForms.body().contains("inv-form"));
            assertFalse(mcpListForms.body().contains("secret-form"));

            HttpResponse<String> mcpDelReportDenied = req(http, "POST", base + "/mcp", aliceTok, Map.of(
                    "jsonrpc", "2.0", "id", 2, "method", "tools/call",
                    "params", Map.of("name", "manage_report", "arguments", Map.of("action", "delete", "id", "inv-report"))));
            assertEquals(-32003, JsonSupport.MAPPER.readTree(mcpDelReportDenied.body()).path("error").path("code").asInt(),
                    mcpDelReportDenied.body());

            // 6. Generate role from application
            HttpResponse<String> genRole = req(http, "POST", base + "/datasheets/default/api/v1/iam/roles/generate-for-application/ops-app",
                    adminTok, Map.of("allowWrite", false));
            assertEquals(201, genRole.statusCode(), genRole.body());
            JsonNode genJson = JsonSupport.MAPPER.readTree(genRole.body());
            assertEquals("app-ops-app-user", genJson.path("role").path("name").asText());
            assertTrue(genJson.path("permissionsCreated").asInt() >= 4);

            // appUserTok (holding role app-ops-app-user) can now load ops-app runtime and read inv-form/inv-report, but not mutate
            HttpResponse<String> rtRes = req(http, "GET", base + "/datasheets/default/api/v1/applications/ops-app/runtime", appUserTok, null);
            assertEquals(200, rtRes.statusCode(), rtRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(rtRes.body()).path("effectiveReadOnly").asBoolean());
            assertEquals(403, req(http, "POST", base + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", appUserTok,
                    Map.of("sku", "NO", "name", "Blocked", "category", "X", "price", 1, "stock", 1, "status", "Active")).statusCode());
        }
    }

    private static void assertNotNullOrEmpty(String s) {
        assertTrue(s != null && !s.isBlank());
    }

    private static boolean containsId(JsonNode arr, String expected) {
        if (!arr.isArray()) return false;
        for (JsonNode n : arr) {
            if (expected.equals(n.path("id").asText())) return true;
        }
        return false;
    }

    private static String grantRole(
            HttpClient http, String base, String adminTok,
            String principalId,
            String resourceType, String resourceId,
            List<String> actions, String effect) throws Exception {
        HttpResponse<String> res = req(http, "POST", base + "/api/v1/iam/permissions", adminTok, Map.of(
                "principalType", "ROLE",
                "principalId", principalId,
                "datasheetId", "*",
                "resourceType", resourceType,
                "resourceId", resourceId,
                "actions", actions,
                "effect", effect));
        assertEquals(201, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body()).path("id").asText();
    }

    private static HttpResponse<String> req(
            HttpClient http, String method, String url, String bearer, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
