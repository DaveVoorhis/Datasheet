package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.JwtVerifier;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

/**
 * Integration tests for Milestone 3: Offline-capable Identity &amp; Access Management (IAM)
 * across {@code HS256}/{@code RS256}/{@code ES256}, PEM/JWKS, local Cells, shared {@code ds://} Cells,
 * and MCP JSON-RPC.
 */
class IamRbacIntegrationTest {

    private static final String SHARED_SECRET = "offline-jwt-super-secret-key-at-least-32-bytes";
    private static final String ISSUER = "https://idp.offline.local";
    private static final String AUDIENCE = "datasheet-cells";

    @Test
    void verifiesOfflineHs256Rs256PemAndEs256JwksTokensWithClaimValidation() throws Exception {
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaPair = rsaGen.generateKeyPair();
        RSAPublicKey rsaPub = (RSAPublicKey) rsaPair.getPublic();
        String rsaPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(rsaPub.getEncoded())
                + "\n-----END PUBLIC KEY-----";

        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();
        ECPublicKey ecPub = (ECPublicKey) ecPair.getPublic();

        String jwksJson = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "keys", List.of(
                        Map.of(
                                "kty", "RSA",
                                "kid", "rsa-k1",
                                "n", b64uUnsigned(rsaPub.getModulus()),
                                "e", b64uUnsigned(rsaPub.getPublicExponent())),
                        Map.of(
                                "kty", "EC",
                                "kid", "ec-k1",
                                "crv", "P-256",
                                "x", b64uFixed(ecPub.getW().getAffineX()),
                                "y", b64uFixed(ecPub.getW().getAffineY())))));

        JwtVerifier verifier = new JwtVerifier(SHARED_SECRET, rsaPem, jwksJson, ISSUER, AUDIENCE);
        long now = Instant.now().getEpochSecond();

        // 1. HS256
        String hsToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "alice",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 300,
                "roles", List.of("analyst")));
        IamPrincipal hsPrincipal = verifier.verify(hsToken);
        assertEquals("alice", hsPrincipal.subject());
        assertTrue(hsPrincipal.roles().contains("analyst"));

        // 2. RS256 via kid in JWKS / PEM
        String rsToken = JwtVerifier.signRs256(rsaPair.getPrivate(), Map.of(
                "sub", "svc-rs",
                "iss", ISSUER,
                "aud", List.of("other", AUDIENCE),
                "exp", now + 300,
                "roles", List.of("admin")), "rsa-k1");
        IamPrincipal rsPrincipal = verifier.verify(rsToken);
        assertEquals("svc-rs", rsPrincipal.subject());
        assertTrue(rsPrincipal.admin());

        // 3. ES256 (P1363 raw 64-byte signature) verified against EC JWK
        String esToken = signEs256(ecPair.getPrivate(), Map.of(
                "sub", "svc-es",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 300,
                "permissions", List.of("table:inventory:Inventory:read")));
        IamPrincipal esPrincipal = verifier.verify(esToken);
        assertEquals("svc-es", esPrincipal.subject());
        assertTrue(esPrincipal.permissions().contains("table:inventory:Inventory:read"));

        // 4. Reject expired / bad issuer / bad audience / tampered signature
        String expired = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "alice", "iss", ISSUER, "aud", AUDIENCE, "exp", now - 120));
        assertThrows(SecurityException.class, () -> verifier.verify(expired));

        String badIss = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "alice", "iss", "https://evil.local", "aud", AUDIENCE, "exp", now + 300));
        assertThrows(SecurityException.class, () -> verifier.verify(badIss));

        String badAud = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "alice", "iss", ISSUER, "aud", "wrong-aud", "exp", now + 300));
        assertThrows(SecurityException.class, () -> verifier.verify(badAud));

        String tampered = hsToken.substring(0, hsToken.lastIndexOf('.') + 1) + "AAAA";
        assertThrows(SecurityException.class, () -> verifier.verify(tampered));
    }

    @Test
    void enforcesPerTableEndpointPluginDsAndMcpRbacAcrossCells(@TempDir Path tempDir) throws Exception {
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaPair = rsaGen.generateKeyPair();
        String rsaPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(rsaPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";

        SiteConfig cfgA = new SiteConfig("cell-iam-a", "127.0.0.1", 0, tempDir.resolve("site-a"), true, null)
                .withAuth(true, SHARED_SECRET, rsaPem, null, ISSUER, AUDIENCE);
        SiteConfig cfgB = new SiteConfig("cell-iam-b", "127.0.0.1", 0, tempDir.resolve("site-b"), false, null)
                .withAuth(true, SHARED_SECRET, rsaPem, null, ISSUER, AUDIENCE);

        long now = Instant.now().getEpochSecond();
        String adminToken = JwtVerifier.signRs256(rsaPair.getPrivate(), Map.of(
                "sub", "root-admin",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("admin")), null);
        String editorToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "editor-bob",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("inventory-editor")));
        String readerToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "reader-carol",
                "iss", ISSUER,
                "aud", AUDIENCE,
                "exp", now + 600,
                "roles", List.of("inventory-reader")));

        try (SiteEngineServer cellA = new SiteEngineServer(cfgA);
             SiteEngineServer cellB = new SiteEngineServer(cfgB);
             HttpClient http = HttpClient.newHttpClient()) {
            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // 1. Health & /api/v1/iam/status remain accessible without token; /api/v1/site/info requires JWT (401)
            assertEquals(200, request(http, "GET", baseA + "/api/v1/health", null, null).statusCode());
            HttpResponse<String> statusAnon = request(http, "GET", baseA + "/api/v1/iam/status", null, null);
            assertEquals(200, statusAnon.statusCode());
            assertTrue(JsonSupport.MAPPER.readTree(statusAnon.body()).get("authEnabled").asBoolean());

            assertEquals(401, request(http, "GET", baseA + "/api/v1/site/info", null, null).statusCode());
            assertEquals(401, request(http, "POST", baseA + "/mcp", null,
                    Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list")).statusCode());

            // 2. Admin sets up second table (AuditLog) and granular RBAC policies on Cell A
            assertEquals(201, request(http, "POST", baseA + "/datasheets/default/api/v1/datasources/inventory/tables", adminToken,
                    Map.of("tableName", "AuditLog", "primaryKey", "id",
                            "columns", List.of(Map.of("name", "note", "type", "TEXT")))).statusCode());

            // Grant role:inventory-editor read+insert on inventory:Inventory, ALLOW POST /quote-check, ALLOW PriceGuardPlugin
            assertEquals(201, request(http, "POST", baseA + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:inventory-editor",
                    "targetType", "TABLE",
                    "targetPattern", "inventory:Inventory",
                    "actions", List.of("read", "insert"),
                    "effect", "ALLOW")).statusCode());
            assertEquals(201, request(http, "POST", baseA + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:inventory-editor",
                    "targetType", "ENDPOINT",
                    "targetPattern", "GET:/quotes/:sku",
                    "actions", List.of("invoke"),
                    "effect", "ALLOW")).statusCode());
            assertEquals(201, request(http, "POST", baseA + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:inventory-editor",
                    "targetType", "PLUGIN",
                    "targetPattern", "PriceGuardPlugin",
                    "actions", List.of("invoke"),
                    "effect", "ALLOW")).statusCode());

            // Grant role:inventory-reader read-only on exposed & external ds:// inventory
            assertEquals(201, request(http, "POST", baseA + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:inventory-reader",
                    "targetType", "TABLE",
                    "targetPattern", "inventory:Inventory",
                    "actions", List.of("read"),
                    "effect", "ALLOW")).statusCode());
            assertEquals(201, request(http, "POST", baseB + "/api/v1/iam/policies", adminToken, Map.of(
                    "principal", "role:inventory-reader",
                    "targetType", "TABLE",
                    "targetPattern", "ds:shared-inv:Inventory",
                    "actions", List.of("read"),
                    "effect", "ALLOW")).statusCode());

            // 3. Verify Cell A table filtering + read/insert allowed vs delete/AuditLog denied (403)
            HttpResponse<String> editorTables = request(http, "GET", baseA + "/datasheets/default/api/v1/datasources/inventory/tables", editorToken, null);
            assertEquals(200, editorTables.statusCode());
            assertTrue(editorTables.body().contains("Inventory"));
            assertFalse(editorTables.body().contains("AuditLog"));

            assertEquals(200, request(http, "GET", baseA + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", editorToken, null).statusCode());
            assertEquals(403, request(http, "GET", baseA + "/datasheets/default/api/v1/datasources/inventory/tables/AuditLog/rows", editorToken, null).statusCode());
            HttpResponse<String> editorInsert = request(http, "POST", baseA + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows", editorToken,
                    Map.of("sku", "SKU-IAM-1", "name", "IAM Sensor", "category", "Security", "price", 90, "stock", 12, "status", "Active"));
            assertEquals(201, editorInsert.statusCode(), editorInsert.body());
            assertEquals(403, request(http, "DELETE", baseA + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/1", editorToken, null).statusCode());

            // 4. Hosted endpoints & plugin invocation permissions
            assertEquals(200, request(http, "GET", baseA + "/datasheets/default/endpoints/quotes/SKU-1001", editorToken, null).statusCode());
            assertEquals(403, request(http, "GET", baseA + "/datasheets/default/endpoints/quotes/SKU-1001", readerToken, null).statusCode());
            assertEquals(200, request(http, "POST", baseA + "/datasheets/default/api/v1/logic/invoke/PriceGuardPlugin", editorToken,
                    Map.of("datasourceId", "inventory", "tableName", "Inventory", "columnName", "price",
                            "eventType", "INSERT", "newValue", 50)).statusCode());
            assertEquals(403, request(http, "POST", baseA + "/datasheets/default/api/v1/logic/invoke/PriceGuardPlugin", readerToken,
                    Map.of("datasourceId", "inventory", "tableName", "Inventory", "columnName", "price",
                            "eventType", "INSERT", "newValue", 50)).statusCode());

            // 5. Shared ds:// Cell A <-> Cell B with Caller JWT forwarding
            assertEquals(201, request(http, "POST", baseA + "/datasheets/default/api/v1/resources", adminToken, Map.of(
                    "datasourceId", "inventory",
                    "resourceName", "shared-inv",
                    "includedTables", List.of("Inventory"),
                    "readOnly", false,
                    "allowQuery", true,
                    "enabled", true)).statusCode());
            assertEquals(201, request(http, "POST", baseB + "/datasheets/default/api/v1/peers", adminToken,
                    Map.of("siteId", "cell-iam-a", "baseUrl", baseA)).statusCode());
            assertEquals(201, request(http, "POST", baseB + "/datasheets/default/api/v1/ds", adminToken,
                    Map.of("id", "shared-inv", "resourceUri", "ds://cell-iam-a/datasheets/default/resources/shared-inv")).statusCode());

            // Carol (reader) reads shared ds:// via Cell B -> succeeds (JWT forwarded to Cell A)
            HttpResponse<String> dsRead = request(http, "GET", baseB + "/datasheets/default/api/v1/ds/shared-inv/tables/Inventory/rows", readerToken, null);
            assertEquals(200, dsRead.statusCode(), dsRead.body());

            // Carol tries inserting into shared ds:// -> 403 Forbidden (enforced on Cell B & Cell A)
            HttpResponse<String> dsInsertDenied = request(http, "POST", baseB + "/datasheets/default/api/v1/ds/shared-inv/tables/Inventory/rows", readerToken,
                    Map.of("sku", "SKU-BAD", "name", "Blocked", "category", "Hardware", "price", 10, "stock", 1, "status", "Active"));
            assertEquals(403, dsInsertDenied.statusCode(), dsInsertDenied.body());

            // 6. MCP IAM enforcement: Carol can query Inventory via MCP tool, but delete_row returns JSON-RPC -32003 Forbidden
            HttpResponse<String> mcpRead = request(http, "POST", baseA + "/mcp", readerToken, Map.of(
                    "jsonrpc", "2.0",
                    "id", 10,
                    "method", "tools/call",
                    "params", Map.of(
                            "name", "list_rows",
                            "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "limit", 5))));
            assertEquals(200, mcpRead.statusCode(), mcpRead.body());
            JsonNode mcpReadJson = JsonSupport.MAPPER.readTree(mcpRead.body());
            assertTrue(mcpReadJson.has("result"), mcpRead.body());

            HttpResponse<String> mcpDelete = request(http, "POST", baseA + "/mcp", readerToken, Map.of(
                    "jsonrpc", "2.0",
                    "id", 11,
                    "method", "tools/call",
                    "params", Map.of(
                            "name", "delete_row",
                            "arguments", Map.of("datasourceId", "inventory", "tableName", "Inventory", "primaryKey", 1))));
            assertEquals(200, mcpDelete.statusCode(), mcpDelete.body());
            JsonNode mcpDeleteJson = JsonSupport.MAPPER.readTree(mcpDelete.body());
            assertEquals(-32003, mcpDeleteJson.path("error").path("code").asInt(), mcpDelete.body());
        }
    }

    private static final int P256_COORD_SIZE = 32;

    private static String signEs256(PrivateKey privateKey, Map<String, Object> claims) throws Exception {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "ES256");
        header.put("typ", "JWT");
        header.put("kid", "ec-k1");
        String h = Base64.getUrlEncoder().withoutPadding().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(header));
        String p = Base64.getUrlEncoder().withoutPadding().encodeToString(JsonSupport.MAPPER.writeValueAsBytes(claims));
        byte[] input = (h + "." + p).getBytes(StandardCharsets.US_ASCII);
        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(privateKey);
        sig.update(input);
        byte[] der = sig.sign();
        byte[] raw = derToP1363(der);
        return h + "." + p + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static byte[] derToP1363(byte[] der) {
        int offset = 2;
        if ((der[1] & 0xff) >= 0x80) offset += (der[1] & 0x7f);
        int rLen = der[offset + 1] & 0xff;
        byte[] r = new byte[rLen];
        System.arraycopy(der, offset + 2, r, 0, rLen);
        int sOffset = offset + 2 + rLen;
        int sLen = der[sOffset + 1] & 0xff;
        byte[] s = new byte[sLen];
        System.arraycopy(der, sOffset + 2, s, 0, sLen);

        byte[] out = new byte[P256_COORD_SIZE * 2];
        copyFixed(r, out, 0);
        copyFixed(s, out, P256_COORD_SIZE);
        return out;
    }

    private static void copyFixed(byte[] src, byte[] dst, int dstOffset) {
        int srcPos = Math.max(0, src.length - P256_COORD_SIZE);
        int copyLen = Math.min(src.length, P256_COORD_SIZE);
        System.arraycopy(src, srcPos, dst, dstOffset + (P256_COORD_SIZE - copyLen), copyLen);
    }

    private static String b64uUnsigned(BigInteger val) {
        byte[] bytes = val.toByteArray();
        if (bytes[0] == 0 && bytes.length > 1) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String b64uFixed(BigInteger val) {
        byte[] raw = val.toByteArray();
        byte[] fixed = new byte[P256_COORD_SIZE];
        copyFixed(raw, fixed, 0);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
    }

    private static HttpResponse<String> request(
            HttpClient http, String method, String url, String bearer, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
