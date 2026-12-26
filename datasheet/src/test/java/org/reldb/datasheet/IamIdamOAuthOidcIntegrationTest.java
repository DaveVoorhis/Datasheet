package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.IamStorageConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.SiteEngineServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests for BFF OIDC/OAuth2 flows (mock Keycloak with PKCE &amp; JWKS rotation,
 * mock Google with allowedDomains &amp; APPROVAL_REQUIRED, mock Facebook OAuth2 with appsecret_proof),
 * CSRF protection, cross-Cell internal forwarding tokens, and revocable {@code dsat_...} API tokens.
 */
class IamIdamOAuthOidcIntegrationTest {

    private static final String SHARED_SECRET = "multi-idp-cell-shared-secret-at-least-32-bytes";
    private static final String FB_SECRET = "fb-app-secret-12345";
    private static final String FB_ACCESS_TOKEN = "fb-access-tok-xyz";

    @Test
    void supportsKeycloakOidcPkceRotationGoogleApprovalFacebookProofCsrfForwardingAndApiTokens(@TempDir Path tempDir)
            throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair rsa1 = kpg.generateKeyPair();
        KeyPair rsa2 = kpg.generateKeyPair();
        AtomicReference<String> activeKid = new AtomicReference<>("kid-1");
        AtomicReference<KeyPair> activePair = new AtomicReference<>(rsa1);
        AtomicReference<String> lastCodeChallenge = new AtomicReference<>();
        AtomicReference<String> lastNonce = new AtomicReference<>();
        AtomicReference<String> lastSeenFbProof = new AtomicReference<>();
        AtomicReference<String> idTokenSub = new AtomicReference<>("kc-alice");
        AtomicReference<String> idTokenEmail = new AtomicReference<>("alice@corp.local");
        AtomicReference<List<String>> idTokenRoles = new AtomicReference<>(List.of("corp-analyst"));
        AtomicReference<Boolean> exposeBothKeys = new AtomicReference<>(false);

        HttpServer idp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String idpBase = "http://127.0.0.1:" + idp.getAddress().getPort();

