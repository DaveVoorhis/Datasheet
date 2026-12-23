package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ColorScheme;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.iam.JwtVerifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

class PwaInstallabilityIntegrationAndPlaywrightTest {

    private static final String SHARED_SECRET = "pwa-iam-test-secret-key-at-least-32-bytes";
    private static final String ISSUER = "https://idp.pwa.local";
    private static final String AUDIENCE = "datasheet-cells";

    private static Playwright playwright;
    private static Browser browser;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) {
            browser.close();
        }
        if (playwright != null) {
            playwright.close();
        }
    }

    @Test
    void servesPwaManifestsServiceWorkersIconsAndEnforcesStandaloneAndIamRules(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("hosted");
        Path standaloneDir = tempDir.resolve("standalone");
        Path iamDir = tempDir.resolve("iam");

        // 1. Hosted mode: Workbench + multiple applications + custom/no/raw-SVG icons + SPA subroutes
        try (CellEngineServer server = new CellEngineServer(new CellConfig("pwa-cell", "127.0.0.1", 0, hostedDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Create app with no custom icon + app with raw custom SVG icon
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "no-icon-app",
                    "name", "No Icon App",
                    "homeFormId", "inventory-manager-cb")).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "raw-svg-app",
                    "name", "Raw SVG App",
                    "homeFormId", "inventory-manager-cb")).statusCode());
            HttpResponse<String> putSvg = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/applications/raw-svg-app/icon"))
                            .header("Content-Type", "image/svg+xml")
                            .PUT(HttpRequest.BodyPublishers.ofString(
                                    "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 32 32\"><rect width=\"32\" height=\"32\" fill=\"#0284c7\"/></svg>"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, putSvg.statusCode(), putSvg.body());

            // Workbench manifest + SW + static icons
            HttpResponse<String> wbManifestResp = get(http, baseUrl + "/manifest.webmanifest");
            assertEquals(200, wbManifestResp.statusCode());
            assertTrue(wbManifestResp.headers().firstValue("Content-Type").orElse("").contains("application/manifest+json"));
            JsonNode wbManifest = JsonSupport.MAPPER.readTree(wbManifestResp.body());
            assertEquals("/", wbManifest.path("id").asText());
            assertEquals("/", wbManifest.path("start_url").asText());
            assertEquals("/", wbManifest.path("scope").asText());
            assertEquals("The Datasheet", wbManifest.path("name").asText());
            for (JsonNode icon : wbManifest.path("icons")) {
                String src = icon.path("src").asText();
                HttpResponse<byte[]> iconResp = getBytes(http, baseUrl + src);
                assertEquals(200, iconResp.statusCode(), "Failed fetching " + src);
                if (src.endsWith(".png")) {
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(iconResp.body()));
                    assertNotNull(img);
                    assertEquals(src.contains("512") ? 512 : 192, img.getWidth());
                }
            }
            assertEquals(200, getBytes(http, baseUrl + "/icons/datasheet-icon-180.png").statusCode());

            HttpResponse<String> wbSw = get(http, baseUrl + "/sw.js");
            assertEquals(200, wbSw.statusCode());
            assertTrue(wbSw.headers().firstValue("Content-Type").orElse("").contains("application/javascript"));
            assertEquals("/", wbSw.headers().firstValue("Service-Worker-Allowed").orElse(""));
            assertTrue(wbSw.body().contains("datasheet-workbench-"));

            // Hosted app manifest + SW + icons
            HttpResponse<String> opsManifestResp = get(http, baseUrl + "/datasheets/default/apps/operations-portal/manifest.webmanifest");
            assertEquals(200, opsManifestResp.statusCode());
            JsonNode opsManifest = JsonSupport.MAPPER.readTree(opsManifestResp.body());
            assertEquals("/datasheets/default/apps/operations-portal", opsManifest.path("id").asText());
            assertEquals("/datasheets/default/apps/operations-portal", opsManifest.path("start_url").asText());
            assertEquals("/datasheets/default/apps/operations-portal", opsManifest.path("scope").asText());
            assertEquals("Operations Portal", opsManifest.path("name").asText());
            assertFalse(opsManifest.path("shortcuts").isEmpty());
            for (JsonNode icon : opsManifest.path("icons")) {
                HttpResponse<byte[]> iconResp = getBytes(http, baseUrl + icon.path("src").asText());
                assertEquals(200, iconResp.statusCode(), "Missing app icon: " + icon);
            }
            assertEquals(200, getBytes(http, baseUrl + "/datasheets/default/apps/operations-portal/icons/icon-180.png").statusCode());

            HttpResponse<String> opsSw = get(http, baseUrl + "/datasheets/default/apps/operations-portal/sw.js");
            assertEquals(200, opsSw.statusCode());
            assertEquals("/datasheets/default/apps/operations-portal", opsSw.headers().firstValue("Service-Worker-Allowed").orElse(""));
            assertTrue(opsSw.body().contains("datasheet-app-default-operations-portal-"));

            // No-icon fallback to Datasheet PNG & raw-SVG fallback PNG + CSP-protected SVG
            for (String file : List.of("icon-180.png", "icon-192.png", "icon-512.png", "icon-maskable-192.png", "icon-maskable-512.png")) {
                HttpResponse<byte[]> noIconPng = getBytes(http, baseUrl + "/datasheets/default/apps/no-icon-app/icons/" + file);
                assertEquals(200, noIconPng.statusCode());
                assertEquals((byte) 0x89, noIconPng.body()[0]);
                HttpResponse<byte[]> rawSvgPng = getBytes(http, baseUrl + "/datasheets/default/apps/raw-svg-app/icons/" + file);
                assertEquals(200, rawSvgPng.statusCode());
                assertEquals((byte) 0x89, rawSvgPng.body()[0]);
            }
            HttpResponse<String> rawSvgPublic = get(http, baseUrl + "/datasheets/default/apps/raw-svg-app/icon.svg");
            assertEquals(200, rawSvgPublic.statusCode());
            assertTrue(rawSvgPublic.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'none'"));

            // SPA subroutes serve injected app.html
            HttpResponse<String> formSubroute = get(http, baseUrl + "/datasheets/default/apps/operations-portal/forms/quick-quote-calculator");
            assertEquals(200, formSubroute.statusCode());
            assertTrue(formSubroute.body().contains("/datasheets/default/apps/operations-portal/manifest.webmanifest"));
            HttpResponse<String> reportSubroute = get(http, baseUrl + "/datasheets/default/apps/operations-portal/reports/inventory-executive-summary");
            assertEquals(200, reportSubroute.statusCode());
            assertTrue(reportSubroute.body().contains("Operations Portal"));

            // Summary includes manifestPath & serviceWorkerPath
            JsonNode appSummary = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/datasheets/default/api/v1/applications/operations-portal").body());
            assertEquals("/datasheets/default/apps/operations-portal/manifest.webmanifest", appSummary.path("manifestPath").asText());
            assertEquals("/datasheets/default/apps/operations-portal/sw.js", appSummary.path("serviceWorkerPath").asText());
        }

        // 2. Standalone mode (--app operations-portal)
        CellConfig standaloneCfg = new CellConfig("sa-pwa-cell", "127.0.0.1", 0, standaloneDir, true, null)
                .withStandaloneApp("operations-portal");
        try (CellEngineServer saServer = new CellEngineServer(standaloneCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            saServer.start();
            String baseUrl = "http://127.0.0.1:" + saServer.getActualPort();

            HttpResponse<String> rootHtml = get(http, baseUrl + "/");
            assertEquals(200, rootHtml.statusCode());
            assertTrue(rootHtml.body().contains("href=\"/manifest.webmanifest\""));
            assertTrue(rootHtml.body().contains("data-pwa-sw-url=\"/sw.js\""));
            assertTrue(rootHtml.body().contains("<title>Operations Portal</title>"));

            JsonNode saManifest = JsonSupport.MAPPER.readTree(get(http, baseUrl + "/manifest.webmanifest").body());
            assertEquals("/", saManifest.path("id").asText());
            assertEquals("/", saManifest.path("start_url").asText());
            assertEquals("/", saManifest.path("scope").asText());
            assertEquals("Operations Portal", saManifest.path("name").asText());

            HttpResponse<String> saSw = get(http, baseUrl + "/sw.js");
            assertEquals(200, saSw.statusCode());
            assertEquals("/", saSw.headers().firstValue("Service-Worker-Allowed").orElse(""));
            assertTrue(saSw.body().contains("datasheet-app-default-operations-portal-"));

            assertEquals(200, get(http, baseUrl + "/forms/quick-quote-calculator").statusCode());
            assertEquals(200, get(http, baseUrl + "/reports/inventory-executive-summary").statusCode());

            // Non-matching apps return 404 in standalone mode
            assertEquals(404, get(http, baseUrl + "/datasheets/default/apps/finance-console/manifest.webmanifest").statusCode());
            assertEquals(404, get(http, baseUrl + "/datasheets/default/apps/finance-console/sw.js").statusCode());
            assertEquals(404, get(http, baseUrl + "/datasheets/default/apps/finance-console/icons/icon-192.png").statusCode());
        }

        // 3. IAM enabled: public manifest/SW/icons return 200 without auth, shortcuts omitted until authenticated
        CellConfig iamCfg = new CellConfig("iam-pwa-cell", "127.0.0.1", 0, iamDir, true, null)
                .withAuth(true, SHARED_SECRET, null, null, ISSUER, AUDIENCE);
        try (CellEngineServer iamServer = new CellEngineServer(iamCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            iamServer.start();
            String baseUrl = "http://127.0.0.1:" + iamServer.getActualPort();

            assertEquals(401, get(http, baseUrl + "/datasheets/default/api/v1/applications/operations-portal/runtime").statusCode());
            assertEquals(200, get(http, baseUrl + "/manifest.webmanifest").statusCode());
            assertEquals(200, get(http, baseUrl + "/sw.js").statusCode());
            assertEquals(200, get(http, baseUrl + "/datasheets/default/apps/operations-portal/sw.js").statusCode());
            assertEquals(200, getBytes(http, baseUrl + "/datasheets/default/apps/operations-portal/icons/icon-192.png").statusCode());

            JsonNode unauthManifest = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/datasheets/default/apps/operations-portal/manifest.webmanifest").body());
            assertTrue(unauthManifest.path("shortcuts").isMissingNode());

            String adminToken = JwtVerifier.signHs256(SHARED_SECRET, Map.of(
                    "sub", "admin",
                    "iss", ISSUER,
                    "aud", AUDIENCE,
                    "exp", Instant.now().getEpochSecond() + 300,
                    "roles", List.of("admin")));
            HttpResponse<String> authManifestResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/apps/operations-portal/manifest.webmanifest"))
                            .header("Authorization", "Bearer " + adminToken)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, authManifestResp.statusCode());
            JsonNode authManifest = JsonSupport.MAPPER.readTree(authManifestResp.body());
            assertFalse(authManifest.path("shortcuts").isEmpty());
        }
    }

    @Test
    void workbenchAndApplicationsOperateAsInstallableOfflineCapableBrowserSpas(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("pw-hosted");
        Path standaloneDir = tempDir.resolve("pw-standalone");

        // 1. Hosted mode Playwright E2E: Workbench PWA + App Editor PWA settings + Hosted App SPA + Offline reload
        try (CellEngineServer server = new CellEngineServer(new CellConfig("pw-pwa-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                     .setViewportSize(1400, 900)
                     .setColorScheme(ColorScheme.DARK));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            List<String> wbErrors = new ArrayList<>();
            Page wbPage = context.newPage();
            attachErrorListeners(wbPage, wbErrors);

            wbPage.navigate(baseUrl + "/");
            assertThat(wbPage.locator("#cell-badge")).containsText("pw-pwa-cell");
            assertThat(wbPage.locator("link[rel='manifest']")).hasAttribute("href", "manifest.webmanifest");
            assertEquals(baseUrl + "/manifest.webmanifest", wbPage.evaluate("() => document.querySelector(\"link[rel='manifest']\").href"));
            assertThat(wbPage.locator("meta[name='theme-color']")).hasAttribute("content", "#0f172a");

            // Light/Dark toggle updates meta theme-color automatically
            wbPage.locator("#theme-mode-light-btn").click();
            assertThat(wbPage.locator("meta[name='theme-color']")).hasAttribute("content", "#f8fafc");
            wbPage.locator("#theme-mode-dark-btn").click();
            assertThat(wbPage.locator("meta[name='theme-color']")).hasAttribute("content", "#0f172a");

            // Wait for Workbench Service Worker to become active and control /
            wbPage.waitForFunction("() => Boolean(navigator.serviceWorker && navigator.serviceWorker.controller)");
            String wbSwScriptUrl = String.valueOf(wbPage.evaluate("() => navigator.serviceWorker.controller.scriptURL"));
            assertTrue(wbSwScriptUrl.endsWith("/sw.js"), "Unexpected WB SW URL: " + wbSwScriptUrl);

            // Synthetic beforeinstallprompt reveals #pwa-install-btn -> click calls prompt() -> appinstalled hides button
            wbPage.evaluate("""
                    () => {
                        window.__wbPromptCalled = false;
                        const ev = new Event('beforeinstallprompt', { cancelable: true });
                        ev.prompt = async () => { window.__wbPromptCalled = true; };
                        ev.userChoice = Promise.resolve({ outcome: 'accepted' });
                        window.dispatchEvent(ev);
                    }
                    """);
            assertThat(wbPage.locator("#pwa-install-btn")).isVisible();
            wbPage.locator("#pwa-install-btn").click();
            assertEquals(Boolean.TRUE, wbPage.evaluate("() => window.__wbPromptCalled === true"));
            wbPage.evaluate("() => window.dispatchEvent(new Event('appinstalled'))");
            assertThat(wbPage.locator("#pwa-install-btn")).isHidden();

            // ?uri= deep link opens target datasource and cleans location back to /datasheets/default
            wbPage.navigate(baseUrl + "/?uri=ds%3A%2F%2Fpw-pwa-cell%2Fdatasheets%2Fdefault%2Finventory%2FOrders");
            assertThat(wbPage.locator("#grid-title")).hasText("inventory / Orders");
            assertEquals(baseUrl + "/datasheets/default", wbPage.url());

            // Application Editor configures custom PWA Short Name, Display Mode, and Theme Color
            wbPage.locator("#apps-nav .nav-item[data-nav-key='app:operations-portal']").click();
            assertThat(wbPage.locator("#app-detail-manifest-url")).containsText("/datasheets/default/apps/operations-portal/manifest.webmanifest");
            wbPage.locator("#edit-app-btn").click();
            assertThat(wbPage.locator("#app-editor-panel")).isVisible();
            wbPage.locator("#app-editor-pwa-short-name").fill("OpsDesk");
            wbPage.locator("#app-editor-pwa-display").selectOption("minimal-ui");
            wbPage.locator("#app-editor-pwa-theme-auto").uncheck();
            wbPage.locator("#app-editor-pwa-theme-color").fill("#1e40af");
            wbPage.locator("#app-editor-submit-btn").click();
            assertThat(wbPage.locator("#app-detail-pwa-summary")).containsText("minimal-ui");
            assertThat(wbPage.locator("#app-detail-pwa-summary")).containsText("OpsDesk");

            JsonNode editedManifest = JsonSupport.MAPPER.readTree(
                    get(http, baseUrl + "/datasheets/default/apps/operations-portal/manifest.webmanifest").body());
            assertEquals("OpsDesk", editedManifest.path("short_name").asText());
            assertEquals("minimal-ui", editedManifest.path("display").asText());
            assertEquals("#1e40af", editedManifest.path("theme_color").asText());
            wbPage.close();
            assertTrue(wbErrors.isEmpty(), "Unexpected Workbench Playwright errors: " + wbErrors);

            // Hosted Application Player SPA + SW + History navigation + Install prompt + Offline reload
            List<String> appErrors = new ArrayList<>();
            Page appPage = context.newPage();
            attachErrorListeners(appPage, appErrors);

            appPage.navigate(baseUrl + "/datasheets/default/apps/operations-portal");
            assertThat(appPage.locator("#app-runner-shell")).isVisible();
            assertThat(appPage.locator("#app-runner-title")).hasText("Operations Portal");
            assertThat(appPage.locator("#app-runner-manifest")).hasAttribute("href", "/datasheets/default/apps/operations-portal/manifest.webmanifest");
            assertThat(appPage.locator("meta[name='theme-color']")).hasAttribute("content", "#1e40af");

            // Scoped SW takes control of /apps/operations-portal
            appPage.waitForFunction("""
                    () => Boolean(navigator.serviceWorker
                        && navigator.serviceWorker.controller
                        && navigator.serviceWorker.controller.scriptURL.endsWith('/apps/operations-portal/sw.js'))
                    """);

            // SPA routing updates pathname for forms and reports
            appPage.locator("#app-form-nav .app-form-nav-btn[data-app-form-id='quick-quote-calculator']").click();
            assertEquals(baseUrl + "/datasheets/default/apps/operations-portal/forms/quick-quote-calculator", appPage.url());
            assertThat(appPage.locator("#form-runtime-view")).isVisible();

            appPage.locator("#app-form-nav .app-form-nav-btn[data-app-report-id='inventory-executive-summary']").click();
            assertEquals(baseUrl + "/datasheets/default/apps/operations-portal/reports/inventory-executive-summary", appPage.url());
            assertThat(appPage.locator("#app-report-viewer-view")).isVisible();

            // Direct reload on report subpath restores the report view
            appPage.reload();
            assertThat(appPage.locator("#app-report-viewer-view")).isVisible();
            assertThat(appPage.locator("#app-report-viewer-body .rpt-doc")).isVisible();

            // Browser Back triggers popstate and navigates cleanly back to the form
            appPage.goBack();
            assertEquals(baseUrl + "/datasheets/default/apps/operations-portal/forms/quick-quote-calculator", appPage.url());
            assertThat(appPage.locator("#form-runtime-view")).isVisible();

            // Install prompt flow in App Player
            appPage.evaluate("""
                    () => {
                        window.__appPromptCalled = false;
                        const ev = new Event('beforeinstallprompt', { cancelable: true });
                        ev.prompt = async () => { window.__appPromptCalled = true; };
                        ev.userChoice = Promise.resolve({ outcome: 'accepted' });
                        window.dispatchEvent(ev);
                    }
                    """);
            assertThat(appPage.locator("#app-install-btn")).isVisible();
            appPage.locator("#app-install-btn").click();
            assertEquals(Boolean.TRUE, appPage.evaluate("() => window.__appPromptCalled === true"));
            appPage.evaluate("() => window.dispatchEvent(new Event('appinstalled'))");
            assertThat(appPage.locator("#app-install-btn")).isHidden();
            assertTrue(appErrors.isEmpty(), "Unexpected App Player Playwright errors: " + appErrors);

            // Offline reload serves cached SPA shell via Service Worker instead of browser offline error page
            try {
                context.setOffline(true);
                appPage.navigate(baseUrl + "/datasheets/default/apps/operations-portal");
                assertThat(appPage.locator("#app-runner-shell")).isVisible();
                assertThat(appPage.locator("#connection-modal")).isVisible();
            } finally {
                context.setOffline(false);
            }
            appPage.close();
        }

        // 2. Standalone mode Playwright E2E at /
        CellConfig standaloneCfg = new CellConfig("pw-sa-cell", "127.0.0.1", 0, standaloneDir, true, null)
                .withStandaloneApp("operations-portal");
        try (CellEngineServer saServer = new CellEngineServer(standaloneCfg);
             BrowserContext saContext = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 860))) {
            saServer.start();
            String baseUrl = "http://127.0.0.1:" + saServer.getActualPort();

            List<String> saErrors = new ArrayList<>();
            Page saPage = saContext.newPage();
            attachErrorListeners(saPage, saErrors);

            saPage.navigate(baseUrl + "/");
            assertThat(saPage.locator("#app-runner-shell")).isVisible();
            assertThat(saPage.locator("#app-runner-title")).hasText("Operations Portal");
            assertThat(saPage.locator("#app-runner-manifest")).hasAttribute("href", "/manifest.webmanifest");

            saPage.waitForFunction("() => Boolean(navigator.serviceWorker && navigator.serviceWorker.controller)");
            String saSwUrl = String.valueOf(saPage.evaluate("() => navigator.serviceWorker.controller.scriptURL"));
            assertTrue(saSwUrl.endsWith("/sw.js"), "Unexpected standalone SW URL: " + saSwUrl);

            saPage.locator("#app-form-nav .app-form-nav-btn[data-app-form-id='quick-quote-calculator']").click();
            assertEquals(baseUrl + "/forms/quick-quote-calculator", saPage.url());
            saPage.reload();
            assertThat(saPage.locator("#form-runtime-view")).isVisible();
            assertTrue(saErrors.isEmpty(), "Unexpected Standalone Playwright errors: " + saErrors);
            saPage.close();
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<byte[]> getBytes(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void attachErrorListeners(Page page, List<String> errors) {
        page.onPageError(err -> errors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                errors.add("console.error: " + msg.text());
            }
        });
    }
}
