package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.BoundingBox;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.config.CellConfig;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

/**
 * Headless Chromium Playwright tests verifying the CSV &amp; Excel UI workflows
 * (add/upload, read-only vs update-able grids, inline edits/inserts/deletes,
 * Edit File, rename, ds:// navigation, and unmount).
 */
class FileDatasourcePlaywrightTest {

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
        CellConfig config = new CellConfig("file-ui-cell", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        server = new CellEngineServer(config);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getActualPort();

        context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        page = context.newPage();
        pageErrors = new ArrayList<>();
        page.onPageError(err -> pageErrors.add("pageerror: " + err));
        page.onConsoleMessage(msg -> {
            if ("error".equals(msg.type())) {
                pageErrors.add("console.error: " + msg.text());
            }
        });

        page.navigate(baseUrl + "/");
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        assertThat(page.locator("#workspace-empty-message")).containsText("Navigate using the sidebar to find items of interest.");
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
    void mountEditRenameAndMutateCsvAndExcelViaWebUi() throws Exception {
        Path externalDir = tempDir.resolve("external");
        Files.createDirectories(externalDir);

        // Prepare a read-only CSV file
        Path csvPath = externalDir.resolve("regions.csv");
        Files.writeString(csvPath, "code,region\nUS,North America\nEU,Europe\n", StandardCharsets.UTF_8);

        // Prepare an update-able .xlsx workbook with 2 sheets
        Path xlsxPath = externalDir.resolve("budgets.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet q1 = wb.createSheet("Q1");
            Row h1 = q1.createRow(0);
            h1.createCell(0).setCellValue("dept");
            h1.createCell(1).setCellValue("amount");
            Row r1 = q1.createRow(1);
            r1.createCell(0).setCellValue("Engineering");
            r1.createCell(1).setCellValue(50000);
            Row r2 = q1.createRow(2);
            r2.createCell(0).setCellValue("Sales");
            r2.createCell(1).setCellValue(30000);

            Sheet summary = wb.createSheet("Summary");
            Row sh = summary.createRow(0);
            sh.createCell(0).setCellValue("note");
            Row sr = summary.createRow(1);
            sr.createCell(0).setCellValue("FY26 Q1");

            try (OutputStream out = Files.newOutputStream(xlsxPath)) {
                wb.write(out);
            }
        }

        // Verify sidebar section title is "Files"
        assertThat(page.locator("section[data-section-key='file'] .nav-section-title")).hasText("Files");

        // Prepare a single-tab .xlsx workbook
        Path singleXlsxPath = externalDir.resolve("single.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet only = wb.createSheet("OnlyTab");
            Row h = only.createRow(0);
            h.createCell(0).setCellValue("label");
            Row r = only.createRow(1);
            r.createCell(0).setCellValue("solo");
            try (OutputStream out = Files.newOutputStream(singleXlsxPath)) {
                wb.write(out);
            }
        }

        // Prepare a .txt file
        Path txtPath = externalDir.resolve("notes.txt");
        Files.writeString(txtPath, "Line one\nLine two\n", StandardCharsets.UTF_8);

        // 1. Add read-only CSV via UI (+ File) using the "Choose file" path picker
        assertThat(page.locator("#link-file-btn")).hasText("+ File");
        page.locator("#link-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        assertThat(page.locator("#grid-container")).isHidden();
        assertThat(page.locator(".toolbar")).isHidden();
        assertThat(page.locator("#file-choose-path-btn")).hasText("Choose file");
        page.locator("#file-choose-path-btn").click();
        assertThat(page.locator("#file-browser-modal")).isVisible();
        assertThat(page.locator("#file-browser-dir-input")).not().hasValue("");
        page.locator("#file-browser-dir-input").fill(externalDir.toString());
        page.locator("#file-browser-go-btn").click();
        assertThat(page.locator("#file-browser-dir-input")).hasValue(externalDir.toString());
        page.locator("#file-browser-list button.file-browser-entry[data-entry-type='file']")
                .filter(new com.microsoft.playwright.Locator.FilterOptions().setHasText("regions.csv"))
                .first()
                .click();
        page.locator("#file-browser-select-btn").click();
        assertThat(page.locator("#file-browser-modal")).isHidden();
        assertThat(page.locator("#file-path")).hasValue(csvPath.toString());
        page.locator("#file-id").fill("regions-ro");
        page.locator("#file-readonly").check();
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:regions-ro / regions");
        assertThat(page.locator("#grid-subtitle")).containsText("Read-Only");
        // CSV appears as a single line in #file-nav (without "file:" prefix, not inside a collapsible .tree-group) with type "CSV"
        var csvNavBtn = page.locator("#file-nav > button.nav-item[data-nav-key='file:regions-ro:regions']");
        assertThat(csvNavBtn).hasCount(1);
        assertThat(csvNavBtn.locator(".nav-item-text")).hasText("regions-ro");
        assertThat(csvNavBtn.locator(".col-type")).hasText("CSV");
        assertThat(page.locator("#file-nav")).not().containsText("file:");
        assertThat(page.locator("#file-nav .tree-group[data-group-key='file:regions-ro']")).hasCount(0);
        assertThat(page.locator("#add-row-btn")).isHidden();
        assertThat(page.locator("#add-column-btn")).isHidden();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        // No editable cell inputs in read-only mode
        assertThat(page.locator("#grid-body input.cell-input")).hasCount(0);

        // 2. Add multi-tab Excel workbook via UI: default mode is WORKBOOK (tabs under expandable workbook item)
        page.locator("#link-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        page.locator("#file-id").fill("budgets-xlsx");
        page.locator("#file-path").fill(xlsxPath.toString());
        assertThat(page.locator("#file-excel-sheets-wrap")).isVisible();
        assertThat(page.locator("#file-sheets-detected-hint")).containsText("Q1, Summary");
        assertThat(page.locator("#file-sheet-mode")).hasValue("WORKBOOK");
        page.locator("#file-readonly").uncheck();
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:budgets-xlsx / Q1");
        // Multi-tab XLSX renders as an expandable group (without "file:" prefix or "(XLSX)") with RW + XLSX on the right and each tab on its own line
        var multiTabGroup = page.locator("#file-nav > .tree-group[data-group-key='file:budgets-xlsx']");
        assertThat(multiTabGroup).hasCount(1);
        assertThat(multiTabGroup.locator(".nav-group-header .nav-group-title")).hasText("budgets-xlsx");
        assertThat(multiTabGroup.locator(".nav-group-header .nav-group-actions .ds-badge")).hasText("RW");
        assertThat(multiTabGroup.locator(".nav-group-header .nav-group-actions .col-type")).hasText("XLSX");
        assertThat(multiTabGroup.locator("button.nav-item[data-nav-key='file:budgets-xlsx:Q1']")).hasCount(1);
        // Verify horizontal alignment between single-line file items and multi-tab workbook parent item
        var csvTitleBox = requireBoundingBox(csvNavBtn.locator(".nav-item-text"));
        var csvTypeBox = requireBoundingBox(csvNavBtn.locator(".col-type"));
        var multiTitleBox = requireBoundingBox(multiTabGroup.locator(".nav-group-header .nav-group-title"));
        var multiTypeBox = requireBoundingBox(multiTabGroup.locator(".nav-group-header .nav-group-actions .col-type"));
        assertEquals(csvTitleBox.x, multiTitleBox.x, 1.0);
        assertEquals(csvTypeBox.x + csvTypeBox.width, multiTypeBox.x + multiTypeBox.width, 1.0);
        assertThat(multiTabGroup.locator("button.nav-item[data-nav-key='file:budgets-xlsx:Summary']")).hasCount(1);
        assertThat(page.locator("#file-nav")).not().containsText("file:");

        // 2a. Mount a single-tab XLSX workbook and verify it renders as a single line (no expandable group)
        page.locator("#link-file-btn").click();
        page.locator("#file-id").fill("single-xlsx");
        page.locator("#file-path").fill(singleXlsxPath.toString());
        page.locator("#file-submit").click();
        var singleXlsxNav = page.locator("#file-nav > button.nav-item[data-nav-key='file:single-xlsx:OnlyTab']");
        assertThat(singleXlsxNav).hasCount(1);
        assertThat(singleXlsxNav.locator(".nav-item-text")).hasText("single-xlsx");
        assertThat(singleXlsxNav.locator(".col-type")).hasText("XLSX");
        assertThat(page.locator("#file-nav .tree-group[data-group-key='file:single-xlsx']")).hasCount(0);

        // 2b. Switch back to budgets-xlsx Q1 and test inline edit, add column, rename & toggle read-only
        multiTabGroup.locator("button.nav-item[data-nav-key='file:budgets-xlsx:Q1']").click();
        assertThat(page.locator("#grid-title")).hasText("file:budgets-xlsx / Q1");
        assertThat(page.locator("#grid-subtitle")).containsText("Update-able");
        assertThat(page.locator("#add-row-btn")).isVisible();
        assertThat(page.locator("#add-column-btn")).isVisible();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);

        // Add a new column via + Add Column modal (no type selector shown for files)
        page.locator("#add-column-btn").click();
        assertThat(page.locator("#add-column-modal")).isVisible();
        assertThat(page.locator("#add-col-type-wrap")).isHidden();
        assertThat(page.locator("#add-col-nullable-wrap")).isHidden();
        assertThat(page.locator("#add-col-fk-wrap")).isHidden();
        assertThat(page.locator("#add-col-ddl-wrap")).isHidden();
        page.locator("#add-col-name").fill("owner");
        page.locator("#add-col-default").fill("alice");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#add-column-modal")).isHidden();
        assertThat(page.locator("#banner")).containsText("Added column 'owner'");
        assertThat(page.locator("#grid-head")).not().containsText("(PK)");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='owner']").first()).hasValue("alice");

        // Edit a cell inline and commit
        var firstAmountInput = page.locator("#grid-body tr:not(.new-row)").first()
                .locator("input.cell-input[data-col-name='amount']");
        firstAmountInput.fill("55000");
        assertThat(page.locator("#commit-btn")).isEnabled();
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed");

        // Add a new row inline and commit
        page.locator("#add-row-btn").click();
        var newRow = page.locator("#grid-body tr.new-row").first();
        newRow.locator("input[data-col-name='dept']").fill("Marketing");
        newRow.locator("input[data-col-name='amount']").fill("22000");
        newRow.locator("button.btn-ok-mini").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(3);

        // Navigate to second sheet via ds:// location bar
        page.locator("#ds-location-input").fill("ds://file-ui-cell/datasheets/default/file:budgets-xlsx/Summary");
        page.locator("#ds-location-go-btn").click();
        assertThat(page.locator("#grid-title")).hasText("file:budgets-xlsx / Summary");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='note']").first()).hasValue("FY26 Q1");

        // Open Edit File, rename file:budgets-xlsx -> file:annual-budgets
        page.locator("#edit-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        page.locator("#file-rename-input").fill("annual-budgets");
        page.locator("#file-rename-btn").click();
        assertThat(page.locator("#grid-title")).hasText("file:annual-budgets / Summary");
        assertThat(page.locator("#file-nav")).containsText("annual-budgets");
        assertThat(page.locator("#file-nav")).not().containsText("file:");

        // Switch back to Q1 via sidebar and verify persisted Excel edits
        page.locator("#file-nav button.nav-item[data-nav-key='file:annual-budgets:Q1']").click();
        assertThat(page.locator("#grid-title")).hasText("file:annual-budgets / Q1");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(3);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='dept']").nth(2)).hasValue("Marketing");

        // Toggle read-only on file:annual-budgets via Edit File
        page.locator("#edit-file-btn").click();
        page.locator("#file-readonly").check();
        page.locator("#file-submit").click();
        assertThat(page.locator("#grid-subtitle")).containsText("Read-Only");
        assertThat(page.locator("#add-row-btn")).isHidden();
        assertThat(page.locator("#add-column-btn")).isHidden();

        // Unmount file:annual-budgets (accepting confirmation dialog)
        page.onceDialog(Dialog::accept);
        page.locator("#edit-file-btn").click();
        page.locator("#file-delete-btn").click();
        assertThat(page.locator("#file-nav")).not().containsText("file:annual-budgets");

        // 3. Create brand-new empty CSV via UI, add a column, verify NO primary key is added, and insert a row
        page.locator("#link-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        page.locator("#file-id").fill("scratch-csv");
        page.locator("#file-path").fill("files/scratch.csv");
        page.locator("#file-create-missing").check();
        page.locator("#file-readonly").uncheck();
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:scratch-csv / scratch");
        assertThat(page.locator("#add-column-btn")).isVisible();
        page.locator("#add-column-btn").click();
        assertThat(page.locator("#add-col-type-wrap")).isHidden();
        page.locator("#add-col-name").fill("item");
        page.locator("#add-col-submit").click();
        assertThat(page.locator("#banner")).containsText("Added column 'item'");
        assertThat(page.locator("#grid-head")).containsText("item");
        assertThat(page.locator("#grid-head")).not().containsText("(PK)");
        assertThat(page.locator("#grid-head")).not().containsText("_row");

        page.locator("#add-row-btn").click();
        var scratchNewRow = page.locator("#grid-body tr.new-row").first();
        scratchNewRow.locator("input[data-col-name='item']").fill("Widget");
        scratchNewRow.locator("button.btn-ok-mini").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(1);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='item']").first()).hasValue("Widget");

        // Edit the row without a PK and commit
        page.locator("#grid-body input.cell-input[data-col-name='item']").first().fill("Widget Updated");
        assertThat(page.locator("#commit-btn")).isEnabled();
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed");

        // 4. Mount .txt file via UI, verify single-line sidebar item (no "file:" prefix) with TXT badge, single 'line' column, and inline edit/insert
        page.locator("#link-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        page.locator("#file-id").fill("notes-txt");
        page.locator("#file-path").fill(txtPath.toString());
        assertThat(page.locator("#file-excel-sheets-wrap")).isHidden();
        assertThat(page.locator("#file-txt-mode-wrap")).isVisible();
        assertThat(page.locator("#file-txt-mode")).hasValue("ROWS");
        page.locator("#file-readonly").uncheck();
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:notes-txt / notes");
        var txtNavBtn = page.locator("#file-nav > button.nav-item[data-nav-key='file:notes-txt:notes']");
        assertThat(txtNavBtn).hasCount(1);
        assertThat(txtNavBtn.locator(".nav-item-text")).hasText("notes-txt");
        assertThat(txtNavBtn.locator(".col-type")).hasText("TXT");
        assertThat(page.locator("#file-nav")).not().containsText("file:");
        assertThat(page.locator("#file-nav .tree-group[data-group-key='file:notes-txt']")).hasCount(0);

        assertThat(page.locator("#add-column-btn")).isHidden();
        assertThat(page.locator("#add-row-btn")).isVisible();
        assertThat(page.locator("#txt-view-mode-toggle")).isVisible();
        assertThat(page.locator("#txt-mode-rows-btn")).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));
        assertThat(page.locator("#txt-mode-text-btn")).not().hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));
        assertThat(page.locator("#grid-head tr.header-row th")).hasCount(2); // '#' gutter + 'line'
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col")).hasCount(1);
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name")).hasText("line");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .col-type")).hasText("STRING");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='line']").first()).hasValue("Line one");

        page.locator("#grid-body input.cell-input[data-col-name='line']").first().fill("Line one edited");
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Committed");

        page.locator("#add-row-btn").click();
        var txtNewRow = page.locator("#grid-body tr.new-row").first();
        txtNewRow.locator("input[data-col-name='line']").fill("Line three");
        txtNewRow.locator("button.btn-ok-mini").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(3);
        assertEquals(List.of("Line one edited", "Line two", "Line three"), Files.readAllLines(txtPath, StandardCharsets.UTF_8));

        // 4a. Toggle directly on the .txt display to Text Editor and back to Row View without shifting the top bar
        var rowToolbarBox = requireBoundingBox(page.locator(".toolbar"));
        var rowEditBtnBox = requireBoundingBox(page.locator("#edit-file-btn"));
        Response txtModeLv = page.waitForResponse(
                r -> r.url().contains("/last-view") && "PUT".equals(r.request().method()),
                () -> page.locator("#txt-mode-text-btn").click());
        assertEquals(200, txtModeLv.status());
        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#txt-mode-text-btn")).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));
        assertThat(page.locator("#txt-editor-textarea")).hasValue("Line one edited\nLine two\nLine three\n");
        var textToolbarBox = requireBoundingBox(page.locator(".toolbar"));
        var textEditBtnBox = requireBoundingBox(page.locator("#edit-file-btn"));
        assertEquals(rowToolbarBox.height, textToolbarBox.height, 1.0);
        assertEquals(rowEditBtnBox.x, textEditBtnBox.x, 1.0);

        // Reloading preserves both the .txt file and its active TEXT editor mode
        page.reload();
        assertThat(page.locator("#grid-title")).hasText("file:notes-txt / notes");
        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#txt-mode-text-btn")).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));
        assertThat(page.locator("#txt-editor-textarea")).hasValue("Line one edited\nLine two\nLine three\n");

        page.locator("#txt-mode-rows-btn").click();
        assertThat(page.locator("#txt-editor-view")).isHidden();
        assertThat(page.locator("#grid-container")).isVisible();
        assertThat(page.locator("#txt-mode-rows-btn")).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));

        // 4b. Change default in Edit File to Text Editor, save, edit full text, and verify re-opening defaults to Edit File setting
        page.locator("#edit-file-btn").click();
        assertThat(page.locator("#file-modal")).isVisible();
        assertThat(page.locator("#file-txt-mode-wrap")).isVisible();
        page.locator("#file-txt-mode").selectOption("TEXT");
        page.locator("#file-submit").click();

        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#grid-container")).isHidden();
        assertThat(page.locator("#txt-editor-textarea")).hasValue("Line one edited\nLine two\nLine three\n");
        page.locator("#txt-editor-textarea").fill("Alpha text\nBeta text\n");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (1)");
        assertThat(page.locator("#commit-btn")).isEnabled();
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Saved 2 line(s)");
        assertThat(page.locator("#commit-btn")).hasText("Commit Changes (0)");
        assertEquals(List.of("Alpha text", "Beta text"), Files.readAllLines(txtPath, StandardCharsets.UTF_8));

        // Navigate away and back via sidebar: must default to Text Editor as set in Edit File
        page.locator("#file-nav > button.nav-item[data-nav-key='file:regions-ro:regions']").click();
        assertThat(page.locator("#txt-view-mode-toggle")).isHidden();
        txtNavBtn.click();
        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#txt-mode-text-btn")).hasClass(java.util.regex.Pattern.compile(".*\\bactive\\b.*"));

        // Switch default back to Rows mode in Edit File
        page.locator("#edit-file-btn").click();
        page.locator("#file-txt-mode").selectOption("ROWS");
        page.locator("#file-submit").click();
        assertThat(page.locator("#txt-editor-view")).isHidden();
        assertThat(page.locator("#grid-container")).isVisible();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='line']").first()).hasValue("Alpha text");

        // 4c. Long datasource/table names stack title above toolbar buttons without overlapping or overflowing
        page.locator("#edit-file-btn").click();
        page.locator("#file-table-name").fill("VeryLongTableNameForTestingTopBarButtonOverlapPrevention");
        page.locator("#file-rename-input").fill("VeryLongDatasourceIdForTestingTopBarButtonOverlapPrevention");
        page.locator("#file-rename-btn").click();
        assertThat(page.locator("#grid-title")).containsText("file:VeryLongDatasourceIdForTestingTopBarButtonOverlapPrevention");
        assertThat(page.locator(".subtitle-uri-chip")).hasCount(0);
        assertThat(page.locator("#ds-location-input")).hasValue(
                "ds://file-ui-cell/datasheets/default/file:VeryLongDatasourceIdForTestingTopBarButtonOverlapPrevention/notes");
        var toolbarBox = requireBoundingBox(page.locator("header.toolbar"));
        var headingBox = requireBoundingBox(page.locator(".toolbar-heading"));
        var titleBox = requireBoundingBox(page.locator("#grid-title"));
        var toolbarActionsBox = requireBoundingBox(page.locator(".toolbar-actions"));
        assertTrue(headingBox.y + headingBox.height <= toolbarActionsBox.y + 1.0,
                "Expected heading row (" + (headingBox.y + headingBox.height) + ") above toolbar actions (" + toolbarActionsBox.y + ")");
        assertTrue(titleBox.x + titleBox.width <= toolbarBox.x + toolbarBox.width + 1.0,
                "Expected title (" + (titleBox.x + titleBox.width) + ") not to overflow toolbar (" + (toolbarBox.x + toolbarBox.width) + ")");

        // 5. Excel start row & column (single-tab) and per-tab offsets (multi-tab) via UI
        Path singleHeadingXlsx = externalDir.resolve("heading-single.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Data");
            s.createRow(0).createCell(0).setCellValue("Confidential Title");
            Row hr = s.createRow(2);
            hr.createCell(0).setCellValue("Legend");
            hr.createCell(1).setCellValue("item");
            hr.createCell(2).setCellValue("qty");
            Row dr = s.createRow(3);
            dr.createCell(0).setCellValue("L1");
            dr.createCell(1).setCellValue("Bolt");
            dr.createCell(2).setCellValue(100);
            try (OutputStream out = Files.newOutputStream(singleHeadingXlsx)) {
                wb.write(out);
            }
        }

        page.locator("#link-file-btn").click();
        page.locator("#file-id").fill("heading-single");
        page.locator("#file-path").fill(singleHeadingXlsx.toString());
        assertThat(page.locator("#file-excel-sheets-wrap")).isHidden();
        assertThat(page.locator("#file-excel-start-wrap")).isVisible();
        assertThat(page.locator("#file-has-header-wrap")).isVisible();
        assertThat(page.locator("#file-has-header")).isChecked();
        page.locator("#file-start-row").fill("3");
        page.locator("#file-start-col").fill("B");
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:heading-single / Data");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name")).hasCount(2);
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(0)).hasText("item");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(1)).hasText("qty");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='item']").first()).hasValue("Bolt");

        Path multiHeadingXlsx = externalDir.resolve("heading-multi.xlsx");
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet q1 = wb.createSheet("East");
            q1.createRow(0).createCell(0).setCellValue("East Banner");
            Row eh = q1.createRow(3);
            eh.createCell(0).setCellValue("Code");
            eh.createCell(1).setCellValue("rep");
            eh.createCell(2).setCellValue("total");
            Row er = q1.createRow(4);
            er.createCell(0).setCellValue("E-1");
            er.createCell(1).setCellValue("Dana");
            er.createCell(2).setCellValue(750);

            Sheet west = wb.createSheet("West");
            west.createRow(0).createCell(0).setCellValue("West Banner");
            Row wh = west.createRow(1);
            wh.createCell(0).setCellValue("K1");
            wh.createCell(1).setCellValue("K2");
            wh.createCell(2).setCellValue("city");
            wh.createCell(3).setCellValue("units");
            Row wr = west.createRow(2);
            wr.createCell(0).setCellValue("w");
            wr.createCell(1).setCellValue("note");
            wr.createCell(2).setCellValue("Seattle");
            wr.createCell(3).setCellValue(42);
            try (OutputStream out = Files.newOutputStream(multiHeadingXlsx)) {
                wb.write(out);
            }
        }

        page.locator("#link-file-btn").click();
        page.locator("#file-id").fill("heading-multi");
        page.locator("#file-path").fill(multiHeadingXlsx.toString());
        assertThat(page.locator("#file-excel-sheets-wrap")).isVisible();
        assertThat(page.locator("#file-sheet-offsets-wrap")).isVisible();
        assertThat(page.locator("#file-excel-start-wrap")).isHidden();
        page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='startRow']").fill("4");
        page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='startColumn']").fill("2");
        page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='startRow']").fill("2");
        page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='startColumn']").fill("C");
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:heading-multi / East");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='rep']").first()).hasValue("Dana");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='total']").first()).hasValue("750");

        page.locator("#file-nav button.nav-item[data-nav-key='file:heading-multi:West']").click();
        assertThat(page.locator("#grid-title")).hasText("file:heading-multi / West");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='city']").first()).hasValue("Seattle");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='units']").first()).hasValue("42");

        // Verify Edit File preserves per-tab offsets and supports per-tab hasHeader independently
        page.locator("#edit-file-btn").click();
        assertThat(page.locator("#file-sheet-offsets-wrap")).isVisible();
        assertThat(page.locator("#file-has-header-wrap")).isHidden();
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='startRow']")).hasValue("4");
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='startColumn']")).hasValue("2");
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='hasHeader']")).isChecked();
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='startRow']")).hasValue("2");
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='startColumn']")).hasValue("3");
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='hasHeader']")).isChecked();

        // Uncheck Headers ONLY on West (East stays checked)
        page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='hasHeader']").uncheck();
        page.locator("#file-submit").click();

        assertThat(page.locator("#grid-title")).hasText("file:heading-multi / West");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(0)).hasText("col_1");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(1)).hasText("col_2");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(2);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='col_1']").nth(0)).hasValue("city");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='col_1']").nth(1)).hasValue("Seattle");

        // East still uses its header row after row offset
        page.locator("#file-nav button.nav-item[data-nav-key='file:heading-multi:East']").click();
        assertThat(page.locator("#grid-title")).hasText("file:heading-multi / East");
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(0)).hasText("rep");
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='rep']").first()).hasValue("Dana");

        // Re-open Edit File: mixed per-tab header checkboxes are preserved accurately
        page.locator("#edit-file-btn").click();
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='East'][data-field='hasHeader']")).isChecked();
        assertThat(page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='hasHeader']")).not().isChecked();
        page.locator("#file-sheet-offsets-list input[data-sheet-name='West'][data-field='hasHeader']").check();
        page.locator("#file-submit").click();
        page.locator("#file-nav button.nav-item[data-nav-key='file:heading-multi:West']").click();
        assertThat(page.locator("#grid-head tr.header-row th.sortable-col .th-name").nth(0)).hasText("city");
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(1);
        assertThat(page.locator("#grid-body input.cell-input[data-col-name='city']").first()).hasValue("Seattle");

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    @Test
    void plainTextEditorToolsFindReplaceTransformAndReadOnlyBehavior() throws Exception {
        Path externalDir = tempDir.resolve("txt-tools");
        Files.createDirectories(externalDir);

        Path rwTxtPath = externalDir.resolve("notes.txt");
        Files.writeString(rwTxtPath,
                """
                alpha item_1
                Alpha item_2
                alphabet soup
                beta  \s

                alpha item_1
                gamma val=42
                """,
                StandardCharsets.UTF_8);

        Path roTxtPath = externalDir.resolve("readonly.txt");
        Files.writeString(roTxtPath, "First readonly line\nSecond readonly line\n", StandardCharsets.UTF_8);

        // Mount writable .txt in TEXT mode
        page.locator("#link-file-btn").click();
        page.locator("#file-id").fill("notes-tools");
        page.locator("#file-path").fill(rwTxtPath.toString());
        page.locator("#file-txt-mode").selectOption("TEXT");
        page.locator("#file-submit").click();

        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#txt-editor-gutter")).isVisible();
        assertThat(page.locator("#txt-editor-gutter .txt-gutter-line")).hasCount(8);
        assertThat(page.locator("#txt-editor-cursor")).hasText("Ln 1, Col 1");

        // Toggle Line # and Wrap off/on
        page.locator("#txt-linenums-btn").click();
        assertThat(page.locator("#txt-editor-gutter")).isHidden();
        page.locator("#txt-linenums-btn").click();
        assertThat(page.locator("#txt-editor-gutter")).isVisible();

        page.locator("#txt-wrap-btn").click();
        assertThat(page.locator("#txt-editor-stage")).hasClass(java.util.regex.Pattern.compile(".*\\bno-wrap\\b.*"));
        page.locator("#txt-wrap-btn").click();
        assertThat(page.locator("#txt-editor-stage")).not().hasClass(java.util.regex.Pattern.compile(".*\\bno-wrap\\b.*"));

        // Find: case-insensitive default finds alpha, Alpha, alphabet, alpha -> 4 matches
        page.locator("#txt-find-btn").click();
        assertThat(page.locator("#txt-find-bar")).isVisible();
        page.locator("#txt-find-input").fill("alpha");
        assertThat(page.locator("#txt-find-count")).hasText("1 of 4");
        assertThat(page.locator("#txt-editor-highlights mark.txt-find-mark")).hasCount(4);

        // Next / Prev stepping
        page.locator("#txt-find-next-btn").click();
        assertThat(page.locator("#txt-find-count")).hasText("2 of 4");
        page.locator("#txt-find-prev-btn").click();
        assertThat(page.locator("#txt-find-count")).hasText("1 of 4");

        // Match Case -> 3 matches ("alpha", "alphabet", "alpha")
        page.locator("#txt-find-case").click();
        assertThat(page.locator("#txt-find-count")).hasText("1 of 3");

        // Whole Word -> 2 matches ("alpha", "alpha")
        page.locator("#txt-find-word").click();
        assertThat(page.locator("#txt-find-count")).hasText("1 of 2");

        // Reset Whole Word & Match Case, test Regex + invalid regex handling
        page.locator("#txt-find-word").click();
        page.locator("#txt-find-case").click();
        page.locator("#txt-find-regex").click();
        page.locator("#txt-find-input").fill("[unclosed");
        assertThat(page.locator("#txt-find-count")).hasText("Invalid regex");

        // Valid regex with capture group + Replace All
        page.locator("#txt-find-input").fill("item_(\\d+)");
        assertThat(page.locator("#txt-find-count")).hasText("1 of 3");
        page.locator("#txt-replace-btn").click();
        assertThat(page.locator("#txt-replace-row")).isVisible();
        page.locator("#txt-replace-input").fill("id-$1");
        page.locator("#txt-replace-all-btn").click();
        assertThat(page.locator("#txt-replace-status")).hasText("Replaced 3 occurrences");
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet soup\nbeta   \n\nalpha id-1\ngamma val=42\n");

        // Undo & Redo
        assertThat(page.locator("#txt-undo-btn")).isEnabled();
        page.locator("#txt-undo-btn").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha item_1\nAlpha item_2\nalphabet soup\nbeta   \n\nalpha item_1\ngamma val=42\n");
        assertThat(page.locator("#txt-redo-btn")).isEnabled();
        page.locator("#txt-redo-btn").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet soup\nbeta   \n\nalpha id-1\ngamma val=42\n");

        // Single Replace (plain mode)
        page.locator("#txt-find-regex").click(); // turn regex off
        page.locator("#txt-find-input").fill("soup");
        page.locator("#txt-replace-input").fill("broth");
        page.locator("#txt-replace-one-btn").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet broth\nbeta   \n\nalpha id-1\ngamma val=42\n");
        page.locator("#txt-find-close-btn").click();
        assertThat(page.locator("#txt-find-bar")).isHidden();

        // Go to Line (line:col)
        page.locator("#txt-goto-btn").click();
        assertThat(page.locator("#txt-goto-bar")).isVisible();
        page.locator("#txt-goto-input").fill("3:4");
        page.locator("#txt-goto-submit-btn").click();
        assertThat(page.locator("#txt-goto-bar")).isHidden();
        assertThat(page.locator("#txt-editor-cursor")).hasText("Ln 3, Col 4");

        // Tools menu: Trim Trailing Whitespace, Remove Blank Lines, Remove Duplicate Lines, Sort Lines
        page.locator("#txt-tools-btn").click();
        assertThat(page.locator("#txt-tools-menu")).isVisible();
        page.locator("#txt-tools-menu button[data-txt-action='trim-trailing']").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet broth\nbeta\n\nalpha id-1\ngamma val=42\n");

        page.locator("#txt-tools-btn").click();
        page.locator("#txt-tools-menu button[data-txt-action='remove-blank-lines']").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet broth\nbeta\nalpha id-1\ngamma val=42\n");

        page.locator("#txt-tools-btn").click();
        page.locator("#txt-tools-menu button[data-txt-action='dedupe-lines']").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "alpha id-1\nAlpha id-2\nalphabet broth\nbeta\ngamma val=42\n");

        page.locator("#txt-tools-btn").click();
        page.locator("#txt-tools-menu button[data-txt-action='sort-desc']").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "gamma val=42\nbeta\nalphabet broth\nAlpha id-2\nalpha id-1\n");

        // Case transform on current line (Go to Line 2 -> "beta" -> UPPERCASE)
        page.locator("#txt-goto-btn").click();
        page.locator("#txt-goto-input").fill("2:1");
        page.locator("#txt-goto-submit-btn").click();
        page.locator("#txt-tools-btn").click();
        page.locator("#txt-tools-menu button[data-txt-action='upper']").click();
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "gamma val=42\nBETA\nalphabet broth\nAlpha id-2\nalpha id-1\n");

        // Tab indent & Shift+Tab outdent on current line (line 2)
        page.locator("#txt-editor-textarea").press("Tab");
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "gamma val=42\n    BETA\nalphabet broth\nAlpha id-2\nalpha id-1\n");
        page.locator("#txt-editor-textarea").press("Shift+Tab");
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "gamma val=42\nBETA\nalphabet broth\nAlpha id-2\nalpha id-1\n");

        // Scoped Replace "In selection" (only replace "id" in last two lines, leaving anything earlier untouched)
        page.evaluate("() => { const ta = document.getElementById('txt-editor-textarea'); const start = ta.value.indexOf('Alpha id-2'); ta.focus(); ta.setSelectionRange(start, ta.value.length); }");
        page.locator("#txt-replace-btn").click();
        page.locator("#txt-find-input").fill("id");
        page.locator("#txt-replace-input").fill("rec");
        page.locator("#txt-replace-in-sel").check();
        assertThat(page.locator("#txt-find-count")).hasText("1 of 2");
        page.locator("#txt-replace-all-btn").click();
        assertThat(page.locator("#txt-replace-status")).hasText("Replaced 2 occurrences");
        assertThat(page.locator("#txt-editor-textarea")).hasValue(
                "gamma val=42\nBETA\nalphabet broth\nAlpha rec-2\nalpha rec-1\n");
        page.locator("#txt-undo-btn").click();
        page.locator("#txt-replace-in-sel").uncheck();
        page.locator("#txt-find-close-btn").click();

        // Commit changes and verify disk content
        page.locator("#commit-btn").click();
        assertThat(page.locator("#banner")).containsText("Saved 5 line(s)");
        assertEquals("gamma val=42\nBETA\nalphabet broth\nAlpha id-2\nalpha id-1\n",
                Files.readString(rwTxtPath, StandardCharsets.UTF_8));

        // Mount read-only .txt in TEXT mode: Find & Go to Line work, Replace & mutating tools disabled
        page.locator("#link-file-btn").click();
        page.locator("#file-id").fill("ro-tools");
        page.locator("#file-path").fill(roTxtPath.toString());
        page.locator("#file-txt-mode").selectOption("TEXT");
        page.locator("#file-readonly").check();
        page.locator("#file-submit").click();

        assertThat(page.locator("#txt-editor-view")).isVisible();
        assertThat(page.locator("#txt-replace-btn")).isDisabled();
        assertThat(page.locator("#txt-undo-btn")).isDisabled();
        assertThat(page.locator("#txt-redo-btn")).isDisabled();

        page.locator("#txt-find-btn").click();
        page.locator("#txt-find-input").fill("readonly");
        assertThat(page.locator("#txt-find-count")).hasText("1 of 2");
        assertThat(page.locator("#txt-find-toggle-replace-btn")).isDisabled();

        page.locator("#txt-tools-btn").click();
        assertThat(page.locator("#txt-tools-menu button[data-txt-action='sort-asc']")).isDisabled();
        assertThat(page.locator("#txt-tools-menu button[data-txt-action='copy-all']")).isEnabled();

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }

    private static BoundingBox requireBoundingBox(Locator locator) {
        return Objects.requireNonNull(locator.boundingBox(), () -> "Expected bounding box for locator: " + locator);
    }
}
