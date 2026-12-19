package org.reldb.datasheet.cell.engine;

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
import org.reldb.datasheet.cell.engine.config.CellConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeWorkbenchPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;
    private static String previousDisableIdeProp;

    @TempDir
    Path tempDir;

    private CellEngineServer server;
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
        CellConfig config = new CellConfig("code-ui-test-cell", "127.0.0.1", 0, tempDir, true, null);
        server = new CellEngineServer(config);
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
        // 1. Sidebar Code section & seeded components (no built-in sample plugins leaked)
        assertThat(page.locator("#code-status-pill")).hasText("OK");
        assertThat(page.locator("#code-nav")).containsText("InventoryFormCodeBehindPlugin");
        assertThat(page.locator("#code-nav")).containsText("PromoDiscountGuard");
        assertThat(page.locator("#code-nav")).containsText("SkuBadgeRule");
        Locator sidebarCodeBtns = page.locator("#code-nav .nav-item");
        int sidebarCount = sidebarCodeBtns.count();
        assertEquals(3, sidebarCount, "Expected only live workspace components in Sidebar -> Code");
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
        Locator wbCompBtns = page.locator("#code-wb-list .code-wb-item");
        int wbCompCount = wbCompBtns.count();
        assertEquals(3, wbCompCount, "Expected only live workspace components in Code Workbench -> Components");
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
        page.keyboard().insertText("package org.reldb.datasheet.workspace.forms;\npublic class InventoryFormCodeBehindPlugin { BROKEN SYNTAX\n");
        page.locator("#code-wb-save-btn").click();

        assertThat(page.locator("#code-status-pill")).containsText("error");
        assertThat(page.locator("#code-wb-problems-count")).not().hasText("0");
        assertThat(page.locator("#code-wb-problems-list .code-wb-problem-row").first()).isVisible();

        // Restore valid code via API snapshot text read from original? Just use Undo (ControlOrMeta+z) or write valid Java class
        String validRestore = """
                package org.reldb.datasheet.workspace.forms;

                import org.reldb.datasheet.cell.sdk.CellContext;
                import org.reldb.datasheet.cell.sdk.FormCodeBehindPlugin;
                import org.reldb.datasheet.cell.sdk.FormEventRequest;
                import org.reldb.datasheet.cell.sdk.FormEventResponse;

                public class InventoryFormCodeBehindPlugin implements FormCodeBehindPlugin {
                    @Override
                    public String getName() {
                        return "InventoryFormCodeBehindPlugin";
                    }

                    @Override
                    public void onAttach(CellContext context) {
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

        // 3. Git/JSON Code Modal (OpenAPI spec read-only JSON): CodeMirror 6 + shared toolbar + Find
        page.locator("#endpoints-nav .nav-item").first().click();
        assertThat(page.locator("#openapi-btn")).isVisible();
        page.locator("#openapi-btn").click();
        assertThat(page.locator("#code-modal")).isVisible();
        Locator modalToolbar = page.locator("#modal-code-editor-toolbar");
        assertThat(modalToolbar).isVisible();
        assertThat(page.locator("#modal-code-editor-host .cm-editor")).isVisible();
        assertThat(modalToolbar.locator("[data-cm-action=\"replace\"]")).isDisabled();
        modalToolbar.locator("[data-cm-action=\"find\"]").click();
        assertThat(page.locator("#modal-code-editor-host .cm-panel.cm-search")).isVisible();
        page.locator("#modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }
}
