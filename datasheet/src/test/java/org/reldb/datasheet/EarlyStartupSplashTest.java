package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.SplashSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.form.FormColumn;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormRow;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;
import org.reldb.datasheet.server.EarlyStartupHttpHost;
import org.reldb.datasheet.server.StartupProgress;

class EarlyStartupSplashTest {

    @TempDir
    Path tempDir;

    @Test
    void earlyHostServesStartupPage503HealthAndHandsOffToWorkbench() throws Exception {
        CellConfig config = new CellConfig("early-pw-cell", "127.0.0.1", 0, tempDir.resolve("wb"), false, null);
        SplashSupport.SplashConfig branding = SplashSupport.resolveForDatasheet();
        StartupProgress progress = new StartupProgress(true, "Preparing initial launch…");
        progress.update(StartupProgress.Phase.SEEDING, "Installing seed data…");

        EarlyStartupHttpHost earlyHost = new EarlyStartupHttpHost(branding, progress, null);
        earlyHost.start("127.0.0.1", 0);
        String baseUrl = "http://127.0.0.1:" + earlyHost.getActualPort();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        CellEngineServer server = null;
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
             BrowserContext context = browser.newContext()) {

            // Before handoff: / returns 200 startup HTML, /api/v1/startup-status is ready=false, /api/v1/health is 503
            HttpResponse<String> pageResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pageResp.statusCode());
            assertTrue(pageResp.body().contains("The Datasheet"));
            assertTrue(pageResp.body().contains("First launch setup"));

            HttpResponse<String> statusResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/startup-status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, statusResp.statusCode());
            assertTrue(statusResp.body().contains("\"ready\":false"));

            HttpResponse<String> healthResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(503, healthResp.statusCode());
            assertTrue(healthResp.body().contains("\"starting\""));

            Page page = context.newPage();
            page.navigate(baseUrl + "/");
            assertThat(page.locator("#startup-card")).isVisible();
            assertThat(page.locator("#startup-message")).containsText("Installing seed data");

            progress.update(StartupProgress.Phase.LOADING_WORKSPACE, "Creating demo databases…");
            assertThat(page.locator("#startup-message")).containsText("Creating demo databases");

            // Hand off to the real CellEngineServer on the same bound port
            server = new CellEngineServer(config, earlyHost, progress);
            server.start();

            HttpResponse<String> readyHealth = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, readyHealth.statusCode());

            HttpResponse<String> readyStatus = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/startup-status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, readyStatus.statusCode());
            assertTrue(readyStatus.body().contains("\"ready\":true"));

            // Browser auto-reloads into the full Workbench and dismisses the Layer 2 overlay
            assertThat(page.locator("#cell-badge")).containsText("early-pw-cell");
            assertThat(page.locator("#boot-splash")).hasClass(java.util.regex.Pattern.compile(".*\\bhidden\\b.*"));
        } finally {
            if (server != null) {
                server.close();
            }
            earlyHost.close();
        }
    }

    @Test
    void earlyHostHandsOffToStandaloneAppWithBrandedOverlay() throws Exception {
        Path dataDir = tempDir.resolve("sa-data");
        CellConfig seedConfig = new CellConfig("sa-seed", "127.0.0.1", 0, dataDir, false, null);
        try (CellEngineServer seedServer = new CellEngineServer(seedConfig)) {
            seedServer.start();
            seedServer.getFormService().saveForm(new FormDefinition(
                    "home-form", "Home", null, null, null, false,
                    List.of(FormColumn.fr(1)), List.of(FormRow.auto()), List.of(), Map.of()));
            seedServer.getApplicationService().saveApplication(new ApplicationDefinition(
                    "portal-app", "Portal App", "Branded portal", "1.5.0",
                    "home-form", List.of("home-form"), true, false,
                    Map.of(
                            SplashSupport.PROP_SPLASH_MESSAGE, "Opening Portal App…",
                            SplashSupport.PROP_SPLASH_BACKGROUND_COLOR, "#0b1120",
                            SplashSupport.PROP_SPLASH_ACCENT_COLOR, "#10b981"
                    )));
        }

        CellConfig saConfig = new CellConfig("sa-live", "127.0.0.1", 0, dataDir, false, null)
                .withStandaloneApp("portal-app");
        SplashSupport.SplashConfig branding = SplashSupport.resolvePreStartup(saConfig, null, new Properties());
        assertEquals("Portal App", branding.title());
        assertEquals("Opening Portal App…", branding.message());

        StartupProgress progress = new StartupProgress(false, branding.message());
        EarlyStartupHttpHost earlyHost = new EarlyStartupHttpHost(branding, progress, null);
        earlyHost.start("127.0.0.1", 0);
        String baseUrl = "http://127.0.0.1:" + earlyHost.getActualPort();

        CellEngineServer liveServer = null;
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
             BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            page.navigate(baseUrl + "/");
            assertThat(page.locator("#startup-card")).containsText("Portal App");
            assertThat(page.locator("#startup-message")).containsText("Opening Portal App");

            liveServer = new CellEngineServer(saConfig, earlyHost, progress);
            liveServer.start();

            assertThat(page.locator("#app-runner-title")).hasText("Portal App");
            assertThat(page.locator("#app-boot-splash")).hasClass(java.util.regex.Pattern.compile(".*\\bhidden\\b.*"));
        } finally {
            if (liveServer != null) {
                liveServer.close();
            }
            earlyHost.close();
        }
    }

    @Test
    void earlyHostDisplaysErrorCardOnStartupFailure() throws Exception {
        StartupProgress progress = new StartupProgress(false, "Booting…");
        try (EarlyStartupHttpHost earlyHost = new EarlyStartupHttpHost(
                SplashSupport.resolveForDatasheet(), progress, null);
             Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
             BrowserContext context = browser.newContext()) {
            earlyHost.start("127.0.0.1", 0);
            Page page = context.newPage();
            page.navigate("http://127.0.0.1:" + earlyHost.getActualPort() + "/");
            assertThat(page.locator("#startup-card")).isVisible();

            progress.markFailed("Simulated boom");
            assertThat(page.locator("#startup-card")).hasClass(java.util.regex.Pattern.compile(".*\\bis-failed\\b.*"));
            assertThat(page.locator("#startup-error")).containsText("Simulated boom");
        }
    }
}
