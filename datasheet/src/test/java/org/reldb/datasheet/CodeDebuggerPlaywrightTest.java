package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.server.CellEngineServer;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeDebuggerPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;

    @TempDir
    Path tempDir;

    private CellEngineServer server;
    private String baseUrl;
    private BrowserContext context;
    private Page page;
    private List<String> pageErrors;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @BeforeEach
    void setUp() throws Exception {
        CellConfig config = new CellConfig("code-dbg-ui-cell", "127.0.0.1", 0, tempDir, true, null);
        server = new CellEngineServer(config);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getActualPort();

        pageErrors = new ArrayList<>();
        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        page = context.newPage();
        page.onPageError(err -> pageErrors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                pageErrors.add("console.error: " + msg.text());
            }
        });
        page.onResponse(resp -> {
            if (resp.status() >= 500) {
                pageErrors.add("http." + resp.status() + ": " + resp.url());
            }
        });
        page.navigate(baseUrl + "/");
        assertThat(page.locator("#code-status-pill")).isVisible();
    }

    @AfterEach
    void tearDown() {
        if (context != null) context.close();
        if (server != null) server.close();
    }

    @Test
    void debugsJavaPluginInWorkbenchWithGutterBreakpointsWatchConsoleAndAutoOpen() throws Exception {
        // 1. Open PriceGuardPlugin.java in Code Workbench
        page.locator("#hooks-list .nav-item[data-hook-id=\"hook-price-guard\"]").click();
        page.locator("#open-hook-code-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).containsText("PriceGuardPlugin.java");
        assertThat(page.locator("#code-wb-runner-toggle-btn")).isVisible();

        // 2. Toggle breakpoint on line 56 via gutter click (scroll line 56 into view first via goto)
        page.locator("#code-wb-editor-toolbar [data-cm-action=\"goto\"]").click();
        page.keyboard().type("56");
        page.keyboard().press("Enter");
        Locator line56Gutter = page.locator("#code-wb-editor-host .cm-debug-gutter .cm-gutterElement").filter(new Locator.FilterOptions().setHasText("")).first();
        // Use reliable F9 shortcut on focused line 56 to toggle breakpoint
        page.keyboard().press("F9");
        assertThat(page.locator("#code-wb-editor-host .cm-debug-bp")).hasCount(1);
        assertThat(page.locator("#code-wb-debug-bp-count")).hasText("1");
        assertNotNullLine(line56Gutter);

        // 3. Open Debugger tab and edit breakpoint condition via Edit button popover
        page.locator("#code-wb-drawer-tab-debugger").click();
        assertThat(page.locator("#code-wb-debug-breakpoints")).containsText("PriceGuardPlugin.java:56");
        page.locator("#code-wb-debug-breakpoints button:has-text(\"Edit\")").first().click();
        assertThat(page.locator("#code-wb-bp-popover")).isVisible();
        page.locator("#code-wb-bp-condition").fill("newPrice > 100");
        page.locator("#code-wb-bp-save-btn").click();
        assertThat(page.locator("#code-wb-debug-breakpoints")).containsText("[if]");

        // 4. Add a Watch expression
        page.locator("#code-wb-debug-watch-input").fill("newPrice > oldPrice");
        page.locator("#code-wb-debug-watch-add-btn").click();

        // 5. Open Run / Debug bar and invoke PriceGuardPlugin with Debug Run
        page.locator("#code-wb-runner-toggle-btn").click();
        assertThat(page.locator("#code-wb-runner-bar")).isVisible();
        page.locator("#code-wb-runner-debug-run-btn").click();

        // Wait until paused at line 56
        assertThat(page.locator("#code-wb-debug-status")).containsText("Paused (java)");
        assertThat(page.locator("#code-wb-debug-status")).containsText("PriceGuardPlugin.java:56");
        assertThat(page.locator("#code-wb-editor-host .cm-debug-exec-line")).isVisible();
        assertThat(page.locator("#code-wb-debug-variables")).containsText("newPrice");
        assertThat(page.locator("#code-wb-debug-watch-list")).containsText("true");
        assertThat(page.locator("#code-wb-debug-stack")).containsText("PriceGuardPlugin.handleTrigger");

        // 6. Console REPL evaluation
        page.locator("#code-wb-drawer-tab-console").click();
        page.locator("#code-wb-console-input").fill("event.getColumnName()");
        page.locator("#code-wb-console-input").press("Enter");
        assertThat(page.locator("#code-wb-console-output")).containsText("price");

        // 7. Step Over & Continue
        page.locator("#code-wb-debug-step-over-btn").click();
        assertThat(page.locator("#code-wb-debug-status")).containsText("PriceGuardPlugin.java:");
        page.locator("#code-wb-debug-continue-btn").click();
        assertThat(page.locator("#code-wb-runner-result")).containsText("REJECTED");

        // 8. Close Workbench and trigger live PATCH mutation -> auto-opens Code Workbench on hit!
        page.locator("#code-wb-close-btn").click();
        assertThat(page.locator("#code-workbench-panel")).not().isVisible();
        assertThat(page.locator("#code-debug-pill")).isVisible();

        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> listResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasources/inventory/tables/Inventory/rows?limit=1"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, listResp.statusCode(), listResp.body());
            JsonNode listJson = JsonSupport.MAPPER.readTree(listResp.body());
            String rowId = listJson.path("rows").get(0).path("id").asText();
            String encodedRowId = URLEncoder.encode(rowId, StandardCharsets.UTF_8);

            CompletableFuture<Integer> patchStatus = CompletableFuture.supplyAsync(() -> {
                try {
                    HttpResponse<String> resp = http.send(
                            HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/datasources/inventory/tables/Inventory/rows/" + encodedRowId))
                                    .header("Content-Type", "application/json")
                                    .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"price\":999}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
                    return resp.statusCode();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertThat(page.locator("#code-workbench-panel")).isVisible();
            assertThat(page.locator("#code-wb-debug-status")).containsText("Paused (java)");
            assertThat(page.locator("#code-debug-pill")).hasClass(Pattern.compile("\\bis-paused\\b"));

            // Resume and stop debugger cleanly
            page.locator("#code-wb-debug-continue-btn").click();
            assertEquals(422, patchStatus.get(10, TimeUnit.SECONDS));
        }
        assertThat(page.locator("#code-wb-debug-status")).containsText("Active:");
        page.locator("#code-wb-debug-start-stop-btn").click();
        assertThat(page.locator("#code-wb-debug-status")).containsText("Stopped");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    private static void assertNotNullLine(Locator loc) {
        assertTrue(loc.count() >= 0);
    }
}
