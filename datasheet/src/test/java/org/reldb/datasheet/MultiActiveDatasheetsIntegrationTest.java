package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.server.SiteEngineServer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration tests for multiple simultaneously active, lazily loaded datasheets per Cell.
 */
class MultiActiveDatasheetsIntegrationTest {

    @Test
    void supportsLazyLoadSimultaneousAccessCrossLinksLegacy404PeerSseAndIamIsolation(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("multi-cell");
        Path alphaDb = tempDir.resolve("alpha-main.db");
        Path betaDb = tempDir.resolve("beta-main.db");

        // Phase 1: Create alpha & beta with identical datasource/table/endpoint/app names, cross-link, peers, legacy 404, SSE isolation
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("multi-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            createDatasheetWithItemsAppAndEndpoint(http, baseUrl, "alpha", alphaDb, "Alpha Widget", "Alpha Portal");
            createDatasheetWithItemsAppAndEndpoint(http, baseUrl, "beta", betaDb, "Beta Gadget", "Beta Portal");

            // 1. Simultaneous reads, writes, hosted /endpoints/*, and /apps/:appId runtime across alpha & beta
            JsonNode alphaEp = getJson(http, baseUrl + "/datasheets/alpha/endpoints/items");
            JsonNode betaEp = getJson(http, baseUrl + "/datasheets/beta/endpoints/items");
            assertTrue(alphaEp.toString().contains("Alpha Widget"));
            assertFalse(alphaEp.toString().contains("Beta Gadget"));
            assertTrue(betaEp.toString().contains("Beta Gadget"));
            assertFalse(betaEp.toString().contains("Alpha Widget"));

            JsonNode alphaApp = getJson(http, baseUrl + "/datasheets/alpha/api/v1/applications/portal/runtime");
            JsonNode betaApp = getJson(http, baseUrl + "/datasheets/beta/api/v1/applications/portal/runtime");
            assertEquals("Alpha Portal", alphaApp.path("application").path("name").asText());
            assertEquals("Beta Portal", betaApp.path("application").path("name").asText());

            // 2. Same-cell cross-datasheet ds:// link: expose alpha/main, link from beta as ds:from-alpha
            JsonNode exposed = postJson(http, baseUrl + "/datasheets/alpha/api/v1/resources", 201, Map.of(
                    "datasourceId", "main",
                    "includedTables", List.of("Items"),
                    "resourceName", "shared-items",
                    "readOnly", false,
                    "allowQuery", true));
            assertEquals("ds://multi-cell/datasheets/alpha/resources/shared-items", exposed.path("resourceUri").asText());

            JsonNode linked = postJson(http, baseUrl + "/datasheets/beta/api/v1/ds", 201, Map.of(
                    "id", "from-alpha",
                    "resourceUri", "ds://multi-cell/datasheets/alpha/resources/shared-items",
                    "peerBaseUrl", baseUrl));
            assertEquals("ds:from-alpha", linked.path("datasourceId").asText());

            JsonNode betaSeesAlpha = getJson(http, baseUrl + "/datasheets/beta/api/v1/ds/from-alpha/tables/Items/rows");
            assertTrue(betaSeesAlpha.toString().contains("Alpha Widget"));

            postJson(http, baseUrl + "/datasheets/beta/api/v1/ds/from-alpha/tables/Items/rows", 201, Map.of(
                    "name", "Written From Beta"));
            JsonNode alphaNowHasRow = getJson(http, baseUrl + "/datasheets/alpha/api/v1/datasources/main/tables/Items/rows");
            assertTrue(alphaNowHasRow.toString().contains("Written From Beta"));

            // 3. Removed legacy URLs return HTTP 404
            for (String legacyPath : List.of(
                    "/api/v1/datasources",
                    "/endpoints/items",
                    "/apps/portal",
                    "/api/v1/datasheets/active",
                    "/api/v1/datasheets/alpha/activate")) {
                HttpResponse<String> resp = http.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + legacyPath)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (legacyPath.endsWith("/activate")) {
                    resp = http.send(
                            HttpRequest.newBuilder(URI.create(baseUrl + legacyPath))
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                }
                assertEquals(404, resp.statusCode(), "Expected 404 for legacy route " + legacyPath + " got " + resp.statusCode());
            }

            // 4. Per-datasheet peer isolation
            postJson(http, baseUrl + "/datasheets/alpha/api/v1/peers", 201, Map.of(
                    "siteId", "peer-alpha-only",
                    "baseUrl", "http://127.0.0.1:19999"));
            JsonNode alphaPeers = getJson(http, baseUrl + "/datasheets/alpha/api/v1/peers");
            JsonNode betaPeers = getJson(http, baseUrl + "/datasheets/beta/api/v1/peers");
            assertTrue(alphaPeers.toString().contains("peer-alpha-only"));
            assertFalse(betaPeers.toString().contains("peer-alpha-only"));

            // 5. SSE event isolation between alpha and beta
            CompletableFuture<java.io.InputStream> alphaStream = new CompletableFuture<>();
            CompletableFuture<java.io.InputStream> betaStream = new CompletableFuture<>();
            CompletableFuture<String> alphaEvent = subscribeFirstMutationEvent(http, baseUrl + "/datasheets/alpha/stream/events", alphaStream);
            CompletableFuture<String> betaEvent = subscribeFirstMutationEvent(http, baseUrl + "/datasheets/beta/stream/events", betaStream);
            try {
                Thread.sleep(200);
                postJson(http, baseUrl + "/datasheets/alpha/api/v1/datasources/main/tables/Items/rows", 201, Map.of(
                        "name", "Alpha SSE Ping"));
                String seenAlpha = alphaEvent.get(5, TimeUnit.SECONDS);
                assertTrue(seenAlpha.contains("ROW_INSERTED"), "Expected ROW_INSERTED on alpha stream, got: " + seenAlpha);
                Thread.sleep(400);
                assertFalse(betaEvent.isDone(), "Beta SSE stream must not receive alpha's ROW_INSERTED event");
            } finally {
                alphaStream.thenAccept(s -> { try { s.close(); } catch (Exception ignored) {} });
                betaStream.thenAccept(s -> { try { s.close(); } catch (Exception ignored) {} });
                alphaEvent.cancel(true);
                betaEvent.cancel(true);
            }

            server.getDatasheetManager().persistAllLoaded();
        }

        // Phase 2: Restart and verify lazy loading on startup + unload/reload
        try (SiteEngineServer restarted = new SiteEngineServer(new SiteConfig("multi-cell", "127.0.0.1", 0, cellDir, false, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            assertTrue(restarted.getDatasheetManager().getLoadedDatasheetIds().isEmpty(),
                    "Expected no datasheets loaded on startup: " + restarted.getDatasheetManager().getLoadedDatasheetIds());

            // Access alpha -> only alpha loads
            getJson(http, baseUrl + "/datasheets/alpha/api/v1/info");
            assertEquals(List.of("alpha"), new ArrayList<>(restarted.getDatasheetManager().getLoadedDatasheetIds()));

            // Access beta -> both loaded
            getJson(http, baseUrl + "/datasheets/beta/api/v1/info");
            assertTrue(restarted.getDatasheetManager().isLoaded("alpha"));
            assertTrue(restarted.getDatasheetManager().isLoaded("beta"));

            // Unload beta -> alpha stays loaded, beta unloads
            postJson(http, baseUrl + "/api/v1/datasheets/beta/unload", 200, Map.of());
            assertTrue(restarted.getDatasheetManager().isLoaded("alpha"));
            assertFalse(restarted.getDatasheetManager().isLoaded("beta"));

            // Access beta again -> transparently reloads
            JsonNode betaRows = getJson(http, baseUrl + "/datasheets/beta/api/v1/datasources/main/tables/Items/rows");
            assertTrue(restarted.getDatasheetManager().isLoaded("beta"));
            assertTrue(betaRows.toString().contains("Beta Gadget"));
        }

        // Phase 3: Playwright two-tab simultaneous viewing + independent switch + full ds:// location bar URIs
        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("multi-cell", "127.0.0.1", 0, cellDir, false, null));
             Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            BrowserContext ctx1 = browser.newContext();
            BrowserContext ctx2 = browser.newContext();
            Page tabAlpha = ctx1.newPage();
            Page tabBeta = ctx2.newPage();
            List<String> errors = new ArrayList<>();
            tabAlpha.onPageError(errors::add);
            tabBeta.onPageError(errors::add);

            tabAlpha.navigate(baseUrl + "/datasheets/alpha");
            tabBeta.navigate(baseUrl + "/datasheets/beta");

            tabAlpha.locator("#sql-nav .nav-item[data-nav-key=\"sql:main:Items\"]").click();
            tabBeta.locator("#sql-nav .nav-item[data-nav-key=\"sql:main:Items\"]").click();

            assertThat(tabAlpha.locator("#grid-body tr:not(.new-row) input.cell-input[data-col-name=\"name\"]").first())
                    .hasValue("Alpha Widget");
            assertThat(tabBeta.locator("#grid-body tr:not(.new-row) input.cell-input[data-col-name=\"name\"]").first())
                    .hasValue("Beta Gadget");
            assertThat(tabAlpha.locator("#ds-location-input"))
                    .hasValue("ds://multi-cell/datasheets/alpha/resources/shared-items/Items");
            assertThat(tabBeta.locator("#ds-location-input"))
                    .hasValue("ds://multi-cell/datasheets/beta/main/Items");

            // Switching tab 1 to 'default' must NOT affect tab 2 ('beta')
            tabAlpha.locator("#datasheet-select").selectOption("default");
            assertThat(tabAlpha.locator("#datasheet-select")).hasValue("default");
            assertThat(tabBeta.locator("#datasheet-select")).hasValue("beta");
            assertThat(tabBeta.locator("#grid-body tr:not(.new-row) input.cell-input[data-col-name=\"name\"]").first())
                    .hasValue("Beta Gadget");
            assertTrue(errors.isEmpty(), "Unexpected browser errors: " + errors);

            ctx1.close();
            ctx2.close();
        }
    }

