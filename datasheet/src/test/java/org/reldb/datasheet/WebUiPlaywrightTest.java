package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.iam.JwtVerifier;
import org.reldb.datasheet.resource.ExposedResourceRequest;
import org.reldb.datasheet.sdk.SdkVersion;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.SiteEngineServer;
import org.reldb.datasheet.server.EngineVersion;

class WebUiPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;

    @TempDir
    Path tempDir;

    private SiteEngineServer server;
    private BrowserContext context;
    private Page page;
    private List<String> pageErrors;
    private volatile boolean allowNetworkDisconnectErrors;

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

    private static boolean isExpectedDisconnectConsoleError(String text) {
        return text.contains("ERR_CONNECTION_")
                || text.contains("Failed to load resource")
                || text.contains("Failed to fetch");
    }

    @BeforeEach
    void setUp() throws Exception {
        allowNetworkDisconnectErrors = false;
        SiteConfig config = new SiteConfig("ui-test-site", "127.0.0.1", 0, tempDir, true, null);
        server = new SiteEngineServer(config);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();

        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        page = context.newPage();
        pageErrors = new ArrayList<>();
        page.onPageError(err -> pageErrors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type()) && !msg.text().contains("422")) {
                if (allowNetworkDisconnectErrors && isExpectedDisconnectConsoleError(msg.text())) {
                    return;
                }
                pageErrors.add("console.error: " + msg.text());
            }
        });

        page.navigate(baseUrl + "/");
        try {
            assertThat(page.locator("#workspace-empty-view")).isVisible();
            assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
            Response lastViewResp = page.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click());
            assertEquals(200, lastViewResp.status());
            assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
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

    private List<String> visibleCellValues(String colName) {
        return page.locator("#grid-body tr:not(.new-row):not(.grid-empty-row) [data-col-name=\"" + colName + "\"]")
                .all()
                .stream()
                .map(Locator::inputValue)
                .toList();
    }

    @Test
    void loadsDemoGridWithSpreadsheetBarAndNoPageErrors() {
        assertThat(page.locator("#site-badge")).containsText("ui-test-site");
        assertThat(page.locator("#grid-bar")).isVisible();
        assertThat(page.locator("#grid-stats")).hasText("4 rows");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col")).hasCount(7);
        assertThat(page.locator("#grid-head tr.filter-row")).isVisible();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sortsColumnsNumericallyAndSupportsMultiColumnSortingWithPrecedence() {
        Locator priceHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("price"));

        // 1st click: ASC (numeric: 45, 80, 120, 250) — single sort has glyph without precedence number
        priceHeader.click();
        assertThat(priceHeader).hasClass(Pattern.compile(".*is-sorted.*"));
        assertThat(priceHeader.locator(".sort-glyph")).hasText("▲");
        assertThat(priceHeader.locator(".sort-rank")).hasCount(0);
        assertEquals(List.of("45", "80", "120", "250"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: price ▲");

        // 2nd click: DESC (250, 120, 80, 45)
        priceHeader.click();
        assertThat(priceHeader.locator(".sort-glyph")).hasText("▼");
        assertThat(priceHeader.locator(".sort-rank")).hasCount(0);
        assertEquals(List.of("250", "120", "80", "45"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: price ▼");

        // 3rd click: unsorted (original DB order: 45, 120, 250, 80)
        priceHeader.click();
        assertEquals(List.of("45", "120", "250", "80"), visibleCellValues("price"));

        // Multi-sort via normal clicks (no modifier key required): category ASC, then price ASC
        Locator categoryHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("category"));
        categoryHeader.click();
        assertThat(categoryHeader.locator(".sort-rank")).hasCount(0);

        priceHeader.click();
        assertThat(categoryHeader.locator(".sort-glyph")).hasText("▲");
        assertThat(categoryHeader.locator(".sort-rank")).hasText("1");
        assertThat(priceHeader.locator(".sort-glyph")).hasText("▲");
        assertThat(priceHeader.locator(".sort-rank")).hasText("2");

        // Verify tiny precedence number font size is smaller than the sort glyph beside it
        Object glyphEval = priceHeader.locator(".sort-glyph")
                .evaluate("el => parseFloat(getComputedStyle(el).fontSize)");
        Object rankEval = priceHeader.locator(".sort-rank")
                .evaluate("el => parseFloat(getComputedStyle(el).fontSize)");
        assertInstanceOf(Number.class, glyphEval);
        assertInstanceOf(Number.class, rankEval);
        double glyphSize = ((Number) glyphEval).doubleValue();
        double rankSize = ((Number) rankEval).doubleValue();
        assertTrue(rankSize < glyphSize,
                "Expected tiny precedence rank font-size (" + rankSize + ") < glyph font-size (" + glyphSize + ")");

        assertEquals(List.of("Chassis", "Electronics", "Electronics", "Hardware"), visibleCellValues("category"));
        assertEquals(List.of("250", "80", "120", "45"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: category ▲, price ▲");

        // Clicking price again flips it to DESC while keeping both active and preserving precedence (1 and 2)
        priceHeader.click();
        assertThat(categoryHeader.locator(".sort-rank")).hasText("1");
        assertThat(priceHeader.locator(".sort-glyph")).hasText("▼");
        assertThat(priceHeader.locator(".sort-rank")).hasText("2");
        assertEquals(List.of("250", "120", "80", "45"), visibleCellValues("price"));
        assertThat(page.locator("#grid-stats")).containsText("Sort: category ▲, price ▼");

        // Clicking category through DESC -> off drops category and clears rank badge from the remaining single sort
        categoryHeader.click(); // category DESC (still rank 1)
        assertThat(categoryHeader.locator(".sort-glyph")).hasText("▼");
        assertThat(categoryHeader.locator(".sort-rank")).hasText("1");
        categoryHeader.click(); // category off -> only price DESC remains
        assertThat(categoryHeader).not().hasClass(Pattern.compile(".*is-sorted.*"));
        assertThat(priceHeader.locator(".sort-glyph")).hasText("▼");
        assertThat(priceHeader.locator(".sort-rank")).hasCount(0);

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
        // 0. Blank bottom row is present implicitly on writable grid load without pending count
        Locator initialBlankRow = page.locator("#grid-body tr.new-row");
        assertThat(initialBlankRow).hasCount(1);
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");
        assertThat(page.locator("#discard-btn")).not().isVisible();

        // 1. Click + Add Row -> focuses existing blank bottom row (no duplicate) and commit singly via ✓
        page.locator("#add-row-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        assertThat(newRow.locator("input[data-col-name=\"sku\"]")).isFocused();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        newRow.locator("input[data-col-name=\"sku\"]").fill("SKU-2005");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        assertThat(page.locator("#discard-btn")).isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(2);

        newRow.locator("input[data-col-name=\"name\"]").fill("Laser Gauge");
        newRow.locator("input[data-col-name=\"category\"]").fill("Optics");
        newRow.locator("input[data-col-name=\"price\"]").fill("180");
        newRow.locator("input[data-col-name=\"stock\"]").fill("25");
        newRow.locator("input[data-col-name=\"status\"]").fill("Active");
        newRow.locator("button.btn-ok-mini").click();

        assertThat(page.locator("#banner")).containsText("Inserted row");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);

        // 2. Fill the blank bottom row then Discard all staged changes -> leaves fresh blank bottom row
        page.locator("#add-row-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        page.locator("#grid-body tr.new-row").first().locator("input[data-col-name=\"sku\"]").fill("SKU-TEMP");
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(2);
        page.locator("#discard-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(page.locator("#grid-body tr.new-row").first().locator("input[data-col-name=\"sku\"]")).hasValue("");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);

        // 3. Stage both an inline edit and a new row, then commit together
        Locator firstRowStock = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]");
        firstRowStock.fill("125");
        page.locator("#add-row-btn").click();
        Locator secondNewRow = page.locator("#grid-body tr.new-row").first();
        secondNewRow.locator("input[data-col-name=\"sku\"]").fill("SKU-2006");
        secondNewRow.locator("input[data-col-name=\"name\"]").fill("Steel Bracket");
        secondNewRow.locator("input[data-col-name=\"category\"]").fill("Hardware");
        secondNewRow.locator("input[data-col-name=\"price\"]").fill("15");
        secondNewRow.locator("input[data-col-name=\"stock\"]").fill("90");
        secondNewRow.locator("input[data-col-name=\"status\"]").fill("Active");

        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (2)");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(6);
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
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
        assertThat(page.locator("#banner")).containsText("Blocked by Datasheet Code");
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
    void navigatesEndpointsTryEndpointAndAddsColumn() {
        // 1. Open Hosted Endpoints and invoke GET /quotes/:sku via Try Endpoint
        page.locator("#endpoints-nav .nav-item").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(9);

        page.locator("#grid-body tr[data-pk-key=\"ep-get-quote\"]").locator("button", new Locator.LocatorOptions().setHasText("Try")).click();
        assertThat(page.locator("#try-endpoint")).isVisible();
        assertInlineWorkspacePanel("#try-endpoint");
        page.locator("#try-send-btn").click();
        assertThat(page.locator("#try-status-badge")).hasText("HTTP 200");
        assertThat(page.locator("#try-response-body")).containsText("SKU-1001");
        page.locator("#try-close-btn").click();
        assertThat(page.locator("#try-endpoint")).not().isVisible();
        assertThat(page.locator("header.toolbar")).isVisible();

        // 2. Switch back to Inventory and add a column via + Add Column modal
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("Inventory")).click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");

        page.locator("#add-column-btn").click();
        assertThat(page.locator("#add-column-modal")).isVisible();
        page.locator("#add-col-name").fill("notes");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).not().isVisible();
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col")).hasCount(8);
        assertThat(page.locator("#grid-head tr.header-row")).containsText("notes");
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsExplicitPaginationAndVirtualizedInfiniteScrollingModes() throws Exception {
        // Seed a 150-row table in the running SQLite datasource
        Path dbPath = tempDir.resolve("datasheets/default/db/inventory.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE LargeOrders (
                        id INTEGER PRIMARY KEY,
                        code TEXT NOT NULL,
                        region TEXT NOT NULL,
                        amount INTEGER NOT NULL
                    )
                    """);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO LargeOrders (id, code, region, amount) VALUES (?, ?, ?, ?)")) {
                for (int i = 1; i <= 150; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, String.format("ORD-%04d", i));
                    ps.setString(3, (i % 5 == 0) ? "EMEA" : "AMER");
                    ps.setInt(4, i * 10);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }

        // Reload sidebar and open LargeOrders
        page.reload();
        Locator ordersNav = page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("LargeOrders"));
        assertThat(ordersNav).isVisible();
        ordersNav.click();
        assertThat(page.locator("#grid-title")).hasText("inventory / LargeOrders");

        // 1. Default mode is Explicit Pagination ("Pages")
        assertThat(page.locator("#mode-pages-btn")).hasClass(Pattern.compile(".*active.*"));
        assertThat(page.locator("#pagination-bar")).isVisible();
        assertThat(page.locator("#pagination-mode-badge")).hasText("Cursor");

        // Switch page size to 25 -> 6 pages, 25 rows visible
        page.locator("#page-size-select").selectOption("25");
        assertThat(page.locator("#grid-body tr:not(.new-row):not(.virtual-spacer)")).hasCount(25);
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 6");
        assertThat(page.locator("#pagination-summary")).hasText("Rows 1–25 of 150");
        assertThat(page.locator("#page-prev-btn")).isDisabled();
        assertThat(page.locator("#page-next-btn")).isEnabled();

        // Navigate Next -> Page 2 / 6 (Rows 26–50 of 150, global gutter row number = 26)
        page.locator("#page-next-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 2 / 6");
        assertThat(page.locator("#pagination-summary")).hasText("Rows 26–50 of 150");
        assertThat(page.locator("#grid-body tr").nth(0).locator("td.row-gutter-td")).hasText("26");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"code\"]")).hasValue("ORD-0026");

        // Navigate Prev -> back to Page 1 / 6
        page.locator("#page-prev-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 6");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"code\"]")).hasValue("ORD-0001");

        // Server-side sort DESC on amount across all 150 rows -> first row becomes ORD-0150 (amount 1500)
        Locator amountHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("amount"));
        amountHeader.click(); // ASC
        amountHeader.click(); // DESC
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"amount\"]")).hasValue("1500");

        // Server-side multi-column sort across all 150 rows: region ASC (1), amount DESC (2) -> first row is AMER / 1490
        amountHeader.click(); // off
        Locator regionHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("region"));
        regionHeader.click(); // region ASC (1)
        amountHeader.click(); // amount ASC (2)
        amountHeader.click(); // amount DESC (2)
        assertThat(regionHeader.locator(".sort-rank")).hasText("1");
        assertThat(amountHeader.locator(".sort-rank")).hasText("2");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"region\"]")).hasValue("AMER");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"amount\"]")).hasValue("1490");

        // Server-side global search across all 150 rows ("EMEA" matches 30 rows -> 2 pages of 25)
        page.locator("#grid-search-input").fill("EMEA");
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 2");
        assertThat(page.locator("#pagination-summary")).hasText("Rows 1–25 of 30");

        // Clear filters/sort back to all 150 rows and capture Pages-mode row height
        page.locator("#clear-filters-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 6");
        BoundingBox pagesRowBox = page.locator("#grid-body tr:not(.virtual-spacer):not(.new-row)").nth(0).boundingBox();
        assertNotNull(pagesRowBox);

        // 2. Toggle to Virtualized Infinite Scrolling ("Infinite")
        page.locator("#mode-infinite-btn").click();
        assertThat(page.locator("#mode-infinite-btn")).hasClass(Pattern.compile(".*active.*"));
        assertThat(page.locator("#pagination-mode-badge")).hasText("Virtual Scroll");
        assertThat(page.locator("#data-grid")).hasClass(Pattern.compile(".*is-virtualized.*"));
        assertThat(page.locator("#pagination-summary")).containsText("of 150 rows");
        BoundingBox infiniteRowBox = page.locator("#grid-body tr:not(.virtual-spacer):not(.new-row)").nth(0).boundingBox();
        assertNotNull(infiniteRowBox);
        assertEquals(pagesRowBox.height, infiniteRowBox.height, 0.5,
                "Row height must remain identical when switching between Pages and Infinite modes");

        // Scroll container to bottom repeatedly to trigger invisible cursor prefetching
        for (int expected = 50; expected <= 150; expected += 25) {
            page.locator("#grid-container").evaluate("el => { el.scrollTop = el.scrollHeight; }");
            try {
                assertThat(page.locator("#pagination-summary")).containsText("Loaded " + expected + " of 150 rows");
            } catch (AssertionError err) {
                Object diag = page.evaluate("""
                        () => {
                            const el = document.getElementById('grid-container');
                            const banner = document.getElementById('banner');
                            const tbody = document.getElementById('grid-body');
                            return {
                                scrollTop: el.scrollTop,
                                scrollHeight: el.scrollHeight,
                                clientHeight: el.clientHeight,
                                rowsInDom: tbody.querySelectorAll('tr').length,
                                spacers: Array.from(tbody.querySelectorAll('tr.virtual-spacer td')).map(td => ({ styleH: td.style.height, rectH: td.getBoundingClientRect().height })),
                                summary: document.getElementById('pagination-summary').textContent,
                                status: document.getElementById('infinite-status').textContent,
                                banner: banner ? banner.textContent : ''
                            };
                        }
                        """);
                throw new AssertionError("Failed reaching " + expected + " rows; diag=" + diag, err);
            }
        }

        // Verify DOM row count stays bounded by virtual window out of 150 loaded rows
        int domDataRows = page.locator("#grid-body tr:not(.virtual-spacer):not(.new-row)").count();
        assertTrue(domDataRows > 0 && domDataRows < 80,
                "Expected virtualized DOM row count to stay bounded (< 80) out of 150 loaded rows, got " + domDataRows);
        assertTrue(page.locator("#grid-body tr.virtual-spacer").count() >= 1,
                "Expected top/bottom virtual spacer row(s) when scrolled deep into 150 rows");
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sharesDatasourceAndLinksExternalDsResourceViaUi() {
        // 1. Share active datasource (inventory) via toolbar Share ds:// button + interactive table chip
        Locator toolbarShareBtn = page.locator("#share-active-ds-btn");
        assertThat(toolbarShareBtn).isVisible();
        assertThat(toolbarShareBtn).hasText("Share ds://");
        toolbarShareBtn.click();

        assertThat(page.locator("#expose-resource-modal")).isVisible();
        assertThat(page.locator("#expose-datasource-select")).hasValue("inventory");
        page.locator("#expose-resource-name").fill("inv-shared");
        Locator inventoryChip = page.locator("#expose-tables-picker .table-chip[data-table=\"Inventory\"]");
        assertThat(inventoryChip).isVisible();
        inventoryChip.click();
        assertThat(page.locator("#expose-uri-preview")).hasText("ds://ui-test-site/datasheets/default/resources/inv-shared");
        assertThat(page.locator("#expose-scoped-hint")).containsText("ds://ui-test-site/datasheets/default/resources/inv-shared/Inventory");

        page.locator("#expose-submit").click();
        assertThat(page.locator("#expose-resource-modal")).not().isVisible();

        // Verify toolbar button and Shared via ds:// sidebar item reflect active sharing, without sidebar microbuttons
        assertThat(toolbarShareBtn).containsText("Shared ds://");
        assertThat(toolbarShareBtn).hasClass(Pattern.compile(".*\\bis-shared\\b.*"));
        assertThat(page.locator("#sql-nav .share-pill")).hasCount(0);
        assertThat(page.locator("#sql-nav .btn-icon")).hasCount(0);
        assertThat(page.locator("#edit-sql-btn")).hasCount(0);
        assertThat(page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn")).isVisible();

        Locator resourceNavItem = page.locator("#exposed-resources-nav .nav-item[data-resource-name=\"inv-shared\"]");
        assertThat(resourceNavItem).isVisible();
        assertThat(resourceNavItem).containsText("inv-shared");
        assertThat(resourceNavItem).containsText("SQL · RW");
        assertThat(page.locator("#exposed-resources-nav .resource-card")).hasCount(0);
        assertThat(page.locator("#exposed-resources-nav .link-btn")).hasCount(0);
        assertThat(page.locator("#exposed-resources-nav .btn-icon")).hasCount(0);
        assertThat(page.locator("#exposed-resources-nav button[data-action]")).hasCount(0);

        // 2. Discover & link the shared ds:// resource via peer discovery in + Link modal
        page.locator("#link-ds-btn").click();
        assertThat(page.locator("#link-ds-modal")).isVisible();
        Locator selfPeerPill = page.locator("#ds-peer-pills .peer-pill[data-peer-id=\"ui-test-site\"]");
        assertThat(selfPeerPill).isVisible();
        selfPeerPill.click();

        Locator discoveredCard = page.locator("#ds-discovered-list .discovered-card[data-resource-uri=\"ds://ui-test-site/datasheets/default/resources/inv-shared\"]");
        assertThat(discoveredCard).isVisible();
        assertThat(discoveredCard).containsText("Inventory");
        discoveredCard.click();

        // Clicking a discovered resource auto-fills the URI and triggers live preview
        assertThat(page.locator("#ds-resource-uri")).hasValue("ds://ui-test-site/datasheets/default/resources/inv-shared");
        assertThat(page.locator("#ds-preview-box")).isVisible();
        assertThat(page.locator("#ds-preview-box")).containsText("RESOURCE");
        assertThat(page.locator("#ds-preview-box")).containsText("Inventory");

        page.locator("#ds-link-submit").click();
        assertThat(page.locator("#link-ds-modal")).not().isVisible();

        // 3. Verify linked ds:// source appears in sidebar and opens in the grid with clickable URI chip and item panel buttons
        Locator dsNavItem = page.locator("#ds-nav .nav-item[data-nav-key=\"ds:inv-shared:Inventory\"]");
        assertThat(dsNavItem).isVisible();
        assertThat(page.locator("#ds-nav .btn-icon")).hasCount(0);
        assertThat(page.locator("#ds-nav .share-pill")).hasCount(0);
        assertThat(page.locator("#refresh-ds-btn")).isVisible();
        assertThat(page.locator("#refresh-ds-btn")).hasText("Sync ds://");
        assertThat(page.locator("#edit-ds-btn")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("ds:inv-shared / Inventory");
        assertThat(page.locator("#grid-subtitle")).containsText("External ds:// from ui-test-site");
        assertThat(page.locator("#grid-subtitle .subtitle-uri-chip")).hasCount(0);
        assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/resources/inv-shared/Inventory");
        assertThat(page.locator("#grid-body tr:not(.new-row):not(.grid-empty-row)")).hasCount(4);

        // 4. Remote PriceGuardPlugin 422 rejection propagates to linked ds:// grid
        Locator row1Price = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"price\"]");
        row1Price.fill("100");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Blocked by Datasheet Code");
        assertThat(page.locator("#banner")).containsText("20%");

        // 5. Revert price with Escape and commit a valid stock update through the ds:// grid
        row1Price.press("Escape");
        assertEquals("45", row1Price.inputValue());
        Locator row1Stock = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]");
        row1Stock.fill("99");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");
        assertEquals("99", page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]").inputValue());

        // 6. Click Shared via ds:// sidebar item and manage via main content area buttons (Edit, Disable/Enable, Open, Unshare)
        resourceNavItem.click();
        assertThat(page.locator("#grid-title")).hasText("Shared ds:// · inv-shared");
        assertThat(page.locator("#exposed-resource-view")).isVisible();
        assertThat(page.locator("#exposed-detail-uri")).hasText("ds://ui-test-site/datasheets/default/resources/inv-shared");
        assertThat(page.locator("#open-exposed-btn")).isVisible();
        assertThat(page.locator("#edit-exposed-btn")).isVisible();
        assertThat(page.locator("#toggle-exposed-btn")).isVisible();
        assertThat(page.locator("#toggle-exposed-btn")).hasText("Disable");
        assertThat(page.locator("#delete-exposed-btn")).isVisible();

        // Edit exposed resource policy (RW -> RO -> RW) via main content area Edit button
        page.locator("#edit-exposed-btn").click();
        assertThat(page.locator("#expose-resource-modal")).isVisible();
        assertThat(page.locator("#expose-modal-title")).containsText("Edit ds:// Resource");
        assertThat(page.locator("#expose-delete-btn")).isVisible();
        page.locator("#expose-mode-ro").click();
        page.locator("#expose-submit").click();
        assertThat(page.locator("#expose-resource-modal")).not().isVisible();
        assertThat(resourceNavItem).containsText("SQL · RO");
        assertThat(page.locator("#exposed-detail-mode")).hasText("Read-Only");

        page.locator("#edit-exposed-btn").click();
        assertThat(page.locator("#expose-resource-modal")).isVisible();
        page.locator("#expose-mode-rw").click();
        page.locator("#expose-submit").click();
        assertThat(page.locator("#expose-resource-modal")).not().isVisible();
        assertThat(resourceNavItem).containsText("SQL · RW");
        assertThat(page.locator("#exposed-detail-mode")).hasText("Read & Write");

        // 7. Disable then re-enable exposed resource via main content area button, open via SQL grid, and verify persisted stock=99
        Locator toggleBtn = page.locator("#toggle-exposed-btn");
        toggleBtn.click();
        assertThat(toggleBtn).hasText("Enable");
        assertThat(resourceNavItem).containsText("OFF");
        toggleBtn.click();
        assertThat(toggleBtn).hasText("Disable");

        // 8. Delete/unshare via main content area Unshare button (dismiss cancels, accept unshares)
        page.onceDialog(Dialog::dismiss);
        page.locator("#delete-exposed-btn").click();
        assertThat(page.locator("#exposed-resources-nav .nav-item[data-resource-name=\"inv-shared\"]")).hasCount(1);

        page.onceDialog(Dialog::accept);
        page.locator("#delete-exposed-btn").click();
        assertThat(page.locator("#banner")).containsText("Unshared ds:// resource 'inv-shared'");
        assertThat(page.locator("#exposed-resources-nav .nav-item[data-resource-name=\"inv-shared\"]")).hasCount(0);

        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertEquals("99", page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]").inputValue());

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void togglesSystemDatasourcesVisibilityPersistsAcrossReloadAndEditsSystemTables() {
        // 0. Main UI header shows semantic version of Engine & SDK
        Locator versionBadge = page.locator("#engine-version-badge");
        assertThat(versionBadge).isVisible();
        assertThat(versionBadge).hasText("v" + EngineVersion.versionString());
        assertThat(versionBadge).hasAttribute("data-engine-version", EngineVersion.versionString());
        assertThat(versionBadge).hasAttribute("data-sdk-version", SdkVersion.versionString());

        Locator systemToggle = page.locator(".nav-section-toggle[data-section-key=\"system\"]");
        Locator systemNav = page.locator("#system-nav");

        // 1. System Datasources section starts collapsed/hidden by default (no extra Show/Hide button)
        assertThat(page.locator("#toggle-system-ds-btn")).hasCount(0);
        assertThat(systemToggle).hasAttribute("aria-expanded", "false");
        assertThat(systemNav).not().isVisible();

        // 2. Toggle via section header -> reveals site:system, forms, and applications groups, persists across reload
        systemToggle.click();
        assertThat(systemToggle).hasAttribute("aria-expanded", "true");
        assertThat(systemNav).isVisible();

        Locator cellSysGroup = systemNav.locator("> .tree-group[data-group-key=\"system:site:system\"]");
        Locator formsSysGroup = systemNav.locator("> .tree-group[data-group-key=\"system:forms\"]");
        Locator appsSysGroup = systemNav.locator("> .tree-group[data-group-key=\"system:applications\"]");
        Locator reportsSysGroup = systemNav.locator("> .tree-group[data-group-key=\"system:reports\"]");
        assertThat(cellSysGroup).isVisible();
        assertThat(formsSysGroup).isVisible();
        assertThat(appsSysGroup).isVisible();
        assertThat(reportsSysGroup).isVisible();
        assertThat(cellSysGroup.locator("> .nav-group-header .nav-group-title")).hasText("site:system");
        assertThat(cellSysGroup.locator("> .nav-group-children > .nav-item"))
                .hasCount(org.reldb.datasheet.system.SystemSchemas.virtualTables().size());
        assertThat(formsSysGroup.locator("> .nav-group-children > .nav-item")).hasCount(4);
        assertThat(appsSysGroup.locator("> .nav-group-children > .nav-item")).hasCount(4);
        assertThat(reportsSysGroup.locator("> .nav-group-children > .nav-item")).hasCount(5);

        // Nested per-form, per-app, and per-report groups start collapsed by default
        Locator nestedOrderFormGroup = formsSysGroup.locator(
                ".tree-group[data-group-key=\"system:form:order-entry-master-detail\"]");
        assertThat(nestedOrderFormGroup).isVisible();
        assertThat(nestedOrderFormGroup.locator("> .nav-group-header > .nav-group-toggle"))
                .hasAttribute("aria-expanded", "false");
        Locator nestedInvReportGroup = reportsSysGroup.locator(
                ".tree-group[data-group-key=\"system:report:inventory-executive-summary\"]");
        assertThat(nestedInvReportGroup).isVisible();
        assertThat(nestedInvReportGroup.locator("> .nav-group-header > .nav-group-toggle"))
                .hasAttribute("aria-expanded", "false");

        page.reload();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"system\"]"))
                .hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#system-nav")).isVisible();
        assertThat(page.locator("#system-nav > .tree-group[data-group-key=\"system:site:system\"] > .nav-group-children > .nav-item"))
                .hasCount(org.reldb.datasheet.system.SystemSchemas.virtualTables().size());
        assertThat(page.locator("#system-nav > .tree-group[data-group-key=\"system:forms\"] > .nav-group-children > .nav-item"))
                .hasCount(4);
        assertThat(page.locator("#system-nav > .tree-group[data-group-key=\"system:applications\"] > .nav-group-children > .nav-item"))
                .hasCount(4);
        assertThat(page.locator("#system-nav > .tree-group[data-group-key=\"system:reports\"] > .nav-group-children > .nav-item"))
                .hasCount(5);

        // 2b. Access forms, form:<id>, applications, and read-only Application_Releases under System Datasources
        page.locator("#system-nav .nav-item[data-nav-key=\"form-ds:forms:Forms\"]").click();
        assertThat(page.locator("#grid-title")).hasText("forms / Forms");
        assertThat(page.locator("#grid-body")).containsText("order-entry-master-detail");

        Locator nestedFormGroup = page.locator(
                "#system-nav .tree-group[data-group-key=\"system:form:order-entry-master-detail\"]");
        nestedFormGroup.locator("> .nav-group-header > .nav-group-toggle").click();
        assertThat(nestedFormGroup.locator("> .nav-group-header > .nav-group-toggle"))
                .hasAttribute("aria-expanded", "true");
        nestedFormGroup.locator(".nav-item[data-nav-key=\"form-ds:form:order-entry-master-detail:Cells\"]").click();
        assertThat(page.locator("#grid-title")).hasText("form:order-entry-master-detail / Cells");

        page.locator("#system-nav .nav-item[data-nav-key=\"app-ds:applications:Applications\"]").click();
        assertThat(page.locator("#grid-title")).hasText("applications / Applications");
        assertThat(page.locator("#grid-body")).containsText("operations-portal");

        page.locator("#system-nav .nav-item[data-nav-key=\"app-ds:applications:Application_Releases\"]").click();
        assertThat(page.locator("#grid-title")).hasText("applications / Application_Releases");
        assertThat(page.locator("#grid-subtitle")).containsText("Read-Only");
        assertThat(page.locator("#add-row-btn")).not().isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(0);

        // 3. Open read-only system table (Datasources) -> Read-Only badge, + Add Row hidden, no blank bottom row
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasources\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasources");
        assertThat(page.locator("#grid-subtitle")).containsText("Read-Only");
        assertThat(page.locator("#add-row-btn")).not().isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(0);
        assertThat(page.locator("#grid-body")).containsText("inventory");
        assertThat(page.locator("#grid-body")).containsText("site:system");

        // 3b. Open writable Datasheets system table -> create, rename, and delete a Datasheet row
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasheets\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasheets");
        assertThat(page.locator("#add-row-btn")).isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(page.locator("#grid-body")).containsText("default");

        page.locator("#add-row-btn").click();
        Locator newSheetRow = page.locator("#grid-body tr.new-row").first();
        newSheetRow.locator("input[data-col-name=\"id\"]").fill("sys-ui-sheet");
        newSheetRow.locator("input[data-col-name=\"name\"]").fill("UI System Sheet");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertThat(page.locator("#datasheet-select option[value=\"sys-ui-sheet\"]")).hasCount(1);

        Locator sheetRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("sys-ui-sheet"));
        sheetRow.locator("input[data-col-name=\"name\"]").fill("Renamed UI Sheet");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");

        page.onceDialog(Dialog::accept);
        page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("sys-ui-sheet"))
                .locator("button.btn-danger-mini").click();
        assertThat(page.locator("#banner")).containsText("Deleted row 'sys-ui-sheet'");
        assertThat(page.locator("#datasheet-select option[value=\"sys-ui-sheet\"]")).hasCount(0);

        // 4. Open writable system table (Peers) -> inline insert, edit, and delete
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Peers\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Peers");
        assertThat(page.locator("#add-row-btn")).isVisible();

        page.locator("#add-row-btn").click();
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        assertThat(newRow).isVisible();
        newRow.locator("input[data-col-name=\"siteId\"]").fill("peer-ui");
        newRow.locator("input[data-col-name=\"baseUrl\"]").fill("http://127.0.0.1:19999");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");

        // Edit newly added peer-ui baseUrl inline
        Locator peerRow = page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("peer-ui"));
        assertThat(peerRow).isVisible();
        Locator baseUrlInput = peerRow.locator("input[data-col-name=\"baseUrl\"]");
        assertEquals("http://127.0.0.1:19999", baseUrlInput.inputValue());
        baseUrlInput.fill("http://127.0.0.1:19998");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");
        assertEquals("http://127.0.0.1:19998",
                page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("peer-ui"))
                        .locator("input[data-col-name=\"baseUrl\"]").inputValue());

        // Delete peer-ui via row delete button
        page.onDialog(Dialog::accept);
        page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("peer-ui"))
                .locator("button.btn-danger-mini").click();
        assertThat(page.locator("#banner")).containsText("Deleted row 'peer-ui'");
        assertThat(page.locator("#grid-body tr", new Page.LocatorOptions().setHasText("peer-ui"))).hasCount(0);

        // 5. Collapse system section -> hides #system-nav and persists across reload
        page.locator(".nav-section-toggle[data-section-key=\"system\"]").click();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"system\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#system-nav")).not().isVisible();

        page.reload();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"system\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#system-nav")).not().isVisible();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void showsConnectionLossModalPreservesEditsAndRecoversWhenServerReturns() throws Exception {
        assertThat(page.locator("#site-badge")).containsText("ui-test-site");
        assertThat(page.locator("#site-badge")).not().hasClass(Pattern.compile(".*\\bbadge-error\\b.*"));

        // Stage a local grid edit before the server drops out
        Locator row1Stock = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]");
        row1Stock.fill("111");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");

        int port = server.getActualPort();
        allowNetworkDisconnectErrors = true;
        server.close();
        server = null;

        // 1. Interacting while disconnected triggers the foreground dimmed modal
        page.locator("#commit-btn").click();
        Locator connModal = page.locator("#connection-modal");
        assertThat(connModal).isVisible();
        assertThat(connModal).hasClass(Pattern.compile(".*\\bmodal-connection\\b.*"));
        assertThat(page.locator("#conn-modal-title")).hasText("Connection to Site Engine Lost");
        assertThat(page.locator("#conn-error-summary")).containsText("Commit changes to inventory / Inventory");
        assertThat(page.locator("#conn-pending-warning")).isVisible();
        assertThat(page.locator("#conn-pending-warning")).containsText("1 unsaved grid change(s)");
        assertThat(page.locator("#conn-detail-request")).containsText("PATCH /datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows/");
        assertThat(page.locator("#site-badge")).containsText("Offline");
        assertThat(page.locator("#site-badge")).hasClass(Pattern.compile(".*\\bbadge-error\\b.*"));

        // Verify dimmed backdrop and elevated foreground z-index
        Number connZIndex = (Number) connModal.evaluate("el => Number(getComputedStyle(el).zIndex)");
        assertNotNull(connZIndex);
        assertTrue(connZIndex.intValue() >= 100, "Expected #connection-modal z-index >= 100, got " + connZIndex);

        // Disable background 5s auto-check so manual retry/dismiss steps are deterministic
        Locator autoRetryCheckbox = page.locator("#conn-auto-retry");
        if (autoRetryCheckbox.isChecked()) {
            autoRetryCheckbox.uncheck();
        }

        // 2. Retrying while server is still down keeps modal open and increments attempt count
        page.locator("#conn-retry-btn").click();
        assertThat(connModal).isVisible();
        assertThat(page.locator("#conn-retry-status")).isVisible();
        assertThat(page.locator("#conn-retry-status")).containsText("attempt #2");

        // 3. Dismissing preserves unsaved edits and keeps visible offline indicators
        page.locator("#conn-dismiss-btn").click();
        assertThat(connModal).not().isVisible();
        assertThat(page.locator("#banner")).isVisible();
        assertThat(page.locator("#banner")).containsText("Disconnected from Site Engine");
        assertThat(page.locator("#banner button.banner-action-btn")).hasText("Reconnect");
        assertThat(page.locator("#site-badge")).containsText("Offline");
        assertEquals("111", row1Stock.inputValue());
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");

        // Clicking offline cell badge re-opens modal; Escape dismisses it
        page.locator("#site-badge").click();
        assertThat(connModal).isVisible();
        page.keyboard().press("Escape");
        assertThat(connModal).not().isVisible();

        // Clicking Reconnect on the banner re-opens the dialog
        page.locator("#banner button.banner-action-btn").click();
        assertThat(connModal).isVisible();
        assertThat(page.locator("#conn-retry-status")).containsText("attempt #3");

        // 4. Restart server on same port and click Retry -> pending commit succeeds & persists
        server = new SiteEngineServer(new SiteConfig("ui-test-site", "127.0.0.1", port, tempDir, true, null));
        server.start();
        allowNetworkDisconnectErrors = false;

        page.locator("#conn-retry-btn").click();
        assertThat(connModal).not().isVisible();
        assertThat(page.locator("#site-badge")).not().hasClass(Pattern.compile(".*\\bbadge-error\\b.*"));
        assertThat(page.locator("#site-badge")).containsText("ui-test-site");
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        page.reload();
        assertEquals("111", page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]").inputValue());

        // 5. Connection modal stacks cleanly over another open modal and recovers on Retry
        page.locator("#add-column-btn").click();
        Locator addColModal = page.locator("#add-column-modal");
        assertThat(addColModal).isVisible();
        page.locator("#add-col-name").fill("notes");

        allowNetworkDisconnectErrors = true;
        server.close();
        server = null;

        page.locator("#add-col-submit").click();
        assertThat(connModal).isVisible();
        assertThat(addColModal).isVisible();
        Number addColZIndex = (Number) addColModal.evaluate("el => Number(getComputedStyle(el).zIndex)");
        assertNotNull(addColZIndex);
        assertTrue(connZIndex.intValue() > addColZIndex.intValue(),
                "Expected #connection-modal z-index (" + connZIndex + ") > #add-column-modal z-index (" + addColZIndex + ")");
        assertThat(page.locator("#conn-error-summary")).containsText("Add column 'notes'");

        server = new SiteEngineServer(new SiteConfig("ui-test-site", "127.0.0.1", port, tempDir, true, null));
        server.start();
        allowNetworkDisconnectErrors = false;

        page.locator("#conn-retry-btn").click();
        assertThat(connModal).not().isVisible();
        assertThat(addColModal).not().isVisible();
        assertThat(page.locator("#grid-head tr.header-row")).containsText("notes");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsSwitchesPersistsAndManagesDatasheetWorkspacesViaUi() {
        // 1. Default workspace is active on boot (sidebar box stays clean with no summary line)
        assertThat(page.locator("#datasheet-select")).hasValue("default");
        assertThat(page.locator("#datasheet-meta-line")).hasCount(0);

        // 2. Create a new blank Datasheet workspace via "+ New"
        page.locator("#new-datasheet-btn").click();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        page.locator("#ds-ws-create-id").fill("ops-ws");
        page.locator("#ds-ws-create-name").fill("Ops Workspace");
        page.locator("#ds-ws-create-desc").fill("Blank workspace created in UI");
        page.locator("#ds-ws-create-submit").click();
        assertThat(page.locator("#datasheet-modal")).not().isVisible();

        assertThat(page.locator("#datasheet-select")).hasValue("ops-ws");
        assertThat(page.locator("#grid-title")).hasText("Ops Workspace");
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#workspace-empty-title")).hasText("Ops Workspace");
        assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
        assertThat(page.locator("#sql-nav")).containsText("No SQL databases connected");

        // 3. Reload confirms active Datasheet persists on the server
        page.reload();
        assertThat(page.locator("#datasheet-select")).hasValue("ops-ws");
        assertThat(page.locator("#grid-title")).hasText("Ops Workspace");
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");

        // 4. Switch back to 'default' via sidebar dropdown
        page.locator("#datasheet-select").selectOption("default");
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

        // 5. Open Manage modal -> Export ops-ws -> Delete inactive ops-ws
        page.locator("#manage-datasheet-btn").click();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        Locator opsCard = page.locator("#ds-ws-list .ws-card[data-datasheet-id=\"ops-ws\"]");
        assertThat(opsCard).isVisible();

        opsCard.locator("button", new Locator.LocatorOptions().setHasText("Export")).click();
        assertThat(page.locator("#ds-ws-import-json")).containsText("\"id\"");
        assertThat(page.locator("#ds-ws-import-json")).containsText("\"ops-ws\"");

        page.locator("#ds-ws-tab-btn-workspaces").click();
        page.onceDialog(Dialog::dismiss);
        opsCard.locator("button", new Locator.LocatorOptions().setHasText("Delete")).click();
        assertThat(page.locator("#ds-ws-list .ws-card[data-datasheet-id=\"ops-ws\"]")).hasCount(1);

        page.onceDialog(Dialog::accept);
        opsCard.locator("button", new Locator.LocatorOptions().setHasText("Delete")).click();
        assertThat(page.locator("#ds-ws-list .ws-card[data-datasheet-id=\"ops-ws\"]")).hasCount(0);
        page.locator("#ds-ws-modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsPreviewsMaterializesEditsAndRefreshesDerivedDatasourceViaUi() {
        // 1. Open + View modal and preview CROSS_SOURCE_SQL over Inventory (no Output Table Name field)
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        assertThat(page.locator("#derive-table")).hasCount(0);
        page.locator("#derive-id").fill("low-stock");
        page.locator("#derive-sql").fill("SELECT id, sku, name, price, stock FROM inventory WHERE stock < 100 ORDER BY id ASC");

        page.locator("#derive-preview-btn").click();
        assertThat(page.locator("#derive-preview-box")).isVisible();
        assertThat(page.locator("#derive-preview-box")).containsText("2 row(s)");
        assertThat(page.locator("#derive-preview-box")).containsText("sku");

        // 2. Enable Materialize + Editable with PK 'id' and create
        page.locator("#derive-materialized").check();
        assertThat(page.locator("#derive-editable")).isEnabled();
        page.locator("#derive-editable").check();
        page.locator("#derive-pk").fill("id");
        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();

        // 3. Verify view 'low-stock' opens with MAT·RW badge and ds://ui-test-site/views/low-stock URI, without sidebar microbuttons
        Locator derNav = page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock\"]");
        assertThat(derNav).isVisible();
        assertThat(page.locator("#derived-nav")).containsText("MAT·RW");
        assertThat(page.locator("#derived-nav .btn-icon")).hasCount(0);
        assertThat(page.locator("#derived-nav .share-pill")).hasCount(0);
        assertThat(page.locator("#grid-title")).hasText("View: low-stock");
        assertThat(page.locator("#grid-subtitle")).containsText("Materialized");
        assertThat(page.locator("#grid-subtitle")).containsText("Editable");
        assertThat(page.locator("#grid-subtitle .subtitle-uri-chip")).hasCount(0);
        assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/views/low-stock");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#refresh-derived-btn")).isVisible();
        assertThat(page.locator("#refresh-derived-btn")).hasText("Recompute View");
        assertThat(page.locator("#refresh-btn")).hasText("Reload Grid");
        assertThat(page.locator("#edit-derived-btn")).isVisible();

        // 4. Edit stock on view row 0 (48 -> 99), commit, verify reload persistence, then Recompute View back to 48
        Locator derivedStock0 = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]");
        assertThat(derivedStock0).hasValue("48");
        derivedStock0.fill("99");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");

        page.reload();
        page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock\"]").click();
        assertThat(page.locator("#grid-title")).hasText("View: low-stock");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]")).hasValue("99");

        page.locator("#refresh-derived-btn").click();
        assertThat(page.locator("#banner")).containsText("Recomputed view 'low-stock'");
        assertThat(page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"stock\"]")).hasValue("48");

        // 5. Edit view definition via toolbar Edit View button
        page.locator("#edit-derived-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.locator("#derive-description").fill("Items with stock below 100");
        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();
        assertThat(page.locator("#banner")).containsText("Updated view 'low-stock'");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void switchesInterchangeablyBetweenSqlRelationalGraphAndQbeViaUi() {
        // 1. Open + View in SQL mode and type a query
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.locator("#derive-id").fill("poly-view");
        page.locator("#derive-sql").fill("SELECT id, sku, name, price, stock FROM inventory WHERE stock < 100 ORDER BY id ASC");

        // 2. Switch on the fly to Relational Graph
        page.locator("#derive-mode-btn-graph").click();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node")).hasCount(4);
        assertThat(page.locator("#derive-graph-tutoriald")).containsText("WHERE stock < 100");

        // Preview intermediate nodes directly in the Relational Graph
        page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RELATION\"] .dgraph-node-preview-btn").click();
        assertThat(page.locator("#derive-graph-node-preview")).isVisible();
        assertThat(page.locator("#derive-graph-node-preview")).containsText("4 row(s)");
        assertThat(page.locator("#derive-graph-node-preview")).containsText("SKU-1004");
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RELATION\"] .dgraph-count-pill")).hasText("4 rows");

        // Edit RESTRICT node in the Graph Inspector (stock < 100 -> Builder -> stock < 200); node preview follows selection & updates
        page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RESTRICT\"]").click();
        assertThat(page.locator("#derive-graph-node-preview")).containsText("2 row(s)");
        Locator predInput = page.locator("#derive-graph-inspector input[data-inspector-field=\"predicate\"]");
        assertThat(predInput).hasValue("stock < 100");
        page.locator("#derive-graph-inspector [data-fb-mode-btn=\"builder\"]").click();
        assertThat(page.locator("#derive-graph-inspector .rpt-fb-inline")).isVisible();
        assertThat(page.locator("#derive-graph-inspector [data-fb-field]").first()).hasValue("stock");
        assertThat(page.locator("#derive-graph-inspector [data-fb-op]").first()).hasValue("lt");
        page.locator("#derive-graph-inspector [data-fb-value]").first().fill("200");
        assertThat(page.locator("#derive-graph-inspector [data-fb-preview]")).containsText("stock < 200");
        assertThat(page.locator("#derive-graph-node-preview")).containsText("3 row(s)");
        page.locator("#derive-graph-inspector [data-fb-mode-btn=\"expression\"]").click();
        assertThat(predInput).isVisible();
        assertThat(predInput).hasValue("stock < 200");
        page.locator("#derive-graph-node-preview [data-node-prev-close]").click();
        assertThat(page.locator("#derive-graph-node-preview")).not().isVisible();

        // Preview directly from Graph mode
        page.locator("#derive-preview-btn").click();
        assertThat(page.locator("#derive-preview-box")).isVisible();
        assertThat(page.locator("#derive-preview-box")).containsText("3 row(s)");

        // 3. Switch on the fly to Query-by-Example (QBE) and verify stock cell reflects < 200
        page.locator("#derive-mode-btn-qbe").click();
        assertThat(page.locator("#derive-pane-qbe")).isVisible();
        Locator qbeStockCell = page.locator("#derive-qbe-root input.qbe-cell-input[data-qbe-col=\"stock\"]");
        assertThat(qbeStockCell).hasValue("P. < 200");

        // Edit QBE cell to filter category = 'Electronics' and remove stock filter
        qbeStockCell.fill("P.");
        page.locator("#derive-qbe-root input.qbe-cell-input[data-qbe-col=\"category\"]").fill("= 'Electronics'");
        // Exercise QBE Condition Box Builder toggle (add, build, remove so downstream SQL stays clean)
        page.locator("#qbe-add-cond-btn").click();
        page.locator("#derive-qbe-root [data-qbe-cond-toggle=\"0\"] [data-fb-mode-btn=\"builder\"]").click();
        assertThat(page.locator("#derive-qbe-root .rpt-fb-inline")).isVisible();
        page.locator("#derive-qbe-root .rpt-fb-inline [data-fb-field]").first().selectOption("stock");
        page.locator("#derive-qbe-root .rpt-fb-inline [data-fb-op]").first().selectOption("gt");
        page.locator("#derive-qbe-root .rpt-fb-inline [data-fb-value]").first().fill("0");
        assertThat(page.locator("#derive-qbe-root .rpt-fb-inline [data-fb-preview]")).containsText("stock > 0");
        page.locator("#derive-qbe-root .qbe-cond-row .btn-danger-mini").first().click();
        page.locator("#derive-preview-btn").click();
        assertThat(page.locator("#derive-preview-box")).containsText("2 row(s)");

        // 4. Switch to SQL mode and verify SQL reflects the QBE edits
        page.locator("#derive-mode-btn-sql").click();
        assertThat(page.locator("#derive-pane-sql")).isVisible();
        String compiledSql = page.locator("#derive-sql").innerText();
        assertTrue(compiledSql.contains("category = 'Electronics'"), "Expected SQL from QBE edit, got: " + compiledSql);

        // 5. Switch to Relational Graph and save as a GRAPH-mode view
        page.locator("#derive-mode-btn-graph").click();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RESTRICT\"]")).isVisible();
        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("View: poly-view");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);

        // 6. Reload browser, reopen Edit View, verify it opens directly in GRAPH mode with nodes intact
        page.reload();
        page.locator("#derived-nav .nav-item[data-nav-key=\"views:poly-view\"]").click();
        assertThat(page.locator("#grid-title")).hasText("View: poly-view");
        assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/views/poly-view");
        page.locator("#edit-derived-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node")).hasCount(4);

        // Switch to QBE, save in QBE mode, reload, and verify reopening in QBE mode
        page.locator("#derive-mode-btn-qbe").click();
        assertThat(page.locator("#derive-pane-qbe")).isVisible();
        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();

        page.reload();
        assertThat(page.locator("#grid-title")).hasText("View: poly-view");
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/views/poly-view");
        page.locator("#ds-location-input").press("Enter");
        assertThat(page.locator("#grid-title")).hasText("View: poly-view");
        page.locator("#edit-derived-btn").click();
        assertThat(page.locator("#derive-pane-qbe")).isVisible();
        assertThat(page.locator("#derive-qbe-root input.qbe-cell-input[data-qbe-col=\"category\"]")).hasValue("= 'Electronics'");
        page.locator("#derive-modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void warnsAndAsksConfirmationBeforeLossyViewModeSwitchWhileAllowingOtherModes() {
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.locator("#derive-id").fill("union-view");
        page.locator("#derive-sql").fill(
                "SELECT id, sku FROM inventory WHERE stock < 100 UNION SELECT id, sku FROM inventory WHERE price > 200");

        // 1. Attempt switch from SQL (UNION) -> QBE: warns & asks confirmation without entering QBE yet
        page.locator("#derive-mode-btn-qbe").click();
        assertThat(page.locator("#derive-pane-sql")).isVisible();
        assertThat(page.locator("#derive-pane-qbe")).not().isVisible();
        assertThat(page.locator("#derive-mode-warning")).isVisible();
        assertThat(page.locator("#derive-mode-warning")).containsText("lost definition");
        assertThat(page.locator("#derive-mode-confirm-btn")).isVisible();
        assertThat(page.locator("#derive-mode-cancel-btn")).isVisible();

        // 2. While confirmation is shown, user can click Relational Graph instead -> lossless switch succeeds!
        page.locator("#derive-mode-btn-graph").click();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-mode-warning")).not().isVisible();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"UNION\"]")).isVisible();

        // 3. From Relational Graph (with UNION), try switching to QBE -> warns again; Stay keeps Graph
        page.locator("#derive-mode-btn-qbe").click();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-mode-warning")).isVisible();
        page.locator("#derive-mode-cancel-btn").click();
        assertThat(page.locator("#derive-mode-warning")).not().isVisible();
        assertThat(page.locator("#derive-pane-graph")).isVisible();

        // 4. Try QBE again and confirm entering anyway -> enters QBE mode
        page.locator("#derive-mode-btn-qbe").click();
        assertThat(page.locator("#derive-mode-confirm-btn")).isVisible();
        page.locator("#derive-mode-confirm-btn").click();
        assertThat(page.locator("#derive-pane-qbe")).isVisible();

        page.locator("#derive-modal-close").click();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void keepsCursorFocusWhenEditingExtendAndRenameInRelationalGraph() {
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.locator("#derive-id").fill("graph-focus-view");
        // Switch to Relational Graph (creates initial RELATION node n1 from default inventory query)
        page.locator("#derive-mode-btn-graph").click();
        assertThat(page.locator("#derive-pane-graph")).isVisible();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RELATION\"]")).isVisible();

        page.locator("#derive-graph-palette [data-graph-add-op=\"EXTEND\"]").click();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"EXTEND\"]")).isVisible();
        page.locator("#derive-graph-inspector button", new Page.LocatorOptions().setHasText("+ Add Extension")).click();

        Locator extAlias = page.locator("#derive-graph-inspector input[data-inspector-field=\"extend-alias\"]").first();
        extAlias.click();
        extAlias.pressSequentially("line_val", new Locator.PressSequentiallyOptions().setDelay(35));
        page.waitForTimeout(350); // past 220ms refreshDerivedGraphMetadata debounce
        assertThat(extAlias).isFocused();
        assertThat(extAlias).hasValue("line_val");

        Locator extExpr = page.locator("#derive-graph-inspector input[data-inspector-field=\"extend-expression\"]").first();
        extExpr.click();
        extExpr.pressSequentially("price * stock", new Locator.PressSequentiallyOptions().setDelay(25));
        page.waitForTimeout(350);
        assertThat(extExpr).isFocused();
        assertThat(extExpr).hasValue("price * stock");

        // Add RENAME downstream of EXTEND and type into rename-from and rename-to across metadata refresh
        page.locator("#derive-graph-palette [data-graph-add-op=\"RENAME\"]").click();
        assertThat(page.locator("#derive-graph-nodes .dgraph-node[data-node-op=\"RENAME\"]")).isVisible();
        page.locator("#derive-graph-inspector button", new Page.LocatorOptions().setHasText("+ Add Rename")).click();

        Locator renameFrom = page.locator("#derive-graph-inspector input[data-inspector-field=\"rename-from\"]").first();
        renameFrom.click();
        renameFrom.fill("");
        renameFrom.pressSequentially("name", new Locator.PressSequentiallyOptions().setDelay(35));
        page.waitForTimeout(350);
        assertThat(renameFrom).isFocused();
        assertThat(renameFrom).hasValue("name");

        Locator renameTo = page.locator("#derive-graph-inspector input[data-inspector-field=\"rename-to\"]").first();
        renameTo.click();
        renameTo.pressSequentially("item_title", new Locator.PressSequentiallyOptions().setDelay(35));
        page.waitForTimeout(350);
        assertThat(renameTo).isFocused();
        assertThat(renameTo).hasValue("item_title");

        // Save and verify the View evaluates properly with extended and renamed attributes
        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("View: graph-focus-view");
        assertThat(page.locator("#grid-head tr.header-row")).containsText("line_val");
        assertThat(page.locator("#grid-head tr.header-row")).containsText("item_title");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void editsSqlConnectionAndManagesTableSchemaViaUi() {
        // 1. Edit inventory database via sidebar Edit button -> toggle readOnly ON, save, verify Read-Only, then toggle OFF
        Locator invEditBtn = page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn");
        assertThat(invEditBtn).isVisible();
        invEditBtn.click();
        assertThat(page.locator("#sql-modal")).isVisible();
        assertThat(page.locator("#sql-modal-title")).containsText("Edit SQL Database · inventory");
        assertThat(page.locator("#sql-id")).isDisabled();

        page.locator("#sql-readonly").check();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#sql-modal")).not().isVisible();
        assertThat(page.locator("#grid-subtitle")).containsText("Read-Only");
        assertThat(page.locator("#add-row-btn")).not().isVisible();

        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
        page.locator("#sql-readonly").uncheck();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#add-row-btn")).isVisible();

        // 2. Create a scratch table via "+ Table" on inventory so we can exercise rename/drop column & rename/drop table
        page.locator("#sql-nav button[title*=\"inventory\"]", new Page.LocatorOptions().setHasText("+ Table")).click();
        assertThat(page.locator("#table-modal")).isVisible();
        page.locator("#table-name-input").fill("ScratchItems");
        page.locator("#table-create-submit").click();
        assertThat(page.locator("#table-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / ScratchItems");
        assertThat(page.locator("#manage-schema-btn")).isVisible();

        // 3. Add a temporary column, then rename 'name' -> 'title' and drop 'temp_col' in Schema modal
        page.locator("#add-column-btn").click();
        page.locator("#add-col-name").fill("temp_col");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#grid-head tr.header-row")).containsText("temp_col");

        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        Locator nameRow = page.locator("#schema-columns-list .schema-col-row[data-column-name=\"name\"]");
        nameRow.locator("input.schema-col-rename-input").fill("title");
        nameRow.locator("button", new Locator.LocatorOptions().setHasText("Rename")).click();
        assertThat(page.locator("#grid-head tr.header-row")).containsText("title");

        Locator tempColRow = page.locator("#schema-columns-list .schema-col-row[data-column-name=\"temp_col\"]");
        page.onceDialog(Dialog::dismiss);
        tempColRow.locator("button.btn-danger-mini").click();
        assertThat(page.locator("#schema-columns-list .schema-col-row[data-column-name=\"temp_col\"]")).hasCount(1);

        page.onceDialog(Dialog::accept);
        tempColRow.locator("button.btn-danger-mini").click();
        assertThat(page.locator("#grid-head tr.header-row")).not().containsText("temp_col");

        // 4. Rename table ScratchItems -> RenamedItems, then Drop table (dismiss keeps table, accept drops)
        page.locator("#schema-rename-table-input").fill("RenamedItems");
        page.locator("#schema-rename-table-submit").click();
        assertThat(page.locator("#schema-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / RenamedItems");

        page.locator("#manage-schema-btn").click();
        page.onceDialog(Dialog::dismiss);
        page.locator("#schema-drop-table-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:RenamedItems\"]")).hasCount(1);

        page.onceDialog(Dialog::accept);
        page.locator("#schema-drop-table-btn").click();
        assertThat(page.locator("#schema-modal")).not().isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:RenamedItems\"]")).hasCount(0);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsLiveWebSocketStreamingPauseResumeAndAutoGridRefresh() throws Exception {
        Locator streamPill = page.locator("#stream-status-pill");
        assertThat(streamPill).isVisible();
        assertThat(streamPill).containsText("Live: WS");
        assertThat(streamPill).hasClass(Pattern.compile(".*\\blive\\b.*"));

        // Pause and resume WebSocket stream via header pill
        streamPill.click();
        assertThat(streamPill).hasText("Stream: Paused");
        assertThat(streamPill).hasClass(Pattern.compile(".*\\bpaused\\b.*"));

        streamPill.click();
        assertThat(streamPill).containsText("Live: WS");
        assertThat(streamPill).hasClass(Pattern.compile(".*\\blive\\b.*"));

        String beforeText = streamPill.textContent();

        // Insert a row out-of-band via REST API -> WebSocket push triggers automatic grid refresh
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();
        String payload = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "sku", "SKU-LIVE-1",
                "name", "Realtime Probe",
                "category", "Telemetry",
                "price", 65,
                "stock", 12,
                "status", "Active"));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> resp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(payload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, resp.statusCode(), resp.body());
        }

        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);
        assertThat(page.locator("#grid-body tr").nth(4).locator("input[data-col-name=\"sku\"]")).hasValue("SKU-LIVE-1");
        assertNotNull(beforeText);
        assertThat(streamPill).not().hasText(beforeText);
        assertThat(streamPill).containsText("Live: WS (");
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void opensLogicModalInspectsPluginsAndBuildsGitArtifactViaUi() {
        page.locator("#logic-runtime-btn").click();
        Locator logicModal = page.locator("#logic-modal");
        assertThat(logicModal).isVisible();
        assertThat(page.locator("#logic-plugins-list")).containsText("PriceGuardPlugin");
        assertThat(page.locator("#logic-plugins-list")).containsText("InventoryQuotePlugin");

        assertThat(page.locator("#artifact-git-repo")).hasValue("code");
        assertThat(page.locator("#artifact-git-ref")).hasValue("HEAD");
        page.locator("#artifact-build-submit").click();

        Locator status = page.locator("#logic-modal-status");
        assertThat(status).isVisible();
        assertThat(status).containsText("Built default:code@");
        assertThat(status).containsText("PriceGuardPlugin");

        page.locator("#logic-modal-close").click();
        assertThat(logicModal).not().isVisible();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void authenticatesWithJwtViaAuthModalWhenIamEnabled() throws Exception {
        Path authDir = tempDir.resolve("auth-cell");
        Files.createDirectories(authDir);
        String secret = "playwright-iam-test-secret-at-least-32-bytes";
        SiteConfig authConfig = new SiteConfig("ui-auth-cell", "127.0.0.1", 0, authDir, true, null)
                .withAuth(true, secret, null, null, "https://idp.ui.local", "datasheet-ui");

        List<String> authPageErrors = new ArrayList<>();
        try (SiteEngineServer authServer = new SiteEngineServer(authConfig);
             BrowserContext authContext = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            authServer.start();
            Page authPage = authContext.newPage();
            authPage.onPageError(err -> authPageErrors.add("pageerror: " + err));
            authPage.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    authPageErrors.add("console.error: " + msg.text());
                }
            });

            String authBaseUrl = "http://127.0.0.1:" + authServer.getActualPort();
            authPage.navigate(authBaseUrl + "/");

            // Unauthenticated visitor immediately sees the IAM login modal without triggering 401 console errors
            assertThat(authPage.locator("#auth-modal")).isVisible();
            assertThat(authPage.locator("#auth-status-summary")).containsText("Yes (Bearer JWT)");
            assertThat(authPage.locator("#auth-modal-status")).containsText("Authentication required");

            String token = JwtVerifier.signHs256(secret, Map.of(
                    "sub", "ui-admin",
                    "iss", "https://idp.ui.local",
                    "aud", "datasheet-ui",
                    "exp", Instant.now().getEpochSecond() + 600,
                    "roles", List.of("admin")));
            authPage.locator("#auth-token-input").fill(token);
            authPage.locator("#auth-save-btn").click();

            assertThat(authPage.locator("#auth-modal")).not().isVisible();
            assertThat(authPage.locator("#auth-status-btn")).containsText("ui-admin");
            assertThat(authPage.locator("#workspace-empty-view")).isVisible();
            assertThat(authPage.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
            authPage.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            assertThat(authPage.locator("#grid-title")).hasText("inventory / Inventory");
            assertThat(authPage.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            assertThat(authPage.locator("#stream-status-pill")).containsText("Live: WS");

            assertTrue(authPageErrors.isEmpty(), "Unexpected IAM browser errors: " + authPageErrors);
        }
    }

    @Test
    void togglesSidebarToMaximiseAndRestoreGridArea() {
        Locator appShell = page.locator("#app-shell");
        Locator sidebar = page.locator("#sidebar");
        Locator workspace = page.locator(".workspace");
        Locator toggleBtn = page.locator("#sidebar-toggle-btn");
        Locator locBar = page.locator(".location-bar");
        Locator backBtn = page.locator("#loc-back-btn");

        assertThat(sidebar).isVisible();
        assertThat(toggleBtn).isVisible();
        assertThat(toggleBtn).hasAttribute("aria-expanded", "true");
        BoundingBox initialWorkspaceBox = workspace.boundingBox();
        assertNotNull(initialWorkspaceBox);
        assertEquals(1150.0, initialWorkspaceBox.width, 1.0);

        // Toggle tab sits aligned with .location-bar and clears #loc-back-btn when expanded
        BoundingBox expandedToggleBox = requireBoundingBox(toggleBtn);
        BoundingBox expandedLocBarBox = requireBoundingBox(locBar);
        BoundingBox expandedBackBtnBox = requireBoundingBox(backBtn);
        assertTrue(expandedToggleBox.y >= expandedLocBarBox.y
                        && expandedToggleBox.y + expandedToggleBox.height <= expandedLocBarBox.y + expandedLocBarBox.height,
                "Expected expanded sidebar toggle tab within .location-bar vertically: toggle=" + expandedToggleBox + ", locBar=" + expandedLocBarBox);
        assertEquals(expandedLocBarBox.y + expandedLocBarBox.height / 2.0,
                expandedToggleBox.y + expandedToggleBox.height / 2.0,
                4.0,
                "Expected expanded sidebar toggle tab vertically centered with .location-bar");
        assertTrue(expandedToggleBox.x + expandedToggleBox.width <= expandedBackBtnBox.x,
                "Expected expanded sidebar toggle tab to clear #loc-back-btn: toggle=" + expandedToggleBox + ", backBtn=" + expandedBackBtnBox);

        // Collapse sidebar to maximise grid area
        toggleBtn.click();
        assertThat(appShell).hasClass(Pattern.compile(".*sidebar-collapsed.*"));
        assertThat(sidebar).not().isVisible();
        assertThat(toggleBtn).isVisible();
        assertThat(toggleBtn).hasAttribute("aria-expanded", "false");
        BoundingBox maximisedWorkspaceBox = workspace.boundingBox();
        assertNotNull(maximisedWorkspaceBox);
        assertEquals(1440.0, maximisedWorkspaceBox.width, 1.0);

        // Toggle tab remains aligned with .location-bar and clears #loc-back-btn when collapsed
        BoundingBox collapsedToggleBox = requireBoundingBox(toggleBtn);
        BoundingBox collapsedLocBarBox = requireBoundingBox(locBar);
        BoundingBox collapsedBackBtnBox = requireBoundingBox(backBtn);
        assertTrue(collapsedToggleBox.y >= collapsedLocBarBox.y
                        && collapsedToggleBox.y + collapsedToggleBox.height <= collapsedLocBarBox.y + collapsedLocBarBox.height,
                "Expected collapsed sidebar toggle tab within .location-bar vertically: toggle=" + collapsedToggleBox + ", locBar=" + collapsedLocBarBox);
        assertEquals(collapsedLocBarBox.y + collapsedLocBarBox.height / 2.0,
                collapsedToggleBox.y + collapsedToggleBox.height / 2.0,
                4.0,
                "Expected collapsed sidebar toggle tab vertically centered with .location-bar");
        assertTrue(collapsedToggleBox.x + collapsedToggleBox.width <= collapsedBackBtnBox.x,
                "Expected collapsed sidebar toggle tab to clear #loc-back-btn: toggle=" + collapsedToggleBox + ", backBtn=" + collapsedBackBtnBox);

        // Reload preserves maximised grid state
        page.reload();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(appShell).hasClass(Pattern.compile(".*sidebar-collapsed.*"));
        assertThat(sidebar).not().isVisible();
        assertThat(toggleBtn).hasAttribute("aria-expanded", "false");

        // Restore sidebar to normal size
        toggleBtn.click();
        assertThat(appShell).not().hasClass(Pattern.compile(".*sidebar-collapsed.*"));
        assertThat(sidebar).isVisible();
        assertThat(toggleBtn).hasAttribute("aria-expanded", "true");
        BoundingBox restoredWorkspaceBox = workspace.boundingBox();
        assertNotNull(restoredWorkspaceBox);
        assertEquals(1150.0, restoredWorkspaceBox.width, 1.0);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void combinesRowNumberOperationsAndAddColumnInCompactAnchoredLeftView() throws Exception {
        // Seed a wide table with 10 data columns so horizontal scrolling is required
        Path dbPath = tempDir.resolve("datasheets/default/db/inventory.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE WideLedger (
                        id INTEGER PRIMARY KEY,
                        col_a TEXT,
                        col_b TEXT,
                        col_c TEXT,
                        col_d TEXT,
                        col_e TEXT,
                        col_f TEXT,
                        col_g TEXT,
                        col_h TEXT,
                        col_i TEXT
                    )
                    """);
            st.execute("INSERT INTO WideLedger VALUES (1, 'A1', 'B1', 'C1', 'D1', 'E1', 'F1', 'G1', 'H1', 'I1')");
            st.execute("INSERT INTO WideLedger VALUES (2, 'A2', 'B2', 'C2', 'D2', 'E2', 'F2', 'G2', 'H2', 'I2')");
        }

        page.reload();
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("WideLedger")).click();
        assertThat(page.locator("#grid-title")).hasText("inventory / WideLedger");

        // Verify no right-side add-column or row-action columns exist: 1 left control column + 10 data columns = 11 headers
        assertThat(page.locator("#grid-head tr.header-row th")).hasCount(11);
        assertThat(page.locator("#grid-head tr.header-row th.th-add-col")).hasCount(0);
        assertThat(page.locator("#grid-body td.td-add-col-spacer")).hasCount(0);

        Locator gridContainer = page.locator("#grid-container");
        Locator leftHeader = page.locator("#grid-head tr.header-row th.row-gutter-th");
        Locator leftFilter = page.locator("#grid-head tr.filter-row th.row-gutter-th");
        Locator leftRow1 = page.locator("#grid-body tr").nth(0).locator("td.row-gutter-td");
        Locator colAHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("col_a"));

        // Verify Add Column button, checkbox, row number, and row delete button are all combined inside the compact left-side view
        assertThat(leftHeader.locator("button.btn-add-col-header")).isVisible();
        assertThat(leftRow1.locator("input.row-select-cb")).isVisible();
        assertThat(leftRow1).hasText("1");
        assertThat(leftRow1.locator("button.btn-danger-mini")).isVisible();

        BoundingBox containerBox = gridContainer.boundingBox();
        BoundingBox leftHeaderBoxBefore = leftHeader.boundingBox();
        BoundingBox leftFilterBoxBefore = leftFilter.boundingBox();
        BoundingBox leftRow1BoxBefore = leftRow1.boundingBox();
        BoundingBox colABoxBefore = colAHeader.boundingBox();
        assertNotNull(containerBox);
        assertNotNull(leftHeaderBoxBefore);
        assertNotNull(leftFilterBoxBefore);
        assertNotNull(leftRow1BoxBefore);
        assertNotNull(colABoxBefore);

        assertTrue(leftHeaderBoxBefore.width <= 86.0,
                "Expected compact left-side view width <= 86px, got " + leftHeaderBoxBefore.width);
        assertEquals(containerBox.x, leftHeaderBoxBefore.x, 1.5);
        assertEquals(containerBox.x, leftRow1BoxBefore.x, 1.5);

        // Clicking + Col inside the left-side header opens Add Column modal and adds a column
        leftHeader.locator("button.btn-add-col-header").click();
        assertThat(page.locator("#add-column-modal")).isVisible();
        page.locator("#add-col-name").fill("col_j");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).not().isVisible();
        assertThat(page.locator("#grid-head tr.header-row th")).hasCount(12);
        assertThat(page.locator("#grid-head tr.header-row")).containsText("col_j");

        // Scroll the grid horizontally: data columns scroll left while left-side view stays anchored
        Number scrollLeft = (Number) gridContainer.evaluate("""
                el => {
                    el.scrollLeft = 360;
                    return el.scrollLeft;
                }
                """);
        assertNotNull(scrollLeft);
        assertTrue(scrollLeft.doubleValue() > 100.0, "Expected horizontal scrollLeft > 100, got " + scrollLeft);

        BoundingBox leftHeaderBoxAfter = leftHeader.boundingBox();
        BoundingBox leftFilterBoxAfter = leftFilter.boundingBox();
        BoundingBox leftRow1BoxAfter = leftRow1.boundingBox();
        BoundingBox colABoxAfter = colAHeader.boundingBox();
        assertNotNull(leftHeaderBoxAfter);
        assertNotNull(leftFilterBoxAfter);
        assertNotNull(leftRow1BoxAfter);
        assertNotNull(colABoxAfter);

        assertEquals(leftHeaderBoxBefore.x, leftHeaderBoxAfter.x, 1.5);
        assertEquals(leftFilterBoxBefore.x, leftFilterBoxAfter.x, 1.5);
        assertEquals(leftRow1BoxBefore.x, leftRow1BoxAfter.x, 1.5);
        assertTrue(colABoxAfter.x < colABoxBefore.x - 100.0,
                "Expected data column to scroll horizontally left (before=" + colABoxBefore.x + ", after=" + colABoxAfter.x + ")");

        // Blank bottom row omits delete 'x' until filled; typing reveals 'x' in the anchored left-side view to cancel/clear it
        page.locator("#add-row-btn").click();
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        Locator newRowGutter = newRow.locator("td.row-gutter-td");
        assertThat(newRowGutter.locator("button.btn-ok-mini")).isVisible();
        assertThat(newRowGutter.locator("button.btn-danger-mini")).not().isVisible();
        newRow.locator("input[data-col-name=\"col_a\"]").fill("temp");
        assertThat(newRowGutter.locator("button.btn-danger-mini")).isVisible();
        BoundingBox newRowGutterBox = newRowGutter.boundingBox();
        assertNotNull(newRowGutterBox);
        assertEquals(containerBox.x, newRowGutterBox.x, 1.5);
        newRowGutter.locator("button.btn-danger-mini").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(page.locator("#grid-body tr.new-row").first().locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();

        // Delete row 1 from the left-side view while scrolled horizontally
        page.onceDialog(Dialog::accept);
        leftRow1.locator("button.btn-danger-mini").click();
        assertThat(page.locator("#banner")).containsText("Deleted row '1'");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(1);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void keepsImplicitBlankBottomRowAndScrollsToItOnAddRow() throws Exception {
        Path dbPath = tempDir.resolve("datasheets/default/db/inventory.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE TallRoster (
                        id INTEGER PRIMARY KEY,
                        code TEXT NOT NULL,
                        note TEXT
                    )
                    """);
            for (int i = 1; i <= 30; i++) {
                st.execute("INSERT INTO TallRoster (id, code, note) VALUES (" + i + ", 'C-" + i + "', 'Row " + i + "')");
            }
        }

        page.reload();
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("TallRoster")).click();
        assertThat(page.locator("#grid-title")).hasText("inventory / TallRoster");
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        // Scroll to top of grid container so the blank bottom row is below the visible viewport
        Locator gridContainer = page.locator("#grid-container");
        gridContainer.evaluate("el => { el.scrollTop = 0; }");
        BoundingBox containerBox = gridContainer.boundingBox();
        Locator blankRow = page.locator("#grid-body tr.new-row").first();
        BoundingBox blankBoxBefore = blankRow.boundingBox();
        assertNotNull(containerBox);
        assertNotNull(blankBoxBefore);
        assertTrue(blankBoxBefore.y + blankBoxBefore.height > containerBox.y + containerBox.height,
                "Expected blank bottom row to start below visible scroll viewport (rowBottom="
                        + (blankBoxBefore.y + blankBoxBefore.height) + ", containerBottom="
                        + (containerBox.y + containerBox.height) + ")");

        // Clicking + Add Row moves display to the empty bottom row and focuses first fillable cell (skipping auto PK id)
        page.locator("#add-row-btn").click();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        Locator codeInput = blankRow.locator("input[data-col-name=\"code\"]");
        assertThat(codeInput).isFocused();

        Number scrollTopAfter = (Number) gridContainer.evaluate("el => el.scrollTop");
        assertNotNull(scrollTopAfter);
        assertTrue(scrollTopAfter.doubleValue() > 0.0, "Expected #add-row-btn to scroll grid down to blank bottom row");
        BoundingBox blankBoxAfter = blankRow.boundingBox();
        assertNotNull(blankBoxAfter);
        assertTrue(blankBoxAfter.y >= containerBox.y && blankBoxAfter.y + blankBoxAfter.height <= containerBox.y + containerBox.height + 2.0,
                "Expected blank bottom row to be scrolled into view inside #grid-container");

        // Typing into the implicit blank row spawns a fresh blank row underneath and enables commit
        codeInput.fill("C-NEW-1");
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(2);
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");

        // Pressing Escape clears the edited cell, removes the extra blank row, and keeps focus in the cell
        codeInput.press("Escape");
        assertEquals("", codeInput.inputValue());
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");
        assertThat(codeInput).isFocused();

        // Fill and commit directly without clicking + Add Row again
        codeInput.fill("C-NEW-2");
        blankRow.locator("input[data-col-name=\"note\"]").fill("Implicit insert");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);

        // Read-only table view removes blank bottom row; restoring writable brings it back
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
        page.locator("#sql-readonly").check();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#add-row-btn")).not().isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(0);

        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
        page.locator("#sql-readonly").uncheck();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#add-row-btn")).isVisible();
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void selectsMultipleRowsWithCheckboxesSelectAllClearAndDeletesSelected() {
        Locator selectAllBtn = page.locator("#select-all-rows-btn");
        Locator clearSelectedBtn = page.locator("#clear-selected-rows-btn");
        Locator deleteSelectedBtn = page.locator("#delete-selected-btn");
        Locator rowCheckboxes = page.locator("#grid-body td.row-gutter-td input.row-select-cb");

        assertThat(selectAllBtn).isVisible();
        assertThat(selectAllBtn).hasText("Select all");
        assertThat(selectAllBtn).isEnabled();
        assertThat(clearSelectedBtn).isVisible();
        assertThat(clearSelectedBtn).hasText("Clear selected");
        assertThat(clearSelectedBtn).isDisabled();
        assertThat(deleteSelectedBtn).isVisible();
        assertThat(deleteSelectedBtn).hasText("Delete selected");
        assertThat(deleteSelectedBtn).isDisabled();
        assertThat(rowCheckboxes).hasCount(4);

        // Select two individual rows via left-side checkboxes
        rowCheckboxes.nth(0).check();
        rowCheckboxes.nth(2).check();
        assertThat(clearSelectedBtn).isEnabled();
        assertThat(deleteSelectedBtn).isEnabled();
        assertThat(deleteSelectedBtn).hasText("Delete selected (2)");
        assertThat(page.locator("#grid-body tr").nth(0)).hasClass(Pattern.compile(".*row-multi-selected.*"));
        assertThat(page.locator("#grid-body tr").nth(2)).hasClass(Pattern.compile(".*row-multi-selected.*"));

        // Clear selected unchecks all rows and disables selection actions
        clearSelectedBtn.click();
        assertThat(clearSelectedBtn).isDisabled();
        assertThat(deleteSelectedBtn).isDisabled();
        assertThat(deleteSelectedBtn).hasText("Delete selected");
        assertThat(rowCheckboxes.nth(0)).not().isChecked();
        assertThat(rowCheckboxes.nth(2)).not().isChecked();

        // Select all checks every visible row
        selectAllBtn.click();
        assertThat(selectAllBtn).isDisabled();
        assertThat(clearSelectedBtn).isEnabled();
        assertThat(deleteSelectedBtn).hasText("Delete selected (4)");
        for (int i = 0; i < 4; i++) {
            assertThat(rowCheckboxes.nth(i)).isChecked();
        }

        // Uncheck first and fourth rows, leaving rows 2 & 3 selected, then Delete selected
        rowCheckboxes.nth(0).uncheck();
        rowCheckboxes.nth(3).uncheck();
        assertThat(selectAllBtn).isEnabled();
        assertThat(deleteSelectedBtn).hasText("Delete selected (2)");

        String keptSku1 = page.locator("#grid-body tr").nth(0).locator("input[data-col-name=\"sku\"]").inputValue();
        String keptSku4 = page.locator("#grid-body tr").nth(3).locator("input[data-col-name=\"sku\"]").inputValue();

        page.onceDialog(Dialog::accept);
        deleteSelectedBtn.click();
        assertThat(page.locator("#banner")).containsText("Deleted 2 selected rows from Inventory.");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);
        assertThat(clearSelectedBtn).isDisabled();
        assertThat(deleteSelectedBtn).isDisabled();
        assertEquals(List.of(keptSku1, keptSku4), visibleCellValues("sku"));

        // Reload to confirm persistence in SQLite
        page.reload();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertEquals(List.of(keptSku1, keptSku4), visibleCellValues("sku"));

        // Read-only view hides multi-row selection controls and row checkboxes
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
        page.locator("#sql-readonly").check();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#row-selection-controls")).not().isVisible();
        assertThat(rowCheckboxes).hasCount(0);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void managesPendingInsertCancelButtonAcrossSingleAndMultipleRows() {
        Locator newRows = page.locator("#grid-body tr.new-row");

        // Initially: 1 blank bottom row, no delete 'x' button on it
        assertThat(newRows).hasCount(1);
        assertThat(newRows.first().locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();

        // Fill first pending row -> its 'x' button appears, and a fresh blank row without 'x' appears below
        Locator row1 = newRows.nth(0);
        row1.locator("input[data-col-name=\"sku\"]").fill("SKU-3001");
        row1.locator("input[data-col-name=\"name\"]").fill("Multi Row One");
        row1.locator("input[data-col-name=\"category\"]").fill("Hardware");
        row1.locator("input[data-col-name=\"price\"]").fill("12");
        row1.locator("input[data-col-name=\"stock\"]").fill("10");
        row1.locator("input[data-col-name=\"status\"]").fill("Active");

        assertThat(newRows).hasCount(2);
        assertThat(row1.locator("td.row-gutter-td button.btn-danger-mini")).isVisible();
        assertThat(newRows.nth(1).locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();

        // Clicking 'x' on the single filled row clears it back to 1 clean blank bottom row without 'x'
        row1.locator("td.row-gutter-td button.btn-danger-mini").click();
        assertThat(newRows).hasCount(1);
        assertThat(newRows.first().locator("input[data-col-name=\"sku\"]")).hasValue("");
        assertThat(newRows.first().locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();

        // Fill three pending rows -> each filled row has 'x', bottom blank row has no 'x'
        Locator pending1 = newRows.nth(0);
        pending1.locator("input[data-col-name=\"sku\"]").fill("SKU-3001");
        pending1.locator("input[data-col-name=\"name\"]").fill("Multi Row One");
        pending1.locator("input[data-col-name=\"category\"]").fill("Hardware");
        pending1.locator("input[data-col-name=\"price\"]").fill("12");
        pending1.locator("input[data-col-name=\"stock\"]").fill("10");
        pending1.locator("input[data-col-name=\"status\"]").fill("Active");

        Locator pending2 = newRows.nth(1);
        pending2.locator("input[data-col-name=\"sku\"]").fill("SKU-3002");
        pending2.locator("input[data-col-name=\"name\"]").fill("Multi Row Two");
        pending2.locator("input[data-col-name=\"category\"]").fill("Hardware");
        pending2.locator("input[data-col-name=\"price\"]").fill("22");
        pending2.locator("input[data-col-name=\"stock\"]").fill("20");
        pending2.locator("input[data-col-name=\"status\"]").fill("Active");

        Locator pending3 = newRows.nth(2);
        pending3.locator("input[data-col-name=\"sku\"]").fill("SKU-3003");
        pending3.locator("input[data-col-name=\"name\"]").fill("Multi Row Three");
        pending3.locator("input[data-col-name=\"category\"]").fill("Hardware");
        pending3.locator("input[data-col-name=\"price\"]").fill("32");
        pending3.locator("input[data-col-name=\"stock\"]").fill("30");
        pending3.locator("input[data-col-name=\"status\"]").fill("Active");

        assertThat(newRows).hasCount(4);
        assertThat(newRows.nth(3).locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (3)");

        // Clicking 'x' on the middle (non-bottom) pending row removes that row while keeping the others
        newRows.nth(1).locator("td.row-gutter-td button.btn-danger-mini").click();
        assertThat(newRows).hasCount(3);
        assertThat(newRows.nth(0).locator("input[data-col-name=\"sku\"]")).hasValue("SKU-3001");
        assertThat(newRows.nth(1).locator("input[data-col-name=\"sku\"]")).hasValue("SKU-3003");
        assertThat(newRows.nth(2).locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (2)");

        // Commit remaining pending inserts via Commit Changes
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 2 row(s)");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(6);
        assertThat(newRows).hasCount(1);
        assertThat(newRows.first().locator("td.row-gutter-td button.btn-danger-mini")).not().isVisible();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");

        List<String> skusAfterCommit = visibleCellValues("sku");
        assertTrue(skusAfterCommit.contains("SKU-3001"));
        assertTrue(skusAfterCommit.contains("SKU-3003"));
        assertFalse(skusAfterCommit.contains("SKU-3002"));

        // Reload to confirm both inserted rows persisted in SQLite
        page.reload();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(6);
        List<String> skusReloaded = visibleCellValues("sku");
        assertTrue(skusReloaded.contains("SKU-3001"));
        assertTrue(skusReloaded.contains("SKU-3003"));
        assertFalse(skusReloaded.contains("SKU-3002"));

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void arrangesMultiSortedColumnsSideBySideLeftToRightInPrecedenceOrder() {
        Locator arrangeBtn = page.locator("#arrange-sort-cols-btn");
        assertThat(arrangeBtn).isVisible();
        assertThat(arrangeBtn).isDisabled();

        Locator statusHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("status"));
        Locator priceHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("price"));
        Locator categoryHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("category"));

        // 1 sorted column -> button stays disabled
        statusHeader.click();
        assertThat(arrangeBtn).isDisabled();

        // 2 sorted columns (status=1, price=2) -> button becomes enabled
        priceHeader.click();
        assertThat(arrangeBtn).isEnabled();
        assertEquals(
                List.of("id (PK)", "sku", "name", "category", "price", "stock", "status"),
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        // Click Arrange sorted -> sorted columns move side-by-side on the left in precedence order
        arrangeBtn.click();

        List<String> expectedHeaders1 = List.of("status", "price", "id (PK)", "sku", "name", "category", "stock");
        assertEquals(expectedHeaders1,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        List<String> expectedColNames1 = List.of("status", "price", "id", "sku", "name", "category", "stock");
        assertEquals(
                List.of("Filter status", "Filter price", "Filter id", "Filter sku", "Filter name", "Filter category", "Filter stock"),
                page.locator("#grid-head tr.filter-row input.col-filter-input").evaluateAll(
                        "els => els.map(e => e.getAttribute('aria-label'))"));
        assertEquals(
                List.of("status", "price", "sku", "name", "category", "stock"),
                page.locator("#grid-body tr:not(.new-row)").first().locator("input[data-col-name]").evaluateAll(
                        "els => els.map(e => e.dataset.colName)"));
        assertThat(page.locator("#grid-body tr:not(.new-row)").first().locator("td").nth(3).locator("input"))
                .hasCount(0);
        assertEquals(
                expectedColNames1,
                page.locator("#grid-body tr.new-row").first().locator("input[data-col-name]").evaluateAll(
                        "els => els.map(e => e.dataset.colName)"));

        // Verify leftmost cells in the first data row contain the corresponding status and price values
        Locator firstDataRowTds = page.locator("#grid-body tr:not(.new-row)").first().locator("td");
        assertThat(firstDataRowTds.nth(1).locator("input")).hasValue(visibleCellValues("status").getFirst());
        assertThat(firstDataRowTds.nth(2).locator("input")).hasValue(visibleCellValues("price").getFirst());

        // Change sort precedence: add category (3), then cycle status (DESC -> off) leaving price=1, category=2
        categoryHeader.click();
        statusHeader.click(); // status DESC
        statusHeader.click(); // status off
        assertThat(arrangeBtn).isEnabled();

        arrangeBtn.click();
        assertEquals(
                List.of("price", "category", "status", "id (PK)", "sku", "name", "stock"),
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        // Clearing sorts drops active sorts below 2 and disables the button again
        page.locator("#clear-filters-btn").click();
        assertThat(arrangeBtn).isDisabled();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void preservesSortFilterAndSearchStateWhenSwitchingBetweenDatasourceViews() {
        // 1. On inventory / Inventory: sort by price DESC, apply column filter and global search
        Locator priceHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("price"));
        priceHeader.click(); // ASC
        priceHeader.click(); // DESC (250, 120, 80, 45)
        assertEquals(List.of("250", "120", "80", "45"), visibleCellValues("price"));

        Locator catFilter = page.locator("#grid-head tr.filter-row input[data-col-name=\"category\"]");
        catFilter.fill("Electronics");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);

        page.locator("#grid-search-input").fill("SKU");
        List<String> expectedSortedFilteredPrices = visibleCellValues("price");
        assertEquals(List.of("120", "80"), expectedSortedFilteredPrices);

        // 2. Switch to site:system / Datasources view and verify it has clean independent view state
        page.locator(".nav-section-toggle[data-section-key=\"system\"]").click();
        assertThat(page.locator("#system-nav")).isVisible();
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasources\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasources");
        assertThat(page.locator("#grid-search-input")).hasValue("");

        // 3. Switch back to inventory / Inventory -> sort order, column filter, and global search are restored!
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");

        Locator restoredPriceHeader = page.locator("#grid-head tr.header-row th.sortable-col",
                new Page.LocatorOptions().setHasText("price"));
        assertThat(restoredPriceHeader).hasClass(Pattern.compile(".*is-sorted.*"));
        assertThat(restoredPriceHeader.locator(".sort-glyph")).hasText("▼");
        assertThat(page.locator("#grid-search-input")).hasValue("SKU");
        assertThat(page.locator("#grid-head tr.filter-row input[data-col-name=\"category\"]")).hasValue("Electronics");
        assertEquals(expectedSortedFilteredPrices, visibleCellValues("price"));

        // Clear all restores all 4 rows cleanly
        page.locator("#clear-filters-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsCompositeForeignKeyTableAndPopulatesGridWithAutomaticFkLookupPickers() {
        // 1. Create parent table 'Teams' with composite PK (org_id, team_code) via UI Create Table modal
        page.locator("#sql-nav button[title=\"Create a new table in inventory\"]").click();
        assertThat(page.locator("#table-modal")).isVisible();
        page.locator("#table-name-input").fill("Teams");

        // Configure columns: org_id (STRING PK), team_code (STRING PK), team_name (STRING)
        Locator colRows = page.locator("#table-columns-list .col-spec-row");
        colRows.nth(0).locator(".col-name").fill("org_id");
        colRows.nth(0).locator(".col-type-select").selectOption("STRING");
        colRows.nth(0).locator(".col-ai").uncheck();

        colRows.nth(1).locator(".col-name").fill("team_code");
        colRows.nth(1).locator(".col-pk").check();

        page.locator("#table-add-col-btn").click();
        colRows.nth(2).locator(".col-name").fill("team_name");
        colRows.nth(2).locator(".col-nullable").uncheck();

        page.locator("#table-create-submit").click();
        assertThat(page.locator("#table-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / Teams");

        // Insert two team rows via Grid pending insert
        Locator newTeamRow = page.locator("#grid-body tr.new-row").first();
        newTeamRow.locator("input[data-col-name=\"org_id\"]").fill("ORG-A");
        newTeamRow.locator("input[data-col-name=\"team_code\"]").fill("CORE");
        newTeamRow.locator("input[data-col-name=\"team_name\"]").fill("Core Platform");

        Locator newTeamRow2 = page.locator("#grid-body tr.new-row").nth(1);
        newTeamRow2.locator("input[data-col-name=\"org_id\"]").fill("ORG-B");
        newTeamRow2.locator("input[data-col-name=\"team_code\"]").fill("DATA");
        newTeamRow2.locator("input[data-col-name=\"team_name\"]").fill("Data Engineering");

        page.locator("#commit-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);

        // 2. Create child table 'Members' with composite FK -> Teams(org_id, team_code) ON DELETE CASCADE via UI
        page.locator("#sql-nav button[title=\"Create a new table in inventory\"]").click();
        assertThat(page.locator("#table-modal")).isVisible();
        page.locator("#table-name-input").fill("Members");

        Locator memCols = page.locator("#table-columns-list .col-spec-row");
        // id (INTEGER PK AutoInc), name (STRING NOT NULL) already present
        page.locator("#table-add-col-btn").click();
        memCols.nth(2).locator(".col-name").fill("org_id");
        memCols.nth(2).locator(".col-type-select").selectOption("STRING");
        memCols.nth(2).locator(".col-nullable").uncheck();

        page.locator("#table-add-col-btn").click();
        memCols.nth(3).locator(".col-name").fill("team_code");
        memCols.nth(3).locator(".col-type-select").selectOption("STRING");
        memCols.nth(3).locator(".col-nullable").uncheck();

        page.locator("#table-add-fk-btn").click();
        Locator fkRow = page.locator("#table-fks-list .fk-spec-row").first();
        fkRow.locator(".fk-ref-table").selectOption("Teams");
        fkRow.locator(".fk-on-delete").selectOption("CASCADE");
        Locator firstPair = fkRow.locator(".fk-pair-row").nth(0);
        firstPair.locator(".fk-local-col").selectOption("org_id");
        firstPair.locator(".fk-ref-col").selectOption("org_id");

        fkRow.locator(".fk-add-pair-btn").click();
        Locator secondPair = fkRow.locator(".fk-pair-row").nth(1);
        secondPair.locator(".fk-local-col").selectOption("team_code");
        secondPair.locator(".fk-ref-col").selectOption("team_code");

        page.locator("#table-create-submit").click();
        try {
            assertThat(page.locator("#table-modal")).not().isVisible();
        } catch (AssertionError err) {
            throw new AssertionError(err.getMessage() + " | tableCreateError=" + page.locator("#table-create-error").textContent() + " | banner=" + page.locator("#banner").textContent(), err);
        }
        assertThat(page.locator("#grid-title")).hasText("inventory / Members");

        // 3. Verify Schema modal lists the composite FK
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-fks-list .fk-card")).hasCount(1);
        assertThat(page.locator("#schema-fks-list .fk-card")).containsText("Teams(org_id, team_code)");
        page.locator("#schema-modal-close").click();

        // 4. Use automatic composite FK searchable lookup picker in Grid pending row!
        Locator memberNewRow = page.locator("#grid-body tr.new-row").first();
        memberNewRow.locator("input[data-col-name=\"name\"]").fill("Ada Lovelace");

        Locator teamPickerBtn = memberNewRow.locator("button.lookup-picker-btn[aria-label=\"Lookup options for team_code\"]");
        assertThat(teamPickerBtn).isVisible();
        teamPickerBtn.click();

        Locator dropdown = page.locator(".lookup-dropdown");
        assertThat(dropdown).isVisible();
        dropdown.locator(".lookup-search-input").fill("Data Engineering");
        assertThat(dropdown.locator(".lookup-option-item")).hasCount(1);
        dropdown.locator(".lookup-option-item").first().click();

        // Both sibling composite FK columns (org_id and team_code) must be populated automatically!
        assertThat(memberNewRow.locator("input[data-col-name=\"team_code\"]")).hasValue("DATA");
        assertThat(memberNewRow.locator("input[data-col-name=\"org_id\"]")).hasValue("ORG-B");

        page.locator("#commit-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(1);
        assertEquals(List.of("ORG-B"), visibleCellValues("org_id"));
        assertEquals(List.of("DATA"), visibleCellValues("team_code"));

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsSingleColumnForeignKeyTableUsingDropdownColumnSelectors() {
        page.locator("#sql-nav button[title=\"Create a new table in inventory\"]").click();
        assertThat(page.locator("#table-modal")).isVisible();
        page.locator("#table-name-input").fill("StockAdjustments");

        // Add FK row first, then add/edit local column to verify live local-column dropdown syncing
        page.locator("#table-add-fk-btn").click();
        Locator fkRow = page.locator("#table-fks-list .fk-spec-row").first();
        Locator localSel = fkRow.locator(".fk-pair-row").first().locator(".fk-local-col");
        Locator refTableSel = fkRow.locator(".fk-ref-table");
        Locator refColSel = fkRow.locator(".fk-pair-row").first().locator(".fk-ref-col");

        // Initially only default columns ("id", "name") are in the local-column dropdown
        assertThat(localSel.locator("option[value=\"id\"]")).hasCount(1);
        assertThat(localSel.locator("option[value=\"name\"]")).hasCount(1);

        page.locator("#table-add-col-btn").click();
        Locator cols = page.locator("#table-columns-list .col-spec-row");
        cols.nth(2).locator(".col-name").fill("item_id");
        cols.nth(2).locator(".col-type-select").selectOption("INTEGER");
        cols.nth(2).locator(".col-nullable").uncheck();

        page.locator("#table-add-col-btn").click();
        cols.nth(3).locator(".col-name").fill("backup_item_id");
        cols.nth(3).locator(".col-type-select").selectOption("INTEGER");

        // Live sync makes "item_id" selectable immediately in the FK local column dropdown
        localSel.selectOption("item_id");
        assertThat(localSel).hasValue("item_id");

        // Selecting Inventory populates its columns and auto-selects its single PK ("id")
        refTableSel.selectOption("Inventory");
        assertThat(refColSel).hasValue("id");
        assertThat(refColSel.locator("option[value=\"sku\"]")).hasCount(1);
        fkRow.locator(".fk-name").fill("fk_adjustments_item");

        page.locator("#table-create-submit").click();
        assertThat(page.locator("#table-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / StockAdjustments");

        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-fks-list .fk-card")).hasCount(1);
        assertThat(page.locator("#schema-fks-list .fk-card").first()).containsText("fk_adjustments_item");
        assertThat(page.locator("#schema-fks-list .fk-card").first()).containsText("(item_id) → Inventory(id)");

        // Add a second named FK via Manage Schema using the shared dropdown pair builder
        Locator schemaFkBuilder = page.locator("#schema-fk-builder .fk-spec-row");
        assertThat(schemaFkBuilder).isVisible();
        schemaFkBuilder.locator(".fk-ref-table").selectOption("Inventory");
        Locator schemaPair = schemaFkBuilder.locator(".fk-pair-row").first();
        schemaPair.locator(".fk-local-col").selectOption("backup_item_id");
        assertThat(schemaPair.locator(".fk-ref-col")).hasValue("id");
        page.locator("#schema-fk-name").fill("fk_adjustments_backup");
        page.locator("#schema-fk-add-btn").click();

        assertThat(page.locator("#schema-fks-list .fk-card")).hasCount(2);
        assertThat(page.locator("#schema-fks-list .fk-card[data-fk-name=\"fk_adjustments_backup\"]"))
                .containsText("(backup_item_id) → Inventory(id)");
        page.locator("#schema-modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void configuresManualStaticAndCodeLookupsInSchemaModalAndSelectsInGrid() {
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        page.locator("#schema-tab-btn-lookups").click();
        assertThat(page.locator("#schema-tab-lookups")).isVisible();

        // 1. Configure CODE lookup (InventoryQuotePlugin) on Inventory.status
        page.locator("#schema-lkp-column").selectOption("status");
        page.locator("#schema-lkp-type").selectOption("CODE");
        page.locator("#schema-lkp-plugin").fill("InventoryQuotePlugin");
        page.locator("#schema-lkp-preview-btn").click();
        assertThat(page.locator("#schema-lkp-preview-box")).containsText("ACTIVE");
        assertThat(page.locator("#schema-lkp-preview-box")).containsText("BACKORDER");

        page.locator("#schema-lkp-save-btn").click();
        assertThat(page.locator("#schema-lookups-list")).containsText("InventoryQuotePlugin");

        // 2. Configure STATIC lookup on Inventory.category
        page.locator("#schema-lkp-column").selectOption("category");
        page.locator("#schema-lkp-type").selectOption("STATIC");
        page.locator("#schema-lkp-static-text").fill("Hardware|Hardware Gear\nCloud|Cloud SaaS");
        page.locator("#schema-lkp-save-btn").click();
        assertThat(page.locator("#schema-lookups-list .lookup-card")).hasCount(2);

        page.locator("#schema-modal-close").click();

        // 3. Pick CODE lookup option directly inside Grid cell
        Locator firstRow = page.locator("#grid-body tr:not(.new-row)").first();
        Locator statusPicker = firstRow.locator("button.lookup-picker-btn[aria-label=\"Lookup options for status\"]");
        assertThat(statusPicker).isVisible();
        statusPicker.click();

        Locator dropdown = page.locator(".lookup-dropdown");
        assertThat(dropdown).isVisible();
        dropdown.locator(".lookup-option-item", new Locator.LocatorOptions().setHasText("BACKORDER")).click();
        assertThat(firstRow.locator("input[data-col-name=\"status\"]")).hasValue("BACKORDER");

        // Column filter input for category/status receives datalist binding
        assertThat(page.locator("#grid-head tr.filter-row input[data-col-name=\"category\"]"))
                .hasAttribute("list", Pattern.compile("dl-.*category.*"));

        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void managesSchemaMigrationsAuditPruneAndRevertWithDataRestoreInSchemaModal() {
        // 1. Add a nullable column 'temp_note' and populate values on existing rows
        page.locator("#add-column-btn").click();
        page.locator("#add-col-name").fill("temp_note");
        page.locator("#add-col-type").selectOption("STRING");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).not().isVisible();

        Locator dataRows = page.locator("#grid-body tr:not(.new-row)");
        dataRows.nth(0).locator("input[data-col-name=\"temp_note\"]").fill("keep-alpha");
        dataRows.nth(1).locator("input[data-col-name=\"temp_note\"]").fill("keep-beta");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 2 row update(s)");

        // 2. Open Schema Modal -> Drop 'temp_note' column
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        page.onceDialog(Dialog::accept);
        page.locator("#schema-columns-list .schema-col-row[data-column-name=\"temp_note\"] button",
                new Page.LocatorOptions().setHasText("Drop")).click();
        assertThat(page.locator("#schema-columns-list .schema-col-row[data-column-name=\"temp_note\"]")).hasCount(0);

        // 3. Switch to Migrations & Audit tab -> see archived DROP_COLUMN changeSet and click Revert (Restore)
        page.locator("#schema-tab-btn-migrations").click();
        assertThat(page.locator("#schema-tab-migrations")).isVisible();

        Locator dropCard = page.locator("#schema-mig-history-list .migration-card",
                new Page.LocatorOptions().setHasText("DROP_COLUMN")).first();
        assertThat(dropCard).isVisible();
        assertThat(dropCard).containsText("Archived");
        page.onceDialog(Dialog::accept);
        dropCard.locator("button", new Locator.LocatorOptions().setHasText("Revert (Restore)")).click();

        // Audit immediately flags REVERSION_DATA_LOSS_RISK & restored row count banner appears
        assertThat(page.locator("#schema-mig-audit-summary")).containsText("BLOCKED");
        assertThat(page.locator("#schema-mig-audit-issues")).containsText("REVERSION_DATA_LOSS_RISK");

        // Close modal temporarily to confirm archived data is back in Grid
        page.locator("#schema-modal-close").click();
        assertEquals("keep-alpha", dataRows.nth(0).locator("input[data-col-name=\"temp_note\"]").inputValue());
        assertEquals("keep-beta", dataRows.nth(1).locator("input[data-col-name=\"temp_note\"]").inputValue());

        // 4. Re-open Migrations tab, click Prune Reversions & Export Clean XML
        page.locator("#manage-schema-btn").click();
        page.locator("#schema-tab-btn-migrations").click();
        page.onceDialog(Dialog::dismiss);
        page.locator("#schema-mig-prune-btn").click();
        assertThat(page.locator("#schema-mig-audit-summary")).containsText("BLOCKED");

        page.onceDialog(Dialog::accept);
        page.locator("#schema-mig-prune-btn").click();
        assertThat(page.locator("#schema-mig-audit-summary")).containsText("SAFE TO DEPLOY");

        page.locator("#schema-mig-export-dialect").selectOption("postgresql");
        page.locator("#schema-mig-export-btn").click();
        assertThat(page.locator("#schema-mig-xml-preview")).isVisible();
        String exportedXml = page.locator("#schema-mig-xml-preview").innerText();
        assertTrue(exportedXml.contains("<databaseChangeLog"));
        assertFalse(exportedXml.contains("<dropColumn"));

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void browserLocationBarReflectsDisplayedResourceAndNavigatesViaDsUris() {
        Locator locationInput = page.locator("#ds-location-input");
        Locator locationForm = page.locator("#ds-location-form");
        Locator backBtn = page.locator("#loc-back-btn");
        Locator forwardBtn = page.locator("#loc-forward-btn");
        Locator homeBtn = page.locator("#loc-home-btn");

        // 1. Initial resource displays its ds:// URI in the location blank and populates autocomplete datalist
        assertThat(locationInput).isVisible();
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/inventory/Inventory");
        assertThat(backBtn).isDisabled();
        assertThat(forwardBtn).isDisabled();

        Object rawDatalist = page.locator("#ds-location-datalist option")
                .evaluateAll("els => els.map(o => o.value)");
        assertInstanceOf(List.class, rawDatalist);
        List<String> datalistValues = ((List<?>) rawDatalist)
                .stream()
                .map(String::valueOf)
                .toList();
        assertTrue(datalistValues.contains("ds://ui-test-site/datasheets/default"),
                "Expected default datasheet URI in datalist: " + datalistValues);
        assertTrue(datalistValues.contains("ds://ui-test-site/datasheets/default/inventory/Inventory"),
                "Expected Inventory table URI in datalist: " + datalistValues);
        assertTrue(datalistValues.contains("ds://ui-test-site/datasheets/default/site:system/Endpoints"),
                "Expected Endpoints URI in datalist: " + datalistValues);

        // 2. Clicking another sidebar resource updates the location blank and enables Back history
        page.locator("#git-nav .nav-item[data-nav-key=\"git:code:Commits\"]").click();
        assertThat(page.locator("#grid-title")).hasText("git:code / Commits");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Commits");
        assertThat(backBtn).isEnabled();
        assertThat(forwardBtn).isDisabled();

        // 3. Navigating by typing a ds:// URI (ControlOrMeta+L focus + Enter) opens the target resource
        page.keyboard().press("ControlOrMeta+l");
        assertThat(locationInput).isFocused();
        locationInput.fill("ds://ui-test-site/datasheets/default/endpoints");
        locationInput.press("Enter");
        assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/site:system/Endpoints");

        // 4. Back and Forward browser history buttons move cleanly across visited URIs
        backBtn.click();
        assertThat(page.locator("#grid-title")).hasText("git:code / Commits");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Commits");
        assertThat(forwardBtn).isEnabled();

        backBtn.click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/inventory/Inventory");

        forwardBtn.click();
        assertThat(page.locator("#grid-title")).hasText("git:code / Commits");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Commits");

        // 5. Pressing Escape in the location blank reverts unsaved URI edits
        locationInput.click();
        locationInput.fill("ds://ui-test-site/datasheets/default/unsaved-draft");
        locationInput.press("Escape");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Commits");

        // 6. Invalid URI highlights the location bar and shows an error banner without changing view
        locationInput.fill("not-a-valid-uri");
        page.locator("#ds-location-go-btn").click();
        assertThat(locationForm).hasClass(Pattern.compile(".*\\bis-invalid\\b.*"));
        assertThat(page.locator("#banner")).containsText("valid ds:// URI");

        locationInput.fill("ds://ui-test-site/datasheets/default/missing-ds/MissingTable");
        page.locator("#ds-location-go-btn").click();
        assertThat(locationForm).hasClass(Pattern.compile(".*\\bis-invalid\\b.*"));
        assertThat(page.locator("#banner")).containsText("was not found");

        // 7. Blank newly-created Datasheet reflects its datasheet ds:// URI, and typing ds://.../datasheets/<id> switches Datasheets
        page.locator("#new-datasheet-btn").click();
        page.locator("#ds-ws-create-id").fill("ops-ws");
        page.locator("#ds-ws-create-name").fill("Ops Workspace");
        page.locator("#ds-ws-create-submit").click();
        assertThat(page.locator("#datasheet-select")).hasValue("ops-ws");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/ops-ws");

        locationInput.fill("ds://ui-test-site/datasheets/default");
        locationInput.press("Enter");
        assertThat(page.locator("#datasheet-select")).hasValue("default");
        assertThat(page.locator("#grid-title")).hasText("git:code / Commits");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Commits");

        // 8. Scoped datasheet + resource ds:// URI switches datasheet AND opens the scoped system table
        locationInput.fill("ds://ui-test-site/datasheets/ops-ws/site:system/Datasheets");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#datasheet-select")).hasValue("ops-ws");
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasheets");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/ops-ws/site:system/Datasheets");
        assertThat(page.locator("#grid-body")).containsText("ops-ws");

        // 9. Copy and Home buttons work cleanly
        page.locator("#ds-location-copy-btn").click();
        assertThat(page.locator("#banner")).containsText("Copied ds://ui-test-site/datasheets/ops-ws/site:system/Datasheets");

        Response homeLastViewResp = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                homeBtn::click);
        assertEquals(200, homeLastViewResp.status());
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
        assertThat(page.locator("#grid-container")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("Ops Workspace");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/ops-ws");

        backBtn.click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasheets");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/ops-ws/site:system/Datasheets");

        Response forwardHomeResp = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                forwardBtn::click);
        assertEquals(200, forwardHomeResp.status());
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("Ops Workspace");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/ops-ws");

        page.reload();
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("Ops Workspace");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void locationBarOpensLocalSharedAndRemotePeerDsResourcesViaUris() throws Exception {
        Locator locationInput = page.locator("#ds-location-input");

        // 1. Share local inventory as 'local-inv' and verify location bar reflects exposed URI & card Open button works
        page.locator("#share-active-ds-btn").click();
        assertThat(page.locator("#expose-resource-modal")).isVisible();
        page.locator("#expose-resource-name").fill("local-inv");
        page.locator("#expose-submit").click();
        assertThat(page.locator("#expose-resource-modal")).not().isVisible();

        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/resources/local-inv/Inventory");

        page.locator("#git-nav .nav-item[data-nav-key=\"git:code:Branches\"]").click();
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/git:code/Branches");

        page.locator("#exposed-resources-nav .nav-item[data-resource-name=\"local-inv\"]").click();
        assertThat(page.locator("#exposed-resource-view")).isVisible();
        page.locator("#open-exposed-btn").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(locationInput).hasValue("ds://ui-test-site/datasheets/default/resources/local-inv/Inventory");

        // 2. Navigate directly via ds:// URI to a shared resource hosted on a peer Site
        Path peerDir = tempDir.resolve("peer-site");
        Files.createDirectories(peerDir);
        SiteConfig peerConfig = new SiteConfig("peer-site", "127.0.0.1", 0, peerDir, true, null);
        try (SiteEngineServer peerServer = new SiteEngineServer(peerConfig)) {
            peerServer.start();
            String peerBaseUrl = "http://127.0.0.1:" + peerServer.getActualPort();
            peerServer.getExposedResourceService().expose("peer-site",
                    new ExposedResourceRequest("peer-inv", "inventory", "Peer inventory", List.of("Inventory"), true, true, true));
            server.getSiteRegistry().register("peer-site", peerBaseUrl);

            locationInput.fill("ds://peer-site/datasheets/default/resources/peer-inv/Inventory");
            locationInput.press("Enter");

            assertThat(page.locator("#grid-title")).hasText("ds:peer-inv-Inventory / Inventory");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            assertThat(locationInput).hasValue("ds://peer-site/datasheets/default/resources/peer-inv/Inventory");
            assertThat(page.locator("#ds-nav .nav-item[data-nav-key=\"ds:peer-inv-Inventory:Inventory\"]")).isVisible();
        }

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void definitionEditorsRenderInsideMainWorkspaceNotAsModals() {
        // Verify helper that an editor panel lives inline inside <main class="workspace">, is non-fixed,
        // does not overlay #sidebar or .location-bar, and disappears when a sidebar item is clicked.
        Runnable assertSidebarAndLocationAccessible = () -> {
            assertThat(page.locator("#sidebar")).isVisible();
            assertThat(page.locator("#ds-location-input")).isVisible();
        };

        // 1. Edit SQL Database renders inside <main class="workspace"> and hides heading toolbar
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
        assertThat(page.locator("#sql-modal")).isVisible();
        assertInlineWorkspacePanel("#sql-modal");
        assertPanelFormSpacing("#sql-modal");
        assertSidebarAndLocationAccessible.run();

        // 2. Opening another panel from sidebar closes prior panel cleanly; closing restores toolbar
        page.locator("#manage-datasheet-btn").click();
        assertThat(page.locator("#sql-modal")).not().isVisible();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        assertInlineWorkspacePanel("#datasheet-modal");
        assertPanelFormSpacing("#datasheet-modal");
        page.locator("#ds-ws-modal-close").click();
        assertThat(page.locator("#datasheet-modal")).not().isVisible();
        assertThat(page.locator("header.toolbar")).isVisible();

        // Manage Schema renders inside <main class="workspace"> and hides heading toolbar
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        assertInlineWorkspacePanel("#schema-modal");
        assertPanelFormSpacing("#schema-modal");
        page.locator("#schema-modal-close").click();
        assertThat(page.locator("#schema-modal")).not().isVisible();
        assertThat(page.locator("header.toolbar")).isVisible();

        // 3. Create View & Edit View render inside <main class="workspace">
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        assertInlineWorkspacePanel("#derive-modal");
        assertPanelFormSpacing("#derive-modal");
        Number deriveOptionsMinGap = (Number) page.evaluate("""
                () => {
                    const wrap = document.querySelector('#derive-datasheet-options');
                    const kids = Array.from(wrap.children).filter(el => getComputedStyle(el).display !== 'none');
                    return kids.slice(1).reduce((min, el, idx) => {
                        const prev = kids[idx].getBoundingClientRect();
                        const cur = el.getBoundingClientRect();
                        return Math.min(min, cur.top - prev.bottom);
                    }, Infinity);
                }
                """);
        assertTrue(deriveOptionsMinGap != null && deriveOptionsMinGap.doubleValue() >= 10.0,
                "Expected >=10px vertical gap in #derive-datasheet-options, got " + deriveOptionsMinGap);
        // Click a sidebar item directly (proving sidebar is unobstructed by any modal backdrop)
        page.locator("#git-nav .nav-item[data-nav-key=\"git:ops-policies:Source_Files\"]").click();
        assertThat(page.locator("#derive-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("git:ops-policies / Source_Files");

        // 4. Edit Git panel renders inside <main class="workspace">
        assertThat(page.locator("#edit-git-btn")).isVisible();
        page.locator("#edit-git-btn").click();
        assertThat(page.locator("#edit-git-modal")).isVisible();
        assertInlineWorkspacePanel("#edit-git-modal");
        page.locator("#edit-git-close").click();

        // 5. Datasheet Workspaces & Logic Runtime panels render inside <main class="workspace">
        page.locator("#manage-datasheet-btn").click();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        assertInlineWorkspacePanel("#datasheet-modal");
        assertPanelFormSpacing("#datasheet-modal");
        page.locator("#ds-ws-tab-btn-transfer").click();
        Object transferToggleOk = page.evaluate("""
                () => {
                    const tab = document.querySelector('#ds-ws-tab-transfer');
                    const toggle = tab.querySelector('.mode-toggle');
                    return toggle.getBoundingClientRect().width < tab.getBoundingClientRect().width * 0.8;
                }
                """);
        assertEquals(Boolean.TRUE, transferToggleOk, "Expected .mode-toggle in #ds-ws-tab-transfer not to stretch full width");
        page.locator("#ds-ws-modal-close").click();

        page.locator("#logic-runtime-btn").click();
        assertThat(page.locator("#logic-modal")).isVisible();
        assertInlineWorkspacePanel("#logic-modal");
        assertPanelFormSpacing("#logic-modal");
        page.locator("#logic-modal-close").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    private void assertInlineWorkspacePanel(String selector) {
        assertThat(page.locator("header.toolbar")).not().isVisible();
        Object layoutObj = page.evaluate("""
                (sel) => {
                    const el = document.querySelector(sel);
                    const ws = document.querySelector('main.workspace');
                    const sidebar = document.getElementById('sidebar');
                    const loc = document.querySelector('.location-bar');
                    const toolbar = document.querySelector('header.toolbar');
                    const cs = getComputedStyle(el);
                    const er = el.getBoundingClientRect();
                    const wr = ws.getBoundingClientRect();
                    const sr = sidebar.getBoundingClientRect();
                    const lr = loc.getBoundingClientRect();
                    return {
                        insideWorkspace: ws.contains(el),
                        isFixed: cs.position === 'fixed',
                        hasModalClass: el.classList.contains('modal'),
                        toolbarHidden: getComputedStyle(toolbar).display === 'none',
                        leftOk: er.left >= sr.right - 2,
                        topOk: er.top >= lr.bottom - 2 && er.top >= wr.top - 2,
                        fillsClientHeight: Math.abs(er.bottom - wr.bottom) <= 2
                    };
                }
                """, selector);
        @SuppressWarnings("unchecked")
        Map<String, Object> layout = (Map<String, Object>) layoutObj;
        assertNotNull(layout);
        assertEquals(Boolean.TRUE, layout.get("insideWorkspace"), selector + " must be inside <main.workspace>");
        assertEquals(Boolean.FALSE, layout.get("isFixed"), selector + " must not use position: fixed");
        assertEquals(Boolean.FALSE, layout.get("hasModalClass"), selector + " must not use .modal overlay class");
        assertEquals(Boolean.TRUE, layout.get("toolbarHidden"), selector + " must hide header.toolbar");
        assertEquals(Boolean.TRUE, layout.get("leftOk"), selector + " must sit inside main area right of #sidebar");
        assertEquals(Boolean.TRUE, layout.get("topOk"), selector + " must sit below .location-bar inside workspace");
        assertEquals(Boolean.TRUE, layout.get("fillsClientHeight"), selector + " must fill client height below .location-bar");
    }

    private void assertPanelFormSpacing(String selector) {
        @SuppressWarnings("unchecked")
        Map<String, Object> spacing = (Map<String, Object>) page.evaluate("""
                (sel) => {
                    const panel = document.querySelector(sel);
                    const form = panel.querySelector('.modal-card > .modal-form:not(.hidden)')
                        || panel.querySelector('.modal-card > .modal-form');
                    const h3 = panel.querySelector('.modal-header h3');
                    const formStyle = getComputedStyle(form);
                    const h3Style = getComputedStyle(h3);
                    return {
                        paddingLeft: formStyle.paddingLeft,
                        h3MarginTop: h3Style.marginTop,
                        h3MarginBottom: h3Style.marginBottom
                    };
                }
                """, selector);
        assertNotNull(spacing);
        assertEquals("20px", spacing.get("paddingLeft"), selector + " .modal-form should align to 20px inset");
        assertEquals("0px", spacing.get("h3MarginTop"), selector + " h3 should have zero top margin");
        assertEquals("0px", spacing.get("h3MarginBottom"), selector + " h3 should have zero bottom margin");
    }

    @Test
    void uiRenamesAllDatasourceTypesRecordsHistoryAndAdvisesLocationBar() throws Exception {
        // Setup: register REST datasource pointing at self /endpoints, create a View, and link a peer ds:// resource
        Path peerDir = tempDir.resolve("rename-peer");
        Files.createDirectories(peerDir);
        SiteConfig peerConfig = new SiteConfig("rename-peer", "127.0.0.1", 0, peerDir, true, null);
        try (SiteEngineServer peerServer = new SiteEngineServer(peerConfig);
             HttpClient http = HttpClient.newHttpClient()) {
            peerServer.start();
            String peerBaseUrl = "http://127.0.0.1:" + peerServer.getActualPort();
            peerServer.getExposedResourceService().expose("rename-peer",
                    new ExposedResourceRequest("peer-inv", "inventory", "Peer inventory", List.of("Inventory"), true, true, true));

            String selfUrl = "http://127.0.0.1:" + server.getActualPort();
            HttpResponse<String> restRes = http.send(
                    HttpRequest.newBuilder(URI.create(selfUrl + "/datasheets/default/api/v1/rest"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "id", "ui-crm",
                                    "baseUrl", selfUrl + "/datasheets/default/endpoints",
                                    "authType", "NONE",
                                    "resources", List.of(Map.of(
                                            "name", "Items",
                                            "listPath", "/inventory/items",
                                            "itemsPointer", "$.rows",
                                            "primaryKeyField", "id"))))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, restRes.statusCode(), restRes.body());

            HttpResponse<String> dsRes = http.send(
                    HttpRequest.newBuilder(URI.create(selfUrl + "/datasheets/default/api/v1/ds"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "id", "ui-feed",
                                    "resourceUri", "ds://rename-peer/datasheets/default/resources/peer-inv",
                                    "peerBaseUrl", peerBaseUrl))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, dsRes.statusCode(), dsRes.body());

            HttpResponse<String> viewRes = http.send(
                    HttpRequest.newBuilder(URI.create(selfUrl + "/datasheets/default/api/v1/views"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "id", "low-stock",
                                    "kind", "SQL_QUERY",
                                    "sourceDatasourceId", "inventory",
                                    "sql", "SELECT id, sku, stock FROM Inventory",
                                    "materialized", false,
                                    "refresh", true))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, viewRes.statusCode(), viewRes.body());

            page.reload();
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            // 1. Rename SQL database: inventory -> inventory-db
            page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn").click();
            assertThat(page.locator("#sql-rename-wrap")).isVisible();
            page.locator("#sql-rename-input").fill("inventory-db");
            page.locator("#sql-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("inventory-db / Inventory");
            assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/inventory-db/Inventory");
            assertThat(page.locator("#banner")).containsText("updated");

            // 2. Rename View: low-stock -> low-stock-v2 (verify View still reads from updated SQL source)
            page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock\"]").click();
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            page.locator("#edit-derived-btn").click();
            assertThat(page.locator("#derive-rename-wrap")).isVisible();
            page.locator("#derive-rename-input").fill("low-stock-v2");
            page.locator("#derive-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("View: low-stock-v2");
            assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/views/low-stock-v2");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            // 3. Rename REST datasource: ui-crm -> crm-v2
            page.locator("#rest-nav .nav-item[data-nav-key=\"rest:ui-crm:Items\"]").click();
            page.locator("#edit-rest-btn").click();
            page.locator("#edit-rest-rename-input").fill("crm-v2");
            page.locator("#edit-rest-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("rest:crm-v2 / Items");

            // 4. Rename Linked ds:// datasource: ui-feed -> feed-v2
            page.locator("#ds-nav .nav-item[data-nav-key=\"ds:ui-feed:Inventory\"]").click();
            page.locator("#edit-ds-btn").click();
            page.locator("#edit-ds-rename-input").fill("feed-v2");
            page.locator("#edit-ds-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("ds:feed-v2 / Inventory");

            // 5. Rename Git repo: ops-policies -> ops-v2
            page.locator("#git-nav .nav-item[data-nav-key=\"git:ops-policies:Source_Files\"]").click();
            page.locator("#edit-git-btn").click();
            page.locator("#edit-git-rename-input").fill("ops-v2");
            page.locator("#edit-git-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("git:ops-v2 / Source_Files");

            // 6. Verify Datasheet Workspaces displays rename history
            page.locator("#manage-datasheet-btn").click();
            assertThat(page.locator("#ds-ws-renames-list")).containsText("inventory");
            assertThat(page.locator("#ds-ws-renames-list")).containsText("inventory-db");
            assertThat(page.locator("#ds-ws-renames-list")).containsText("views/low-stock-v2");
            page.locator("#ds-ws-modal-close").click();

            // 7. Navigating via location bar to old renamed ds:// URI displays advisory pointing to new name
            Locator locInput = page.locator("#ds-location-input");
            locInput.fill("ds://ui-test-site/datasheets/default/inventory/Inventory");
            locInput.press("Enter");
            assertThat(page.locator("#banner")).isVisible();
            assertThat(page.locator("#banner")).containsText("inventory-db");
        }

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void rendersProgrammaticDatasourcesModalAndMultiTableFkDropdowns(@TempDir Path tempDir) throws Exception {
        SiteConfig config = new SiteConfig("ui-prog-fk-cell", "127.0.0.1", 0, tempDir, true, null);
        List<String> pageErrors = new ArrayList<>();
        try (SiteEngineServer server = new SiteEngineServer(config);
             BrowserContext ctx = browser.newContext()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            Page page = ctx.newPage();
            page.onPageError(pageErrors::add);

            page.navigate(baseUrl + "/");
            assertThat(page.locator("#workspace-empty-view")).isVisible();
            assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");

            // 1. Multi-table FK Demo: sidebar shows all 6 inventory tables, Orders has FK dropdowns
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Locations\"]")).isVisible();
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Suppliers\"]")).isVisible();
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:StockLevels\"]")).isVisible();
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]")).isVisible();
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:OrderItems\"]")).isVisible();

            page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]").click();
            assertThat(page.locator("#grid-title")).hasText("inventory / Orders");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            Locator firstOrdersRow = page.locator("#grid-body tr:not(.new-row)").first();
            assertThat(firstOrdersRow.locator("input[data-col-name=\"location_id\"]")).isVisible();
            assertThat(firstOrdersRow.locator("input[data-col-name=\"supplier_id\"]")).isVisible();
            Locator locLookupCell = firstOrdersRow.locator("td:has(input[data-col-name=\"location_id\"])");
            assertThat(locLookupCell.locator(".lookup-picker-btn")).isVisible();
            locLookupCell.locator(".lookup-picker-btn").click();
            assertThat(page.locator(".lookup-dropdown .lookup-options-list")).containsText("London Hub");
            page.keyboard().press("Escape");

            // 2. Programmatic sidebar lists seeded RO (fx-rates) & RW (work-notes) tables
            assertThat(page.locator("#prog-nav .nav-item[data-nav-key=\"prog:fx-rates:ExchangeRates\"]")).isVisible();
            assertThat(page.locator("#prog-nav .nav-item[data-nav-key=\"prog:work-notes:WorkNotes\"]")).isVisible();

            // Open RO prog:fx-rates -> grid has 5 rows, no .new-row, add-row hidden
            page.locator("#prog-nav .nav-item[data-nav-key=\"prog:fx-rates:ExchangeRates\"]").click();
            assertThat(page.locator("#grid-title")).hasText("prog:fx-rates / ExchangeRates");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);
            assertThat(page.locator("#grid-body tr.new-row")).hasCount(0);
            assertThat(page.locator("#add-row-btn")).isHidden();
            assertThat(page.locator("#edit-prog-btn")).isVisible();

            // Open RW prog:work-notes -> editable grid, edit a cell, add via modal -> rename -> unmount
            page.locator("#prog-nav .nav-item[data-nav-key=\"prog:work-notes:WorkNotes\"]").click();
            assertThat(page.locator("#grid-title")).hasText("prog:work-notes / WorkNotes");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
            assertThat(page.locator("#grid-body tr.new-row")).hasCount(1);

            page.locator("#link-prog-btn").click();
            assertThat(page.locator("#prog-modal")).isVisible();
            page.locator("#prog-id").fill("ui-notes");
            page.locator("#prog-plugin").fill("WorkNotesDatasourcePlugin");
            page.locator("#prog-description").fill("UI mounted notes");
            page.locator("#prog-submit").click();
            assertThat(page.locator("#prog-nav .nav-item[data-nav-key=\"prog:ui-notes:WorkNotes\"]")).isVisible();

            page.locator("#prog-nav .nav-item[data-nav-key=\"prog:ui-notes:WorkNotes\"]").click();
            assertThat(page.locator("#grid-title")).hasText("prog:ui-notes / WorkNotes");
            page.locator("#edit-prog-btn").click();
            assertThat(page.locator("#prog-rename-wrap")).isVisible();
            page.locator("#prog-rename-input").fill("ui-notes-v2");
            page.locator("#prog-rename-btn").click();
            assertThat(page.locator("#grid-title")).hasText("prog:ui-notes-v2 / WorkNotes");

            page.locator("#edit-prog-btn").click();
            page.onceDialog(Dialog::accept);
            page.locator("#prog-delete-btn").click();
            assertThat(page.locator("#prog-nav .nav-item[data-nav-key=\"prog:ui-notes-v2:WorkNotes\"]")).hasCount(0);

            // 3. Multi-datasource demo sections are all populated and inspectable in the Web UI
            assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:finance:Budgets\"]")).isVisible();
            assertThat(page.locator("#rest-nav .nav-item[data-nav-key=\"rest:inventory-api:Items\"]")).isVisible();
            assertThat(page.locator("#rest-nav .nav-item[data-nav-key=\"rest:site-directory:HostedEndpoints\"]")).isVisible();
            assertThat(page.locator("#ds-nav .nav-item[data-nav-key=\"ds:shared-finance:Budgets\"]")).isVisible();
            assertThat(page.locator("#ds-nav .nav-item[data-nav-key=\"ds:shared-notes:WorkNotes\"]")).isVisible();
            assertThat(page.locator("#prog-nav .nav-item[data-nav-key=\"prog:fx-rates-eur:ExchangeRates\"]")).isVisible();
            assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:orders-pipeline\"]")).isVisible();
            assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:budget-utilization-qbe\"]")).isVisible();
            assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:inventory-eur-rates\"]")).isVisible();
            assertThat(page.locator("#git-nav .nav-item[data-nav-key=\"git:ops-policies:Commits\"]")).isVisible();

            // Click through REST & QBE View & Linked ds:// grids directly
            page.locator("#rest-nav .nav-item[data-nav-key=\"rest:inventory-api:Items\"]").click();
            assertThat(page.locator("#grid-title")).hasText("rest:inventory-api / Items");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            page.locator("#rest-nav .nav-item[data-nav-key=\"rest-ops:site-directory:Operations\"]").click();
            assertThat(page.locator("#grid-title")).hasText("rest:site-directory / Operations");
            assertThat(page.locator("#grid-subtitle")).isVisible();
            assertThat(page.locator("#grid-subtitle .subtitle-uri-chip")).hasCount(0);
            assertThat(page.locator("#ds-location-input")).hasValue(Pattern.compile(".*/rest:site-directory/Operations$"));
            String opsSubtitle = page.locator("#grid-subtitle").innerText();
            assertTrue(opsSubtitle.contains("http://127.0.0.1:") && opsSubtitle.contains("/api/v1"),
                    "Expected resolved REST baseUrl in subtitle, got: " + opsSubtitle);
            assertFalse(opsSubtitle.contains("${DATASHEET_SELF_URL"),
                    "Expected placeholder to be resolved in subtitle, got: " + opsSubtitle);
            page.locator("#refresh-btn").click();
            assertThat(page.locator("#grid-subtitle")).isVisible();
            assertThat(page.locator("#grid-subtitle .subtitle-uri-chip")).hasCount(0);
            String opsSubtitleAfterReload = page.locator("#grid-subtitle").innerText();
            assertTrue(opsSubtitleAfterReload.contains("http://127.0.0.1:") && opsSubtitleAfterReload.contains("/api/v1"),
                    "Expected resolved REST baseUrl after reload, got: " + opsSubtitleAfterReload);
            assertFalse(opsSubtitleAfterReload.contains("${DATASHEET_SELF_URL"),
                    "Expected placeholder to remain resolved after reload, got: " + opsSubtitleAfterReload);

            page.locator("#derived-nav .nav-item[data-nav-key=\"views:inventory-eur-rates\"]").click();
            assertThat(page.locator("#grid-title")).hasText("View: inventory-eur-rates");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            page.locator("#ds-nav .nav-item[data-nav-key=\"ds:shared-notes:WorkNotes\"]").click();
            assertThat(page.locator("#grid-title")).hasText("ds:shared-notes / WorkNotes");
            assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        }

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sidebarHierarchyExpandsContractsAndPersistsAcrossReload() {
        // 0. Top-level and nested sidebar section ordering and headings
        assertEquals(
                List.of("datasources", "forms", "reports", "applications", "apis-sharing", "code"),
                page.locator("#sidebar-tree > .nav-section").evaluateAll("els => els.map(el => el.dataset.sectionKey)"));
        assertEquals(
                List.of("Datasources", "Forms", "Reports", "Applications", "APIs & Sharing", "Code"),
                page.locator("#sidebar-tree > .nav-section > .nav-section-header .nav-section-title")
                        .evaluateAll("els => els.map(el => el.textContent.trim())"));
        assertEquals(
                List.of("sql", "rest", "ds", "prog", "file", "git", "derived", "updates", "system"),
                page.locator("#datasources-nav > .nav-section").evaluateAll("els => els.map(el => el.dataset.sectionKey)"));
        assertEquals(
                List.of("exposed", "endpoints"),
                page.locator("#apis-sharing-nav > .nav-section").evaluateAll("els => els.map(el => el.dataset.sectionKey)"));
        assertEquals(
                List.of("code-components", "hooks"),
                page.locator("#code-section-nav > .nav-section").evaluateAll("els => els.map(el => el.dataset.sectionKey)"));
        assertThat(page.locator("#system-section .nav-section-title")).hasText("System");
        assertThat(page.locator("#system-section .nav-section-toggle")).hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#system-nav")).not().isVisible();

        // 1. Active datasheet switcher remains single-datasheet with + New / Manage controls
        assertThat(page.locator("#datasheet-select")).hasValue("default");
        assertThat(page.locator("#new-datasheet-btn")).isVisible();
        assertThat(page.locator("#manage-datasheet-btn")).isVisible();

        // 2. Group-level collapse/expand (inventory inside #sql-nav)
        Locator demoGroupToggle = page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] .nav-group-toggle");
        Locator demoInventoryItem = page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]");
        Locator financeBudgetsItem = page.locator("#sql-nav .nav-item[data-nav-key=\"sql:finance:Budgets\"]");
        assertThat(demoGroupToggle).hasAttribute("aria-expanded", "true");
        assertThat(demoInventoryItem).isVisible();
        assertThat(financeBudgetsItem).isVisible();

        demoGroupToggle.click();
        assertThat(demoGroupToggle).hasAttribute("aria-expanded", "false");
        assertThat(demoInventoryItem).not().isVisible();
        // Sibling SQL datasource remains expanded
        assertThat(financeBudgetsItem).isVisible();

        // 3. Nested and parent section-level collapse/expand (Views + Datasources, APIs & Sharing)
        Locator datasourcesToggle = page.locator(".nav-section-toggle[data-section-key=\"datasources\"]");
        Locator derivedToggle = page.locator(".nav-section-toggle[data-section-key=\"derived\"]");
        Locator apisSharingToggle = page.locator(".nav-section-toggle[data-section-key=\"apis-sharing\"]");
        Locator derivedItem = page.locator("#derived-nav .nav-item[data-nav-key=\"views:orders-pipeline\"]");
        assertThat(datasourcesToggle).hasAttribute("aria-expanded", "true");
        assertThat(derivedToggle).hasAttribute("aria-expanded", "true");
        assertThat(apisSharingToggle).hasAttribute("aria-expanded", "true");
        assertThat(derivedItem).isVisible();

        derivedToggle.click();
        assertThat(derivedToggle).hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#derived-nav")).not().isVisible();

        datasourcesToggle.click();
        assertThat(datasourcesToggle).hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#datasources-nav")).not().isVisible();

        apisSharingToggle.click();
        assertThat(apisSharingToggle).hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#apis-sharing-nav")).not().isVisible();
        assertThat(page.locator("#exposed-resources-nav")).not().isVisible();
        assertThat(page.locator("#endpoints-nav")).not().isVisible();

        // 4. Reload preserves group, subsection, and parent section collapsed states
        page.reload();
        assertThat(page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] .nav-group-toggle"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]")).not().isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"datasources\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#datasources-nav")).not().isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"derived\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#derived-nav")).not().isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"apis-sharing\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#apis-sharing-nav")).not().isVisible();
        assertThat(page.locator("#exposed-resources-nav")).not().isVisible();
        assertThat(page.locator("#endpoints-nav")).not().isVisible();

        // 5. Navigating via location bar to an item inside nested collapsed sections expands all ancestor sections and highlights it
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/views/orders-pipeline");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#grid-title")).hasText("View: orders-pipeline");
        assertThat(page.locator("#edit-derived-btn")).isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"datasources\"]"))
                .hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#datasources-nav")).isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"derived\"]"))
                .hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:orders-pipeline\"]")).isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]")).not().isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:finance:Budgets\"]")).isVisible();

        // Navigating to Endpoints expands APIs & Sharing without expanding System
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/endpoints");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"apis-sharing\"]"))
                .hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#apis-sharing-nav")).isVisible();
        assertThat(page.locator("#endpoints-nav .nav-item")).isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"system\"]"))
                .hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#system-nav")).not().isVisible();

        // Collapsing Datasources and navigating to site:system/Datasheets expands both Datasources and System
        datasourcesToggle.click();
        assertThat(datasourcesToggle).hasAttribute("aria-expanded", "false");
        assertThat(page.locator("#datasources-nav")).not().isVisible();
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/site:system/Datasheets");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasheets");
        assertThat(datasourcesToggle).hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#datasources-nav")).isVisible();
        assertThat(page.locator(".nav-section-toggle[data-section-key=\"system\"]"))
                .hasAttribute("aria-expanded", "true");
        assertThat(page.locator("#system-nav")).isVisible();
        assertThat(page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasheets\"]")).isVisible();

        // 6. Re-expanding inventory reveals its tables and clicking opens content; Edit button is on the database header
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] .nav-group-toggle").click();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]")).isVisible();
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(page.locator("#edit-sql-btn")).hasCount(0);
        assertThat(page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-edit-btn")).isVisible();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void connectsSqlDatabaseWithPresetsAutoIncludesTablesAndRemovesConnection() throws Exception {
        // Verify sidebar uses "SQL Databases" heading
        assertThat(page.locator(".nav-section[data-section-key=\"sql\"] .nav-section-title"))
                .hasText("SQL Databases");

        // Prepare a standalone SQLite database file with 2 existing tables
        Path extraDb = tempDir.resolve("extra-multi.db");
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + extraDb);
             java.sql.Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE Customers (id INTEGER PRIMARY KEY, email TEXT)");
            st.execute("INSERT INTO Customers (id, email) VALUES (1, 'a@example.com')");
            st.execute("CREATE TABLE Audits (id INTEGER PRIMARY KEY, note TEXT)");
            st.execute("INSERT INTO Audits (id, note) VALUES (1, 'init')");
        }

        // 1. Open + Connect panel and verify presets + updated labels
        page.locator("#connect-sql-btn").click();
        assertThat(page.locator("#sql-modal")).isVisible();
        assertThat(page.locator("#sql-modal")).containsText("Connect as read-only database");
        assertThat(page.locator("#sql-modal")).containsText("Automatically include all existing tables");

        page.locator("#sql-preset-oracle").click();
        assertThat(page.locator("#sql-jdbc-url")).hasValue("jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
        assertThat(page.locator("#sql-user")).hasValue("${ERP_ORACLE_DB_USERNAME}");
        assertThat(page.locator("#sql-pass")).hasValue("${ERP_ORACLE_DB_PASSWORD}");

        page.locator("#sql-preset-sybase").click();
        assertThat(page.locator("#sql-jdbc-url")).hasValue("jdbc:jtds:sybase://localhost:5000/mydb");
        assertThat(page.locator("#sql-user")).hasValue("${LEGACY_SYBASE_DB_USERNAME}");

        page.locator("#sql-preset-sqlserver").click();
        assertThat(page.locator("#sql-jdbc-url")).hasValue(Pattern.compile("jdbc:sqlserver://localhost:1433.*"));
        assertThat(page.locator("#sql-user")).hasValue("${REPORTING_MSSQL_DB_USERNAME}");

        page.locator("#sql-preset-mariadb").click();
        assertThat(page.locator("#sql-jdbc-url")).hasValue("jdbc:mariadb://localhost:3306/orders");
        assertThat(page.locator("#sql-user")).hasValue("${ORDERS_MARIADB_DB_USERNAME}");

        // 2. Connect the new SQLite database with auto-include checked -> both tables appear
        page.locator("#sql-id").fill("crm-extra");
        page.locator("#sql-driver").fill("org.sqlite.JDBC");
        page.locator("#sql-jdbc-url").fill("jdbc:sqlite:" + extraDb);
        page.locator("#sql-user").fill("");
        page.locator("#sql-pass").fill("");
        assertThat(page.locator("#sql-auto-include-tables")).isChecked();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#sql-modal")).not().isVisible();

        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:crm-extra:Customers\"]")).isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:crm-extra:Audits\"]")).isVisible();

        // 3. Edit database -> uncheck auto-include and exclude Audits
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:crm-extra\"] button.sql-edit-btn").click();
        assertThat(page.locator("#sql-modal")).isVisible();
        page.locator("#sql-auto-include-tables").uncheck();
        Locator auditsCheckbox = page.locator("#sql-tables-list input[type=\"checkbox\"][value=\"Audits\"]");
        assertThat(auditsCheckbox).isChecked();
        auditsCheckbox.uncheck();
        page.locator("#sql-connect-submit").click();
        assertThat(page.locator("#sql-modal")).not().isVisible();

        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:crm-extra:Customers\"]")).isVisible();
        assertThat(page.locator("#sql-nav .nav-item[data-nav-key=\"sql:crm-extra:Audits\"]")).hasCount(0);

        // 4. Edit database -> click Include All to re-include all tables, then Remove Connection
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:crm-extra\"] button.sql-edit-btn").click();
        page.locator("#sql-include-all-btn").click();
        assertThat(page.locator("#sql-test-result")).containsText("Automatically including all 2 existing table(s)");

        page.onceDialog(Dialog::dismiss);
        page.locator("#sql-delete-btn").click();
        assertThat(page.locator("#sql-modal")).isVisible();

        page.onceDialog(Dialog::accept);
        page.locator("#sql-delete-btn").click();
        assertThat(page.locator("#sql-modal")).not().isVisible();
        assertThat(page.locator("#sql-nav .tree-group[data-group-key=\"sql:crm-extra\"]")).hasCount(0);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void managesExtensibleAndShareableDatasheetTypesAndEnforcesValidationInUi() {
        // 1. Open Datasheet Types workbench -> built-in & seeded shareable EMAIL / CURRENCY types appear
        page.locator("#types-btn").click();
        assertThat(page.locator("#types-modal")).isVisible();
        assertThat(page.locator("#types-list .type-card[data-type-name=\"EMAIL\"]")).isVisible();
        assertThat(page.locator("#types-list .type-card[data-type-name=\"CURRENCY\"]")).containsText("Shared");

        // 2. Register a custom declarative type TICKET_CODE and validate sample values
        page.locator("#type-name-input").fill("TICKET_CODE");
        page.locator("#type-base-select").selectOption("STRING");
        page.locator("#type-desc-input").fill("Support ticket code");
        page.locator("#type-pattern-input").fill("^TKT-\\d{3}$");
        page.locator("#type-placeholder-input").fill("TKT-101");
        page.locator("#type-register-btn").click();
        assertThat(page.locator("#types-list .type-card[data-type-name=\"TICKET_CODE\"]")).isVisible();

        page.locator("#type-test-select").selectOption("TICKET_CODE");
        page.locator("#type-test-value").fill("TKT-404");
        page.locator("#type-test-btn").click();
        assertThat(page.locator("#type-test-result")).containsText("Valid!");

        page.locator("#type-test-value").fill("BAD");
        page.locator("#type-test-btn").click();
        assertThat(page.locator("#type-test-result")).containsText("does not match");

        page.locator("#types-modal-close").click();
        assertThat(page.locator("#types-modal")).not().isVisible();

        // 3. Create a table on inventory using custom type TICKET_CODE and EMAIL
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button[title*=\"inventory\"]",
                new Page.LocatorOptions().setHasText("+ Table")).click();
        page.locator("#table-name-input").fill("Tickets");
        page.locator("#table-columns-list .col-spec-row").nth(1).locator("input.col-name").fill("ticket_code");
        page.locator("#table-columns-list .col-spec-row").nth(1).locator("select.col-type-select").selectOption("TICKET_CODE");
        page.locator("#table-create-submit").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Tickets");
        assertThat(page.locator("#grid-head tr.header-row")).containsText("TICKET_CODE");

        // 4. Attempting to commit an invalid value in grid shows validation error; valid value commits
        Locator newTicketInput = page.locator("#grid-body tr.new-row input[data-col-name=\"ticket_code\"]").first();
        newTicketInput.fill("INVALID-1");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("does not match");

        newTicketInput.fill("TKT-901");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertEquals(List.of("TKT-901"), visibleCellValues("ticket_code"));

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void detectsBackendUnavailabilityViaHeartbeatWhileIdleAndRecoversAutomatically() throws Exception {
        assertThat(page.locator("#site-badge")).containsText("ui-test-site");
        assertThat(page.locator("#stream-status-pill")).containsText("Live: WS");

        int port = server.getActualPort();
        allowNetworkDisconnectErrors = true;
        server.close();
        server = null;

        // Without any user interaction, heartbeat/WS close detection should identify the backend is offline
        Locator connModal = page.locator("#connection-modal");
        assertThat(connModal).isVisible(new LocatorAssertions.IsVisibleOptions().setTimeout(8000));
        assertThat(page.locator("#site-badge")).containsText("Offline");
        assertThat(page.locator("#conn-detail-request")).containsText("/api/v1/heartbeat");

        // Restart server -> background health check / heartbeat automatically restores UI and WebSocket stream
        server = new SiteEngineServer(new SiteConfig("ui-test-site", "127.0.0.1", port, tempDir, true, null));
        server.start();
        allowNetworkDisconnectErrors = false;

        assertThat(connModal).not().isVisible(new LocatorAssertions.IsVisibleOptions().setTimeout(10000));
        assertThat(page.locator("#site-badge")).containsText("ui-test-site");
        assertThat(page.locator("#site-badge")).not().hasClass(Pattern.compile(".*\\bbadge-error\\b.*"));
        assertThat(page.locator("#stream-status-pill")).containsText("Live: WS");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsInteractiveSqlSessionsWithRowsetGridMultiStatementTabsAndTransactions() {
        // 1. Open interactive SQL session for 'inventory' from sidebar SQL button
        Locator sqlOpenBtn = page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn");
        assertThat(sqlOpenBtn).isVisible();
        sqlOpenBtn.click();

        Locator panel = page.locator("#sql-session-panel");
        assertThat(panel).isVisible();
        assertInlineWorkspacePanel("#sql-session-panel");
        assertThat(page.locator("#sql-session-title")).hasText("SQL Session — inventory");
        assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/inventory/sql");

        // 2. Execute ad-hoc SELECT query -> renders output in grid
        Locator editor = page.locator("#sql-session-editor");
        editor.fill("SELECT sku, name, price FROM Inventory WHERE price >= 80 ORDER BY price DESC");
        page.locator("#sql-session-run-btn").click();

        assertThat(page.locator("#sql-session-status")).containsText("3 row(s)");
        assertThat(page.locator("#sql-session-grid-container")).isVisible();
        assertThat(page.locator("#sql-session-result-head th")).hasCount(4); // # + 3 columns
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(3);
        assertThat(page.locator("#sql-session-result-body tr").nth(0).locator("td").nth(1)).hasText("SKU-1003");
        assertThat(page.locator("#sql-session-result-body tr").nth(0).locator("td").nth(3)).hasText("250");

        // 3. Filter and sort inside the SQL result grid
        page.locator("#sql-session-result-filter").fill("SKU-1002");
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(1);
        page.locator("#sql-session-result-filter").fill("");
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(3);

        // 4. Execute multi-statement script (SELECT + PRAGMA) -> shows statement tabs & rowset grid
        editor.fill("SELECT COUNT(*) AS total FROM Inventory; PRAGMA table_info(Inventory);");
        page.locator("#sql-session-run-btn").click();

        Locator tabs = page.locator("#sql-session-stmt-tabs button.sql-stmt-tab");
        assertThat(tabs).hasCount(2);
        // Second statement (PRAGMA table_info) returns column metadata rows in grid
        assertThat(page.locator("#sql-session-result-head")).containsText("name");
        assertThat(page.locator("#sql-session-result-body")).containsText("sku");

        // Switch to first statement tab (COUNT(*))
        tabs.nth(0).click();
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(1);
        assertThat(page.locator("#sql-session-result-body tr").nth(0).locator("td").nth(1)).hasText("4");

        // 5. Execute BEGIN + INSERT -> Commit button appears -> commit -> close refreshes active grid
        editor.fill("BEGIN; INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES ('SKU-SQL-9', 'SQL Session Part', 'Hardware', 35, 19, 'Active');");
        page.locator("#sql-session-run-btn").click();

        assertThat(page.locator("#sql-session-tx-badge")).isVisible();
        assertThat(page.locator("#sql-session-commit-btn")).isVisible();
        page.locator("#sql-session-commit-btn").click();
        assertThat(page.locator("#sql-session-tx-badge")).not().isVisible();
        assertThat(page.locator("#sql-session-status")).containsText("Transaction committed");

        page.locator("#sql-session-close-btn").click();
        assertThat(panel).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(5);

        // 6. Navigate directly via ds://<cellId>/finance/sql in location bar
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/finance/sql");
        page.locator("#ds-location-go-btn").click();
        assertThat(panel).isVisible();
        assertThat(page.locator("#sql-session-title")).hasText("SQL Session — finance");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void resizesSidebarByDragAndKeyboardAndPersistsWidthAcrossReload() {
        Locator sidebar = page.locator("#sidebar");
        Locator workspace = page.locator(".workspace");
        Locator resizer = page.locator("#sidebar-resizer");

        assertThat(resizer).isVisible();
        BoundingBox initialSidebar = sidebar.boundingBox();
        BoundingBox initialWorkspace = workspace.boundingBox();
        assertNotNull(initialSidebar);
        assertNotNull(initialWorkspace);
        assertEquals(290.0, initialSidebar.width, 1.5);
        assertEquals(1150.0, initialWorkspace.width, 1.5);

        // 1. Drag resizer right by +120px -> sidebar widens to ~410px, workspace narrows to ~1030px
        BoundingBox rBox = resizer.boundingBox();
        assertNotNull(rBox);
        double startX = rBox.x + rBox.width / 2.0;
        double startY = rBox.y + 100.0;
        page.mouse().move(startX, startY);
        page.mouse().down();
        page.mouse().move(startX + 120.0, startY);
        page.mouse().up();

        BoundingBox draggedSidebar = sidebar.boundingBox();
        BoundingBox draggedWorkspace = workspace.boundingBox();
        assertNotNull(draggedSidebar);
        assertNotNull(draggedWorkspace);
        assertEquals(410.0, draggedSidebar.width, 4.0);
        assertEquals(1030.0, draggedWorkspace.width, 4.0);
        assertThat(resizer).hasAttribute("aria-valuenow", Pattern.compile("40[6-9]|41[0-4]"));

        // 2. Reload preserves resized sidebar width
        page.reload();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        BoundingBox reloadedSidebar = sidebar.boundingBox();
        assertNotNull(reloadedSidebar);
        assertEquals(410.0, reloadedSidebar.width, 4.0);

        // 3. Collapse and restore preserves custom width
        page.locator("#sidebar-toggle-btn").click();
        assertThat(sidebar).not().isVisible();
        assertThat(resizer).not().isVisible();
        page.locator("#sidebar-toggle-btn").click();
        assertThat(sidebar).isVisible();
        assertEquals(410.0, requireBoundingBox(sidebar).width, 4.0);

        // 4. Keyboard ArrowLeft / ArrowRight & double-click reset back to 290px
        resizer.focus();
        page.keyboard().press("ArrowLeft");
        assertEquals(394.0, requireBoundingBox(sidebar).width, 4.0);
        resizer.dblclick(new Locator.DblclickOptions().setPosition(4, 100));
        assertEquals(290.0, requireBoundingBox(sidebar).width, 2.0);
        assertEquals(1150.0, requireBoundingBox(workspace).width, 2.0);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsUuidColumnTableAndValidatesNormalizesInUi() {
        // 1. Verify UUID appears in the Types workbench built-in list & baseType dropdown
        page.locator("#types-btn").click();
        assertThat(page.locator("#types-modal")).isVisible();
        assertThat(page.locator("#types-list .type-card[data-type-name=\"UUID\"]")).isVisible();
        assertThat(page.locator("#type-base-select option[value=\"UUID\"]")).hasCount(1);
        page.locator("#types-modal-close").click();

        // 2. Create a table with a UUID primary key and label via the Create Table modal
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button[title*=\"inventory\"]",
                new Page.LocatorOptions().setHasText("+ Table")).click();
        page.locator("#table-name-input").fill("UuidDevices");
        Locator pkRow = page.locator("#table-columns-list .col-spec-row").nth(0);
        pkRow.locator("select.col-type-select").selectOption("UUID");
        pkRow.locator("input.col-ai").uncheck();
        page.locator("#table-columns-list .col-spec-row").nth(1).locator("input.col-name").fill("device_name");
        page.locator("#table-create-submit").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / UuidDevices");
        assertThat(page.locator("#grid-head tr.header-row")).containsText("UUID");

        // 3. Add a nullable UUID column via Add Column modal and check DDL preview
        page.locator("#add-column-btn").click();
        page.locator("#add-col-name").fill("owner_uuid");
        page.locator("#add-col-type").selectOption("UUID");
        assertThat(page.locator("#add-col-ddl-preview")).containsText("\"owner_uuid\" UUID");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).not().isVisible();
        assertThat(page.locator("#grid-head tr.header-row")).containsText("owner_uuid");

        // 4. Attempting to commit an invalid UUID shows client/server validation error; valid uppercase UUID normalizes
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        newRow.locator("input[data-col-name=\"id\"]").fill("not-a-uuid");
        newRow.locator("input[data-col-name=\"device_name\"]").fill("Sensor-A");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("valid UUID");

        String rawUpperUuid = "550E8400-E29B-41D4-A716-446655440000";
        String ownerUpperUuid = "123E4567-E89B-12D3-A456-426614174000";
        newRow.locator("input[data-col-name=\"id\"]").fill(rawUpperUuid);
        newRow.locator("input[data-col-name=\"owner_uuid\"]").fill(ownerUpperUuid);
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertThat(page.locator("#grid-body tr:not(.new-row)").first()).containsText(rawUpperUuid.toLowerCase());
        assertEquals(List.of(ownerUpperUuid.toLowerCase()), visibleCellValues("owner_uuid"));

        // 5. Editing an existing UUID cell with an invalid value rejects on server (HTTP 422)
        Locator existingOwner = page.locator("#grid-body tr:not(.new-row)").first()
                .locator("input[data-col-name=\"owner_uuid\"]");
        existingOwner.fill("bad-uuid");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Invalid UUID");
        page.locator("#discard-btn").click();

        // 6. On manual UUID PK table, clicking inline Gen button generates a valid UUID v4 and allows insert
        Locator manualNewRow = page.locator("#grid-body tr.new-row").first();
        Locator genBtn = manualNewRow.locator("button.cell-uuid-gen-btn");
        assertThat(genBtn).isVisible();
        genBtn.click();
        String clientGenUuid = manualNewRow.locator("input[data-col-name=\"id\"]").inputValue();
        assertTrue(clientGenUuid.matches("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"),
                "Expected generated UUID v4, got: " + clientGenUuid);
        manualNewRow.locator("input[data-col-name=\"device_name\"]").fill("Sensor-ClientGen");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertThat(page.locator("#grid-body")).containsText(clientGenUuid);

        // 7. Toggle Auto UUID ON in Schema modal for UuidDevices -> placeholder becomes (auto UUID) and insert without id works
        page.locator("#manage-schema-btn").click();
        assertThat(page.locator("#schema-modal")).isVisible();
        Locator autoCb = page.locator("#schema-columns-list .schema-col-row[data-column-name=\"id\"] input.schema-col-autogen-cb");
        assertThat(autoCb).isVisible();
        assertThat(autoCb).not().isChecked();
        autoCb.check();
        assertThat(page.locator("#schema-columns-list .schema-col-row[data-column-name=\"id\"]")).containsText("UUID·PK·Auto");
        page.locator("#schema-modal-close").click();

        Locator autoRowAfterToggle = page.locator("#grid-body tr.new-row").first();
        assertEquals("(auto UUID)", autoRowAfterToggle.locator("input[data-col-name=\"id\"]").getAttribute("placeholder"));
        autoRowAfterToggle.locator("input[data-col-name=\"device_name\"]").fill("Sensor-ToggledAuto");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(3);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsAutoGeneratedUuidPrimaryKeyTableAndConfirmsDestructiveActionsInUi() {
        // 1. Create a table with AutoGen UUID PK (label switches to AutoGen when UUID is selected, checkbox remains checked)
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button[title*=\"inventory\"]",
                new Page.LocatorOptions().setHasText("+ Table")).click();
        assertThat(page.locator("#table-modal")).isVisible();
        page.locator("#table-name-input").fill("AutoUuidItems");

        Locator pkRow = page.locator("#table-columns-list .col-spec-row").nth(0);
        pkRow.locator("select.col-type-select").selectOption("UUID");
        assertThat(pkRow.locator(".col-ai-text")).hasText("AutoGen");
        assertThat(pkRow.locator("input.col-ai")).isChecked();
        page.locator("#table-columns-list .col-spec-row").nth(1).locator("input.col-name").fill("title");
        page.locator("#table-create-submit").click();
        assertThat(page.locator("#table-modal")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("inventory / AutoUuidItems");

        // 2. Insert a row leaving id blank -> server auto-generates UUID v4 primary key
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        assertEquals("(auto UUID)", newRow.locator("input[data-col-name=\"id\"]").getAttribute("placeholder"));
        newRow.locator("input[data-col-name=\"title\"]").fill("Auto-Generated Item");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");

        Locator savedRow = page.locator("#grid-body tr:not(.new-row)").first();
        String serverUuid = savedRow.locator("td.uuid-cell").first().innerText().trim();
        assertTrue(serverUuid.matches("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"),
                "Expected server-generated UUID v4, got: " + serverUuid);
        assertEquals("Auto-Generated Item", savedRow.locator("input[data-col-name=\"title\"]").inputValue());

        // 3. Verify confirmation prompts guard Delete View, Remove Type, Unlink REST, and SQL Session Rollback
        page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock-alerts\"]").click();
        page.locator("#edit-derived-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.onceDialog(Dialog::dismiss);
        page.locator("#derive-delete-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:low-stock-alerts\"]")).hasCount(1);
        page.locator("#derive-modal-close").click();

        page.locator("#rest-nav .nav-item[data-nav-key=\"rest:inventory-api:Items\"]").click();
        page.locator("#edit-rest-btn").click();
        assertThat(page.locator("#edit-rest-modal")).isVisible();
        page.onceDialog(Dialog::dismiss);
        page.locator("#edit-rest-delete-btn").click();
        assertThat(page.locator("#edit-rest-modal")).isVisible();
        page.locator("#edit-rest-close").click();

        page.locator("#types-btn").click();
        assertThat(page.locator("#types-modal")).isVisible();
        page.onceDialog(Dialog::dismiss);
        page.locator("#types-list .type-card[data-type-name=\"EMAIL\"] button",
                new Page.LocatorOptions().setHasText("Remove")).click();
        assertThat(page.locator("#types-list .type-card[data-type-name=\"EMAIL\"]")).hasCount(1);
        page.locator("#types-modal-close").click();

        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn").click();
        page.locator("#sql-session-editor").fill("BEGIN; INSERT INTO Inventory (sku, name, category, price, stock, status) VALUES ('SKU-RB', 'Rollback Check', 'Hardware', 10, 1, 'Active');");
        page.locator("#sql-session-run-btn").click();
        assertThat(page.locator("#sql-session-rollback-btn")).isVisible();
        page.onceDialog(Dialog::dismiss);
        page.locator("#sql-session-rollback-btn").click();
        assertThat(page.locator("#sql-session-tx-badge")).isVisible();
        page.onceDialog(Dialog::accept);
        page.locator("#sql-session-rollback-btn").click();
        assertThat(page.locator("#sql-session-status")).containsText("Transaction rolled back");
        page.locator("#sql-session-close-btn").click();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void editsStringAttributesInPopupTextEditorIncludingMultilineAndReadOnly() {
        // 1. Existing row: click popup text editor button on a string cell ('name' in inventory/Inventory)
        Locator firstRow = page.locator("#grid-body tr:not(.new-row)").first();
        Locator nameCell = firstRow.locator("td").filter(new Locator.FilterOptions().setHas(
                page.locator("input.cell-input[data-col-name=\"name\"]"))).first();
        Locator editBtn = nameCell.locator("button.cell-text-edit-btn");
        assertThat(editBtn).isVisible();
        editBtn.click();

        assertThat(page.locator("#text-cell-modal")).isVisible();
        assertThat(page.locator("#text-cell-apply-btn")).isVisible();
        assertThat(page.locator("#text-cell-gutter")).isVisible();

        // Resize the popup dialog via its bottom-right handle and verify it updates and resets on double-click
        BoundingBox initialBox = requireBoundingBox(page.locator("#text-cell-modal-card"));
        BoundingBox gripBox = requireBoundingBox(page.locator("#text-cell-resize-handle"));
        double gripCx = gripBox.x + gripBox.width / 2.0;
        double gripCy = gripBox.y + gripBox.height / 2.0;
        page.mouse().move(gripCx, gripCy);
        page.mouse().down();
        page.mouse().move(gripCx + 60, gripCy + 40);
        page.mouse().up();
        assertThat(page.locator("#text-cell-modal")).isVisible();
        BoundingBox resizedBox = requireBoundingBox(page.locator("#text-cell-modal-card"));
        assertTrue(resizedBox.width > initialBox.width + 80,
                "Expected wider dialog after resize drag: initial=" + initialBox.width + ", resized=" + resizedBox.width);
        assertTrue(resizedBox.height > initialBox.height + 50,
                "Expected taller dialog after resize drag: initial=" + initialBox.height + ", resized=" + resizedBox.height);

        page.locator("#text-cell-resize-handle").dblclick();
        BoundingBox resetBox = requireBoundingBox(page.locator("#text-cell-modal-card"));
        assertEquals(initialBox.width, resetBox.width, 2.0);
        assertEquals(initialBox.height, resetBox.height, 2.0);

        // Drag resize again so persistence across reopen is also verified
        gripBox = requireBoundingBox(page.locator("#text-cell-resize-handle"));
        gripCx = gripBox.x + gripBox.width / 2.0;
        gripCy = gripBox.y + gripBox.height / 2.0;
        page.mouse().move(gripCx, gripCy);
        page.mouse().down();
        page.mouse().move(gripCx + 50, gripCy + 30);
        page.mouse().up();
        BoundingBox persistedTarget = requireBoundingBox(page.locator("#text-cell-modal-card"));

        // Use Find & Replace and write multi-line text inside the popup text editor
        page.locator("#text-cell-textarea").fill("alpha line\nbeta line");
        page.locator("#text-cell-find-btn").click();
        assertThat(page.locator("#text-cell-find-bar")).isVisible();
        page.locator("#text-cell-find-input").fill("line");
        assertThat(page.locator("#text-cell-find-count")).hasText("1 of 2");
        page.locator("#text-cell-find-close-btn").click();

        page.locator("#text-cell-tools-btn").click();
        page.locator("#text-cell-tools-menu button[data-txt-action='upper']").click();
        assertThat(page.locator("#text-cell-textarea")).hasValue("alpha line\nBETA LINE");

        page.locator("#text-cell-apply-btn").click();
        assertThat(page.locator("#text-cell-modal")).isHidden();
        assertThat(nameCell).hasClass(Pattern.compile(".*dirty.*"));
        Locator nameInput = nameCell.locator("input.cell-input[data-col-name=\"name\"]");
        assertThat(nameInput).hasClass(Pattern.compile(".*is-multiline.*"));
        assertThat(nameInput).hasValue("alpha line ⏎ BETA LINE");

        // Commit staged multi-line string edit and reload grid to verify SQLite persistence
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update(s)");
        page.locator("#refresh-btn").click();

        Locator reloadedFirstNameCell = page.locator("#grid-body tr:not(.new-row)").first()
                .locator("td").filter(new Locator.FilterOptions().setHas(
                        page.locator("input.cell-input[data-col-name=\"name\"]"))).first();
        reloadedFirstNameCell.locator("button.cell-text-edit-btn").click();
        assertThat(page.locator("#text-cell-modal")).isVisible();
        BoundingBox reopenedBox = requireBoundingBox(page.locator("#text-cell-modal-card"));
        assertEquals(persistedTarget.width, reopenedBox.width, 2.0);
        assertEquals(persistedTarget.height, reopenedBox.height, 2.0);
        assertThat(page.locator("#text-cell-textarea")).hasValue("alpha line\nBETA LINE");
        page.locator("#text-cell-cancel-btn").click();
        assertThat(page.locator("#text-cell-modal")).isHidden();

        // 2. New row: edit string cell via popup text editor and commit new row
        Locator newRow = page.locator("#grid-body tr.new-row").first();
        newRow.locator("input.cell-input[data-col-name=\"sku\"]").fill("SKU-POPUP-1");
        Locator newNameCell = newRow.locator("td").filter(new Locator.FilterOptions().setHas(
                page.locator("input.cell-input[data-col-name=\"name\"]"))).first();
        newNameCell.locator("button.cell-text-edit-btn").click();
        assertThat(page.locator("#text-cell-modal")).isVisible();
        page.locator("#text-cell-textarea").fill("Popup Created\nSecond Line");
        page.locator("#text-cell-apply-btn").click();
        newRow.locator("input.cell-input[data-col-name=\"category\"]").fill("Hardware");
        newRow.locator("input.cell-input[data-col-name=\"price\"]").fill("15.50");
        newRow.locator("input.cell-input[data-col-name=\"stock\"]").fill("12");
        newRow.locator("input.cell-input[data-col-name=\"status\"]").fill("Active");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted 1 row(s)");

        // 3. Read-only string cell: double-click opens popup text editor in read-only mode
        page.locator(".nav-section-toggle[data-section-key=\"system\"]").click();
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasources\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasources");
        Locator roCell = page.locator("#grid-body tr:not(.new-row) td.cell-readonly-string").first();
        roCell.dblclick();
        assertThat(page.locator("#text-cell-modal")).isVisible();
        assertThat(page.locator("#text-cell-apply-btn")).isHidden();
        assertThat(page.locator("#text-cell-textarea")).not().isEditable();
        page.locator("#text-cell-close").click();
        assertThat(page.locator("#text-cell-modal")).isHidden();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void createsAndPromptsForParameterizedViewViaUiAndDsUri() {
        // 1. Create a parameterized View via + View
        page.locator("#derive-ds-btn").click();
        assertThat(page.locator("#derive-modal")).isVisible();
        page.locator("#derive-id").fill("param-stock");
        page.locator("#derive-kind").selectOption("SQL_QUERY");
        page.locator("#derive-source-ds").selectOption("inventory");
        page.locator("#derive-sql").fill("SELECT id, sku, name, category, stock FROM Inventory WHERE category = :category AND stock <= :max_stock ORDER BY id ASC");

        // Detect parameters automatically from SQL and configure :max_stock as INTEGER
        page.locator("#derive-detect-params-btn").click();
        assertThat(page.locator("#derive-params-list .derive-param-row")).hasCount(2);
        Locator maxStockRow = page.locator("#derive-params-list .derive-param-row").nth(1);
        assertThat(maxStockRow.locator("input.derive-param-name")).hasValue("max_stock");
        maxStockRow.locator("select.derive-param-type").selectOption("INTEGER");
        maxStockRow.locator("input.derive-param-label").fill("Max Stock");

        page.locator("#derive-submit").click();
        assertThat(page.locator("#derive-modal")).isHidden();

        // 2. Opening the newly created parameterized View prompts the user via #view-params-modal
        assertThat(page.locator("#view-params-modal")).isVisible();
        assertThat(page.locator("#view-params-title")).containsText("param-stock");
        assertThat(page.locator("#derived-nav .nav-item[data-nav-key=\"views:param-stock\"]")).containsText("PARAM");
        assertThat(page.locator("#view-params-fields .view-param-header").nth(0)).hasText("categorySTRING");
        assertThat(page.locator("#view-params-fields .view-param-header").nth(1)).hasText("Max StockINTEGER");

        // Submitting empty required parameter shows validation error
        page.locator("#view-params-submit").click();
        assertThat(page.locator("#view-params-error")).isVisible();
        assertThat(page.locator("#view-params-error")).containsText("required");

        // Fill parameter values and run View
        page.locator("#view-params-fields [data-param-name=\"category\"]").fill("Hardware");
        page.locator("#view-params-fields [data-param-name=\"max_stock\"]").fill("200");
        page.locator("#view-params-submit").click();
        assertThat(page.locator("#view-params-modal")).isHidden();

        assertThat(page.locator("#grid-title")).hasText("View: param-stock");
        assertThat(page.locator("#params-bar")).isVisible();
        assertThat(page.locator("#params-bar input[data-view-param=\"category\"]")).hasValue("Hardware");
        assertThat(page.locator("#params-bar input[data-view-param=\"max_stock\"]")).hasValue("200");
        int hwCount = page.locator("#grid-body tr:not(.new-row)").count();
        assertTrue(hwCount >= 1, "Expected at least 1 Hardware row with stock <= 200");

        // 3. Re-run with tighter max_stock directly from #params-bar
        page.locator("#params-bar input[data-view-param=\"max_stock\"]").fill("10");
        page.locator("#view-params-bar-run-btn").click();
        assertThat(page.locator("#grid-body tr.grid-empty-row")).isVisible();

        // 4. Invoke directly via ds:// URI with query params without prompting
        page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/views/param-stock?category=Hardware&max_stock=200");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#view-params-modal")).isHidden();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(hwCount);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsBrowserLightAndDarkThemeWithToggleOverrideAndPersistence() {
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();
        List<String> themeErrors = new ArrayList<>();
        try (BrowserContext themeContext = browser.newContext(new Browser.NewContextOptions()
                .setViewportSize(1440, 900)
                .setColorScheme(ColorScheme.LIGHT))) {
            Page themePage = themeContext.newPage();
            themePage.onPageError(err -> themeErrors.add("pageerror: " + err));
            themePage.onConsoleMessage(msg -> {
                if ("error".equals(msg.type()) && !msg.text().contains("422")) {
                    themeErrors.add("console.error: " + msg.text());
                }
            });

            themePage.navigate(baseUrl + "/");
            assertThat(themePage.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            // 1. Auto mode tracks browser Light preference
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertThat(themePage.locator("#theme-mode-auto-btn")).hasAttribute("aria-pressed", "true");
            assertThat(themePage.locator("#theme-mode-light-btn")).hasAttribute("aria-pressed", "false");
            assertThat(themePage.locator("#theme-mode-dark-btn")).hasAttribute("aria-pressed", "false");
            assertEquals("rgb(248, 250, 252)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));
            assertEquals("rgb(15, 23, 42)",
                    themePage.evaluate("() => getComputedStyle(document.body).color"));

            // 2. Live browser switch to Dark updates UI automatically in Auto mode
            themePage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.DARK));
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertEquals("rgb(15, 23, 42)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            // 3. Explicit Light toggle overrides browser Dark and persists in localStorage
            themePage.locator("#theme-mode-light-btn").click();
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "light");
            assertThat(themePage.locator("#theme-mode-light-btn")).hasAttribute("aria-pressed", "true");
            assertEquals("light", themePage.evaluate("() => window.localStorage.getItem('datasheet.theme')"));
            assertEquals("rgb(248, 250, 252)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            // 4. Browser scheme switches and reload preserve the Light override
            themePage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.LIGHT));
            themePage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.DARK));
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "light");
            themePage.reload();
            assertThat(themePage.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "light");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "light");
            assertEquals("rgb(248, 250, 252)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            // 5. Explicit Dark toggle overrides browser Light and persists across reload
            themePage.emulateMedia(new Page.EmulateMediaOptions().setColorScheme(ColorScheme.LIGHT));
            themePage.locator("#theme-mode-dark-btn").click();
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "dark");
            assertEquals("dark", themePage.evaluate("() => window.localStorage.getItem('datasheet.theme')"));
            themePage.reload();
            assertThat(themePage.locator("#grid-body tr:not(.new-row)")).hasCount(4);
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "dark");
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "dark");
            assertEquals("rgb(15, 23, 42)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            // 6. Clicking Auto clears the manual override and follows browser Light immediately
            themePage.locator("#theme-mode-auto-btn").click();
            assertNull(themePage.evaluate("() => window.localStorage.getItem('datasheet.theme')"));
            assertThat(themePage.locator("html")).hasAttribute("data-theme-mode", "system");
            assertThat(themePage.locator("html")).hasAttribute("data-theme", "light");
            assertEquals("rgb(248, 250, 252)",
                    themePage.evaluate("() => getComputedStyle(document.body).backgroundColor"));

            assertTrue(themeErrors.isEmpty(), "Unexpected browser errors during theme test: " + themeErrors);
        }
    }

    @Test
    void defaultsToEmptyGuidanceAndRestoresLastDisplayedViewAcrossReloadRestartAndSwitch(@TempDir Path freshDir) throws Exception {
        List<String> uiErrors = new ArrayList<>();
        int port1;
        try (SiteEngineServer server1 = new SiteEngineServer(new SiteConfig("last-view-ui-cell", "127.0.0.1", 0, freshDir, true, null));
             BrowserContext ctx1 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            server1.start();
            port1 = server1.getActualPort();
            String baseUrl1 = "http://127.0.0.1:" + port1;
            Page p1 = ctx1.newPage();
            p1.onPageError(err -> uiErrors.add("pageerror: " + err));
            p1.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    uiErrors.add("console.error: " + msg.text());
                }
            });

            // 1. Fresh datasheet shows empty guidance view, not a SQL datasource
            p1.navigate(baseUrl1 + "/");
            assertThat(p1.locator("#workspace-empty-view")).isVisible();
            assertThat(p1.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
            assertThat(p1.locator("#grid-container")).not().isVisible();
            assertThat(p1.locator("#grid-bar")).not().isVisible();
            assertThat(p1.locator("#refresh-btn")).not().isVisible();
            assertThat(p1.locator("#commit-btn")).not().isVisible();
            assertThat(p1.locator("#ds-location-input")).hasValue("ds://last-view-ui-cell/datasheets/default");

            // 2. Collapse sidebar -> Show Sidebar button restores it
            p1.locator("#sidebar-toggle-btn").click();
            assertThat(p1.locator("#workspace-empty-show-sidebar-btn")).isVisible();
            p1.locator("#workspace-empty-show-sidebar-btn").click();
            assertThat(p1.locator("#sidebar")).isVisible();
            assertThat(p1.locator("#workspace-empty-show-sidebar-btn")).not().isVisible();

            // 3. Open Form -> reload -> Form restored
            Response formLv = p1.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> p1.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-entry-master-detail\"]").click());
            assertEquals(200, formLv.status());
            assertThat(p1.locator("#form-runtime-view")).isVisible();
            p1.reload();
            assertThat(p1.locator("#grid-title")).containsText("order-entry-master-detail");
            assertThat(p1.locator("#form-runtime-view")).isVisible();

            // 4. Open Report -> reload -> Report restored
            Response reportLv = p1.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> p1.locator("#reports-nav .nav-item[data-nav-key=\"report:inventory-executive-summary\"]").click());
            assertEquals(200, reportLv.status());
            assertThat(p1.locator("#report-viewer-view")).isVisible();
            p1.reload();
            assertThat(p1.locator("#grid-title")).containsText("inventory-executive-summary");
            assertThat(p1.locator("#report-viewer-view")).isVisible();

            // 5. Open Application -> reload -> Application detail restored
            Response appLv = p1.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> p1.locator("#apps-nav .nav-item[data-nav-key=\"app:operations-portal\"]").click());
            assertEquals(200, appLv.status());
            assertThat(p1.locator("#app-detail-view")).isVisible();
            p1.reload();
            assertThat(p1.locator("#grid-title")).containsText("operations-portal");
            assertThat(p1.locator("#app-detail-view")).isVisible();

            // 6. Open View -> reload -> View restored
            Response viewLv = p1.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> p1.locator("#derived-nav .nav-item[data-nav-key=\"views:orders-pipeline\"]").click());
            assertEquals(200, viewLv.status());
            assertThat(p1.locator("#grid-title")).hasText("View: orders-pipeline");
            p1.reload();
            assertThat(p1.locator("#grid-title")).hasText("View: orders-pipeline");
            assertThat(p1.locator("#grid-container")).isVisible();

            // 7. Open SQL table (inventory / Orders), wait for server persistence, then stop server1
            Response sqlLv = p1.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> p1.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]").click());
            assertEquals(200, sqlLv.status());
            assertThat(p1.locator("#grid-title")).hasText("inventory / Orders");
        }

        // Restart SiteEngineServer on a fresh port with brand-new BrowserContext (empty localStorage)
        try (SiteEngineServer server2 = new SiteEngineServer(new SiteConfig("last-view-ui-cell", "127.0.0.1", 0, freshDir, true, null));
             BrowserContext ctx2 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
             HttpClient http = HttpClient.newHttpClient()) {
            server2.start();
            String baseUrl2 = "http://127.0.0.1:" + server2.getActualPort();
            Page p2 = ctx2.newPage();
            p2.onPageError(err -> uiErrors.add("pageerror2: " + err));
            p2.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    uiErrors.add("console.error2: " + msg.text());
                }
            });

            p2.navigate(baseUrl2 + "/");
            assertThat(p2.locator("#grid-title")).hasText("inventory / Orders");
            assertThat(p2.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            // 8. Create blank Datasheet -> shows empty guidance; switch back to default -> restores Orders
            p2.locator("#new-datasheet-btn").click();
            p2.locator("#ds-ws-create-id").fill("ops-ws");
            p2.locator("#ds-ws-create-name").fill("Ops Workspace");
            p2.locator("#ds-ws-create-submit").click();
            assertThat(p2.locator("#datasheet-select")).hasValue("ops-ws");
            assertThat(p2.locator("#workspace-empty-view")).isVisible();
            assertThat(p2.locator("#workspace-empty-title")).hasText("Ops Workspace");

            p2.locator("#datasheet-select").selectOption("default");
            assertThat(p2.locator("#grid-title")).hasText("inventory / Orders");
            assertThat(p2.locator("#grid-body tr:not(.new-row)")).hasCount(4);

            // 9. Open a table, drop it externally via REST, reload -> clean empty guidance with no error banner
            HttpResponse<String> createTbl = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl2 + "/datasheets/default/api/v1/datasources/inventory/tables"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(Map.of(
                                    "tableName", "TempCheck",
                                    "columns", List.of(
                                            Map.of("name", "id", "datasheetType", "INTEGER", "primaryKey", true),
                                            Map.of("name", "label", "datasheetType", "STRING", "nullable", true))))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, createTbl.statusCode(), createTbl.body());

            Response tempLv = p2.waitForResponse(
                    r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                    () -> {
                        p2.locator("#ds-location-input").fill("ds://last-view-ui-cell/datasheets/default/inventory/TempCheck");
                        p2.locator("#ds-location-input").press("Enter");
                    });
            assertEquals(200, tempLv.status());
            assertThat(p2.locator("#grid-title")).hasText("inventory / TempCheck");

            HttpResponse<String> dropTbl = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl2 + "/datasheets/default/api/v1/datasources/inventory/tables/TempCheck"))
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, dropTbl.statusCode(), dropTbl.body());

            p2.reload();
            assertThat(p2.locator("#workspace-empty-view")).isVisible();
            assertThat(p2.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
            assertThat(p2.locator("#banner")).not().isVisible();
        }

        assertTrue(uiErrors.isEmpty(), "Unexpected browser errors: " + uiErrors);
    }

    @Test
    void reordersDatasheetColumnsByDragAndDropAndPersistsAcrossReload() {
        Locator resetColsBtn = page.locator("#reset-col-order-btn");
        assertThat(resetColsBtn).isHidden();

        List<String> defaultHeaders = List.of("id (PK)", "sku", "name", "category", "price", "stock", "status");
        assertEquals(defaultHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        // 1. Resize 'price' wider first so we can verify widths follow column across reorder
        Locator priceHeader = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"price\"]");
        Locator priceResizer = priceHeader.locator(".col-resizer");
        BoundingBox resizerBox = requireBoundingBox(priceResizer);
        double priceBeforeWidth = requireBoundingBox(priceHeader).width;
        page.mouse().move(resizerBox.x + resizerBox.width / 2.0, resizerBox.y + resizerBox.height / 2.0);
        page.mouse().down();
        page.mouse().move(resizerBox.x + 70, resizerBox.y + resizerBox.height / 2.0);
        page.mouse().up();
        double priceResizedWidth = requireBoundingBox(priceHeader).width;
        assertTrue(priceResizedWidth > priceBeforeWidth + 40,
                "Expected price width to grow from " + priceBeforeWidth + " to > " + (priceBeforeWidth + 40) + ", got " + priceResizedWidth);

        // 2. Stage an unsaved cell edit to ensure dirty edits survive column drag-and-drop
        Locator firstStockInput = page.locator("#grid-body tr:not(.new-row)").first().locator("input[data-col-name=\"stock\"]");
        String originalStock = firstStockInput.inputValue();
        firstStockInput.fill("999");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");

        // 3. Drag 'price' before 'sku' (target left half)
        Locator skuHeader = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"sku\"]");
        BoundingBox priceBox = requireBoundingBox(priceHeader);
        BoundingBox skuBox = requireBoundingBox(skuHeader);
        priceHeader.dragTo(skuHeader, new Locator.DragToOptions()
                .setSourcePosition(priceBox.width / 2.0, priceBox.height / 2.0)
                .setTargetPosition(Math.max(8.0, skuBox.width * 0.2), skuBox.height / 2.0));

        assertEquals(
                List.of("id (PK)", "price", "sku", "name", "category", "stock", "status"),
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());
        assertEquals(
                List.of("Filter id", "Filter price", "Filter sku", "Filter name", "Filter category", "Filter stock", "Filter status"),
                page.locator("#grid-head tr.filter-row input.col-filter-input").evaluateAll(
                        "els => els.map(e => e.getAttribute('aria-label'))"));
        assertEquals(
                List.of("price", "sku", "name", "category", "stock", "status"),
                page.locator("#grid-body tr:not(.new-row)").first().locator("input[data-col-name]").evaluateAll(
                        "els => els.map(e => e.dataset.colName)"));
        assertEquals(
                List.of("id", "price", "sku", "name", "category", "stock", "status"),
                page.locator("#grid-body tr.new-row").first().locator("input[data-col-name]").evaluateAll(
                        "els => els.map(e => e.dataset.colName)"));

        // Verify dirty edit survived and no accidental sort was triggered by the drag
        // td indices: 0=gutter, 1=id(PK), 2=price, 3=sku, 4=name, 5=category, 6=stock, 7=status
        Locator stockTdAfterMove = page.locator("#grid-body tr:not(.new-row)").first().locator("td").nth(6);
        assertThat(stockTdAfterMove).hasClass(Pattern.compile(".*\\bdirty\\b.*"));
        assertThat(stockTdAfterMove.locator("input[data-col-name=\"stock\"]")).hasValue("999");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        assertThat(page.locator("#grid-head tr.header-row th.is-sorted")).hasCount(0);

        // Verify 'price' retained its resized width at its new position
        double movedPriceWidth = requireBoundingBox(
                page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"price\"]")).width;
        assertEquals(priceResizedWidth, movedPriceWidth, 2.0);
        assertThat(resetColsBtn).isVisible();

        // 4. Drag adjacent column 'sku' onto 'name' (center-to-center dragTo)
        page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"sku\"]")
                .dragTo(page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"name\"]"));
        assertEquals(
                List.of("id (PK)", "price", "name", "sku", "category", "stock", "status"),
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        // 5. Drag 'id' onto right half of 'status' -> moves to the rightmost position
        Locator idHeader = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"id\"]");
        Locator statusHeader = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"status\"]");
        BoundingBox idBox = requireBoundingBox(idHeader);
        BoundingBox statusBox = requireBoundingBox(statusHeader);
        idHeader.dragTo(statusHeader, new Locator.DragToOptions()
                .setSourcePosition(idBox.width / 2.0, idBox.height / 2.0)
                .setTargetPosition(statusBox.width - 8.0, statusBox.height / 2.0));

        List<String> finalCustomHeaders = List.of("price", "name", "sku", "category", "stock", "status", "id (PK)");
        assertEquals(finalCustomHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        // Discard pending edit cleanly
        page.locator("#discard-btn").click();
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");
        assertThat(page.locator("#grid-body tr:not(.new-row)").first().locator("input[data-col-name=\"stock\"]"))
                .hasValue(originalStock);

        // 6. Switch to another table (independent order) and back, then reload page -> order persists
        page.locator(".nav-section-toggle[data-section-key=\"system\"]").click();
        assertThat(page.locator("#system-nav")).isVisible();
        page.locator("#system-nav .nav-item[data-nav-key=\"system:site:system:Datasources\"]").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Datasources");
        assertThat(resetColsBtn).isHidden();

        Response backResp = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                () -> page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click());
        assertEquals(200, backResp.status());
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertEquals(finalCustomHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());
        assertThat(resetColsBtn).isVisible();

        page.reload();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertEquals(finalCustomHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());
        assertThat(resetColsBtn).isVisible();

        // 7. Reset columns restores default order and persists across reload
        resetColsBtn.click();
        assertEquals(defaultHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());
        assertThat(resetColsBtn).isHidden();

        page.reload();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertEquals(defaultHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());
        assertThat(resetColsBtn).isHidden();

        // 8. Column resizer drag still resizes without reordering
        Locator nameHeader = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"name\"]");
        double nameBeforeWidth = requireBoundingBox(nameHeader).width;
        BoundingBox nameResizerBox = requireBoundingBox(nameHeader.locator(".col-resizer"));
        page.mouse().move(nameResizerBox.x + nameResizerBox.width / 2.0, nameResizerBox.y + nameResizerBox.height / 2.0);
        page.mouse().down();
        page.mouse().move(nameResizerBox.x + 60, nameResizerBox.y + nameResizerBox.height / 2.0);
        page.mouse().up();
        assertTrue(requireBoundingBox(nameHeader).width > nameBeforeWidth + 35);
        assertEquals(defaultHeaders,
                page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts());

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void reordersColumnsOnGridWithPinnedTryColumnAndSqlSessionResultGrid() {
        // 1. Open Hosted Endpoints grid (has pinned '#' and 'Try' columns on the left)
        page.locator("#endpoints-nav .nav-item").click();
        assertThat(page.locator("#grid-title")).hasText("site:system / Endpoints");
        List<String> initialEndpointHeaders = page.locator("#grid-head tr.header-row th.sortable-col .th-name").allInnerTexts();
        assertTrue(initialEndpointHeaders.size() >= 3);
        List<String> initialEndpointCols = page.locator("#grid-head tr.header-row th.sortable-col")
                .all().stream().map(el -> el.getAttribute("data-col-name")).toList();

        String col0 = initialEndpointCols.get(0);
        String col2 = initialEndpointCols.get(2);
        Locator srcTh = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"" + col2 + "\"]");
        Locator tgtTh = page.locator("#grid-head tr.header-row th.sortable-col[data-col-name=\"" + col0 + "\"]");
        BoundingBox srcBox = requireBoundingBox(srcTh);
        BoundingBox tgtBox = requireBoundingBox(tgtTh);
        srcTh.dragTo(tgtTh, new Locator.DragToOptions()
                .setSourcePosition(srcBox.width / 2.0, srcBox.height / 2.0)
                .setTargetPosition(Math.max(8.0, tgtBox.width * 0.2), tgtBox.height / 2.0));

        // '#' and 'Try' remain pinned at indices 0 and 1
        assertThat(page.locator("#grid-head tr.header-row th").nth(0)).containsText("#");
        assertThat(page.locator("#grid-head tr.header-row th").nth(1)).containsText("Try");
        assertThat(page.locator("#grid-body tr:not(.new-row)").first().locator("td").nth(1).locator("button"))
                .hasText("Try");

        List<String> expectedEndpointCols = new ArrayList<>(initialEndpointCols);
        expectedEndpointCols.remove(col2);
        expectedEndpointCols.addFirst(col2);
        assertEquals(expectedEndpointCols,
                page.locator("#grid-head tr.header-row th.sortable-col")
                        .all().stream().map(el -> el.getAttribute("data-col-name")).toList());
        assertThat(page.locator("#reset-col-order-btn")).isVisible();
        page.locator("#reset-col-order-btn").click();
        assertThat(page.locator("#reset-col-order-btn")).isHidden();

        // 2. Open SQL Session and reorder result grid columns by drag-and-drop
        page.locator("#sql-nav .tree-group[data-group-key=\"sql:inventory\"] button.sql-session-open-btn").click();
        assertThat(page.locator("#sql-session-panel")).isVisible();
        page.locator("#sql-session-editor").fill("SELECT sku, name, price FROM Inventory ORDER BY id");
        page.locator("#sql-session-run-btn").click();

        assertThat(page.locator("#sql-session-result-head th")).hasCount(4);
        assertThat(page.locator("#sql-session-result-body tr")).hasCount(4);

        Locator firstSqlRowTds = page.locator("#sql-session-result-body tr").first().locator("td");
        String firstSku = firstSqlRowTds.nth(1).innerText();
        String firstName = firstSqlRowTds.nth(2).innerText();
        String firstPrice = firstSqlRowTds.nth(3).innerText();

        Locator sqlPriceTh = page.locator("#sql-session-result-head th[data-col-name=\"price\"]");
        Locator sqlSkuTh = page.locator("#sql-session-result-head th[data-col-name=\"sku\"]");
        BoundingBox sqlPriceBox = requireBoundingBox(sqlPriceTh);
        BoundingBox sqlSkuBox = requireBoundingBox(sqlSkuTh);
        sqlPriceTh.dragTo(sqlSkuTh, new Locator.DragToOptions()
                .setSourcePosition(sqlPriceBox.width / 2.0, sqlPriceBox.height / 2.0)
                .setTargetPosition(Math.max(8.0, sqlSkuBox.width * 0.2), sqlSkuBox.height / 2.0));

        assertEquals(
                List.of("price", "sku", "name"),
                page.locator("#sql-session-result-head th .sql-res-col-name").allInnerTexts());
        assertThat(page.locator("#sql-session-result-body tr").first().locator("td").nth(1)).hasText(firstPrice);
        assertThat(page.locator("#sql-session-result-body tr").first().locator("td").nth(2)).hasText(firstSku);
        assertThat(page.locator("#sql-session-result-body tr").first().locator("td").nth(3)).hasText(firstName);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void logicSidebarItemsMatchNavStyleAndOpenHookDetailScreen() throws Exception {
        // 1. Sidebar renders PriceGuardPlugin as a standard .nav-item without hook-card chips or inline details
        Locator hooksList = page.locator("#hooks-list");
        Locator priceGuardItem = hooksList.locator(".nav-item[data-hook-id=\"hook-price-guard\"]");
        assertThat(priceGuardItem).isVisible();
        assertThat(priceGuardItem).containsText("PriceGuardPlugin");
        assertThat(priceGuardItem).containsText("JVM");
        assertThat(hooksList.locator(".hook-card")).hasCount(0);
        assertThat(hooksList.locator(".ds-badge")).hasCount(0);
        assertThat(hooksList.locator("code")).hasCount(0);
        String sidebarText = priceGuardItem.innerText();
        assertFalse(sidebarText.contains("Target:"), "Sidebar item should not show inline target detail: " + sidebarText);
        assertFalse(sidebarText.contains("Git:"), "Sidebar item should not show inline git detail: " + sidebarText);

        // 2. Clicking the sidebar item activates it and shows all details on #hook-detail-view
        Response lastViewResp = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                priceGuardItem::click);
        assertEquals(200, lastViewResp.status());

        assertThat(priceGuardItem).hasClass(Pattern.compile(".*\\bactive\\b.*"));
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#grid-container")).not().isVisible();
        assertThat(page.locator("#grid-title")).hasText("Code · PriceGuardPlugin");
        assertThat(page.locator("#ds-location-input")).hasValue("ds://ui-test-site/datasheets/default/logic/hook-price-guard");

        assertThat(page.locator("#hook-detail-name")).hasText("PriceGuardPlugin");
        assertThat(page.locator("#hook-detail-id")).hasText("hook-price-guard");
        assertThat(page.locator("#hook-detail-runtime")).hasText("jvm-inprocess");
        assertThat(page.locator("#hook-detail-datasource")).hasText("inventory");
        assertThat(page.locator("#hook-detail-table")).hasText("Inventory");
        assertThat(page.locator("#hook-detail-column")).hasText("price");
        assertThat(page.locator("#hook-detail-class")).hasText("org.reldb.datasheet.workspace.hooks.PriceGuardPlugin");
        assertThat(page.locator("#hook-detail-git-repo")).hasText("code/java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java");
        assertThat(page.locator("#hook-detail-git-commit")).hasText("Live (auto-reload)");
        assertThat(page.locator("#hook-detail-uri")).hasText("ds://ui-test-site/datasheets/default/logic/hook-price-guard");
        assertThat(page.locator("#hook-detail-badges")).containsText("jvm-inprocess");
        assertThat(page.locator("#hook-detail-badges")).containsText("Column");
        assertThat(page.locator("#hook-detail-badges")).containsText("Loaded");
        assertThat(page.locator("#open-hook-git-btn")).not().isVisible();

        // 3. Opening Runtimes workspace panel hides #hook-detail-view; closing restores it
        page.locator("#logic-runtime-btn").click();
        assertThat(page.locator("#logic-modal")).isVisible();
        assertThat(page.locator("#hook-detail-view")).not().isVisible();
        page.locator("#logic-modal-close").click();
        assertThat(page.locator("#logic-modal")).not().isVisible();
        assertThat(page.locator("#hook-detail-view")).isVisible();

        // 4. Open Target opens inventory / Inventory; Back returns to #hook-detail-view
        page.locator("#open-hook-target-btn").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
        assertThat(page.locator("#hook-detail-view")).not().isVisible();
        page.locator("#loc-back-btn").click();
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("Code · PriceGuardPlugin");

        // 5. Edit Code opens live PriceGuardPlugin.java in Code Workbench; collapsing Code and Hooks and navigating via location bar expands both
        page.locator("#open-hook-code-btn").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();
        assertThat(page.locator("#code-wb-file-path")).hasText("java/src/main/java/org/reldb/datasheet/workspace/hooks/PriceGuardPlugin.java");
        page.locator("#code-wb-close-btn").click();

        page.locator("#git-nav .nav-item[data-nav-key=\"git:code:Source_Files\"]").click();
        assertThat(page.locator("#grid-title")).hasText("git:code / Source_Files");
        Locator hooksSectionToggle = page.locator(".nav-section-toggle[data-section-key=\"hooks\"]");
        Locator codeSectionToggle = page.locator(".nav-section-toggle[data-section-key=\"code\"]");
        hooksSectionToggle.click();
        assertThat(hooksSectionToggle).hasAttribute("aria-expanded", "false");
        assertThat(hooksList).not().isVisible();
        codeSectionToggle.click();
        assertThat(codeSectionToggle).hasAttribute("aria-expanded", "false");

        Response navLastViewResp = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                () -> {
                    page.locator("#ds-location-input").fill("ds://ui-test-site/datasheets/default/logic/hook-price-guard");
                    page.locator("#ds-location-go-btn").click();
                });
        assertEquals(200, navLastViewResp.status());
        assertThat(codeSectionToggle).hasAttribute("aria-expanded", "true");
        assertThat(hooksSectionToggle).hasAttribute("aria-expanded", "true");
        assertThat(hooksList).isVisible();
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("Code · PriceGuardPlugin");

        // 6. Reload restores #hook-detail-view via /last-view persistence
        page.reload();
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#grid-title")).hasText("Code · PriceGuardPlugin");
        assertThat(page.locator("#hook-detail-name")).hasText("PriceGuardPlugin");
        assertThat(hooksList.locator(".nav-item[data-hook-id=\"hook-price-guard\"]"))
                .hasClass(Pattern.compile(".*\\bactive\\b.*"));

        // 7. Register temporary hook, confirm dismiss keeps it, confirm accept removes it and clears view
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();
        String hookPayload = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "hookId", "hook-temp-quote",
                "datasourceId", "inventory",
                "tableName", "Orders",
                "pluginName", "InventoryQuotePlugin",
                "className", "org.reldb.datasheet.workspace.endpoints.InventoryQuotePlugin",
                "runtime", "jvm-inprocess"
        ));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> regResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/logic/hooks"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(hookPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, regResp.statusCode(), regResp.body());
        }

        page.reload();
        Locator tempHookItem = hooksList.locator(".nav-item[data-hook-id=\"hook-temp-quote\"]");
        assertThat(tempHookItem).isVisible();
        assertThat(tempHookItem).containsText("InventoryQuotePlugin");
        tempHookItem.click();
        assertThat(page.locator("#hook-detail-view")).isVisible();
        assertThat(page.locator("#hook-detail-id")).hasText("hook-temp-quote");
        assertThat(page.locator("#hook-detail-column")).hasText("All columns (table-level)");
        assertThat(page.locator("#open-hook-git-btn")).not().isVisible();

        page.onceDialog(Dialog::dismiss);
        page.locator("#delete-hook-btn").click();
        assertThat(tempHookItem).hasCount(1);
        assertThat(page.locator("#hook-detail-view")).isVisible();

        page.onceDialog(Dialog::accept);
        page.locator("#delete-hook-btn").click();
        assertThat(page.locator("#banner")).containsText("Removed hook 'InventoryQuotePlugin'");
        assertThat(tempHookItem).hasCount(0);
        assertThat(page.locator("#hook-detail-view")).not().isVisible();
        assertThat(page.locator("#workspace-empty-view")).isVisible();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    private static BoundingBox requireBoundingBox(Locator locator) {
        BoundingBox box = locator.boundingBox();
        assertNotNull(box);
        return box;
    }
}



