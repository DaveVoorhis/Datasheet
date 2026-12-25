package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ColorScheme;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.server.CellEngineServer;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordViewPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;

    @TempDir
    Path tempDir;

    private CellEngineServer server;
    private BrowserContext context;
    private Page page;
    private List<String> pageErrors;
    private String baseUrl;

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
        CellConfig config = new CellConfig("record-view-cell", "127.0.0.1", 0, tempDir, true, null);
        server = new CellEngineServer(config);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getActualPort();

        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        page = context.newPage();
        pageErrors = new ArrayList<>();
        attachErrorCollector(page, "main", pageErrors);

        page.navigate(baseUrl + "/");
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Inventory");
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

    private static void attachErrorCollector(Page target, String label, List<String> errors) {
        target.onPageError(err -> errors.add(label + " pageerror: " + err));
        target.onConsoleMessage(msg -> {
            String text = msg.text();
            if ("error".equals(msg.type()) && !text.contains("422") && !text.contains("412") && !text.contains("Precondition Failed")) {
                errors.add(label + " console.error: " + text);
            }
        });
    }

    private List<String> recordFieldOrder() {
        return page.locator("#record-view tbody.record-fields-tbody tr.rv-field-row")
                .all()
                .stream()
                .map(row -> row.getAttribute("data-col-name"))
                .toList();
    }

    private List<String> gridHeaderOrder() {
        return page.locator("#grid-head tr.header-row th.sortable-col")
                .all()
                .stream()
                .map(th -> th.getAttribute("data-col-name"))
                .toList();
    }

    private void createWideAndPagedTables() throws Exception {
        Path dbPath = tempDir.resolve("datasheets/default/db/inventory.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE WideCatalog (
                        id INTEGER PRIMARY KEY,
                        col_01 TEXT, col_02 TEXT, col_03 TEXT, col_04 TEXT,
                        col_05 TEXT, col_06 TEXT, col_07 TEXT, col_08 TEXT,
                        col_09 TEXT, col_10 TEXT, col_11 TEXT, col_12 TEXT,
                        col_13 TEXT, col_14 TEXT, col_15 TEXT, col_16 TEXT
                    )
                    """);
            for (int r = 1; r <= 3; r++) {
                StringBuilder vals = new StringBuilder();
                vals.append(r);
                for (int c = 1; c <= 16; c++) {
                    vals.append(", 'R").append(r).append("-C").append(c).append("'");
                }
                st.execute("INSERT INTO WideCatalog VALUES (" + vals + ")");
            }

            st.execute("""
                    CREATE TABLE PagedNotes (
                        id INTEGER PRIMARY KEY,
                        title TEXT NOT NULL,
                        amount INTEGER NOT NULL,
                        payload TEXT
                    )
                    """);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO PagedNotes (id, title, amount, payload) VALUES (?, ?, ?, ?)")) {
                for (int i = 1; i <= 60; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, String.format("Note %02d", i));
                    ps.setInt(3, i * 10);
                    ps.setString(4, "{\"seq\":" + i + ",\"tag\":\"t" + i + "\"}");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
        }
    }

    @Test
    void togglesBetweenGridAndRecordOnWideTableWithZeroHorizontalOverflowAndPersistence() throws Exception {
        createWideAndPagedTables();
        page.reload();
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("WideCatalog")).click();
        assertThat(page.locator("#grid-title")).hasText("inventory / WideCatalog");
        assertThat(page.locator("#layout-grid-btn")).hasAttribute("aria-pressed", "true");
        assertThat(page.locator("#layout-record-btn")).hasAttribute("aria-pressed", "false");

        // Confirm horizontal grid overflows horizontally on 16+ columns
        Number gridScrollOverflow = (Number) page.locator("#grid-container")
                .evaluate("el => el.scrollWidth - el.clientWidth");
        assertNotNull(gridScrollOverflow);
        assertTrue(gridScrollOverflow.doubleValue() > 0.0,
                "Expected wide table in Grid mode to overflow horizontally");

        // Select row 2 (index 1) via active cell in Grid mode before toggling
        page.locator("#grid-body tr:not(.new-row)").nth(1).locator("input[data-col-name=\"col_02\"]").click();

        // Switch to Record mode -> lands on record 2 with all 17 fields stacked vertically and zero horizontal overflow
        page.locator("#layout-record-btn").click();
        assertThat(page.locator("#layout-record-btn")).hasAttribute("aria-pressed", "true");
        assertThat(page.locator("#data-grid")).isHidden();
        assertThat(page.locator("#record-view")).isVisible();
        assertThat(page.locator("#rv-jump-input")).hasValue("2");
        assertThat(page.locator("#rv-total-label")).hasText("of 3");
        assertThat(page.locator("#record-view tr.rv-field-row")).hasCount(17);
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"col_02\"]")).hasValue("R2-C2");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"col_16\"]")).hasValue("R2-C16");

        Number recordScrollOverflow = (Number) page.locator("#grid-container")
                .evaluate("el => el.scrollWidth - el.clientWidth");
        assertNotNull(recordScrollOverflow);
        assertTrue(recordScrollOverflow.doubleValue() <= 1.0,
                "Expected Record mode to have zero horizontal overflow, got: " + recordScrollOverflow);

        // Toggle back to Grid mode -> hands off current record selection back to grid
        page.locator("#rv-next-btn").click();
        assertThat(page.locator("#rv-jump-input")).hasValue("3");
        page.locator("#layout-grid-btn").click();
        assertThat(page.locator("#data-grid")).isVisible();
        assertThat(page.locator("#record-view")).isHidden();
        assertThat(page.locator("#grid-body tr:not(.new-row)").nth(2)).hasClass(Pattern.compile(".*row-selected.*"));

        // Switch back to Record mode and verify persistence across reload
        page.locator("#layout-record-btn").click();
        assertThat(page.locator("#record-view")).isVisible();
        page.reload();
        assertThat(page.locator("#record-view")).isVisible();
        assertThat(page.locator("#layout-record-btn")).hasAttribute("aria-pressed", "true");

        // Light mode rendering sanity check
        page.locator("#theme-mode-light-btn").click();
        assertThat(page.locator("html")).hasAttribute("data-theme", "light");
        assertThat(page.locator("#record-view .record-view-card")).isVisible();
        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void navigatesRecordsAcrossPagesAndChunksWithoutRunawayPrefetch() throws Exception {
        createWideAndPagedTables();
        page.reload();
        page.locator("#sql-nav .nav-item", new Page.LocatorOptions().setHasText("PagedNotes")).click();
        assertThat(page.locator("#grid-title")).hasText("inventory / PagedNotes");
        page.locator("#page-size-select").selectOption("25");
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 3");

        page.locator("#layout-record-btn").click();
        assertThat(page.locator("#rv-jump-input")).hasValue("1");
        assertThat(page.locator("#rv-total-label")).hasText("of 25 (page 1)");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"title\"]")).hasValue("Note 01");

        // Jump input & Next/Prev/First/Last
        page.locator("#rv-jump-input").fill("25");
        page.locator("#rv-jump-input").press("Enter");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"title\"]")).hasValue("Note 25");

        // Next on record 25 of page 1 auto-advances to page 2 record 1
        page.locator("#rv-next-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 2 / 3");
        assertThat(page.locator("#rv-jump-input")).hasValue("1");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"title\"]")).hasValue("Note 26");

        // Prev on record 1 of page 2 auto-navigates back to page 1 record 25
        page.locator("#rv-prev-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 3");
        assertThat(page.locator("#rv-jump-input")).hasValue("25");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"title\"]")).hasValue("Note 25");

        // Switch to page 2, then First returns to page 1 record 1
        page.locator("#rv-next-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 2 / 3");
        page.locator("#rv-first-btn").click();
        assertThat(page.locator("#page-indicator")).hasText("Page 1 / 3");
        assertThat(page.locator("#rv-jump-input")).hasValue("1");

        // Infinite mode: switching to Infinite MUST NOT runaway-prefetch all 60 rows
        AtomicInteger rowsRequests = new AtomicInteger(0);
        page.onRequest(req -> {
            if (req.url().contains("/tables/PagedNotes/rows")) {
                rowsRequests.incrementAndGet();
            }
        });
        page.locator("#mode-infinite-btn").click();
        assertThat(page.locator("#pagination-summary")).hasText("Loaded 25 of 60 rows");
        page.waitForTimeout(350);
        assertEquals(1, rowsRequests.get(), "Record mode must not runaway-prefetch infinite chunks");
        assertThat(page.locator("#infinite-status")).hasText("Click Next or Load More for more");

        // Stepping Next past record 25 loads next chunk on demand and lands on record 26
        page.locator("#rv-last-btn").click();
        assertThat(page.locator("#rv-jump-input")).hasValue("25");
        page.locator("#rv-next-btn").click();
        assertThat(page.locator("#pagination-summary")).hasText("Loaded 50 of 60 rows");
        assertThat(page.locator("#rv-jump-input")).hasValue("26");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"title\"]")).hasValue("Note 26");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsEditingDirtyHandoffCommitDiscardInsertDeleteAndMultiSelect() {
        page.locator("#layout-record-btn").click();
        assertThat(page.locator("#rv-jump-input")).hasValue("1");

        // Edit stock on record 1 and verify dirty state survives toggling Record -> Grid -> Record
        Locator stockInput = page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]");
        String originalStock = stockInput.inputValue();
        stockInput.fill("777");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        assertThat(page.locator("#discard-btn")).isVisible();

        page.locator("#layout-grid-btn").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)").first().locator("input[data-col-name=\"stock\"]")).hasValue("777");
        assertThat(page.locator("#grid-body tr:not(.new-row)").first().locator("td.dirty")).hasCount(1);

        page.locator("#layout-record-btn").click();
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]")).hasValue("777");
        assertThat(page.locator("#record-view td.rv-value-td.dirty")).hasCount(1);

        // Discard reverts edit
        page.locator("#discard-btn").click();
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]")).hasValue(originalStock);
        assertThat(page.locator("#commit-btn")).isDisabled();

        // Edit and commit
        page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]").fill("555");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed 1 row update");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]")).hasValue("555");

        // Create new record via + New button and insert
        String existingStatus = page.locator("#record-view td.rv-value-td input[data-col-name=\"status\"]").inputValue();
        page.locator("#rv-new-btn").click();
        assertThat(page.locator("#record-view .record-new-badge")).hasText("New Record");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"sku\"]").fill("SKU-RV-1");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"name\"]").fill("Record View Item");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"category\"]").fill("Tools");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]").fill("12");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"price\"]").fill("99");
        page.locator("#record-view td.rv-value-td input[data-col-name=\"status\"]").fill(existingStatus);
        assertThat(page.locator("#rv-discard-insert-btn")).isVisible();

        // Navigate back to existing record and verify Unsaved New pill jumps back
        page.locator("#rv-first-btn").click();
        assertThat(page.locator("#rv-dirty-new-btn")).isVisible();
        assertThat(page.locator("#rv-dirty-new-btn")).containsText("Unsaved New (1)");
        page.locator("#rv-dirty-new-btn").click();
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"sku\"]")).hasValue("SKU-RV-1");

        page.locator("#rv-insert-btn").click();
        assertThat(page.locator("#banner")).containsText("Inserted row");
        assertThat(page.locator("#rv-total-label")).hasText("of 5");

        // Single-record Delete on record 5
        page.locator("#rv-last-btn").click();
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"sku\"]")).hasValue("SKU-RV-1");
        page.onceDialog(Dialog::accept);
        page.locator("#rv-delete-btn").click();
        assertThat(page.locator("#banner")).containsText("Deleted row");
        assertThat(page.locator("#rv-total-label")).hasText("of 4");

        // Multi-select via record checkbox, Select all, Clear selected, Delete selected
        page.locator("#rv-first-btn").click();
        page.locator("#rv-select-cb").check();
        assertThat(page.locator("#delete-selected-btn")).hasText("Delete selected (1)");
        page.locator("#select-all-rows-btn").click();
        assertThat(page.locator("#delete-selected-btn")).hasText("Delete selected (4)");
        page.locator("#clear-selected-rows-btn").click();
        assertThat(page.locator("#delete-selected-btn")).isDisabled();

        page.locator("#rv-last-btn").click();
        page.locator("#rv-select-cb").check();
        assertThat(page.locator("#delete-selected-btn")).hasText("Delete selected (1)");
        page.onceDialog(Dialog::accept);
        page.locator("#delete-selected-btn").click();
        assertThat(page.locator("#banner")).containsText("Deleted 1 selected row");
        assertThat(page.locator("#rv-total-label")).hasText("of 3");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void sortsReordersVerticallyAndSyncsColumnOrderWithGridMode() {
        page.locator("#layout-record-btn").click();
        List<String> initialOrder = recordFieldOrder();
        assertTrue(initialOrder.indexOf("category") > 0);

        // Multi-column sort with precedence badges: category ASC (1), price DESC (2)
        Locator categoryTh = page.locator("#record-view th.rv-field-th[data-col-name=\"category\"]");
        Locator priceTh = page.locator("#record-view th.rv-field-th[data-col-name=\"price\"]");
        categoryTh.click();
        assertThat(categoryTh.locator(".sort-glyph")).hasText("▲");
        assertThat(categoryTh.locator(".sort-rank")).hasCount(0);

        priceTh.click();
        priceTh.click();
        assertThat(categoryTh.locator(".sort-rank")).hasText("1");
        assertThat(priceTh.locator(".sort-glyph")).hasText("▼");
        assertThat(priceTh.locator(".sort-rank")).hasText("2");
        assertThat(page.locator("#grid-stats")).containsText("Sort: category ▲, price ▼");

        // Arrange sorted moves category and price to top of vertical fields
        page.locator("#arrange-sort-cols-btn").click();
        List<String> arranged = recordFieldOrder();
        assertEquals("category", arranged.get(0));
        assertEquals("price", arranged.get(1));
        assertThat(page.locator("#reset-col-order-btn")).isVisible();

        // Vertical drag-and-drop: drag price above category
        page.locator("#record-view th.rv-field-th[data-col-name=\"price\"]")
                .dragTo(page.locator("#record-view th.rv-field-th[data-col-name=\"category\"]"));
        List<String> afterDrag = recordFieldOrder();
        assertEquals("price", afterDrag.get(0));
        assertEquals("category", afterDrag.get(1));

        // Switch to Grid mode -> column order matches vertical field order
        page.locator("#layout-grid-btn").click();
        List<String> gridOrder = gridHeaderOrder();
        assertEquals("price", gridOrder.get(0));
        assertEquals("category", gridOrder.get(1));

        // Reset columns restores default order in both modes
        page.locator("#reset-col-order-btn").click();
        assertEquals(initialOrder, gridHeaderOrder());
        page.locator("#layout-record-btn").click();
        assertEquals(initialOrder, recordFieldOrder());

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void filtersLivePreservingFocusAndShowsEmptyBannerWithFiltersVisible() {
        page.locator("#layout-record-btn").click();

        // '/' shortcut focuses global search
        page.keyboard().press("/");
        assertThat(page.locator("#grid-search-input")).isFocused();
        page.locator("#grid-search-input").fill("Electronics");
        assertThat(page.locator("#rv-total-label")).hasText("of 2");
        page.locator("#grid-search-clear").click();
        assertThat(page.locator("#rv-total-label")).hasText("of 4");

        // Per-column filter keeps focus while typing sequentially
        Locator priceFilter = page.locator("#record-view input.col-filter-input[aria-label=\"Filter price\"]");
        priceFilter.click();
        priceFilter.pressSequentially(">100");
        assertThat(priceFilter).isFocused();
        assertThat(page.locator("#rv-total-label")).hasText("of 2");

        // 0-match empty state shows banner while keeping field rows and filters visible
        priceFilter.fill(">99999");
        assertThat(priceFilter).isFocused();
        assertThat(page.locator("#record-view .record-empty-banner")).isVisible();
        assertThat(page.locator("#record-view .record-empty-banner")).containsText("No rows match the active filter");
        assertThat(page.locator("#record-view input.col-filter-input[aria-label=\"Filter price\"]")).isVisible();

        // Toggle Filters off hides filter column; toggle on restores it
        page.locator("#toggle-filters-btn").click();
        assertThat(page.locator("#record-view td.rv-filter-td")).hasCount(0);
        page.locator("#toggle-filters-btn").click();
        assertThat(page.locator("#record-view td.rv-filter-td")).hasCount(7);

        // Clear restores all rows
        page.locator("#clear-filters-btn").click();
        assertThat(page.locator("#rv-total-label")).hasText("of 4");
        assertThat(page.locator("#record-view .record-empty-banner")).isHidden();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void supportsPopupTextJsonLookupAddColumnStatsEndpointsAndGit() throws Exception {
        createWideAndPagedTables();
        page.reload();
        page.locator("#layout-record-btn").click();

        // Active cell numeric stats on Inventory price
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        page.locator("#record-view td.rv-value-td input[data-col-name=\"price\"]").click();
        assertThat(page.locator("#grid-active-cell")).containsText("price (DECIMAL)");
        assertThat(page.locator("#grid-active-cell")).containsText("Sum");
        assertThat(page.locator("#grid-active-cell")).containsText("Avg");

        // Popup text editor via F2
        Locator nameInput = page.locator("#record-view td.rv-value-td input[data-col-name=\"name\"]");
        nameInput.focus();
        nameInput.press("F2");
        assertThat(page.locator("#text-cell-modal")).isVisible();
        page.locator("#text-cell-textarea").fill("Edited via F2");
        page.locator("#text-cell-apply-btn").click();
        assertThat(page.locator("#text-cell-modal")).isHidden();
        assertThat(nameInput).hasValue("Edited via F2");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        page.locator("#discard-btn").click();

        // + Col inside Record mode header opens Add Column modal and adds column
        page.locator("#record-view button.rv-add-col-btn").click();
        assertThat(page.locator("#add-column-modal")).isVisible();
        page.locator("#add-col-name").fill("rv_note");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).isHidden();
        assertThat(page.locator("#record-view tr.rv-field-row[data-col-name=\"rv_note\"]")).isVisible();

        // FK Lookup picker dropdown in Orders table
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]").click();
        assertThat(page.locator("#grid-title")).hasText("inventory / Orders");
        Locator locPicker = page.locator("#record-view td.rv-value-td[data-col-name=\"location_id\"] .lookup-picker-btn");
        assertThat(locPicker).isVisible();
        locPicker.click();
        assertThat(page.locator(".lookup-dropdown .lookup-options-list")).containsText("London Hub");
        page.keyboard().press("Escape");

        // Hosted Endpoints: editable method input + Try button
        page.locator("#endpoints-nav .nav-item").click();
        assertThat(page.locator("#grid-title")).hasText("cell:system / Endpoints");
        assertThat(page.locator("#record-view td.rv-value-td input[data-col-name=\"method\"]")).isVisible();
        page.locator("#rv-jump-input").fill("1");
        page.locator("#rv-jump-input").press("Enter");
        assertThat(page.locator("#rv-try-btn")).isVisible();
        page.locator("#rv-try-btn").click();
        assertThat(page.locator("#try-endpoint")).isVisible();
        page.locator("#try-close-btn").click();
        assertThat(page.locator("#record-view")).isVisible();

        // JSON chip opens Code Workbench JSON editor on Hosted Endpoints (if present)
        Locator jsonChip = page.locator("#record-view td.rv-value-td .json-chip").first();
        if (jsonChip.count() > 0) {
            jsonChip.click();
            assertThat(page.locator("#code-workbench-panel")).isVisible();
            page.locator("#code-wb-close-btn").click();
            assertThat(page.locator("#record-view")).isVisible();
        }

        // Git Source_Files content editor opens Code Workbench
        page.locator("#git-nav .nav-item[data-nav-key=\"git:ops-policies:Source_Files\"]").click();
        assertThat(page.locator("#grid-title")).hasText("git:ops-policies / Source_Files");
        assertThat(page.locator("#record-view td.rv-value-td[data-col-name=\"content\"] .code-preview")).isVisible();
        page.locator("#record-view td.rv-value-td[data-col-name=\"content\"] .code-preview").click();
        assertThat(page.locator("#code-workbench-panel")).isVisible();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void handlesMultiClientLiveEditingAndConflictModalInRecordMode() {
        try (BrowserContext ctx1 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900).setColorScheme(ColorScheme.DARK));
             BrowserContext ctx2 = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900).setColorScheme(ColorScheme.LIGHT))) {
            Page p1 = ctx1.newPage();
            Page p2 = ctx2.newPage();
            List<String> errors = new ArrayList<>();
            attachErrorCollector(p1, "p1", errors);
            attachErrorCollector(p2, "p2", errors);

            p1.navigate(baseUrl + "/");
            p2.navigate(baseUrl + "/");
            assertThat(p1.locator("#stream-status-pill")).containsText(Pattern.compile("Live: (WS|SSE)"));
            assertThat(p2.locator("#stream-status-pill")).containsText(Pattern.compile("Live: (WS|SSE)"));

            p1.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            p2.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            p1.locator("#layout-record-btn").click();
            p2.locator("#layout-record-btn").click();

            assertThat(p1.locator("#record-view .record-view-card[data-pk-key=\"1\"]")).isVisible();
            assertThat(p2.locator("#record-view .record-view-card[data-pk-key=\"1\"]")).isVisible();

            // p1 edits stock (uncommitted) -> p2 sees remote editing pill on record 1
            p1.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]").fill("811");
            assertThat(p2.locator("#record-view .record-view-card")).hasClass(Pattern.compile(".*row-remote-editing.*"));
            assertThat(p2.locator("#record-view .rv-remote-pill")).isVisible();

            // p2 edits & commits record 1 -> p1 sees stale pill & highlight
            p2.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]").fill("822");
            p2.locator("#commit-btn").click();
            assertThat(p2.locator("#banner")).containsText("Committed");
            assertThat(p1.locator("#record-view .record-view-card")).hasClass(Pattern.compile(".*row-stale.*"));
            assertThat(p1.locator("#record-view .rv-stale-pill")).isVisible();
            assertThat(p1.locator("#banner")).containsText("updated remotely");

            // p1 commits -> conflict modal -> Overwrite succeeds & updates p2
            p1.locator("#commit-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isVisible();
            p1.locator("#conflict-overwrite-btn").click();
            assertThat(p1.locator("#row-conflict-modal")).isHidden();
            assertThat(p1.locator("#banner")).containsText("Committed");
            assertThat(p2.locator("#record-view td.rv-value-td input[data-col-name=\"stock\"]")).hasValue("811");
            assertThat(p2.locator("#record-view .rv-remote-pill")).isHidden();

            assertTrue(errors.isEmpty(), "Unexpected browser errors: " + errors);
        }
    }
}