        // Mock Keycloak OIDC discovery + JWKS + token + userinfo
        idp.createContext("/kc/.well-known/openid-configuration", ex -> sendJson(ex, 200, Map.of(
                "issuer", idpBase + "/kc",
                "authorization_endpoint", idpBase + "/kc/auth",
                "token_endpoint", idpBase + "/kc/token",
                "userinfo_endpoint", idpBase + "/kc/userinfo",
                "jwks_uri", idpBase + "/kc/jwks",
                "end_session_endpoint", idpBase + "/kc/logout")));
        idp.createContext("/kc/jwks", ex -> {
            List<Map<String, Object>> keys = exposeBothKeys.get()
                    ? List.of(rsaJwk("kid-1", rsa1), rsaJwk("kid-2", rsa2))
                    : List.of(rsaJwk(activeKid.get(), activePair.get()));
            sendJson(ex, 200, Map.of("keys", keys));
        });
        idp.createContext("/kc/token", ex -> {
            Map<String, String> form = parseForm(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String verifier = form.get("code_verifier");
            String computed = pkceS256(verifier == null ? "" : verifier);
            if (!computed.equals(lastCodeChallenge.get())) {
                sendJson(ex, 400, Map.of("error", "invalid_grant", "error_description", "PKCE mismatch"));
                return;
            }
            long now = Instant.now().getEpochSecond();
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", idpBase + "/kc");
            claims.put("aud", "ds-kc");
            claims.put("sub", idTokenSub.get());
            claims.put("email", idTokenEmail.get());
            claims.put("email_verified", true);
            claims.put("name", "Alice Corp");
            claims.put("preferred_username", "alice");
            claims.put("nonce", lastNonce.get());
            claims.put("iat", now);
            claims.put("exp", now + 300);
            claims.put("realm_access", Map.of("roles", idTokenRoles.get()));
            String idToken = JwtVerifier.signRs256(activePair.get().getPrivate(), claims, activeKid.get());
            sendJson(ex, 200, Map.of("access_token", "kc-access-1", "id_token", idToken, "token_type", "Bearer"));
        });
        idp.createContext("/kc/userinfo", ex -> sendJson(ex, 200, Map.of(
                "sub", idTokenSub.get(), "email", idTokenEmail.get(), "email_verified", true, "name", "Alice Corp")));

        // Mock Google OIDC (tests allowedDomains, APPROVAL_REQUIRED, no implicit admin)
        AtomicReference<String> googleEmail = new AtomicReference<>("bob@blocked.example");
        AtomicReference<String> googleSub = new AtomicReference<>("g-bob");
        idp.createContext("/google/.well-known/openid-configuration", ex -> sendJson(ex, 200, Map.of(
                "issuer", idpBase + "/google",
                "authorization_endpoint", idpBase + "/google/auth",
                "token_endpoint", idpBase + "/google/token",
                "userinfo_endpoint", idpBase + "/google/userinfo",
                "jwks_uri", idpBase + "/google/jwks")));
        idp.createContext("/google/jwks", ex -> sendJson(ex, 200, Map.of("keys", List.of(rsaJwk("kid-1", rsa1)))));
        idp.createContext("/google/token", ex -> {
            long now = Instant.now().getEpochSecond();
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", idpBase + "/google");
            claims.put("aud", "ds-google");
            claims.put("sub", googleSub.get());
            claims.put("email", googleEmail.get());
            claims.put("email_verified", true);
            claims.put("name", "Bob Google");
            claims.put("roles", List.of("admin")); // MUST NOT be trusted without claimRoleMappings!
            claims.put("nonce", lastNonce.get());
            claims.put("iat", now);
            claims.put("exp", now + 300);
            sendJson(ex, 200, Map.of(
                    "access_token", "g-access-1",
                    "id_token", JwtVerifier.signRs256(rsa1.getPrivate(), claims, "kid-1")));
        });

        // Mock Facebook OAuth2 (non-OIDC + appsecret_proof check)
        idp.createContext("/fb/token", ex -> sendJson(ex, 200, Map.of(
                "access_token", FB_ACCESS_TOKEN, "token_type", "bearer")));
        idp.createContext("/fb/me", ex -> {
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            lastSeenFbProof.set(q.get("appsecret_proof"));
            sendJson(ex, 200, Map.of("id", "fb-carol-42", "name", "Carol FB", "email", "carol@fb.local"));
        });
        idp.start();

        SiteConfig cfgA = new SiteConfig("cell-idam-a", "127.0.0.1", 0, tempDir.resolve("site-a"), true, null)
                .withAuth(true, SHARED_SECRET, null, null, "https://local.issuer", "ds")
                .withIamStorage(IamStorageConfig.defaults().withAllowPrivateIdpUrls(true));
        SiteConfig cfgB = new SiteConfig("cell-idam-b", "127.0.0.1", 0, tempDir.resolve("site-b"), false, null)
                .withAuth(true, SHARED_SECRET, null, null, "https://local.issuer", "ds")
                .withIamStorage(IamStorageConfig.defaults().withAllowPrivateIdpUrls(true));

        long nowSec = Instant.now().getEpochSecond();
        String adminTok = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                "sub", "root", "iss", "https://local.issuer", "aud", "ds", "exp", nowSec + 600, "roles", List.of("admin")));

        try (SiteEngineServer cellA = new SiteEngineServer(cfgA);
             SiteEngineServer cellB = new SiteEngineServer(cfgB);
             HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            cellA.start();
            cellB.start();
            String baseA = "http://127.0.0.1:" + cellA.getActualPort();
            String baseB = "http://127.0.0.1:" + cellB.getActualPort();

            // Register providers on Cell B (and link Cell A's Inventory to Cell B for cross-Cell forwarding test)
            assertEquals(201, req(http, "POST", baseB + "/api/v1/iam/providers", adminTok, null, Map.ofEntries(
                    Map.entry("id", "kc"),
                    Map.entry("providerType", "OIDC"),
                    Map.entry("displayName", "Keycloak"),
                    Map.entry("enabled", true),
                    Map.entry("issuerUrl", idpBase + "/kc"),
                    Map.entry("clientId", "ds-kc"),
                    Map.entry("clientSecret", "kc-secret"),
                    Map.entry("rolesClaim", "realm_access.roles"),
                    Map.entry("provisioningMode", "JIT_ACTIVE"),
                    Map.entry("claimRoleMappings", Map.of("corp-analyst", List.of("analyst"))))).statusCode());

            assertEquals(201, req(http, "POST", baseB + "/api/v1/iam/providers", adminTok, null, Map.ofEntries(
                    Map.entry("id", "google"),
                    Map.entry("providerType", "OIDC"),
                    Map.entry("displayName", "Google"),
                    Map.entry("enabled", true),
                    Map.entry("issuerUrl", idpBase + "/google"),
                    Map.entry("clientId", "ds-google"),
                    Map.entry("allowedDomains", List.of("acme.org")),
                    Map.entry("provisioningMode", "APPROVAL_REQUIRED"),
                    Map.entry("trustedEmailAuthority", true))).statusCode());

            assertEquals(201, req(http, "POST", baseB + "/api/v1/iam/providers", adminTok, null, Map.ofEntries(
                    Map.entry("id", "facebook"),
                    Map.entry("providerType", "OAUTH2"),
                    Map.entry("displayName", "Facebook"),
                    Map.entry("enabled", true),
                    Map.entry("authorizationUrl", idpBase + "/fb/auth"),
                    Map.entry("tokenUrl", idpBase + "/fb/token"),
                    Map.entry("userinfoUrl", idpBase + "/fb/me?fields=id,name,email&hint=graph.facebook.com"),
                    Map.entry("clientId", "fb-app-1"),
                    Map.entry("clientSecret", FB_SECRET),
                    Map.entry("provisioningMode", "JIT_ACTIVE"))).statusCode());

            // Verify public providers endpoint never leaks secrets
            HttpResponse<String> pubProv = req(http, "GET", baseB + "/api/v1/auth/providers", null, null, null);
            assertEquals(200, pubProv.statusCode());
            assertTrue(pubProv.body().contains("Keycloak"));
            assertFalse(pubProv.body().contains("kc-secret"));
            assertFalse(pubProv.body().contains(FB_SECRET));

            // 1. Keycloak OIDC BFF login + PKCE + role mapping + session cookie + CSRF check
            String kcCookie = runBffLogin(http, baseB, "kc", lastCodeChallenge, lastNonce);
            assertNotNull(kcCookie);
            HttpResponse<String> whoRes = req(http, "GET", baseB + "/api/v1/iam/whoami", null, kcCookie, null);
            assertEquals(200, whoRes.statusCode(), whoRes.body());
            JsonNode who = JsonSupport.MAPPER.readTree(whoRes.body());
            assertEquals("session", who.path("authMethod").asText());
            assertTrue(who.path("roles").toString().contains("analyst"));
            assertFalse(who.path("admin").asBoolean());

            // CSRF rejection on cookie POST without X-Datasheet-Csrf header
            HttpResponse<String> csrfBlocked = req(http, "POST", baseB + "/api/v1/iam/my-tokens", null, kcCookie,
                    Map.of("name", "NoCsrf"));
            assertEquals(403, csrfBlocked.statusCode(), csrfBlocked.body());

            // Succeeds with X-Datasheet-Csrf: 1 -> create scoped dsat_... API token
            HttpResponse<String> tokRes = reqWithHeaders(http, "POST", baseB + "/api/v1/iam/my-tokens", null, kcCookie,
                    Map.of("X-Datasheet-Csrf", "1"),
                    Map.of("name", "CI Token", "scopedRoles", List.of("analyst")));
            assertEquals(201, tokRes.statusCode(), tokRes.body());
            String rawApiToken = JsonSupport.MAPPER.readTree(tokRes.body()).path("token").asText();
            String apiTokenId = JsonSupport.MAPPER.readTree(tokRes.body()).path("metadata").path("id").asText();
            assertTrue(rawApiToken.startsWith("dsat_"));

            // Cannot escalate API token beyond user's held roles
            assertEquals(403, reqWithHeaders(http, "POST", baseB + "/api/v1/iam/my-tokens", null, kcCookie,
                    Map.of("X-Datasheet-Csrf", "1"),
                    Map.of("name", "BadTok", "scopedRoles", List.of("site-admin"))).statusCode());

            // Authenticate via dsat_... Bearer token, then revoke and verify immediate 401
            assertEquals(200, req(http, "GET", baseB + "/api/v1/iam/whoami", rawApiToken, null, null).statusCode());
            assertEquals(200, reqWithHeaders(http, "DELETE", baseB + "/api/v1/iam/my-tokens/" + apiTokenId, null, kcCookie,
                    Map.of("X-Datasheet-Csrf", "1"), null).statusCode());
            assertEquals(401, req(http, "GET", baseB + "/api/v1/iam/whoami", rawApiToken, null, null).statusCode());

            // Verify logout CSRF protection + RP-initiated endSessionUrl + session invalidation
            assertEquals(403, req(http, "POST", baseB + "/api/v1/auth/logout", null, kcCookie, null).statusCode());
            HttpResponse<String> logoutRes = reqWithHeaders(http, "POST", baseB + "/api/v1/auth/logout", null, kcCookie,
                    Map.of("X-Datasheet-Csrf", "1"), null);
            assertEquals(200, logoutRes.statusCode(), logoutRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(logoutRes.body()).path("endSessionUrl").asText().contains("/kc/logout"));
            assertEquals(401, req(http, "GET", baseB + "/api/v1/iam/whoami", null, kcCookie, null).statusCode());

            // 2. Dynamic JWKS rotation: sign with kid-2 after kid-1 was cached -> Bearer JWT verifies cleanly!
            // Advance cache miss check by rotating key in mock IdP & forcing Bearer auth
            exposeBothKeys.set(true);
            activeKid.set("kid-2");
            activePair.set(rsa2);
            // Force refresh window by evicting discovery cache minimum gap isn't hit (freshly loaded > 30s or test direct)
            // First hit via evict isn't needed if JWKS wasn't fetched within 30s; call test-discovery if needed only if <30s
            String rotatedJwt = JwtVerifier.signRs256(rsa2.getPrivate(), Map.of(
                    "iss", idpBase + "/kc", "aud", "ds-kc", "sub", "kc-alice",
                    "email", "alice@corp.local", "exp", nowSec + 300,
                    "realm_access", Map.of("roles", List.of("corp-analyst"))), "kid-2");
            // Reset discovery cache cooldown just like 30s elapsed
            cellB.getIamService().getDiscoveryCache().evict("kc");
            HttpResponse<String> rotRes = req(http, "GET", baseB + "/api/v1/iam/whoami", rotatedJwt, null, null);
            assertEquals(200, rotRes.statusCode(), rotRes.body());
            assertTrue(JsonSupport.MAPPER.readTree(rotRes.body()).path("roles").toString().contains("analyst"));

            // 3. Google OIDC: blocked domain -> authError redirect; allowed domain -> APPROVAL_REQUIRED pending -> activate -> login (no implicit admin!)
            String blockedLoc = runGoogleBffCallbackLocation(http, baseB, lastCodeChallenge, lastNonce);
            assertTrue(blockedLoc.contains("authError="), blockedLoc);

            googleEmail.set("bob@acme.org");
            String pendingLoc = runGoogleBffCallbackLocation(http, baseB, lastCodeChallenge, lastNonce);
            assertTrue(pendingLoc.contains("authError=") && pendingLoc.toLowerCase().contains("approval"), pendingLoc);

            // Admin activates Bob, then Bob logs in and is NOT admin despite Google returning roles:["admin"]
            String bobId = cellB.getIamService().getRepository().findUserByEmail("bob@acme.org").orElseThrow().id();
            assertEquals(200, req(http, "PATCH", baseB + "/api/v1/iam/users/" + bobId, adminTok, null,
                    Map.of("status", "ACTIVE")).statusCode());
            String bobCookie = runBffLogin(http, baseB, "google", lastCodeChallenge, lastNonce);
            JsonNode bobWho = JsonSupport.MAPPER.readTree(
                    req(http, "GET", baseB + "/api/v1/iam/whoami", null, bobCookie, null).body());
            assertFalse(bobWho.path("admin").asBoolean(), "External admin claim must NOT be trusted without claimRoleMappings");

            // 4. Facebook OAuth2 with appsecret_proof + cross-Cell ds:// internal JWT forwarding via shared secret
            String fbCookie = runBffLogin(http, baseB, "facebook", lastCodeChallenge, lastNonce);
            assertEquals(expectedFacebookAppSecretProof(), lastSeenFbProof.get(),
                    "Facebook UserInfo call must include valid HMAC-SHA256 appsecret_proof");

            // Expose Cell A Inventory & mount on Cell B; grant Carol read via role:fb-reader on both Cells
            assertEquals(201, req(http, "POST", baseA + "/datasheets/default/api/v1/resources", adminTok, null, Map.of(
                    "datasourceId", "inventory", "resourceName", "shared-inv",
                    "includedTables", List.of("Inventory"), "readOnly", true, "enabled", true)).statusCode());
            assertEquals(201, req(http, "POST", baseB + "/datasheets/default/api/v1/peers", adminTok, null,
                    Map.of("siteId", "cell-idam-a", "baseUrl", baseA)).statusCode());
            assertEquals(201, req(http, "POST", baseB + "/datasheets/default/api/v1/ds", adminTok, null,
                    Map.of("id", "shared-inv", "resourceUri", "ds://cell-idam-a/datasheets/default/resources/shared-inv")).statusCode());

            String carolId = cellB.getIamService().getRepository().findUserByEmail("carol@fb.local").orElseThrow().id();
            assertEquals(201, req(http, "POST", baseB + "/api/v1/iam/roles", adminTok, null,
                    Map.of("name", "fb-reader")).statusCode());
            assertEquals(200, req(http, "POST", baseB + "/api/v1/iam/users/" + carolId + "/roles", adminTok, null,
                    Map.of("role", "fb-reader")).statusCode());
            assertEquals(201, req(http, "POST", baseB + "/api/v1/iam/permissions", adminTok, null, Map.of(
                    "principalType", "ROLE", "principalId", "fb-reader", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "ds:shared-inv:Inventory",
                    "actions", List.of("read"), "effect", "ALLOW")).statusCode());
            assertEquals(201, req(http, "POST", baseA + "/api/v1/iam/permissions", adminTok, null, Map.of(
                    "principalType", "ROLE", "principalId", "fb-reader", "datasheetId", "*",
                    "resourceType", "TABLE", "resourceId", "inventory:Inventory",
                    "actions", List.of("read"), "effect", "ALLOW")).statusCode());

            // Browser cookie session on Cell B forwards internal datasheet-site: HS256 JWT to Cell A
            HttpResponse<String> fwdRes = req(http, "GET", baseB + "/datasheets/default/api/v1/ds/shared-inv/tables/Inventory/rows",
                    null, fbCookie, null);
            assertEquals(200, fwdRes.statusCode(), fwdRes.body());
        } finally {
            idp.stop(0);
        }
    }

    private static String runBffLogin(
            HttpClient http, String base, String providerId,
            AtomicReference<String> lastChallenge, AtomicReference<String> lastNonce) throws Exception {
        HttpResponse<String> start = req(http, "GET", base + "/api/v1/auth/login/" + providerId, null, null, null);
        assertEquals(302, start.statusCode(), start.body());
        String stateCookie = extractCookiePair(start, "DATASHEET_OAUTH_STATE");
        URI authUri = URI.create(start.headers().firstValue("Location").orElseThrow());
        Map<String, String> q = parseQuery(authUri.getRawQuery());
        lastChallenge.set(q.get("code_challenge"));
        lastNonce.set(q.get("nonce"));

        HttpResponse<String> cb = req(http, "GET",
                base + "/api/v1/auth/callback/" + providerId + "?code=code123&state=" + q.get("state"),
                null, stateCookie, null);
        assertEquals(302, cb.statusCode(), cb.body());
        String loc = cb.headers().firstValue("Location").orElse("");
        assertFalse(loc.contains("authError="), "Unexpected authError redirect: " + loc);
        return extractCookiePair(cb, "DATASHEET_SESSION");
    }

    private static String runGoogleBffCallbackLocation(
            HttpClient http, String base,
            AtomicReference<String> lastChallenge, AtomicReference<String> lastNonce) throws Exception {
        HttpResponse<String> start = req(http, "GET", base + "/api/v1/auth/login/google", null, null, null);
        assertEquals(302, start.statusCode());
        String stateCookie = extractCookiePair(start, "DATASHEET_OAUTH_STATE");
        URI authUri = URI.create(start.headers().firstValue("Location").orElseThrow());
        Map<String, String> q = parseQuery(authUri.getRawQuery());
        lastChallenge.set(q.get("code_challenge"));
        lastNonce.set(q.get("nonce"));

        HttpResponse<String> cb = req(http, "GET",
                base + "/api/v1/auth/callback/google?code=code123&state=" + q.get("state"),
                null, stateCookie, null);
        assertEquals(302, cb.statusCode());
        return cb.headers().firstValue("Location").orElse("");
    }

    private static String extractCookiePair(HttpResponse<?> res, String name) {
        for (String h : res.headers().allValues("Set-Cookie")) {
            String first = h.split(";", 2)[0].trim();
            if (first.startsWith(name + "=")) {
                return first;
            }
        }
        throw new AssertionError("Cookie not found: " + name);
    }

    private static Map<String, Object> rsaJwk(String kid, KeyPair kp) {
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        return Map.of(
                "kty", "RSA", "use", "sig", "alg", "RS256", "kid", kid,
                "n", b64uUnsigned(pub.getModulus()),
                "e", b64uUnsigned(pub.getPublicExponent()));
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

    private static String pkceS256(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String expectedFacebookAppSecretProof() throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(FB_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(FB_ACCESS_TOKEN.getBytes(StandardCharsets.UTF_8)));
    }

    private static Map<String, String> parseQuery(String raw) {
        return parseForm(raw == null ? "" : raw);
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) return out;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonSupport.MAPPER.writeValueAsBytes(payload);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static HttpResponse<String> req(
            HttpClient http, String method, String url, String bearer, String cookie, Object body) throws Exception {
        return reqWithHeaders(http, method, url, bearer, cookie, Map.of(), body);
    }

    private static HttpResponse<String> reqWithHeaders(
            HttpClient http, String method, String url, String bearer, String cookie,
            Map<String, String> extraHeaders, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (cookie != null) b.header("Cookie", cookie);
        extraHeaders.forEach(b::header);
        if (body != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