    @Test
    void enforcesIamIsolationAcrossMultipleDatasheets(@TempDir Path tempDir) throws Exception {
        String secret = "multi-datasheet-iam-secret-key-at-least-32-bytes";
        SiteConfig cfg = new SiteConfig("iam-multi-cell", "127.0.0.1", 0, tempDir, false, null)
                .withAuth(true, secret, null, null, null, null);
        try (SiteEngineServer server = new SiteEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            long exp = Instant.now().getEpochSecond() + 3600;
            String adminToken = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "admin",
                    "exp", exp,
                    "roles", List.of("site-admin")));
            String alphaToken = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "alpha-user",
                    "exp", exp,
                    "roles", List.of("alpha-reader")));

            // Configure role alpha-reader and grant READ on datasheet 'alpha' datasource 'alpha-db' only
            JsonNode role = postJsonWithToken(http, baseUrl + "/api/v1/iam/roles", 201, adminToken, Map.of(
                    "name", "alpha-reader"));
            String roleId = role.path("id").asText();
            postJsonWithToken(http, baseUrl + "/api/v1/iam/permissions", 201, adminToken, Map.of(
                    "principalType", "ROLE",
                    "principalId", roleId,
                    "datasheetId", "alpha",
                    "resourceType", "DATASOURCE",
                    "resourceId", "alpha-db",
                    "actions", List.of("read"),
                    "effect", "ALLOW"));

            postJsonWithToken(http, baseUrl + "/api/v1/datasheets", 201, adminToken, Map.of("id", "alpha", "name", "Alpha"));
            postJsonWithToken(http, baseUrl + "/api/v1/datasheets", 201, adminToken, Map.of("id", "beta", "name", "Beta"));

            postJsonWithToken(http, baseUrl + "/datasheets/alpha/api/v1/datasources", 201, adminToken, Map.of(
                    "id", "alpha-db",
                    "jdbcUrl", "jdbc:sqlite:" + tempDir.resolve("a.db"),
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));
            postJsonWithToken(http, baseUrl + "/datasheets/alpha/api/v1/datasources/alpha-db/tables", 201, adminToken, Map.of(
                    "tableName", "Records",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "label", "datasheetType", "STRING", "nullable", false))));
            postJsonWithToken(http, baseUrl + "/datasheets/alpha/api/v1/datasources/alpha-db/tables/Records/rows", 201, adminToken, Map.of(
                    "label", "Alpha Secret"));

            postJsonWithToken(http, baseUrl + "/datasheets/beta/api/v1/datasources", 201, adminToken, Map.of(
                    "id", "beta-db",
                    "jdbcUrl", "jdbc:sqlite:" + tempDir.resolve("b.db"),
                    "driverClassName", "org.sqlite.JDBC",
                    "readOnly", false));
            postJsonWithToken(http, baseUrl + "/datasheets/beta/api/v1/datasources/beta-db/tables", 201, adminToken, Map.of(
                    "tableName", "Records",
                    "columns", List.of(
                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                            Map.of("name", "label", "datasheetType", "STRING", "nullable", false))));
            postJsonWithToken(http, baseUrl + "/datasheets/beta/api/v1/datasources/beta-db/tables/Records/rows", 201, adminToken, Map.of(
                    "label", "Beta Secret"));

            HttpResponse<String> alphaOk = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/alpha/api/v1/datasources/alpha-db/tables/Records/rows"))
                            .header("Authorization", "Bearer " + alphaToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, alphaOk.statusCode(), alphaOk.body());
            assertTrue(alphaOk.body().contains("Alpha Secret"));

            HttpResponse<String> betaDenied = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/beta/api/v1/datasources/beta-db/tables/Records/rows"))
                            .header("Authorization", "Bearer " + alphaToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, betaDenied.statusCode(), betaDenied.body());

            // Verify /api/v1/iam/capabilities on alpha shows alpha-db and not beta-db
            HttpResponse<String> capsAlpha = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/alpha/api/v1/iam/capabilities"))
                            .header("Authorization", "Bearer " + alphaToken)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, capsAlpha.statusCode(), capsAlpha.body());
            assertTrue(capsAlpha.body().contains("alpha-db"));
            assertFalse(capsAlpha.body().contains("beta-db"));
        }
    }

    private static void createDatasheetWithItemsAppAndEndpoint(
            HttpClient http, String baseUrl, String dsId, Path dbPath, String itemName, String appName) throws Exception {
        postJson(http, baseUrl + "/api/v1/datasheets", 201, Map.of(
                "id", dsId,
                "name", appName + " DS"));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/datasources", 201, Map.of(
                "id", "main",
                "jdbcUrl", "jdbc:sqlite:" + dbPath,
                "driverClassName", "org.sqlite.JDBC",
                "readOnly", false));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/datasources/main/tables", 201, Map.of(
                "tableName", "Items",
                "columns", List.of(
                        Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true, "autoIncrement", true),
                        Map.of("name", "name", "datasheetType", "STRING", "nullable", false))));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/datasources/main/tables/Items/rows", 201, Map.of(
                "name", itemName));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/endpoints", 201, Map.of(
                "endpointId", "ep-items",
                "method", "GET",
                "pathTemplate", "/items",
                "handlerKind", "TABLE_RESOURCE",
                "datasourceId", "main",
                "tableName", "Items",
                "description", "List items"));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/forms", 201, Map.of(
                "id", "home",
                "title", appName + " Home",
                "datasourceId", "main",
                "tableName", "Items",
                "columns", List.of(Map.of("width", 1, "unit", "FR")),
                "rows", List.of(Map.of("unit", "AUTO")),
                "cells", List.of()));
        postJson(http, baseUrl + "/datasheets/" + dsId + "/api/v1/applications", 201, Map.of(
                "id", "portal",
                "name", appName,
                "homeFormId", "home",
                "formIds", List.of("home")));
    }

    private static CompletableFuture<String> subscribeFirstMutationEvent(
            HttpClient http, String sseUrl, CompletableFuture<java.io.InputStream> streamHolder) {
        CompletableFuture<String> result = new CompletableFuture<>();
        CompletableFuture<HttpResponse<java.io.InputStream>> reqFuture = http.sendAsync(
                HttpRequest.newBuilder(URI.create(sseUrl))
                        .header("Accept", "text/event-stream")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        reqFuture.thenAccept(resp -> {
            streamHolder.complete(resp.body());
            Thread.startVirtualThread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while (!result.isCancelled() && (line = br.readLine()) != null) {
                        if (line.contains("ROW_INSERTED")) {
                            result.complete(line);
                            return;
                        }
                    }
                } catch (Exception e) {
                    if (!result.isDone()) {
                        result.completeExceptionally(e);
                    }
                }
            });
        });
        result.whenComplete((_, _) -> {
            if (result.isCancelled()) {
                reqFuture.cancel(true);
            }
        });
        return result;
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> resp = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "GET " + url + " -> " + resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }

    private static JsonNode postJson(HttpClient http, String url, int expectedStatus, Object payload) throws Exception {
        return postJsonWithToken(http, url, expectedStatus, null, payload);
    }

    private static JsonNode postJsonWithToken(
            HttpClient http, String url, int expectedStatus, String token, Object payload) throws Exception {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(payload)));
        if (token != null) {
            rb.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expectedStatus, resp.statusCode(), "POST " + url + " -> " + resp.body());
        return resp.body().isBlank() ? JsonSupport.MAPPER.createObjectNode() : JsonSupport.MAPPER.readTree(resp.body());
    }
}
