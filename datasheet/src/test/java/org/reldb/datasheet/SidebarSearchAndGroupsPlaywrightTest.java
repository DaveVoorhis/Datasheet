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
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.server.SiteEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SidebarSearchAndGroupsPlaywrightTest {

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
        SiteConfig config = new SiteConfig("sidebar-groups-ui-cell", "127.0.0.1", 0, tempDir, true, null);
        server = new SiteEngineServer(config);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();

        seedGroupedFixtures(baseUrl);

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
        try {
            assertThat(page.locator("#sidebar-search-input")).isVisible();
            assertThat(page.locator("#code-status-pill")).hasText("OK");
        } catch (AssertionError err) {
            throw new AssertionError(err.getMessage() + " | pageErrors=" + pageErrors, err);
        }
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

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void seedGroupedFixtures(String base) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/views", Map.of(
                "id", "sales-overview-view",
                "kind", "SQL_QUERY",
                "sourceDatasourceId", "inventory",
                "sql", "SELECT * FROM Inventory",
                "group", "Sales/Invoicing"
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/forms", Map.of(
                "id", "invoice-entry-form",
                "title", "Invoice Entry",
                "group", "Sales/Invoicing",
                "datasourceId", "inventory",
                "tableName", "Inventory"
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                "kind", "FORM",
                "language", "java",
                "pluginName", "InvoiceEntryFormPlugin",
                "target", Map.of("formId", "invoice-entry-form"),
                "withTest", true,
                "bind", true
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/reports", Map.of(
                "id", "ops-summary-report",
                "title", "Ops Summary",
                "group", "Operations",
                "datasourceId", "inventory",
                "tableName", "Inventory"
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/code/scaffold", Map.of(
                "kind", "REPORT",
                "language", "java",
                "pluginName", "OpsSummaryReportPlugin",
                "target", Map.of("reportId", "ops-summary-report"),
                "withTest", true,
                "bind", true
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/applications", Map.of(
                "id", "ops-portal-app",
                "name", "Ops Portal",
                "group", "Operations/Portals",
                "homeFormId", "invoice-entry-form"
        )).statusCode());

        assertEquals(201, postJson(http, base + "/datasheets/default/api/v1/updates", Map.of(
                "id", "ops-sync-update",
                "operation", "MERGE",
                "sourceDatasourceId", "views",
                "sourceTableName", "sales-overview-view",
                "targetDatasourceId", "inventory",
                "targetTableName", "Inventory",
                "group", "Operations/Pipelines"
        )).statusCode());

        assertEquals(200, postJson(http, base + "/datasheets/default/api/v1/code/build", Map.of("language", "java")).statusCode());
    }

    @Test
    void rendersNestedGroupsFiltersSidebarRestoresCollapseStateAndRepackagesViaUi() {
        // 1. Nested collapsible groups & count badges in views, forms, reports, and code-nav
        assertThat(page.locator("#derived-nav .tree-group[data-group-key=\"views-grp:Sales\"]")).isVisible();
        assertThat(page.locator("#derived-nav .tree-group[data-group-key=\"views-grp:Sales/Invoicing\"]")).isVisible();
        assertThat(page.locator("#derived-nav .tree-group[data-group-key=\"views-grp:Sales/Invoicing\"] > .nav-group-header .nav-group-count")).hasText("1");

        assertThat(page.locator("#forms-nav .tree-group[data-group-key=\"forms-grp:Sales\"]")).isVisible();
        assertThat(page.locator("#forms-nav .tree-group[data-group-key=\"forms-grp:Sales/Invoicing\"]")).isVisible();
        assertThat(page.locator("#forms-nav .tree-group[data-group-key=\"forms-grp:Sales/Invoicing\"] > .nav-group-header .nav-group-count")).hasText("1");

        assertThat(page.locator("#reports-nav .tree-group[data-group-key=\"reports-grp:Operations\"]")).isVisible();
        assertThat(page.locator("#reports-nav .tree-group[data-group-key=\"reports-grp:Operations\"] > .nav-group-header .nav-group-count")).hasText("1");

        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Operations\"]")).isVisible();
        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Operations/Portals\"]")).isVisible();
        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Operations/Portals\"] > .nav-group-header .nav-group-count")).hasText("1");
        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Operations/Portals\"]")).containsText("Ops Portal");

        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Operations\"]")).isVisible();
        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Operations/Pipelines\"]")).isVisible();
        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Operations/Pipelines\"] > .nav-group-header .nav-group-count")).hasText("1");
        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Operations/Pipelines\"]")).containsText("ops-sync-update");

        assertThat(page.locator("#code-nav .tree-group[data-group-key=\"code-grp:form:Sales/Invoicing\"]")).containsText("InvoiceEntryFormPlugin");
        assertThat(page.locator("#code-nav .tree-group[data-group-key=\"code-grp:report:Operations\"]")).containsText("OpsSummaryReportPlugin");

        // 2. Collapse Forms section and Views > Sales group before searching
        Locator formsSection = page.locator(".nav-section[data-section-key=\"forms\"]");
        formsSection.locator(":scope > .nav-section-header .nav-section-toggle").click();
        assertThat(formsSection).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));

        Locator viewsSalesGrp = page.locator("#derived-nav .tree-group[data-group-key=\"views-grp:Sales\"]");
        viewsSalesGrp.locator(":scope > .nav-group-header > .nav-group-toggle").click();
        assertThat(viewsSalesGrp).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));

        // 3. Search for Invoice Entry -> auto-expands collapsed ancestors, hides non-matching sections, shows match count (includes form, code-behind plugin, and virtual form:* tables across entire sidebar)
        Locator searchInput = page.locator("#sidebar-search-input");
        searchInput.fill("Invoice Entry");
        assertThat(page.locator("#sidebar-search-status")).hasText(java.util.regex.Pattern.compile("^\\d+ matches$"));
        Locator formItem = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:invoice-entry-form\"]");
        assertThat(formItem).isVisible();
        assertThat(formsSection).hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-force-open\\b.*"));
        assertThat(page.locator("#forms-nav .tree-group[data-group-key=\"forms-grp:Sales/Invoicing\"]"))
                .hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-force-open\\b.*"));
        assertThat(page.locator("#code-nav .tree-group[data-group-key=\"code-grp:form:Sales/Invoicing\"]"))
                .hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-force-open\\b.*"));
        assertThat(page.locator(".nav-section[data-section-key=\"reports\"]"))
                .hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-hidden\\b.*"));

        // 4. Clear button restores previous collapse state cleanly
        page.locator("#sidebar-search-clear").click();
        assertThat(page.locator("#sidebar-search-status")).isHidden();
        assertThat(formsSection).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));
        assertThat(viewsSalesGrp).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));
        assertEquals(0, page.locator(".sidebar-search-force-open").count());
        assertEquals(0, page.locator(".sidebar-search-hidden").count());

        // 5. Search again with a view ID under the collapsed Views > Sales group (also matches the Update reading from it) and clear via Escape
        searchInput.fill("sales-overview-view");
        assertThat(page.locator("#sidebar-search-status")).hasText("2 matches");
        assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:sales-overview-view\"]")).isVisible();
        assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ops-sync-update\"]")).isVisible();
        searchInput.press("Escape");
        assertThat(page.locator("#sidebar-search-status")).isHidden();
        assertThat(formsSection).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));
        assertThat(viewsSalesGrp).hasClass(java.util.regex.Pattern.compile(".*\\bis-collapsed\\b.*"));

        // 5b. Search finds grouped Application
        searchInput.fill("ops-portal-app");
        assertThat(page.locator("#apps-nav .nav-item[data-nav-key=\"app:ops-portal-app\"]")).isVisible();
        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Operations/Portals\"]"))
                .hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-force-open\\b.*"));
        searchInput.press("Escape");
        assertThat(page.locator("#sidebar-search-status")).isHidden();

        // 5c. Change Application group via Application Editor UI -> moves to new group folder in #apps-nav
        page.locator("#apps-nav .nav-item[data-nav-key=\"app:ops-portal-app\"]").click();
        assertThat(page.locator("#app-detail-badges")).containsText("Operations/Portals");
        page.locator("#edit-app-btn").click();
        assertThat(page.locator("#app-editor-group")).isVisible();
        page.locator("#app-editor-group").fill("Executive/Suites");
        page.locator("#app-editor-submit-btn").click();
        assertThat(page.locator("#apps-nav .tree-group[data-group-key=\"apps-grp:Executive/Suites\"]"))
                .containsText("Ops Portal");
        assertThat(page.locator("#app-detail-badges")).containsText("Executive/Suites");

        // 5d. Search finds grouped Update and editing its group moves it in #updates-nav and updates #update-detail-badges
        searchInput.fill("ops-sync-update");
        assertThat(page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ops-sync-update\"]")).isVisible();
        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Operations/Pipelines\"]"))
                .hasClass(java.util.regex.Pattern.compile(".*\\bsidebar-search-force-open\\b.*"));
        searchInput.press("Escape");
        assertThat(page.locator("#sidebar-search-status")).isHidden();

        page.locator("#updates-nav .nav-item[data-nav-key=\"updates:ops-sync-update\"]").click();
        assertThat(page.locator("#update-detail-badges")).containsText("Operations/Pipelines");
        page.locator("#edit-update-btn").click();
        assertThat(page.locator("#update-group")).isVisible();
        page.locator("#update-group").fill("Data/ETL");
        page.locator("#update-submit").click();
        assertThat(page.locator("#updates-nav .tree-group[data-group-key=\"updates-grp:Data/ETL\"]"))
                .containsText("ops-sync-update");
        assertThat(page.locator("#update-detail-badges")).containsText("Data/ETL");

        // 6. Change Form group via Form Designer UI -> moves in sidebar AND repackages code-behind in #code-nav and Code Workbench
        formsSection.locator(":scope > .nav-section-header .nav-section-toggle").click();
        formItem.click();
        page.locator("#edit-form-btn").click();
        assertThat(page.locator("#form-editor-panel")).isVisible();
        page.locator("#form-editor-settings-btn").click();
        assertThat(page.locator("#form-editor-settings-drawer")).isVisible();
        assertThat(page.locator("#form-editor-group")).isVisible();
        page.locator("#form-editor-group").fill("Finance/Billing");
        page.locator("#form-editor-submit-btn").click();

        assertThat(page.locator("#forms-nav .tree-group[data-group-key=\"forms-grp:Finance/Billing\"]"))
                .containsText("Invoice Entry");
        Locator movedCodeBtn = page.locator("#code-nav .tree-group[data-group-key=\"code-grp:form:Finance/Billing\"] .nav-item");
        assertThat(movedCodeBtn).containsText("InvoiceEntryFormPlugin");
        assertThat(movedCodeBtn).hasAttribute(
                "data-code-path",
                "java/src/main/java/org/reldb/datasheet/workspace/forms/finance/billing/InvoiceEntryFormPlugin.java");

        // 7. Verify Code Workbench Components tab displays grouped Form & Report plugins
        page.locator("#open-code-workbench-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        page.locator("#code-wb-tab-components").click();
        assertThat(page.locator("#code-wb-list")).containsText("Form Plugins");
        assertThat(page.locator("#code-wb-list")).containsText("Report Plugins");
        assertThat(page.locator("#code-wb-list")).containsText("Finance/Billing");
        assertThat(page.locator("#code-wb-list")).containsText("InvoiceEntryFormPlugin");
        assertThat(page.locator("#code-wb-list")).containsText("Operations");
        assertThat(page.locator("#code-wb-list")).containsText("OpsSummaryReportPlugin");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser/server errors: " + pageErrors);
    }
}
