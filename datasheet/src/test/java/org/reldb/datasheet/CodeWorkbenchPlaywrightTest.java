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
import org.reldb.datasheet.config.SiteConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;

class CodeWorkbenchPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;
    private static String previousDisableIdeProp;

    @TempDir
    Path tempDir;

    private SiteEngineServer server;
    private BrowserContext context;
    private Page page;
    private List<String> pageErrors;

    @BeforeAll
    static void launchBrowser() {
        previousDisableIdeProp = System.getProperty("datasheet.disable.ide.launch");
        System.setProperty("datasheet.disable.ide.launch", "true");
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
        if (previousDisableIdeProp == null) {
            System.clearProperty("datasheet.disable.ide.launch");
        } else {
            System.setProperty("datasheet.disable.ide.launch", previousDisableIdeProp);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        SiteConfig config = new SiteConfig("code-ui-test-site", "127.0.0.1", 0, tempDir, true, null);
        server = new SiteEngineServer(config);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();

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
        if (context != null) {
            context.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @Test
    void opensCodeMirrorWorkbenchShowsDiagnosticsSwitchesThemeScaffoldsAndCommits() {
        // 1. Unified Code sidebar section (no top-level Logic section) & seeded live workspace components
        assertThat(page.locator("#code-status-pill")).hasText("OK");
        List<String> topLevelTitles = page.locator(".sidebar-tree > .nav-section > .nav-section-header .nav-section-title").allInnerTexts();
        assertFalse(topLevelTitles.stream().anyMatch(t -> t.trim().equalsIgnoreCase("Logic")),
                "Expected separate top-level Logic section to be removed, found: " + topLevelTitles);
        Locator codeSection = page.locator(".nav-section[data-section-key=\"code\"]");
        assertThat(codeSection.locator("#code-nav")).isVisible();
        assertThat(codeSection.locator("#hooks-list")).isVisible();
        assertThat(codeSection.locator("#types-btn")).isVisible();
        assertThat(codeSection.locator("#logic-runtime-btn")).isVisible();

        assertThat(page.locator("#code-nav")).containsText("CurrencyTypePlugin");
        assertThat(page.locator("#code-nav")).containsText("EmailTypePlugin");
        assertThat(page.locator("#code-nav")).containsText("FulfillmentReportCodeBehindPlugin");
        assertThat(page.locator("#code-nav")).containsText("FxRatesDatasourcePlugin");
        assertThat(page.locator("#code-nav")).containsText("InventoryFormCodeBehindPlugin");
        assertThat(page.locator("#code-nav")).containsText("InventoryQuotePlugin");
        assertThat(page.locator("#code-nav")).containsText("PriceGuardPlugin");
        assertThat(page.locator("#code-nav")).containsText("PromoDiscountGuard");
        assertThat(page.locator("#code-nav")).containsText("SkuBadgeRule");
        assertThat(page.locator("#code-nav")).containsText("WorkNotesDatasourcePlugin");
        Locator sidebarCodeBtns = page.locator("#code-nav .nav-item");
        int sidebarCount = sidebarCodeBtns.count();
        assertEquals(10, sidebarCount, "Expected all 10 demo code/ components in Sidebar -> Code -> Components");
        for (int i = 0; i < sidebarCount; i++) {
            Locator btn = sidebarCodeBtns.nth(i);
            assertTrue(btn.isEnabled(), "Sidebar code item should be enabled: " + btn.innerText());
            String codePath = btn.getAttribute("data-code-path");
            assertNotNull(codePath);
            assertFalse(codePath.isBlank(), "Sidebar code item missing data-code-path: " + btn.innerText());
        }

        // Click every sidebar Code item and confirm its file opens in the Code Workbench
        for (int i = 0; i < sidebarCount; i++) {
            Locator btn = sidebarCodeBtns.nth(i);
            String expectedPath = btn.getAttribute("data-code-path");
            assertNotNull(expectedPath);
            btn.click();
            assertThat(page.locator("#code-workbench-panel")).isVisible();
            assertThat(page.locator("#code-wb-file-path")).hasText(expectedPath);
        }

        // Verify every Code Workbench -> Components item is enabled and opens its file
        page.locator("#code-wb-tab-components").click();
        assertThat(page.locator("#code-wb-list")).containsText("Form Plugins");
        assertThat(page.locator("#code-wb-list")).containsText("Hook Plugins");
        Locator wbCompBtns = page.locator("#code-wb-list .code-wb-item");
        int wbCompCount = wbCompBtns.count();
        assertEquals(10, wbCompCount, "Expected all 10 demo code/ components in Code Workbench -> Components");
        for (int i = 0; i < wbCompCount; i++) {
            Locator btn = wbCompBtns.nth(i);
            assertTrue(btn.isEnabled(), "Workbench component item should be enabled: " + btn.innerText());
            String expectedPath = btn.getAttribute("data-path");
            assertNotNull(expectedPath);
            assertFalse(expectedPath.isBlank(), "Workbench component missing data-path: " + btn.innerText());
            btn.click();
            assertThat(page.locator("#code-wb-file-path")).hasText(expectedPath);
        }

        // Reveal and Open in IDE show warning banner (not false green OK) when launching is disabled
        page.locator("#code-wb-reveal-btn").click();
        assertThat(page.locator("#banner")).hasClass(java.util.regex.Pattern.compile("\\bwarn\\b"));
        assertThat(page.locator("#banner")).containsText("disabled");
        page.locator("#code-wb-open-ide-btn").click();
        assertThat(page.locator("#banner")).hasClass(java.util.regex.Pattern.compile("\\bwarn\\b"));
        assertThat(page.locator("#banner")).containsText("disabled");

        page.locator("#code-wb-close-btn").click();

        // 2. Open inventory-manager-cb form -> click </> Code button
        page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]").click();
        assertThat(page.locator("#form-code-btn")).isVisible();
        page.locator("#form-code-btn").click();

        Locator panel = page.locator("#code-workbench-panel");
        assertThat(panel).isVisible();
        assertThat(page.locator("#code-wb-file-path")).containsText("InventoryFormCodeBehindPlugin.java");
        Locator cmEditor = page.locator("#code-wb-editor-host .cm-editor");
        assertThat(cmEditor).isVisible();
        assertTrue(page.locator("#code-wb-editor-host .cm-content span").count() > 0,
                "Expected CodeMirror 6 syntax-highlighted tokens");

        // Capture original source directly from editor content
        String originalSource = (String) page.evaluate(
                "() => document.querySelector('#code-wb-editor-host .cm-content')?.innerText || ''");
        assertNotNull(originalSource);
        assertTrue(originalSource.contains("InventoryFormCodeBehindPlugin"));

        // 3. Introduce syntax error -> Save & Reload -> diagnostic & ERROR pill
        Locator cmContent = page.locator("#code-wb-editor-host .cm-content");
        cmContent.click();
        page.keyboard().press("ControlOrMeta+a");
        page.keyboard().insertText("package org.reldb.datasheet.workspace.forms.inventory.catalog;\npublic class InventoryFormCodeBehindPlugin { BROKEN SYNTAX\n");
        page.locator("#code-wb-save-btn").click();

        assertThat(page.locator("#code-status-pill")).containsText("error");
        assertThat(page.locator("#code-wb-problems-count")).not().hasText("0");
        assertThat(page.locator("#code-wb-problems-list .code-wb-problem-row").first()).isVisible();

        // Restore valid code via API snapshot text read from original? Just use Undo (ControlOrMeta+z) or write valid Java class
        String validRestore = """
                package org.reldb.datasheet.workspace.forms.inventory.catalog;

                import org.reldb.datasheet.sdk.SiteContext;
                import org.reldb.datasheet.sdk.FormCodeBehindPlugin;
                import org.reldb.datasheet.sdk.FormEventRequest;
                import org.reldb.datasheet.sdk.FormEventResponse;

                public class InventoryFormCodeBehindPlugin implements FormCodeBehindPlugin {
                    @Override
                    public String getName() {
                        return "InventoryFormCodeBehindPlugin";
                    }

                    @Override
                    public void onAttach(SiteContext context) {
                    }

                    @Override
                    public FormEventResponse onOpen(FormEventRequest req) {
                        return FormEventResponse.message("Restored");
                    }
                }
                """;
        cmContent.click();
        page.keyboard().press("ControlOrMeta+a");
        page.keyboard().press("Backspace");
        page.keyboard().insertText(validRestore);
        page.locator("#code-wb-save-btn").click();

        assertThat(page.locator("#code-status-pill")).hasText("OK");
        assertThat(page.locator("#code-wb-problems-count")).hasText("0");

        // 4. Toggle theme and confirm CodeMirror 6 updates theme cleanly
        String bgBefore = (String) page.evaluate(
                "() => getComputedStyle(document.querySelector('#code-wb-editor-host .cm-editor')).backgroundColor");
        String themeBefore = (String) page.evaluate("() => document.documentElement.dataset.theme || 'dark'");
        String nextChoice = "light".equals(themeBefore) ? "dark" : "light";
        page.locator("#theme-toggle [data-theme-choice=\"" + nextChoice + "\"]").click();
        assertEquals(nextChoice, page.evaluate("() => document.documentElement.dataset.theme"));
        page.waitForFunction(
                "prev => getComputedStyle(document.querySelector('#code-wb-editor-host .cm-editor')).backgroundColor !== prev",
                bgBefore);
        String bgAfter = (String) page.evaluate(
                "() => getComputedStyle(document.querySelector('#code-wb-editor-host .cm-editor')).backgroundColor");
        assertNotEquals(bgBefore, bgAfter, "Expected CodeMirror 6 editor background to update on theme switch");
        String darkBg = "dark".equals(themeBefore) ? bgBefore : bgAfter;
        assertEquals("rgb(6, 11, 22)", darkBg, "Expected dark-mode CodeMirror editor background to be #060b16");

        // 5. Scaffold a new component via + New Code bar and commit snapshot
        page.locator("#code-wb-new-btn").click();
        assertThat(page.locator("#code-wb-scaffold-bar")).isVisible();
        page.locator("#code-wb-scaffold-kind").selectOption("HOOK");
        page.locator("#code-wb-scaffold-lang").selectOption("java");
        page.locator("#code-wb-scaffold-name").fill("UiSmokeHook");
        page.locator("#code-wb-scaffold-submit").click();

        assertThat(page.locator("#code-wb-file-path")).containsText("UiSmokeHook.java");
        assertEquals("OK", page.locator("#code-status-pill").innerText().trim());

        page.locator("#code-wb-git-toggle-btn").click();
        assertThat(page.locator("#code-wb-git-bar")).isVisible();
        page.locator("#code-wb-git-msg").fill("Add UiSmokeHook");
        page.locator("#code-wb-git-commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed code snapshot");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sharedCodeMirrorToolbarWorksAcrossWorkbenchSqlSessionAndCodeModal() {
        // 1. Code Workbench toolbar: Find, Replace, Go to Line, Wrap toggle, cursor readout
        page.locator("#open-code-workbench-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        Locator wbToolbar = page.locator("#code-wb-editor-toolbar");
        assertThat(wbToolbar).isVisible();
        assertThat(wbToolbar.locator(".cm-toolbar-cursor")).containsText("Ln ");

        wbToolbar.locator("[data-cm-action=\"find\"]").click();
        assertThat(page.locator("#code-wb-editor-host .cm-panel.cm-search")).isVisible();

        wbToolbar.locator("[data-cm-action=\"replace\"]").click();
        assertThat(page.locator("#code-wb-editor-host .cm-search input[name=\"replace\"]")).isFocused();

        wbToolbar.locator("[data-cm-action=\"goto\"]").click();
        assertThat(page.locator("#code-wb-editor-host .cm-dialog")).isVisible();
        page.keyboard().press("Escape");

        Locator wbWrap = wbToolbar.locator("[data-cm-action=\"wrap\"]");
        assertThat(wbWrap).hasAttribute("aria-pressed", "false");
        wbWrap.click();
        assertThat(wbWrap).hasAttribute("aria-pressed", "true");
        assertThat(wbWrap).hasClass(java.util.regex.Pattern.compile("\\bactive\\b"));

        // 1b. Find in Files sidebar tab: search across code/, filter by Python, click hit to jump
        page.locator("#code-wb-tab-search").click();
        assertThat(page.locator("#code-wb-search-box")).isVisible();
        page.locator("#code-wb-search-input").fill("APPROVED");
        page.locator("#code-wb-search-input").press("Enter");
        assertThat(page.locator("#code-wb-search-summary")).containsText("match");
        assertThat(page.locator("#code-wb-list mark").first()).isVisible();

        page.locator("#code-wb-search-lang").selectOption("python");
        assertThat(page.locator("#code-wb-list .code-wb-search-file-header").first()).containsText("python/");
        Locator firstHit = page.locator("#code-wb-list .code-wb-search-hit").first();
        String hitLine = firstHit.locator(".code-wb-search-line").innerText().replace(":", "").trim();
        firstHit.click();
        assertThat(page.locator("#code-wb-file-path")).containsText("python/");
        assertThat(wbToolbar.locator(".cm-toolbar-cursor")).containsText("Ln " + hitLine + ",");

        page.locator("#code-wb-close-btn").click();

        // 2. SQL Session editor: CodeMirror 6 + shared toolbar + Find/Replace + query execution
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn").click();
        assertThat(page.locator("#sql-session-panel")).isVisible();
        Locator sqlToolbar = page.locator("#sql-session-editor-toolbar");
        assertThat(sqlToolbar).isVisible();
        assertThat(page.locator("#sql-session-editor-host .cm-editor")).isVisible();
        assertThat(sqlToolbar.locator(".cm-toolbar-cursor")).containsText("Ln ");

        sqlToolbar.locator("[data-cm-action=\"find\"]").click();
        assertThat(page.locator("#sql-session-editor-host .cm-panel.cm-search")).isVisible();
        sqlToolbar.locator("[data-cm-action=\"replace\"]").click();
        assertThat(page.locator("#sql-session-editor-host .cm-search input[name=\"replace\"]")).isFocused();
        page.keyboard().press("Escape");

        page.locator("#sql-session-editor").fill("SELECT COUNT(*) AS total FROM Inventory");
        page.locator("#sql-session-run-btn").click();
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(1);
        assertThat(page.locator("#sql-session-result-body tr").nth(0).locator("td").nth(1)).hasText("4");
        page.locator("#sql-session-close-btn").click();

        // 3. OpenAPI spec read-only JSON opens inside unified Code Workbench (#code-modal retired)
        assertThat(page.locator("#code-modal")).hasCount(0);
        page.locator("#endpoints-nav .nav-item").first().click();
        assertThat(page.locator("#openapi-btn")).isVisible();
        page.locator("#openapi-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).containsText("OpenAPI 3.1.0");
        Locator modalToolbar = page.locator("#code-wb-editor-toolbar");
        assertThat(modalToolbar).isVisible();
        assertThat(page.locator("#code-wb-editor-host .cm-editor")).isVisible();
        assertThat(page.locator("#code-wb-save-btn")).not().isVisible();
        assertThat(modalToolbar.locator("[data-cm-action=\"replace\"]")).isDisabled();
        modalToolbar.locator("[data-cm-action=\"find\"]").click();
        assertThat(page.locator("#code-wb-editor-host .cm-panel.cm-search")).isVisible();
        page.locator("#code-wb-close-btn").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void unifiesPriceGuardGitEndpointsSqlAndLookupEditingInCodeWorkbench() {
        assertThat(page.locator("#code-modal")).hasCount(0);

        // 1. Code -> Hooks -> PriceGuardPlugin -> </> Edit Code opens live code/ PriceGuardPlugin.java in Code Workbench
        page.locator("#hooks-list .nav-item[data-hook-id=\"hook-price-guard\"]").click();
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#hook-detail-git-repo")).hasText("code/java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java");
        assertThat(page.locator("#hook-detail-git-commit")).hasText("Live (auto-reload)");
        page.locator("#open-hook-code-btn").click();

        String pgRelPath = "java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java";
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).hasText(pgRelPath);
        assertThat(page.locator("#code-wb-editor-host .cm-editor")).isVisible();
        assertThat(page.locator("#code-wb-file-commit-msg")).not().isVisible();
        assertThat(page.locator("#code-wb-save-btn")).containsText("Save & Reload");

        // Edit MAX_INCREASE_FACTOR 1.20 -> 1.50 and Save & Reload -> hot-reloads live code/ workspace
        // Fetch full source via API because CodeMirror 6 virtualizes off-screen lines from .innerText
        String originalPg = (String) page.evaluate(
                "async () => { const r = await fetch('/datasheets/default/api/v1/code/files/java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java'); const d = await r.json(); return d.content || ''; }");
        assertNotNull(originalPg);
        assertTrue(originalPg.contains("1.20"), "Expected PriceGuardPlugin source to contain 1.20");
        assertThat(page.locator("#code-wb-editor-host .cm-content")).containsText("1.20");
        String updatedPg = originalPg.replace("1.20", "1.50");
        Locator cmContent = page.locator("#code-wb-editor-host .cm-content");
        cmContent.click();
        page.keyboard().press("ControlOrMeta+a");
        page.keyboard().press("Backspace");
        page.keyboard().insertText(updatedPg);
        page.locator("#code-wb-save-btn").click();

        assertThat(page.locator("#banner")).containsText("Saved & reloaded");

        // Verify the edited live plugin took effect immediately: +30% price increase (old 1.20 limit rejects with 422) now returns 200
        Number patchStatusNum = (Number) page.evaluate("""
                async () => {
                    const listRes = await fetch('/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?limit=1');
                    const listData = await listRes.json();
                    const row = listData.rows[0];
                    const nextPrice = Math.round(Number(row.price) * 1.30 * 100) / 100;
                    const patchRes = await fetch('/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/' + encodeURIComponent(row.id), {
                        method: 'PATCH',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ price: nextPrice })
                    });
                    return patchRes.status;
                }
                """);
        assertNotNull(patchStatusNum);
        int patchStatus = patchStatusNum.intValue();
        assertEquals(200, patchStatus, "Expected +30% price update to succeed after raising PriceGuardPlugin limit to 1.50");
        page.locator("#code-wb-close-btn").click();

        // 2. git:code Source_Files content cell click opens live code/ file; git:ops-policies opens git-commit mode
        page.locator("#git-nav .nav-item[data-nav-key=\"git:code:Source_Files\"]").click();
        assertThat(page.locator("#grid-title")).hasText("git:code / Source_Files");
        page.locator("#grid-body .code-preview").first().click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).not().containsText("git:code ::");
        page.locator("#code-wb-close-btn").click();

        page.locator("#git-nav .nav-item[data-nav-key=\"git:ops-policies:Source_Files\"]").click();
        assertThat(page.locator("#grid-title")).hasText("git:ops-policies / Source_Files");
        page.locator("#grid-body .code-preview").first().click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).containsText("git:ops-policies ::");
        page.locator("#code-wb-close-btn").click();

        // 3. Hosted REST Endpoints -> </> Code opens canonical code/endpoints.json directly
        page.locator("#endpoints-nav .nav-item").first().click();
        assertThat(page.locator("#open-endpoints-code-btn")).isVisible();
        page.locator("#open-endpoints-code-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).hasText("endpoints.json");
        assertThat(page.locator("#code-wb-editor-host .cm-content")).containsText("ep-get-quote");
        page.locator("#code-wb-close-btn").click();

        // 4. Derived View SQL uses inline CodeMirror 6 + </> Workbench round-trip
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        Locator deriveFrame = page.locator("#derive-pane-sql .cm-inline-frame");
        assertThat(deriveFrame).isVisible();
        assertThat(deriveFrame.locator(".cm-editor")).isVisible();
        deriveFrame.locator("[data-cm-action=\"workbench\"]").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-lang")).hasText("SQL");
        cmContent.click();
        page.keyboard().press("ControlOrMeta+a");
        page.keyboard().press("Backspace");
        page.keyboard().insertText("SELECT sku, name FROM inventory WHERE stock < 10");
        page.locator("#code-wb-save-btn").click();
        assertThat(page.locator("#code-workbench-panel")).not().isVisible();
        assertThat(page.locator("#derive-modal")).isVisible();
        assertThat(page.locator("#derive-sql")).containsText("stock < 10");
        page.locator("#derive-modal-close").click();

        // 5. SQL Session <-> Code Workbench round-trip + Run SQL
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn").click();
        assertThat(page.locator("#sql-session-panel")).isVisible();
        page.locator("#sql-session-editor-toolbar [data-cm-action=\"workbench\"]").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-lang")).hasText("SQL");
        assertThat(page.locator("#code-wb-run-sql-btn")).isVisible();
        cmContent.click();
        page.keyboard().press("ControlOrMeta+a");
        page.keyboard().press("Backspace");
        page.keyboard().insertText("SELECT COUNT(*) AS total FROM Inventory");
        page.locator("#code-wb-run-sql-btn").click();
        assertThat(page.locator("#sql-session-panel")).isVisible();
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(1);
        assertThat(page.locator("#sql-session-result-body tr").nth(0).locator("td").nth(1)).hasText("4");
        page.locator("#sql-session-close-btn").click();

        // 6. Schema -> Lookups (CODE) exposes </> Edit Code button opening Code Workbench
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        page.locator("#manage-schema-btn").click();
        page.locator("#schema-tab-btn-lookups").click();
        page.locator("#schema-lkp-type").selectOption("CODE");
        assertThat(page.locator("#schema-lkp-edit-code-btn")).isVisible();
        page.locator("#schema-lkp-edit-code-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-scaffold-bar")).isVisible();
        assertThat(page.locator("#code-wb-scaffold-kind")).hasValue("LOOKUP");
        page.locator("#code-wb-close-btn").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void codeWorkbenchFillsAreaBelowLocationBarFromEveryDemoView() {
        // 1. Stored procedure detail view: CalculateFreightQuote
        Locator calcQuoteNav = page.locator("#sql-nav .nav-item[data-nav-key=\"sql-proc:fulfillment:CalculateFreightQuote\"]");
        calcQuoteNav.click();
        assertThat(page.locator("#sql-proc-detail-view")).isVisible();

        page.locator("#open-code-workbench-btn").click();
        assertThat(page.locator("#sql-proc-detail-view")).isHidden();
        assertPanelFillsBelowLocationBar(page, "#code-workbench-panel", "CalculateFreightQuote -> Code Edit");

        page.locator("#code-wb-close-btn").click();
        assertThat(page.locator("#sql-proc-detail-view")).isVisible();

        page.locator("#edit-sql-proc-btn").click();
        assertThat(page.locator("#sql-proc-detail-view")).isHidden();
        assertPanelFillsBelowLocationBar(page, "#sql-proc-modal", "CalculateFreightQuote -> Edit Routine");

        page.locator("#sql-proc-modal [data-cm-action=\"workbench\"]").click();
        assertThat(page.locator("#sql-proc-detail-view")).isHidden();
        assertPanelFillsBelowLocationBar(page, "#code-workbench-panel", "Edit Routine -> Workbench");

        page.locator("#code-wb-close-btn").click();
        assertPanelFillsBelowLocationBar(page, "#sql-proc-modal", "Workbench Close -> Edit Routine");

        page.locator("#sql-proc-modal-close").click();
        assertThat(page.locator("#sql-proc-detail-view")).isVisible();

        // 2. Stored procedure detail view: GetShipmentsByRegion
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql-proc:fulfillment:GetShipmentsByRegion\"]").click();
        assertThat(page.locator("#sql-proc-detail-view")).isVisible();
        page.locator("#code-nav .nav-item").first().click();
        assertThat(page.locator("#sql-proc-detail-view")).isHidden();
        assertPanelFillsBelowLocationBar(page, "#code-workbench-panel", "GetShipmentsByRegion -> Code Component");
        page.locator("#code-wb-close-btn").click();

        // 3. Sweep all other demo view types
        List<Runnable> views = List.of(
                () -> page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click(),
                () -> page.locator("#sql-nav .nav-item[data-nav-key=\"sql:fulfillment:ActiveShipments\"]").click(),
                () -> {
                    page.locator("#sql-nav .sql-erd-open-btn[data-nav-key=\"erd:fulfillment:ERD\"]").click();
                    assertThat(page.locator("#erd-viewer-view")).isVisible();
                },
                () -> {
                    page.locator("#file-nav .nav-item[data-nav-key=\"file:dispatch-checklist:dispatch-checklist\"]").click();
                    page.locator("#txt-mode-text-btn").click();
                    assertThat(page.locator("#txt-editor-view")).isVisible();
                },
                () -> page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock-alerts\"]").click(),
                () -> {
                    page.locator("#updates-nav .nav-item[data-nav-key=\"updates:log-low-stock-work-notes\"]").click();
                    assertThat(page.locator("#update-detail-view")).isVisible();
                },
                () -> {
                    page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]").click();
                    assertThat(page.locator("#form-runtime-view")).isVisible();
                },
                () -> {
                    page.locator("#reports-nav .nav-item").first().click();
                    assertThat(page.locator("#report-viewer-view")).isVisible();
                },
                () -> {
                    page.locator("#apps-nav .nav-item").first().click();
                    assertThat(page.locator("#app-detail-view")).isVisible();
                },
                () -> {
                    page.locator("#exposed-resources-nav .nav-item").first().click();
                    assertThat(page.locator("#exposed-resource-view")).isVisible();
                },
                () -> page.locator("#endpoints-nav .nav-item[data-nav-key=\"endpoints:site:system:Endpoints\"]").click(),
                () -> {
                    page.locator("#hooks-list .nav-item[data-hook-id=\"hook-price-guard\"]").click();
                    assertThat(page.locator("#hook-detail-view")).isVisible();
                },
                () -> {
                    page.locator("#loc-home-btn").click();
                    assertThat(page.locator("#workspace-empty-view")).isVisible();
                }
        );
        List<String> labels = List.of(
                "SQL table (Inventory)",
                "SQL view (ActiveShipments)",
                "ERD viewer (fulfillment)",
                "Plain text editor (dispatch-checklist)",
                "Derived view (low-stock-alerts)",
                "Update detail (log-low-stock-work-notes)",
                "Form runtime (inventory-manager-cb)",
                "Report viewer (first report)",
                "Application detail (first app)",
                "Shared ds:// detail (first exposed)",
                "Hosted REST Endpoints",
                "Hook detail (hook-price-guard)",
                "Workspace Home (empty view)"
        );

        for (int i = 0; i < views.size(); i++) {
            String label = labels.get(i);
            views.get(i).run();
            page.locator("#open-code-workbench-btn").click();
            assertPanelFillsBelowLocationBar(page, "#code-workbench-panel", label);
            page.locator("#code-wb-close-btn").click();
        }

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void codeEditorsFillContentAreaAcrossWorkspacePanels() {
        // 1. Edit Routine (#sql-proc-modal on fulfillment.GetShipmentsByRegion)
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql-proc:fulfillment:GetShipmentsByRegion\"]").click();
        assertThat(page.locator("#sql-proc-detail-view")).isVisible();
        page.locator("#edit-sql-proc-btn").click();
        assertThat(page.locator("#sql-proc-modal")).isVisible();
        Map<String, Object> procMetrics = measureInlineFillFrame(page, "#sql-proc-modal", "#sql-proc-modal .cm-inline-frame.is-fill");
        assertTrue(requireDouble(procMetrics, "hostHeight") >= 450.0, "Edit Routine host too short: " + procMetrics);
        assertTrue(requireDouble(procMetrics, "gapToFooter") <= 24.0, "Edit Routine should fill down to footer: " + procMetrics);
        assertTrue(Math.abs(requireDouble(procMetrics, "editorHeight") - requireDouble(procMetrics, "hostHeight")) <= 2.0,
                "Edit Routine cm-editor height mismatch: " + procMetrics);

        StringBuilder manySqlLines = new StringBuilder();
        for (int i = 1; i <= 200; i++) {
            manySqlLines.append("-- line ").append(i).append("\n");
        }
        page.locator("#sql-proc-sql").fill(manySqlLines.toString());
        Map<String, Object> procOverflow = measureInlineFillFrame(page, "#sql-proc-modal", "#sql-proc-modal .cm-inline-frame.is-fill");
        assertTrue(requireDouble(procOverflow, "frameBottom") <= requireDouble(procOverflow, "modalFormBottom") + 2.0,
                "Edit Routine frame blew out past modal-form: " + procOverflow);
        assertTrue(requireDouble(procOverflow, "modalFormScrollHeight") <= requireDouble(procOverflow, "modalFormClientHeight") + 2.0,
                "Edit Routine outer modal-form should not scroll on long document: " + procOverflow);
        assertTrue(requireDouble(procOverflow, "scrollerScrollHeight") > requireDouble(procOverflow, "scrollerClientHeight"),
                "Edit Routine cm-scroller should scroll internally: " + procOverflow);
        page.locator("#sql-proc-modal-close").click();

        // 2. Edit SQL View (#derive-modal on fulfillment.ActiveShipments)
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:fulfillment:ActiveShipments\"]").click();
        assertThat(page.locator("#edit-sql-view-btn")).isVisible();
        page.locator("#edit-sql-view-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        Map<String, Object> sqlViewMetrics = measureInlineFillFrame(page, "#derive-modal", "#derive-pane-sql .cm-inline-frame.is-fill");
        assertTrue(requireDouble(sqlViewMetrics, "hostHeight") >= 350.0, "Edit SQL View host too short: " + sqlViewMetrics);
        assertTrue(requireDouble(sqlViewMetrics, "gapToFooter") <= 24.0, "Edit SQL View should fill down to footer: " + sqlViewMetrics);
        page.locator("#derive-modal-close").click();

        // 3. Edit Derived View (#derive-modal on views:low-stock-alerts)
        page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock-alerts\"]").click();
        assertThat(page.locator("#edit-derived-btn")).isVisible();
        page.locator("#edit-derived-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        Map<String, Object> derivedMetrics = measureInlineFillFrame(page, "#derive-modal", "#derive-pane-sql .cm-inline-frame.is-fill");
        assertTrue(requireDouble(derivedMetrics, "hostHeight") >= 180.0, "Edit Derived View host too short: " + derivedMetrics);
        page.locator("#derive-mode-btn-graph").click();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-pane-sql")).isHidden();
        page.locator("#derive-modal-close").click();

        // 4. Interactive SQL Session (#sql-session-panel)
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn").click();
        assertThat(page.locator("#sql-session-panel")).isVisible();
        assertThat(page.locator("#sql-session-grid-container")).isHidden();
        Map<String, Object> sqlSessionEmpty = evalMetrics(page, """
                () => {
                    const body = document.querySelector('#sql-session-panel .sql-session-body');
                    const host = document.querySelector('#sql-session-editor-host');
                    const actions = document.querySelector('#sql-session-panel .sql-session-actions');
                    const bodyStyle = getComputedStyle(body);
                    const bodyInnerBottom = body.getBoundingClientRect().bottom - parseFloat(bodyStyle.paddingBottom);
                    const hostRect = host.getBoundingClientRect();
                    const actionsRect = actions.getBoundingClientRect();
                    return {
                        hostHeight: hostRect.height,
                        gapToBodyBottom: bodyInnerBottom - actionsRect.bottom
                    };
                }
                """, "SQL Session empty layout");
        assertTrue(requireDouble(sqlSessionEmpty, "hostHeight") >= 450.0,
                "SQL Session editor should fill panel when no results are shown: " + sqlSessionEmpty);
        assertTrue(requireDouble(sqlSessionEmpty, "gapToBodyBottom") <= 24.0,
                "SQL Session actions should sit near panel bottom when no results are shown: " + sqlSessionEmpty);

        page.locator("#sql-session-editor").fill("SELECT * FROM Inventory");
        page.locator("#sql-session-run-btn").click();
        assertThat(page.locator("#sql-session-grid-container")).isVisible();
        assertThat(page.locator("#sql-session-result-body tr").first()).isVisible();
        Map<String, Object> sqlSessionWithResults = evalMetrics(page, """
                () => {
                    const host = document.querySelector('#sql-session-editor-host');
                    const grid = document.querySelector('#sql-session-grid-container');
                    return {
                        hostHeight: host.getBoundingClientRect().height,
                        gridHeight: grid.getBoundingClientRect().height
                    };
                }
                """, "SQL Session with results layout");
        double splitHostHeight = requireDouble(sqlSessionWithResults, "hostHeight");
        assertTrue(splitHostHeight >= 128.0 && splitHostHeight <= 320.0,
                "SQL Session editor should shrink to split height when results are visible: " + sqlSessionWithResults);
        assertTrue(requireDouble(sqlSessionWithResults, "gridHeight") >= 200.0,
                "SQL Session grid should have substantial height: " + sqlSessionWithResults);
        page.locator("#sql-session-close-btn").click();

        // 5. Form Editor -> JSON Definition (#form-editor-panel)
        page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]").click();
        assertThat(page.locator("#form-runtime-view")).isVisible();
        page.locator("#edit-form-btn").click();
        assertThat(page.locator("#form-editor-panel")).isVisible();
        assertThat(page.locator("#form-editor-visual-pane")).isVisible();
        Map<String, Object> visualPaneMetrics = evalMetrics(page, """
                () => {
                    const pane = document.querySelector('#form-editor-visual-pane');
                    const form = document.querySelector('#form-editor-panel .modal-form');
                    return {
                        paneHeight: pane.getBoundingClientRect().height,
                        formHeight: form.getBoundingClientRect().height
                    };
                }
                """, "Form visual designer layout");
        assertTrue(requireDouble(visualPaneMetrics, "paneHeight") >= requireDouble(visualPaneMetrics, "formHeight") - 40.0,
                "Form visual designer should fill height: " + visualPaneMetrics);

        page.locator("#form-editor-mode-json-btn").click();
        assertThat(page.locator("#form-editor-json-pane")).isVisible();
        Map<String, Object> formJsonMetrics = measureInlineFillFrame(page, "#form-editor-panel", "#form-editor-json-pane .cm-inline-frame.is-fill");
        assertTrue(requireDouble(formJsonMetrics, "hostHeight") >= 500.0, "Form JSON host too short: " + formJsonMetrics);
        assertTrue(requireDouble(formJsonMetrics, "gapToFooter") <= 24.0, "Form JSON should fill down to footer: " + formJsonMetrics);
        StringBuilder manyJsonLines = new StringBuilder("{\n");
        for (int i = 1; i <= 200; i++) {
            manyJsonLines.append("  \"k").append(i).append("\": ").append(i).append(",\n");
        }
        manyJsonLines.append("  \"end\": true\n}");
        page.locator("#form-editor-json-textarea").fill(manyJsonLines.toString());
        Map<String, Object> formJsonOverflow = measureInlineFillFrame(page, "#form-editor-panel", "#form-editor-json-pane .cm-inline-frame.is-fill");
        assertTrue(requireDouble(formJsonOverflow, "modalFormScrollHeight") <= requireDouble(formJsonOverflow, "modalFormClientHeight") + 2.0,
                "Form JSON outer modal-form should not scroll on long document: " + formJsonOverflow);
        assertTrue(requireDouble(formJsonOverflow, "scrollerScrollHeight") > requireDouble(formJsonOverflow, "scrollerClientHeight"),
                "Form JSON cm-scroller should scroll internally: " + formJsonOverflow);
        page.locator("#form-editor-close").click();

        // 6. Link External REST API (#rest-modal - OpenAPI & Manual JSON tabs)
        page.locator("#link-rest-btn").click();
        assertThat(page.locator("#rest-modal")).isVisible();
        Map<String, Object> oaMetrics = measureInlineFillFrame(page, "#rest-modal", "#rest-tab-openapi .cm-inline-frame.is-fill");
        assertTrue(requireDouble(oaMetrics, "hostHeight") >= 250.0, "OpenAPI spec host too short: " + oaMetrics);
        Map<String, Object> oaBottomCheck = evalMetrics(page, """
                () => {
                    const form = document.querySelector('#rest-tab-openapi');
                    const footer = document.querySelector('#rest-modal .modal-footer');
                    const children = Array.from(form.children).filter(el => getComputedStyle(el).display !== 'none');
                    const last = children[children.length - 1];
                    return {
                        gapToFooter: footer.getBoundingClientRect().top - last.getBoundingClientRect().bottom
                    };
                }
                """, "OpenAPI tab bottom gap");
        assertTrue(requireDouble(oaBottomCheck, "gapToFooter") <= 40.0,
                "OpenAPI tab last visible control should sit near footer: " + oaBottomCheck);

        page.locator("#rest-tab-btn-manual").click();
        assertThat(page.locator("#rest-tab-manual")).isVisible();
        Map<String, Object> restManualMetrics = measureInlineFillFrame(page, "#rest-modal", "#rest-tab-manual .cm-inline-frame.is-fill");
        assertTrue(requireDouble(restManualMetrics, "hostHeight") >= 500.0, "REST Manual JSON host too short: " + restManualMetrics);
        assertTrue(requireDouble(restManualMetrics, "gapToFooter") <= 24.0, "REST Manual JSON should fill down to footer: " + restManualMetrics);
        String restContentBorderTop = (String) page.evaluate("() => getComputedStyle(document.getElementById('rest-config-editor')).borderTopWidth");
        assertEquals("0px", restContentBorderTop, "Stale #rest-config-editor border rule leaked onto CodeMirror content");
        page.locator("#rest-modal-close").click();

        // 7. Manage Datasheets -> Import / Export JSON (#datasheet-modal)
        page.locator("#manage-datasheet-btn").click();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        page.locator("#ds-ws-tab-btn-import").click();
        assertThat(page.locator("#ds-ws-tab-import")).isVisible();
        Map<String, Object> dsImportMetrics = measureInlineFillFrame(page, "#datasheet-modal", "#ds-ws-tab-import .cm-inline-frame.is-fill");
        assertTrue(requireDouble(dsImportMetrics, "hostHeight") >= 450.0, "Datasheet Import JSON host too short: " + dsImportMetrics);
        page.locator("#ds-ws-modal-close").click();

        // 8. Mount Programmatic Datasource (#prog-modal)
        page.locator("#link-prog-btn").click();
        assertThat(page.locator("#prog-modal")).isVisible();
        Map<String, Object> progMetrics = measureInlineFillFrame(page, "#prog-modal", "#prog-modal .cm-inline-frame.is-fill");
        assertTrue(requireDouble(progMetrics, "hostHeight") >= 280.0, "Programmatic config host too short: " + progMetrics);
        assertTrue(requireDouble(progMetrics, "gapToFooter") <= 24.0, "Programmatic config should fill down to footer: " + progMetrics);
        page.locator("#prog-modal-close").click();

        // 9. Manage Schema -> Migrations -> Export Clean XML (#schema-modal)
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        page.locator("#schema-tab-btn-migrations").click();
        page.locator("#schema-mig-export-btn").click();
        assertThat(page.locator("#schema-mig-xml-preview")).isVisible();
        Map<String, Object> migXmlMetrics = measureInlineFillFrame(page, "#schema-modal", "#schema-tab-migrations .cm-inline-frame.is-fill");
        assertTrue(requireDouble(migXmlMetrics, "hostHeight") >= 180.0, "Migration XML host too short: " + migXmlMetrics);
        page.locator("#schema-modal-close").click();

        // 10. Short viewport check (1280x560)
        page.setViewportSize(1280, 560);
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql-proc:fulfillment:GetShipmentsByRegion\"]").click();
        page.locator("#edit-sql-proc-btn").click();
        assertThat(page.locator("#sql-proc-modal")).isVisible();
        assertShortViewportFillFrame(page, "#sql-proc-modal", "#sql-proc-modal .cm-inline-frame.is-fill", "#sql-proc-name");
        page.locator("#sql-proc-modal-close").click();

        page.locator("#link-rest-btn").click();
        assertThat(page.locator("#rest-modal")).isVisible();
        assertShortViewportFillFrame(page, "#rest-modal", "#rest-tab-openapi .cm-inline-frame.is-fill", "#oa-id");
        page.locator("#rest-modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> evalMetrics(Page page, String expression, String label) {
        Map<String, Object> metrics = (Map<String, Object>) page.evaluate(expression);
        assertNotNull(metrics, "Expected metrics for " + label);
        return metrics;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> measureInlineFillFrame(Page page, String panelSelector, String frameSelector) {
        Map<String, Object> metrics = (Map<String, Object>) page.evaluate("""
                ([panelSel, frameSel]) => {
                    const panel = document.querySelector(panelSel);
                    const frame = document.querySelector(frameSel);
                    const host = frame.querySelector('.cm-inline-host');
                    const editor = host.querySelector('.cm-editor');
                    const scroller = host.querySelector('.cm-scroller');
                    const modalForm = frame.closest('.modal-form');
                    const footer = panel.querySelector('.modal-footer');
                    const frameRect = frame.getBoundingClientRect();
                    const hostRect = host.getBoundingClientRect();
                    const editorRect = editor.getBoundingClientRect();
                    const formRect = modalForm.getBoundingClientRect();
                    const formStyle = getComputedStyle(modalForm);
                    const formPaddingBottom = parseFloat(formStyle.paddingBottom) || 0;
                    const footerTop = footer ? footer.getBoundingClientRect().top : formRect.bottom;
                    return {
                        frameHeight: frameRect.height,
                        frameBottom: frameRect.bottom,
                        hostHeight: hostRect.height,
                        editorHeight: editorRect.height,
                        modalFormBottom: formRect.bottom,
                        modalFormClientHeight: modalForm.clientHeight,
                        modalFormScrollHeight: modalForm.scrollHeight,
                        scrollerClientHeight: scroller ? scroller.clientHeight : 0,
                        scrollerScrollHeight: scroller ? scroller.scrollHeight : 0,
                        gapToFooter: footerTop - frameRect.bottom - formPaddingBottom
                    };
                }
                """, new Object[]{panelSelector, frameSelector});
        assertNotNull(metrics, "Expected metrics for " + frameSelector);
        return metrics;
    }

    @SuppressWarnings("unchecked")
    private static void assertShortViewportFillFrame(Page page, String panelSelector, String frameSelector, String inputSelector) {
        Map<String, Object> metrics = (Map<String, Object>) page.evaluate("""
                ([panelSel, frameSel, inputSel]) => {
                    const panel = document.querySelector(panelSel);
                    const frame = document.querySelector(frameSel);
                    const input = document.querySelector(inputSel);
                    const footer = panel.querySelector('.modal-footer');
                    const footerRect = footer.getBoundingClientRect();
                    return {
                        frameHeight: frame.getBoundingClientRect().height,
                        inputHeight: input.getBoundingClientRect().height,
                        footerTop: footerRect.top,
                        footerBottom: footerRect.bottom,
                        viewportHeight: window.innerHeight
                    };
                }
                """, new Object[]{panelSelector, frameSelector, inputSelector});
        assertNotNull(metrics, "Expected short viewport metrics for " + frameSelector);
        assertTrue(requireDouble(metrics, "frameHeight") >= 218.0, "Frame below min-height on short viewport: " + metrics);
        assertTrue(requireDouble(metrics, "inputHeight") >= 28.0, "Sibling input squished on short viewport: " + metrics);
        assertTrue(requireDouble(metrics, "footerTop") >= 0.0 && requireDouble(metrics, "footerBottom") <= requireDouble(metrics, "viewportHeight") + 1.0,
                "Modal footer pushed outside short viewport: " + metrics);
    }

    @SuppressWarnings("unchecked")
    private static void assertPanelFillsBelowLocationBar(Page page, String panelSelector, String contextLabel) {
        assertThat(page.locator(panelSelector)).isVisible();
        assertThat(page.locator("#banner")).isHidden();

        Map<String, Object> layout = (Map<String, Object>) page.evaluate("""
                (sel) => {
                    const loc = document.querySelector('.location-bar');
                    const ws = document.querySelector('main.workspace');
                    const panel = document.querySelector(sel);
                    const locRect = loc.getBoundingClientRect();
                    const wsRect = ws.getBoundingClientRect();
                    const panelRect = panel.getBoundingClientRect();
                    const visibleUnexpected = [];
                    for (const child of ws.children) {
                        if (child.classList.contains('location-bar')
                                || child.id === 'banner'
                                || child.classList.contains('workspace-panel')) {
                            continue;
                        }
                        if (getComputedStyle(child).display !== 'none') {
                            visibleUnexpected.push(child.id || child.className || child.tagName);
                        }
                    }
                    return {
                        locBottom: locRect.bottom,
                        locHeight: locRect.height,
                        wsBottom: wsRect.bottom,
                        wsHeight: wsRect.height,
                        panelTop: panelRect.top,
                        panelBottom: panelRect.bottom,
                        panelHeight: panelRect.height,
                        visibleUnexpected
                    };
                }
                """, panelSelector);

        assertNotNull(layout, "Expected layout metrics for [" + contextLabel + "]");
        double locBottom = requireDouble(layout, "locBottom");
        double locHeight = requireDouble(layout, "locHeight");
        double wsBottom = requireDouble(layout, "wsBottom");
        double wsHeight = requireDouble(layout, "wsHeight");
        double panelTop = requireDouble(layout, "panelTop");
        double panelBottom = requireDouble(layout, "panelBottom");
        double panelHeight = requireDouble(layout, "panelHeight");
        List<String> visibleUnexpected = (List<String>) layout.get("visibleUnexpected");
        assertNotNull(visibleUnexpected, "Missing visibleUnexpected list for [" + contextLabel + "]");

        String details = String.format(
                "[%s] panel=%s locBottom=%.1f locHeight=%.1f wsBottom=%.1f wsHeight=%.1f panelTop=%.1f panelBottom=%.1f panelHeight=%.1f visibleUnexpected=%s",
                contextLabel, panelSelector, locBottom, locHeight, wsBottom, wsHeight, panelTop, panelBottom, panelHeight, visibleUnexpected);

        assertTrue(visibleUnexpected.isEmpty(), "Unexpected visible workspace siblings " + details);
        assertTrue(Math.abs(panelTop - locBottom) <= 2.0, "Panel top does not align with location bar bottom " + details);
        assertTrue(Math.abs(panelBottom - wsBottom) <= 2.0, "Panel bottom does not align with workspace bottom " + details);
        assertTrue(panelHeight >= wsHeight - locHeight - 2.0, "Panel does not fill area below location bar " + details);
    }

    @Test
    void hookEditCodeOpensExistingFileEvenWhenJavaBuildFailedOnStartup() throws Exception {
        Path brokenDir = tempDir.resolve("broken-java-startup");
        SiteConfig brokenCfg = new SiteConfig("broken-java-site", "127.0.0.1", 0, brokenDir, true, null);
        try (SiteEngineServer seedServer = new SiteEngineServer(brokenCfg)) {
            seedServer.start();
        }
        Path codeDir = brokenDir.resolve("datasheets").resolve("default").resolve("code");
        String priceGuardRel = "java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java";
        Path priceGuardPath = codeDir.resolve(priceGuardRel);
        String legacySource = """
                package org.reldb.datasheet.workspace.hooks;

                import org.reldb.datasheet.sdk.ActionResponse;
                import org.reldb.datasheet.sdk.CellContext;
                import org.reldb.datasheet.sdk.CellPlugin;
                import org.reldb.datasheet.sdk.TriggerEvent;

                public class PriceGuardPlugin implements CellPlugin {
                    @Override
                    public String getName() { return "PriceGuardPlugin"; }
                    @Override
                    public void onAttach(CellContext context) {}
                    @Override
                    public ActionResponse handleTrigger(TriggerEvent event) { return ActionResponse.approve(); }
                }
                """;
        Files.writeString(priceGuardPath, legacySource, StandardCharsets.UTF_8);
        Path builtJar = codeDir.resolve(".built/java-workspace.jar");
        Files.createDirectories(builtJar.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(builtJar))) {
            jos.putNextEntry(new JarEntry("META-INF/services/org.reldb.datasheet.sdk.CellPlugin"));
            jos.write("org.reldb.datasheet.workspace.hooks.PriceGuardPlugin\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        Files.setLastModifiedTime(builtJar, FileTime.fromMillis(System.currentTimeMillis() + 60_000L));

        List<String> brokenPageErrors = new ArrayList<>();
        try (SiteEngineServer brokenServer = new SiteEngineServer(brokenCfg);
             BrowserContext brokenContext = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            brokenServer.start();
            Page brokenPage = brokenContext.newPage();
            brokenPage.onPageError(err -> brokenPageErrors.add("pageerror: " + err));
            brokenPage.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    String loc = msg.location();
                    boolean expectedMissingProg = msg.text().contains("status of 404")
                            && loc.contains("/api/v1/programmatic/");
                    if (!expectedMissingProg) {
                        brokenPageErrors.add("console.error: " + msg.text() + " (" + loc + ")");
                    }
                }
            });
            brokenPage.onResponse(resp -> {
                if (resp.status() >= 500) {
                    brokenPageErrors.add("http." + resp.status() + ": " + resp.url());
                }
            });
            brokenPage.navigate("http://127.0.0.1:" + brokenServer.getActualPort() + "/");
            assertThat(brokenPage.locator("#code-status-pill")).containsText("error");

            Locator priceGuardCompBtn = brokenPage.locator("#code-nav .nav-item[data-code-path*=\"PriceGuardPlugin.java\"]");
            assertThat(brokenPage.locator("#code-nav")).containsText("PriceGuardPlugin");
            assertThat(priceGuardCompBtn).isEnabled();

            brokenPage.locator("#hooks-list .nav-item[data-hook-id=\"hook-price-guard\"]").click();
            assertThat(brokenPage.locator("#hook-detail-view")).isVisible();
            assertThat(brokenPage.locator("#hook-detail-view")).containsText("Unloaded");
            assertThat(brokenPage.locator("#hook-detail-view")).containsText("code/" + priceGuardRel);

            brokenPage.locator("#open-hook-code-btn").click();
            assertThat(brokenPage.locator("#code-workbench-panel")).isVisible();
            assertThat(brokenPage.locator("#code-wb-scaffold-bar")).isHidden();
            assertThat(brokenPage.locator("#code-wb-file-path")).hasText(priceGuardRel);
            assertThat(brokenPage.locator("#code-wb-editor-host .cm-content")).containsText("CellPlugin");
            assertThat(brokenPage.locator("#code-wb-save-btn")).isEnabled();

            brokenPage.locator("#code-wb-close-btn").click();
            priceGuardCompBtn.click();
            assertThat(brokenPage.locator("#code-workbench-panel")).isVisible();
            assertThat(brokenPage.locator("#code-wb-file-path")).hasText(priceGuardRel);
            assertThat(brokenPage.locator("#code-wb-problems-count")).not().hasText("0");
            assertTrue(brokenPageErrors.isEmpty(), "Unexpected browser errors: " + brokenPageErrors);
        }
    }

    private static double requireDouble(Map<String, Object> map, String key) {
        Object value = map.get(key);
        assertNotNull(value, "Missing layout metric: " + key);
        return ((Number) value).doubleValue();
    }
}
