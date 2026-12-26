package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.server.SiteEngineServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DemoApplicationsEndToEndPlaywrightTest {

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
    void operationsPortalHostedAndStandalone(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("ops-hosted");
        Path standaloneDir = tempDir.resolve("ops-standalone");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("ops-hosted-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            exerciseOperationsPortal(context, http, baseUrl, "/datasheets/default/apps/operations-portal", false);
        }

        try (SiteEngineServer server = new SiteEngineServer(
                new SiteConfig("ops-sa-cell", "127.0.0.1", 0, standaloneDir, true, null).withStandaloneApp("operations-portal"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            exerciseOperationsPortal(context, http, baseUrl, "/", true);

            // Standalone isolation check: unrelated API blocked
            HttpResponse<String> blocked = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, blocked.statusCode(), blocked.body());
            assertTrue(blocked.body().contains("STANDALONE_APP_MODE"), blocked.body());
        }
    }

    private void exerciseOperationsPortal(BrowserContext context, HttpClient http, String baseUrl, String entryPath, boolean standalone) throws Exception {
        Page page = context.newPage();
        List<String> errors = new ArrayList<>();
        attachStrictListeners(page, errors);

        page.navigate(baseUrl + entryPath);
        assertThat(page.locator("#app-runner-shell")).isVisible();
        assertThat(page.locator("#app-runner-title")).hasText("Operations Portal");
        assertZeroWorkbenchControls(page);

        // Verify all 6 form nav buttons and 2 report nav buttons
        for (String formId : List.of(
                "order-entry-master-detail",
                "inventory-manager-cb",
                "stock-search-view-form",
                "work-notes-form",
                "quick-quote-calculator",
                "stock-update-console")) {
            assertThat(page.locator("#app-form-nav [data-app-form-id=\"" + formId + "\"]")).isVisible();
        }
        for (String reportId : List.of("inventory-executive-summary", "orders-fulfillment-trends")) {
            assertThat(page.locator("#app-form-nav [data-app-report-id=\"" + reportId + "\"]")).isVisible();
        }

        // 1. order-entry-master-detail
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 4");
        Locator regionBadge = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"location-detail-subform\"] .form-widget-badge");
        assertThat(regionBadge).hasText("EMEA");
        assertCustomBadgeColor(regionBadge, "rgb(56, 189, 248)");

        // Toggle record list pane and navigate Next -> Prev
        page.locator("#form-toggle-list-btn").click();
        assertThat(page.locator("#form-record-list-pane")).isVisible();
        page.locator("#form-runtime-toolbar-wrap button[title='Next record'], #form-runtime-toolbar-wrap button:has-text('▶')").first().click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 2 of 4");
        page.locator("#form-runtime-toolbar-wrap button[title='Previous record'], #form-runtime-toolbar-wrap button:has-text('◀')").first().click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 4");
        page.locator("#form-toggle-list-btn").click();

        // Order Line Items subform: computed Line Total, add row, live update, save, delete
        Locator orderItemsBox = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"orderitems-subform\"]");
        assertThat(orderItemsBox.locator("thead th:has-text('Line Total')")).isVisible();
        assertThat(orderItemsBox.locator("tbody tr")).hasCount(2);
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"5\"][data-col=\"0\"] .form-widget-computed")).hasText("2");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"5\"][data-col=\"1\"] .form-widget-computed")).hasText("70");

        orderItemsBox.locator(".form-subform-add-btn").click();
        assertThat(orderItemsBox.locator("tbody tr")).hasCount(3);
        Locator newLineRow = orderItemsBox.locator("tbody tr").nth(2);
        newLineRow.locator("select[data-subform-field=\"inventory_id\"]").selectOption("1");
        newLineRow.locator("input[data-subform-field=\"quantity\"]").fill("5");
        newLineRow.locator("input[data-subform-field=\"unit_price\"]").fill("10");
        assertThat(newLineRow.locator(".form-subform-computed")).hasText("$50.00");
        newLineRow.locator(".form-subform-save-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("OrderItems row saved.");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"5\"][data-col=\"0\"] .form-widget-computed")).hasText("3");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"5\"][data-col=\"1\"] .form-widget-computed")).hasText("75");

        page.onceDialog(Dialog::accept);
        orderItemsBox.locator("tbody tr").nth(2).locator(".form-subform-del-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("OrderItems row deleted.");
        assertThat(orderItemsBox.locator("tbody tr")).hasCount(2);

        // Matching Finance Invoices subform: Budget lookup select + Currency select + paid toggle + add/save/delete
        Locator invoicesBox = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"invoices-subform\"]");
        assertThat(invoicesBox.locator("tbody tr")).hasCount(1);
        Locator existingCurrencySel = invoicesBox.locator("tbody tr").first().locator("select[data-subform-field=\"currency\"]");
        assertThat(existingCurrencySel).isVisible();
        assertThat(existingCurrencySel).hasValue("USD");
        assertThat(invoicesBox.locator("tbody tr").first().locator("select[data-subform-field=\"budget_id\"]")).isVisible();

        invoicesBox.locator(".form-subform-add-btn").click();
        assertThat(invoicesBox.locator("tbody tr")).hasCount(2);
        Locator newInvRow = invoicesBox.locator("tbody tr").nth(1);
        newInvRow.locator("input[data-subform-field=\"invoice_number\"]").fill("INV-2026-999");
        newInvRow.locator("select[data-subform-field=\"budget_id\"]").selectOption("1");
        newInvRow.locator("input[data-subform-field=\"supplier_code\"]").fill("SUP-TEST");
        newInvRow.locator("input[data-subform-field=\"amount_usd\"]").fill("250");
        newInvRow.locator("select[data-subform-field=\"currency\"]").selectOption("EUR");
        newInvRow.locator("input[data-subform-field=\"paid\"]").check();
        newInvRow.locator(".form-subform-save-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Invoices row saved.");
        assertThat(invoicesBox.locator("tbody tr")).hasCount(2);
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"5\"][data-col=\"2\"] .form-widget-computed")).hasText("$4,900.00");

        page.onceDialog(Dialog::accept);
        invoicesBox.locator("tbody tr").nth(1).locator(".form-subform-del-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Invoices row deleted.");
        assertThat(invoicesBox.locator("tbody tr")).hasCount(1);

        // 2. inventory-manager-cb
        page.locator("#app-form-nav [data-app-form-id=\"inventory-manager-cb\"]").click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 4");
        Locator statusBadge = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"2\"] .form-widget-badge");
        assertThat(statusBadge).hasText("Active");
        assertCustomBadgeColor(statusBadge, "rgb(34, 197, 94)");
        Locator alertLabel = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"3\"][data-col=\"0\"] .form-widget-static-label");
        assertThat(alertLabel).not().isVisible();
        Locator restockBtn = page.locator("#form-runtime-card-wrap [data-widget-id=\"btnRestock\"] button");
        assertThat(restockBtn).hasText("Restock +10");

        // Apply 10% Discount then Reset
        Locator priceInput = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input");
        assertThat(priceInput).hasValue("45");
        page.locator("#form-runtime-card-wrap [data-widget-id=\"btnApplyDiscount\"] button").click();
        assertThat(priceInput).hasValue("40.5");
        assertThat(page.locator("#form-runtime-status")).containsText("Applied 10% discount");
        page.locator("#form-runtime-toolbar-wrap button:has-text('Reset')").click();
        assertThat(priceInput).hasValue("45");

        // Navigate to SKU-1002 (stock=48): low-stock alert colored + btnRestock patched
        page.locator("#form-runtime-toolbar-wrap button[title='Next record'], #form-runtime-toolbar-wrap button:has-text('▶')").first().click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 2 of 4");
        assertThat(alertLabel).isVisible();
        assertEquals("rgb(245, 158, 11)", alertLabel.evaluate("el => getComputedStyle(el).color"));
        assertEquals("600", alertLabel.evaluate("el => getComputedStyle(el).fontWeight"));
        assertThat(restockBtn).hasText("Restock Now!");
        assertEquals("rgb(217, 119, 6)", restockBtn.evaluate("el => el.style.borderColor"));

        // Click Restock Now! — must NOT trigger a confirm dialog, must stay on Record 2, revert patch, preserve message
        List<String> unexpectedDialogs = new ArrayList<>();
        java.util.function.Consumer<Dialog> failOnDialog = d -> {
            unexpectedDialogs.add(d.message());
            d.dismiss();
        };
        page.onDialog(failOnDialog);
        try {
            restockBtn.click();
            assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"1\"] input")).hasValue("58");
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 2 of 4");
            assertThat(page.locator("#form-runtime-status")).containsText("Restocked to 58");
            assertThat(alertLabel).not().isVisible();
            assertThat(restockBtn).hasText("Restock +10");
            assertEquals("", restockBtn.evaluate("el => el.style.borderColor"));
        } finally {
            page.offDialog(failOnDialog);
        }
        assertTrue(unexpectedDialogs.isEmpty(), "Unexpected confirm dialogs on Restock: " + unexpectedDialogs);

        // Fetch Live Quote endpoint (renders human-friendly Summary by default with JSON toggle)
        page.locator("#form-runtime-card-wrap button:has-text('Fetch Live Quote')").click();
        assertThat(page.locator("#form-action-result")).isVisible();
        assertThat(page.locator("#form-action-result")).containsText("Live Inventory Quote");
        assertThat(page.locator("#form-action-result-summary")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).not().isVisible();
        assertThat(page.locator("#form-action-result-summary")).containsText("SKU-1002");
        assertThat(page.locator("#form-action-result-summary")).containsText("$120.00");
        assertThat(page.locator("#form-action-result-summary")).containsText("In Stock");
        page.locator("#form-action-result-json-btn").click();
        assertThat(page.locator("#form-action-result-pre")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).containsText("\"sku\": \"SKU-1002\"");
        page.locator("#form-action-result-summary-btn").click();
        assertThat(page.locator("#form-action-result-summary")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).not().isVisible();

        // 3. stock-search-view-form
        page.locator("#app-form-nav [data-app-form-id=\"stock-search-view-form\"]").click();
        assertThat(page.locator("#form-view-params-bar")).isVisible();
        // SKU-1002 was restocked to 58, so all 3 items >= 20 still match
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 3");
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Delete')")).isDisabled();
        Locator viewSkuInput = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input");
        assertEquals(Boolean.TRUE, viewSkuInput.evaluate("el => el.readOnly"));

        page.locator("#form-view-params-bar [data-param-name=\"min_stock\"]").fill("100");
        page.locator("#form-view-params-apply-btn").click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");

        // + New Record makes SKU editable and inserts cleanly
        page.locator("#form-runtime-toolbar-wrap button:has-text('+ New Record')").click();
        assertEquals(Boolean.FALSE, viewSkuInput.evaluate("el => el.readOnly"));
        viewSkuInput.fill("SKU-9999");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("Test Sensor");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input").fill("Electronics");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"1\"] select").selectOption("Active");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] input").fill("99.5");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] input").fill("150");
        page.locator("#form-runtime-toolbar-wrap button:has-text('Insert Record')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 3 of 3");

        page.locator("#form-runtime-card-wrap button:has-text('Preview Sync (>= Current Stock)')").click();
        assertThat(page.locator("#form-action-result")).containsText("DRY RUN");

        page.onceDialog(Dialog::accept);
        page.locator("#form-runtime-card-wrap button:has-text('Sync Inventory (>= Current Stock)')").click();
        assertThat(page.locator("#form-action-result")).containsText("OK");

        // 4. work-notes-form
        page.locator("#app-form-nav [data-app-form-id=\"work-notes-form\"]").click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");
        Locator priorityBadge = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"1\"] .form-widget-badge");
        assertThat(priorityBadge).hasText("HIGH");
        assertCustomBadgeColor(priorityBadge, "rgb(239, 68, 68)");

        page.locator("#form-runtime-toolbar-wrap button:has-text('+ New Record')").click();
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input").fill("Inspect Depot A");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input").fill("dave");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] input[type='radio'][value='LOW']").check();
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] input[type='checkbox']").check();
        page.locator("#form-runtime-toolbar-wrap button:has-text('Insert Record')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 3 of 3");

        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input").fill("claire");
        page.locator("#form-runtime-toolbar-wrap button:has-text('Save Record')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
        page.onceDialog(Dialog::accept);
        page.locator("#form-runtime-toolbar-wrap button:has-text('Delete')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record deleted.");
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");

        // 5. quick-quote-calculator
        page.locator("#app-form-nav [data-app-form-id=\"quick-quote-calculator\"]").click();
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$450.00");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("$405.00");
        page.locator("#form-runtime-card-wrap button:has-text('Fetch Server Quote')").click();
        assertThat(page.locator("#form-action-result")).containsText("SKU-1001");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("100");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$1,000.00");
        page.locator("#form-runtime-card-wrap button:has-text('Reset')").click();
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$450.00");

        // 6. stock-update-console
        page.locator("#app-form-nav [data-app-form-id=\"stock-update-console\"]").click();
        Locator embeddedNotes = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"work-notes-form\"]");
        assertThat(embeddedNotes.locator("thead th:has-text('Priority')")).isVisible();
        assertEquals(0, embeddedNotes.locator("thead th:has-text('Priority Badge')").count());
        Locator prioritySel = embeddedNotes.locator("tbody tr").first().locator("select[data-subform-field=\"priority\"]");
        assertThat(prioritySel).isVisible();
        assertThat(prioritySel.locator("option")).hasCount(4); // blank + LOW + MEDIUM + HIGH

        page.locator("#form-runtime-card-wrap button:has-text('Preview Inventory Sync')").click();
        assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
        page.locator("#form-runtime-card-wrap button:has-text('Preview Low-Stock Alerts')").click();
        assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
        page.onceDialog(Dialog::accept);
        page.locator("#form-runtime-card-wrap button:has-text('Log Low-Stock Work Notes')").click();
        assertThat(page.locator("#form-action-result")).containsText("OK");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-widget-computed")).hasText("6");

        // 7. Reports & exports
        openAndVerifyReport(page, http, baseUrl, "inventory-executive-summary", "Inventory Executive Summary", List.of("pdf", "docx", "doc", "html", "json"));
        openAndVerifyReport(page, http, baseUrl, "orders-fulfillment-trends", "Orders & Fulfillment Trends", List.of("pdf", "docx", "doc", "html", "json"));
        // Filter test on inventory-executive-summary
        page.locator("#app-form-nav [data-app-report-id=\"inventory-executive-summary\"]").click();
        assertThat(page.locator("#app-report-viewer-body .rpt-doc")).isVisible();
        page.locator("#app-report-filter-input").fill("category = 'Hardware'");
        page.locator("#app-report-filter-apply-btn").click();
        assertThat(page.locator("#app-report-filter-clear-btn")).isVisible();
        assertThat(page.locator("#app-report-viewer-body .rpt-doc")).containsText("Hardware");
        page.locator("#app-report-filter-clear-btn").click();
        assertThat(page.locator("#app-report-filter-clear-btn")).not().isVisible();

        assertTrue(errors.isEmpty(), (standalone ? "Standalone" : "Hosted") + " Operations Portal errors: " + errors);
        page.close();
    }

    @Test
    void financeConsoleHostedAndStandalone(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("fin-hosted");
        Path standaloneDir = tempDir.resolve("fin-standalone");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("fin-hosted-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            exerciseFinanceConsole(context, http, "http://127.0.0.1:" + server.getActualPort(), "/datasheets/default/apps/finance-console", false);
        }

        try (SiteEngineServer server = new SiteEngineServer(
                new SiteConfig("fin-sa-cell", "127.0.0.1", 0, standaloneDir, true, null).withStandaloneApp("finance-console"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            exerciseFinanceConsole(context, http, "http://127.0.0.1:" + server.getActualPort(), "/", true);
        }
    }

    private void exerciseFinanceConsole(BrowserContext context, HttpClient http, String baseUrl, String entryPath, boolean standalone) throws Exception {
        Page page = context.newPage();
        List<String> errors = new ArrayList<>();
        attachStrictListeners(page, errors);

        page.navigate(baseUrl + entryPath);
        assertThat(page.locator("#app-runner-title")).hasText("Finance Console");
        assertZeroWorkbenchControls(page);

        // 1. cost-center-budgets
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input")).hasValue("CC-OPS");
        Locator budgetBox = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"budget-lines-subform\"]");
        assertThat(budgetBox.locator("thead th:has-text('Remaining (USD)')")).isVisible();
        assertThat(budgetBox.locator("tbody tr")).hasCount(2);
        assertThat(budgetBox.locator("tbody tr").first().locator(".form-subform-computed")).hasText("$26,600.00");

        // Live computed update when editing allocated_usd
        Locator allocInput = budgetBox.locator("tbody tr").first().locator("input[data-subform-field=\"allocated_usd\"]");
        allocInput.fill("50000");
        assertThat(budgetBox.locator("tbody tr").first().locator(".form-subform-computed")).hasText("$31,600.00");
        allocInput.fill("45000");
        assertThat(budgetBox.locator("tbody tr").first().locator(".form-subform-computed")).hasText("$26,600.00");

        // Add & delete budget line
        budgetBox.locator(".form-subform-add-btn").click();
        Locator newRow = budgetBox.locator("tbody tr").nth(2);
        newRow.locator("input[data-subform-field=\"fiscal_quarter\"]").fill("2026-Q4");
        newRow.locator("input[data-subform-field=\"allocated_usd\"]").fill("20000");
        newRow.locator("input[data-subform-field=\"spent_usd\"]").fill("5000");
        assertThat(newRow.locator(".form-subform-computed")).hasText("$15,000.00");
        newRow.locator(".form-subform-save-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Budgets row saved.");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"3\"][data-col=\"0\"] .form-widget-computed")).hasText("$115,000.00");

        page.onceDialog(Dialog::accept);
        budgetBox.locator("tbody tr").nth(2).locator(".form-subform-del-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Budgets row deleted.");
        assertThat(budgetBox.locator("tbody tr")).hasCount(2);

        // 2. order-predicate-review
        page.locator("#app-form-nav [data-app-form-id=\"order-predicate-review\"]").click();
        Locator statusBadge = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-widget-badge");
        assertThat(statusBadge).hasText("OPEN");
        assertCustomBadgeColor(statusBadge, "rgb(245, 158, 11)");

        // Parent toolbar write actions must be disabled (only readOnly/badge/unbound widgets exist)
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('+ New Record')")).isDisabled();
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Duplicate')")).isDisabled();
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Delete')")).isDisabled();
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Save Record')")).isDisabled();

        // Changing unbound min_qty filter must NOT mark form dirty or prompt on Next
        assertThat(page.locator("#form-runtime-card-wrap .form-subform-table tbody tr")).hasCount(2);
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"2\"] input").fill("25");
        assertThat(page.locator("#form-runtime-card-wrap .form-subform-table tbody tr")).hasCount(1);
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("50");
        assertThat(page.locator("#form-dirty-pill")).not().isVisible();

        List<String> unexpectedDialogs = new ArrayList<>();
        java.util.function.Consumer<Dialog> failOnDialog = d -> {
            unexpectedDialogs.add(d.message());
            d.dismiss();
        };
        page.onDialog(failOnDialog);
        try {
            page.locator("#form-runtime-toolbar-wrap button[title='Next record'], #form-runtime-toolbar-wrap button:has-text('▶')").first().click();
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 2 of 4");
        } finally {
            page.offDialog(failOnDialog);
        }
        assertTrue(unexpectedDialogs.isEmpty(), "Unexpected dirty prompt navigating away from order-predicate-review: " + unexpectedDialogs);

        // 3. Reports & exports
        openAndVerifyReport(page, http, baseUrl, "finance-budget-analysis", "Finance Budget & Variance Analysis", List.of("pdf", "docx", "html", "json"));
        openAndVerifyReport(page, http, baseUrl, "fx-currency-exposure", "Treasury FX & Dual-Currency Pricing", List.of("pdf", "docx", "html", "json"));

        assertTrue(errors.isEmpty(), (standalone ? "Standalone" : "Hosted") + " Finance Console errors: " + errors);
        page.close();
    }

    @Test
    void warehouseKioskReadOnlyHostedAndStandalone(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("wk-hosted");
        Path standaloneDir = tempDir.resolve("wk-standalone");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("wk-hosted-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            exerciseWarehouseKiosk(context, http, "http://127.0.0.1:" + server.getActualPort(), "/datasheets/default/apps/warehouse-kiosk", false);
        }

        try (SiteEngineServer server = new SiteEngineServer(
                new SiteConfig("wk-sa-cell", "127.0.0.1", 0, standaloneDir, true, null).withStandaloneApp("warehouse-kiosk"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            exerciseWarehouseKiosk(context, http, baseUrl, "/", true);

            // Backend read-only enforcement checks
            HttpResponse<String> curEvt = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/inventory-manager-cb/events", Map.of(
                    "eventType", "RECORD_CURRENT",
                    "formId", "inventory-manager-cb",
                    "primaryKey", "2",
                    "values", Map.of("id", 2, "stock", 48)));
            assertEquals(200, curEvt.statusCode(), curEvt.body());

            HttpResponse<String> restockEvt = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/inventory-manager-cb/events", Map.of(
                    "eventType", "WIDGET_CLICK",
                    "formId", "inventory-manager-cb",
                    "widgetId", "btnRestock",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "primaryKey", "2",
                    "values", Map.of("id", 2, "stock", 48)));
            assertEquals(403, restockEvt.statusCode(), restockEvt.body());
            assertTrue(restockEvt.body().contains("STANDALONE_APP_MODE"), restockEvt.body());

            // Confirm stock in DB remained 48
            JsonNode invRows = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?limit=20").path("rows");
            int sku1002Stock = -1;
            for (JsonNode row : invRows) {
                if ("SKU-1002".equals(row.path("sku").asText())) {
                    sku1002Stock = row.path("stock").asInt();
                }
            }
            assertEquals(48, sku1002Stock, "Read-only standalone event must not mutate Inventory.stock");

            HttpResponse<String> execRes = postJson(http, baseUrl + "/datasheets/default/api/v1/updates/sync-inventory-from-search/execute",
                    Map.of("params", Map.of("min_stock", 20)));
            assertEquals(403, execRes.statusCode(), execRes.body());
            assertTrue(execRes.body().contains("STANDALONE_APP_MODE"), execRes.body());

            HttpResponse<String> previewRes = postJson(http, baseUrl + "/datasheets/default/api/v1/updates/sync-inventory-from-search/preview",
                    Map.of("params", Map.of("min_stock", 20)));
            assertEquals(200, previewRes.statusCode(), previewRes.body());
        }
    }

    private void exerciseWarehouseKiosk(BrowserContext context, HttpClient http, String baseUrl, String entryPath, boolean standalone) throws Exception {
        Page page = context.newPage();
        List<String> errors = new ArrayList<>();
        attachStrictListeners(page, errors);

        page.navigate(baseUrl + entryPath);
        assertThat(page.locator("#app-runner-title")).hasText("Warehouse Stock Kiosk");
        assertThat(page.locator("#app-readonly-badge")).isVisible();
        assertZeroWorkbenchControls(page);
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Save Record')")).hasCount(0);
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('+ New Record')")).hasCount(0);
        assertThat(page.locator("#form-runtime-toolbar-wrap button:has-text('Delete')")).hasCount(0);

        // 1. stock-search-view-form
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 3");
        page.locator("#form-view-params-bar [data-param-name=\"min_stock\"]").fill("100");
        page.locator("#form-view-params-apply-btn").click();
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");
        Locator previewBtn = page.locator("#form-runtime-card-wrap button:has-text('Preview Sync (>= Current Stock)')");
        Locator syncBtn = page.locator("#form-runtime-card-wrap button:has-text('Sync Inventory (>= Current Stock)')");
        assertThat(previewBtn).isEnabled();
        assertThat(syncBtn).isDisabled();
        previewBtn.click();
        assertThat(page.locator("#form-action-result")).containsText("DRY RUN");

        // 2. inventory-manager-cb
        page.locator("#app-form-nav [data-app-form-id=\"inventory-manager-cb\"]").click();
        assertThat(page.locator("#form-runtime-card-wrap [data-widget-id=\"btnApplyDiscount\"] button")).isDisabled();
        assertThat(page.locator("#form-runtime-card-wrap [data-widget-id=\"btnRestock\"] button")).isDisabled();
        Locator fetchQuoteBtn = page.locator("#form-runtime-card-wrap button:has-text('Fetch Live Quote')");
        assertThat(fetchQuoteBtn).isEnabled();
        fetchQuoteBtn.click();
        assertThat(page.locator("#form-action-result")).containsText("SKU-1001");

        // Navigate to SKU-1002 -> read-only RECORD_CURRENT patch still renders label/border, button remains disabled!
        page.locator("#form-runtime-toolbar-wrap button[title='Next record'], #form-runtime-toolbar-wrap button:has-text('▶')").first().click();
        Locator restockBtn = page.locator("#form-runtime-card-wrap [data-widget-id=\"btnRestock\"] button");
        assertThat(restockBtn).hasText("Restock Now!");
        assertThat(restockBtn).isDisabled();
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"3\"][data-col=\"0\"] .form-widget-static-label")).isVisible();

        // 3. location-detail-subform
        page.locator("#app-form-nav [data-app-form-id=\"location-detail-subform\"]").click();
        Locator locBadge = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] .form-widget-badge");
        assertThat(locBadge).hasText("EMEA");
        assertCustomBadgeColor(locBadge, "rgb(56, 189, 248)");
        page.locator("#form-runtime-toolbar-wrap button[title='Next record'], #form-runtime-toolbar-wrap button:has-text('▶')").first().click();
        assertThat(locBadge).hasText("AMER");
        assertCustomBadgeColor(locBadge, "rgb(168, 85, 247)");

        // 4. Reports + parameters modal on pricing-distribution-stats
        openAndVerifyReport(page, http, baseUrl, "warehouse-stock-heatmap", "Warehouse Stock & Reorder Heatmap", List.of("pdf", "html", "json"));
        openAndVerifyReport(page, http, baseUrl, "pricing-distribution-stats", "Pricing Statistical Digest (Parametric)", List.of("pdf", "html", "json"));
        assertThat(page.locator("#app-report-params-btn")).isVisible();
        String initialMeta = page.locator("#app-report-viewer-meta").textContent();
        page.locator("#app-report-params-btn").click();
        assertThat(page.locator("#view-params-modal")).isVisible();
        page.locator("#view-params-fields [data-param-name=\"min_stock\"]").fill("100");
        page.locator("#view-params-submit").click();
        assertThat(page.locator("#view-params-modal")).not().isVisible();
        assertThat(page.locator("#app-report-viewer-meta")).containsText("2 rows");
        assertFalse(initialMeta != null && initialMeta.startsWith("2 rows"), "Expected initial min_stock=10 to return >2 rows, got: " + initialMeta);

        assertTrue(errors.isEmpty(), (standalone ? "Standalone" : "Hosted") + " Warehouse Kiosk errors: " + errors);
        page.close();
    }

    @Test
    void quoteCalculatorHostedAndStandalone(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("qq-hosted");
        Path standaloneDir = tempDir.resolve("qq-standalone");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("qq-hosted-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960))) {
            server.start();
            exerciseQuoteCalculator(context, "http://127.0.0.1:" + server.getActualPort(), "/datasheets/default/apps/quote-calculator", false);
        }

        try (SiteEngineServer server = new SiteEngineServer(
                new SiteConfig("qq-sa-cell", "127.0.0.1", 0, standaloneDir, true, null).withStandaloneApp("quote-calculator"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960))) {
            server.start();
            exerciseQuoteCalculator(context, "http://127.0.0.1:" + server.getActualPort(), "/", true);
        }
    }

    private void exerciseQuoteCalculator(BrowserContext context, String baseUrl, String entryPath, boolean standalone) {
        Page page = context.newPage();
        List<String> errors = new ArrayList<>();
        attachStrictListeners(page, errors);

        page.navigate(baseUrl + entryPath);
        assertThat(page.locator("#app-runner-title")).hasText("Quick Quote Tool");
        assertThat(page.locator("#app-form-nav")).not().isVisible();
        assertZeroWorkbenchControls(page);

        Locator skuCell = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"0\"]");
        assertThat(skuCell.locator("input")).hasValue("SKU-1001");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$450.00");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("$405.00");

        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("80");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$800.00");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("$720.00");

        page.locator("#form-runtime-card-wrap button:has-text('Fetch Server Quote')").click();
        assertThat(page.locator("#form-action-result")).isVisible();
        assertThat(page.locator("#form-action-result")).containsText("Server Quote");
        assertThat(page.locator("#form-action-result-summary")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).not().isVisible();
        assertThat(page.locator("#form-action-result-summary")).containsText("SKU-1001");
        assertThat(page.locator("#form-action-result-summary")).containsText("$405.00");
        assertThat(page.locator("#form-action-result-summary")).containsText("10%");
        assertThat(page.locator("#form-action-result-summary")).containsText("In Stock");
        page.locator("#form-action-result-json-btn").click();
        assertThat(page.locator("#form-action-result-pre")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).containsText("\"sku\": \"SKU-1001\"");
        page.locator("#form-action-result-summary-btn").click();
        assertThat(page.locator("#form-action-result-summary")).isVisible();
        assertThat(page.locator("#form-action-result-pre")).not().isVisible();

        page.locator("#form-runtime-card-wrap button:has-text('Reset')").click();
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$450.00");
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("$405.00");

        assertTrue(errors.isEmpty(), (standalone ? "Standalone" : "Hosted") + " Quick Quote Tool errors: " + errors);
        page.close();
    }

    @Test
    void workNotesDeskHostedAndStandalone(@TempDir Path tempDir) throws Exception {
        Path hostedDir = tempDir.resolve("wn-hosted");
        Path standaloneDir = tempDir.resolve("wn-standalone");

        try (SiteEngineServer server = new SiteEngineServer(new SiteConfig("wn-hosted-cell", "127.0.0.1", 0, hostedDir, true, null));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960))) {
            server.start();
            exerciseWorkNotesDesk(context, "http://127.0.0.1:" + server.getActualPort(), "/datasheets/default/apps/work-notes-desk", false);
        }

        try (SiteEngineServer server = new SiteEngineServer(
                new SiteConfig("wn-sa-cell", "127.0.0.1", 0, standaloneDir, true, null).withStandaloneApp("work-notes-desk"));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960))) {
            server.start();
            exerciseWorkNotesDesk(context, "http://127.0.0.1:" + server.getActualPort(), "/", true);
        }
    }

    private void exerciseWorkNotesDesk(BrowserContext context, String baseUrl, String entryPath, boolean standalone) {
        Page page = context.newPage();
        List<String> errors = new ArrayList<>();
        attachStrictListeners(page, errors);

        page.navigate(baseUrl + entryPath);
        assertThat(page.locator("#app-runner-title")).hasText("Work Notes Desk");
        assertZeroWorkbenchControls(page);

        // 1. work-notes-form CRUD
        Locator prioBadge = page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"1\"] .form-widget-badge");
        assertThat(prioBadge).hasText("HIGH");
        assertCustomBadgeColor(prioBadge, "rgb(239, 68, 68)");

        page.locator("#form-runtime-toolbar-wrap button:has-text('+ New Record')").click();
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input").fill("Check Invoices");
        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input").fill("alice");
        page.locator("#form-runtime-toolbar-wrap button:has-text('Insert Record')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 3 of 3");

        page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input").fill("bob");
        page.locator("#form-runtime-toolbar-wrap button:has-text('Save Record')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");

        page.onceDialog(Dialog::accept);
        page.locator("#form-runtime-toolbar-wrap button:has-text('Delete')").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Record deleted.");
        assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");

        // 2. order-entry-master-detail lookups & invoice add/delete in standalone mode
        page.locator("#app-form-nav [data-app-form-id=\"order-entry-master-detail\"]").click();
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"1\"] select option")).hasCount(4); // blank + 3 Locations
        assertThat(page.locator("#form-runtime-card-wrap .form-grid-cell[data-row=\"1\"][data-col=\"2\"] select option")).hasCount(4); // blank + 3 Suppliers

        Locator invoicesBox = page.locator("#form-runtime-card-wrap .form-subform-box[data-subform-id=\"invoices-subform\"]");
        assertThat(invoicesBox.locator("tbody tr")).hasCount(1);
        invoicesBox.locator(".form-subform-add-btn").click();
        Locator newInvRow = invoicesBox.locator("tbody tr").nth(1);
        newInvRow.locator("input[data-subform-field=\"invoice_number\"]").fill("INV-WN-001");
        newInvRow.locator("select[data-subform-field=\"budget_id\"]").selectOption("1");
        newInvRow.locator("input[data-subform-field=\"supplier_code\"]").fill("SUP-WN");
        newInvRow.locator("input[data-subform-field=\"amount_usd\"]").fill("100");
        newInvRow.locator("select[data-subform-field=\"currency\"]").selectOption("GBP");
        newInvRow.locator(".form-subform-save-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Invoices row saved.");

        page.onceDialog(Dialog::accept);
        invoicesBox.locator("tbody tr").nth(1).locator(".form-subform-del-row").click();
        assertThat(page.locator("#form-runtime-status")).containsText("Invoices row deleted.");

        assertTrue(errors.isEmpty(), (standalone ? "Standalone" : "Hosted") + " Work Notes Desk errors: " + errors);
        page.close();
    }

    private void openAndVerifyReport(Page page, HttpClient http, String baseUrl, String reportId, String expectedTitle, List<String> formats) throws Exception {
        page.locator("#app-form-nav [data-app-report-id=\"" + reportId + "\"]").click();
        assertThat(page.locator("#app-report-viewer-view")).isVisible();
        assertThat(page.locator("#app-report-viewer-body .rpt-doc")).containsText(expectedTitle);
        assertEquals(0, page.locator("#app-report-viewer-body .inline-status.error").count(), "Report error UI shown for " + reportId);

        // Wait briefly for chart containers (if any) to mount Plotly or fallback image
        Locator chartHosts = page.locator("#app-report-viewer-body .rpt-chart-host");
        int chartCount = chartHosts.count();
        for (int i = 0; i < chartCount; i++) {
            Locator host = chartHosts.nth(i);
            host.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE));
            page.waitForFunction(
                    "el => el.classList.contains('js-plotly-plot') || Boolean(el.querySelector('.js-plotly-plot, svg.main-svg, canvas, img.rpt-chart-fallback-img'))",
                    host.elementHandle());
        }

        for (String fmt : formats) {
            HttpResponse<byte[]> res = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/" + reportId + "/render?format=" + fmt + "&download=true"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, res.statusCode(), "Report export failed for " + reportId + " format=" + fmt + " body=" + new String(res.body()));
            assertTrue(res.body().length > 0, "Empty export body for " + reportId + " format=" + fmt);
        }
    }

    private static void assertCustomBadgeColor(Locator badge, String expectedRgb) {
        assertEquals(expectedRgb, badge.evaluate("el => getComputedStyle(el).color"));
        String cls = badge.getAttribute("class");
        assertTrue(cls != null && cls.contains("is-custom-color") && !cls.contains("is-#"),
                "Unexpected badge class: " + cls);
    }

    private static void assertZeroWorkbenchControls(Page page) {
        assertThat(page.locator("#sidebar")).hasCount(0);
        assertThat(page.locator("#edit-form-btn")).hasCount(0);
        assertThat(page.locator("#form-editor-panel")).hasCount(0);
        assertThat(page.locator("#edit-report-btn")).hasCount(0);
        assertThat(page.locator("#report-editor-panel")).hasCount(0);
    }

    private static void attachStrictListeners(Page page, List<String> errors) {
        page.onPageError(err -> errors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                errors.add("console.error: " + msg.text());
            }
        });
        page.onResponse(res -> {
            if (res.status() >= 400) {
                errors.add("HTTP " + res.status() + " " + res.request().method() + " " + res.url());
            }
        });
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "GET " + url + " failed (" + res.statusCode() + "): " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
