package org.reldb.datasheet.cell.engine;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.BoundingBox;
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
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebUiPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;

    @TempDir
    Path tempDir;

    private CellEngineServer server;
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
        if (browser != null) {
            browser.close();
        }
        if (playwright != null) {
            playwright.close();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        CellConfig config = new CellConfig("ui-test-cell", "127.0.0.1", 0, tempDir, true, null);
        server = new CellEngineServer(config);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();

        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        page = context.newPage();
        pageErrors = new ArrayList<>();
        page.onPageError(err -> pageErrors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type()) && !msg.text().contains("422")) {
                pageErrors.add("console.error: " + msg.text());
            }
        });

        page.navigate(baseUrl + "/");
        assertThat(page.locator("#grid-title")).hasText("demo-sqlite / Inventory");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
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

    private List<String> visibleCellValues(String colName) {
        return page.locator("#grid-body tr:not(.new-row):not(.grid-empty-row) [data-col-name=\"" + colName + "\"]")
                .all()
                .stream()
                .map(Locator::inputValue)
                .toList();
    }

    @Test
    void loadsDemoGridWithSpreadsheetBarAndNoPageErrors() {
        assertThat(page.locator("#cell-badge")).containsText("ui-test-cell");
        assertThat(page.locator("#grid-bar")).isVisible();
        assertThat(page.locator("#grid-stats")).hasText("4 rows");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col")).hasCount(7);
        assertThat(page.locator("#grid-head tr.filter-row")).isVisible();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sortsColumnsNumericallyAndSupportsMultiColumnShiftSort() {
        Locator priceHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("price"));

        // 1st click: ASC (numeric: 45, 80, 120, 250)
        priceHeader.click();
        assertThat(priceHeader).hasClass(Pattern.compile(".*is-sorted.*"));
        assertEquals(List.of("45", "80", "120", "250"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: price ▲");

        // 2nd click: DESC (250, 120, 80, 45)
        priceHeader.click();
        assertEquals(List.of("250", "120", "80", "45"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: price ▼");

        // 3rd click: unsorted (original DB order: 45, 120, 250, 80)
        priceHeader.click();
        assertEquals(List.of("45", "120", "250", "80"), visibleCellValues("price"));

        // Multi-sort: category ASC, then Shift+Click price ASC
        Locator categoryHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("category"));
        categoryHeader.click();
        priceHeader.click(new Locator.ClickOptions().setModifiers(
                List.of(com.microsoft.playwright.options.KeyboardModifier.SHIFT)));

        assertEquals(List.of("Chassis", "Electronics", "Electronics", "Hardware"), visibleCellValues("category"));
        assertEquals(List.of("250", "80", "120", "45"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: category ▲, price ▲");
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void filtersLiveWithGlobalSearchAndColumnOperatorsWithoutLosingFocus() {
        // '/' shortcut focuses global search
        page.keyboard().press("/");
        assertThat(page.locator("#grid-search-input")).isFocused();
        page.locator("#grid-search-input").fill("Electronics");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#grid-stats")).containsText("2 of 4 rows");

        // Clear global search
        page.locator("#grid-search-clear").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

        // Numeric comparison (>100) keeps focus in filter input while typing
        Locator priceFilter = page.locator("input.col-filter-input[aria-label=\"Filter price\"]");
        priceFilter.click();
        priceFilter.pressSequentially(">100");
        assertThat(priceFilter).isFocused();
        assertEquals(List.of("120", "250"), visibleCellValues("price"));

        // Decimal/numeric range (40..100)
        priceFilter.fill("40..100");
        assertEquals(List.of("45", "80"), visibleCellValues("price"));

        // Clear filters via Clear button, then test exclusion (!Electronics)
        page.locator("#clear-filters-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

        Locator categoryFilter = page.locator("input.col-filter-input[aria-label=\"Filter category\"]");
        categoryFilter.fill("!Electronics");
        assertEquals(List.of("Hardware", "Chassis"), visibleCellValues("category"));

        // Toggle filter row off and back on
        page.locator("#toggle-filters-btn").click();
        assertThat(page.locator("#grid-head tr.filter-row")).hasCount(0);
        page.locator("#toggle-filters-btn").click();
        assertThat(page.locator("#grid-head tr.filter-row")).isVisible();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void inlineAddRowSingleInsertDiscardAndUnifiedCommitPersist() {
        // 1. Add row inline and commit singly via ✓
        page.locator("#add-row-btn").click();
        Locator newRow = page.locator("#grid-body tr.new-row");
        assertThat(newRow).hasCount(1);
        assertThat(newRow.locator("input[data-col-name=\"sku\"]")).isFocused();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        assertThat(page.locator("#discard-btn")).isVisible();

        newRow.locator("input[data-col-name=\"sku\"]").fill("SKU-2005");
        newRow.locator("input[data-col-name=\"name\"]").fill("Laser Gauge");
        newRow.locator("input[data-col-name=\"category\"]").fill("Optics");
        newRow.locator("input[data-col-name=\"price\"]").fill("180");
        newRow.locator("input[data-col-name=\"stock\"]").fill("25");
        newRow.locator("input[data-col-name=\"status\"]").fill("Active");
        newRow.locator("button.btn-ok-mini").click();

        assertThat(page.locator("#banner")).containsText("Inserted row");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);

        // 2. Add another row then Discard all staged changes
        page.locator("#add-row-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        page.locator("#grid-body tr.new-row input[data-col-name=\"sku\"]").fill("SKU-TEMP");
        page.locator("#discard-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(0);
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);

        // 3. Stage both an inline edit and a new row, then commit together
        Locator firstRowStock = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]");
        firstRowStock.fill("125");
        page.locator("#add-row-btn").click();
        Locator secondNewRow = page.locator("#grid-body tr.new-row");
        secondNewRow.locator("input[data-col-name=\"sku\"]").fill("SKU-2006");
        secondNewRow.locator("input[data-col-name=\"name\"]").fill("Steel Bracket");
        secondNewRow.locator("input[data-col-name=\"category\"]").fill("Hardware");
        secondNewRow.locator("input[data-col-name=\"price\"]").fill("15");
        secondNewRow.locator("input[data-col-name=\"stock\"]").fill("90");
        secondNewRow.locator("input[data-col-name=\"status\"]").fill("Active");

        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (2)");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(6);
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        // Reload page to confirm persistence in SQLite
        page.reload();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(6);
        assertEquals("125", page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]").inputValue());
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void escapeRevertsDirtyCellAndCellLogicBlocksExcessivePriceIncrease() {
        Locator firstPrice = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"price\"]");
        firstPrice.fill("100");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");

        // Escape reverts dirty input back to original 45
        firstPrice.press("Escape");
        assertEquals("45", firstPrice.inputValue());
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        // Excessive increase (+122%) is blocked by PriceGuardPlugin
        firstPrice.fill("100");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Blocked by Cell Logic");
        assertThat(page.locator("#banner")).containsText("20%");
    }

    @Test
    void supportsKeyboardNavigationNumericStatsRowSelectionAndColumnResize() {
        Locator row1Price = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"price\"]");
        row1Price.click();
        assertThat(page.locator("#grid-active-cell")).containsText("R1 · price (DECIMAL) · Sum 495 · Avg 123.75");

        // ArrowDown moves focus to row 2 price cell
        row1Price.press("ArrowDown");
        Locator row2Price = page.locator("#grid-body tr").nth(1).locator("input[data-col-name=\"price\"]");
        assertThat(row2Price).isFocused();
        assertThat(page.locator("#grid-active-cell")).containsText("R2 · price (DECIMAL)");

        // Click row gutter selects/deselects row
        Locator gutter1 = page.locator("#grid-body tr").nth(0).locator("td.row-gutter-td");
        gutter1.click();
        assertThat(page.locator("#grid-body tr").nth(0)).hasClass(Pattern.compile(".*row-selected.*"));
        gutter1.click();
        assertThat(page.locator("#grid-body tr").nth(0)).not().hasClass(Pattern.compile(".*row-selected.*"));

        // Drag column resizer on 'name' column, then double-click to reset
        Locator nameHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("name"));
        Locator nameResizer = nameHeader.locator(".col-resizer");
        BoundingBox box = nameResizer.boundingBox();
        assertNotNull(box);
        BoundingBox beforeBox = nameHeader.boundingBox();
        assertNotNull(beforeBox);
        double beforeWidth = beforeBox.width;

        page.mouse().move(box.x + box.width / 2.0, box.y + box.height / 2.0);
        page.mouse().down();
        page.mouse().move(box.x + 80, box.y + box.height / 2.0);
        page.mouse().up();
        BoundingBox resizedBox = nameHeader.boundingBox();
        assertNotNull(resizedBox);
        double resizedWidth = resizedBox.width;
        assertTrue(resizedWidth > beforeWidth + 50,
                "Expected column width to grow from " + beforeWidth + " to > " + (beforeWidth + 50) + ", got " + resizedWidth);

        nameResizer.dblclick();
        BoundingBox resetBox = nameHeader.boundingBox();
        assertNotNull(resetBox);
        double resetWidth = resetBox.width;
        assertEquals(beforeWidth, resetWidth, 2.0);
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void navigatesEndpointsTryDrawerAndAddsColumn() {
        // 1. Open Hosted Endpoints and invoke GET /quotes/:sku via Try drawer
        page.locator("#endpoints-nav .nav-item").click();
        assertThat(page.locator("#grid-title")).hasText("cell:system / Endpoints");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(8);

        page.locator("#grid-body tr").nth(0).locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
        assertThat(page.locator("#try-drawer")).isVisible();
        page.locator("#try-send-btn").click();
        assertThat(page.locator("#try-status-badge")).hasText("HTTP 200");
        assertThat(page.locator("#try-response-body")).containsText("SKU-1001");
        page.locator("#try-close-btn").click();

        // 2. Switch back to Inventory and add a column via + Add Column modal
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("Inventory")).click();
        assertThat(page.locator("#grid-title")).hasText("demo-sqlite / Inventory");

        page.locator("#add-column-btn").click();
        assertThat(page.locator("#add-column-modal")).isVisible();
        page.locator("#add-col-name").fill("notes");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).not().isVisible();
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col")).hasCount(8);
        assertThat(page.locator("#grid-head tr.header-row")).containsText("notes");
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }
}
