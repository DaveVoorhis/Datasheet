package org.reldb.datasheet;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.server.CellEngineServer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasheetBackupUiPlaywrightTest {

    private static Playwright playwright;
    private static Browser browser;

    @TempDir
    Path tempDir;

    private CellEngineServer cellA;
    private CellEngineServer cellB;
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
        cellA = new CellEngineServer(new CellConfig("ui-cell-a", "127.0.0.1", 0, tempDir.resolve("a"), true, null));
        cellB = new CellEngineServer(new CellConfig("ui-cell-b", "127.0.0.1", 0, tempDir.resolve("b"), false, null));
        cellA.start();
        cellB.start();
        cellA.getCellRegistry().register("ui-cell-b", "http://127.0.0.1:" + cellB.getActualPort());

        context = browser.newContext(new Browser.NewContextOptions().setAcceptDownloads(true));
        page = context.newPage();
        pageErrors = new ArrayList<>();
        page.onPageError(pageErrors::add);
        page.navigate("http://127.0.0.1:" + cellA.getActualPort() + "/");
        assertThat(page.locator("#workspace-empty-view")).isVisible();
        page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
        assertThat(page.locator("#grid-body tr:not(.new-row)")).hasCount(4);
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
        if (cellA != null) {
            cellA.close();
        }
        if (cellB != null) {
            cellB.close();
        }
    }

    @Test
    void backupsInspectsRestoresAndTransfersDatasheetsViaUi() {
        String urlB = "http://127.0.0.1:" + cellB.getActualPort();

        // 1. Open Manage -> Backup & Restore tab -> download full backup
        page.locator("#manage-datasheet-btn").click();
        assertThat(page.locator("#datasheet-modal")).isVisible();
        page.locator("#ds-ws-tab-btn-backup").click();
        assertThat(page.locator("#ds-ws-tab-backup")).isVisible();

        Download dl = page.waitForDownload(() -> page.locator("#ds-ws-backup-download-btn").click());
        Path downloaded = tempDir.resolve("ui-download.dsbackup.zip");
        dl.saveAs(downloaded);
        assertThat(page.locator("#ds-ws-backup-status")).containsText("Downloaded");

        // 2. Upload downloaded archive -> Inspect & Verify -> Restore as 'restored-ui' & activate
        page.locator("#ds-ws-restore-file").setInputFiles(downloaded);
        page.locator("#ds-ws-restore-inspect-btn").click();
        assertThat(page.locator("#ds-ws-restore-preview")).containsText("SHA-256 Verified");
        assertThat(page.locator("#ds-ws-restore-preview")).containsText("inventory");

        page.locator("#ds-ws-restore-target-id").fill("restored-ui");
        page.locator("#ds-ws-restore-activate").check();
        page.locator("#ds-ws-restore-submit-btn").click();
        assertThat(page.locator("#ds-ws-restore-status")).containsText("Restored");
        assertThat(page.locator("#datasheet-select")).hasValue("restored-ui");

        // Wait for async openDatasheet transition & re-open Manage -> Cell Migration / Copy tab
        if (!page.locator("#datasheet-modal").isVisible()) {
            page.locator("#manage-datasheet-btn").click();
            assertThat(page.locator("#datasheet-modal")).isVisible();
        }
        page.locator("#ds-ws-tab-btn-transfer").click();
        assertThat(page.locator("#ds-ws-tab-transfer")).isVisible();
        page.locator("#ds-ws-transfer-url").fill(urlB);
        page.locator("#ds-ws-transfer-source-id").selectOption("restored-ui");
        page.locator("#ds-ws-transfer-target-id").fill("pushed-from-ui");
        page.locator("#ds-ws-transfer-submit-btn").click();
        assertThat(page.locator("#ds-ws-transfer-status")).containsText("Pushed");
        assertTrue(cellB.getDatasheetManager().exists("pushed-from-ui"));

        // 4. Switch to Pull mode -> discover remote datasheets -> pull back as 'pulled-ui'
        page.locator("#ds-ws-transfer-dir-pull").click();
        page.locator("#ds-ws-pull-discover-btn").click();
        assertThat(page.locator("#ds-ws-transfer-status")).containsText("Found");
        page.locator("#ds-ws-pull-source-id").fill("pushed-from-ui");
        page.locator("#ds-ws-pull-target-id").fill("pulled-ui");
        page.locator("#ds-ws-transfer-submit-btn").click();
        assertThat(page.locator("#ds-ws-transfer-status")).containsText("Pulled");
        assertTrue(cellA.getDatasheetManager().exists("pulled-ui"));
        assertThat(page.locator("#datasheet-select option[value=\"pulled-ui\"]")).hasCount(1);

        assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
    }
}
