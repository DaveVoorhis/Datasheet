package org.reldb.datasheet.cell.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.KeyboardModifier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.config.CellConfig;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormsIntegrationAndPlaywrightTest {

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
    void formsPersistAcrossRestartAndExposeDatasourceRestRoutes(@TempDir Path tempDir) throws Exception {
        try (CellEngineServer server = new CellEngineServer(new CellConfig("form-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Create predefined subform via /api/v1/forms/tables/Forms/rows
            HttpResponse<String> createSub = postJson(http, baseUrl + "/api/v1/forms/tables/Forms/rows", Map.of(
                    "id", "note-subform",
                    "title", "Quick Note",
                    "rowCount", 1,
                    "columnCount", 1));
            assertEquals(201, createSub.statusCode(), createSub.body());

            HttpResponse<String> addWidget = postJson(http, baseUrl + "/api/v1/forms/note-subform/tables/Cells/rows", Map.of(
                    "rowIndex", 0,
                    "columnIndex", 0,
                    "contentKind", "WIDGET",
                    "widgetType", "TEXT_AREA",
                    "fieldName", "note",
                    "label", "Note"));
            assertEquals(201, addWidget.statusCode(), addWidget.body());

            // Create parent form via /api/v1/forms
            HttpResponse<String> createParent = postJson(http, baseUrl + "/api/v1/forms", Map.of(
                    "id", "item-editor",
                    "title", "Item Editor",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columns", List.of(
                            Map.of("width", 160, "unit", "PX", "resizable", true),
                            Map.of("width", 1, "unit", "FR", "resizable", true)
                    ),
                    "rows", List.of(
                            Map.of("unit", "AUTO", "resizable", true),
                            Map.of("unit", "AUTO", "resizable", true)
                    ),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "LABEL", "label", "SKU")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "sku", "label", "SKU")),
                            Map.of("row", 1, "column", 0, "colSpan", 2, "contentKind", "SUBFORM",
                                    "subform", Map.of("formId", "note-subform"))
                    )));
            assertEquals(201, createParent.statusCode(), createParent.body());

            // Verify /api/v1/cell/info and cell:system/Datasources include forms
            JsonNode info = getJson(http, baseUrl + "/api/v1/cell/info");
            assertEquals(2, info.path("forms").size());

            HttpResponse<String> sysDs = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/system/tables/Datasources/rows")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertTrue(sysDs.body().contains("\"id\":\"forms\""));
            assertTrue(sysDs.body().contains("\"id\":\"form:item-editor\""));
        }

        // Restart server against same tempDir -> forms are restored from manifest.json
        try (CellEngineServer restarted = new CellEngineServer(new CellConfig("form-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            JsonNode formsList = getJson(http, baseUrl + "/api/v1/forms");
            assertEquals(2, formsList.path("forms").size());

            JsonNode cells = getJson(http, baseUrl + "/api/v1/forms/item-editor/tables/Cells/rows");
            assertEquals(3, cells.path("rows").size());
        }
    }

    @Test
    void sidebarExpandableFormsSectionAddClickToUseAndTopBarEdit(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("ui-forms-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(err -> {
                System.err.println("[PLAYWRIGHT PAGE ERROR] " + err);
                pageErrors.add("pageerror: " + err);
            });
            page.onConsoleMessage(msg -> {
                if ("error".equals(msg.type()) && !msg.text().contains("422")) {
                    System.err.println("[PLAYWRIGHT CONSOLE ERROR] " + msg.text());
                    pageErrors.add("console.error: " + msg.text());
                }
            });

            page.navigate(baseUrl + "/");

            // 1. Forms sidebar section is visible and expandable/collapsible
            Locator formsTitle = page.locator(".nav-section[data-section-key=\"forms\"] .nav-section-title");
            assertThat(formsTitle).hasText("Forms");
            Locator formsToggle = page.locator(".nav-section-toggle[data-section-key=\"forms\"]");
            assertThat(formsToggle).hasAttribute("aria-expanded", "true");
            assertThat(page.locator("#forms-nav")).containsText("No forms");

            formsToggle.click();
            assertThat(formsToggle).hasAttribute("aria-expanded", "false");
            assertThat(page.locator("#forms-nav")).not().isVisible();
            formsToggle.click();
            assertThat(formsToggle).hasAttribute("aria-expanded", "true");
            assertThat(page.locator("#forms-nav")).isVisible();

            // 2. Create a predefined subform via + Form
            page.locator("#add-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-id").fill("contact-card");
            page.locator("#form-editor-title-input").fill("Contact Card");
            page.locator("#form-editor-rem-row-btn").click();
            page.locator("#form-editor-rem-col-btn").click();
            page.locator("#cell-insp-kind").selectOption("WIDGET");
            page.locator("#cell-insp-widget-type").selectOption("TEXT_INPUT");
            page.locator("#cell-insp-widget-label").fill("Owner Email");
            page.locator("#cell-insp-widget-field").fill("ownerEmail");
            page.locator("#cell-insp-apply-btn").click();
            page.locator("#form-editor-submit-btn").click();

            assertThat(page.locator("#form-editor-panel")).not().isVisible();
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:contact-card\"]")).isVisible();

            // 3. Create a data-bound form populated from inventory / Inventory + embedding contact-card subform
            page.locator("#add-form-btn").click();
            page.locator("#form-editor-id").fill("inventory-card");
            page.locator("#form-editor-title-input").fill("Inventory Card");
            page.locator("#form-editor-ds").selectOption("inventory");
            page.locator("#form-editor-table").selectOption("Inventory");
            page.locator("#form-editor-populate-btn").click();

            // Test spreadsheet-like column and row resizing by dragging borders
            Locator colResizer0 = page.locator("#form-editor-grid-canvas .form-sheet-col-resizer[data-col-resizer=\"0\"]");
            BoundingBox colBox = colResizer0.boundingBox();
            assertNotNull(colBox);
            double colStartX = colBox.x + colBox.width / 2.0;
            double colStartY = colBox.y + colBox.height / 2.0;
            page.mouse().move(colStartX, colStartY);
            page.mouse().down();
            page.mouse().move(colStartX + 40, colStartY);
            page.mouse().up();
            assertThat(page.locator("#form-editor-grid-canvas .form-sheet-col-header[data-col-header=\"0\"] .form-sheet-track-size"))
                    .containsText("200px");

            Locator rowResizer0 = page.locator("#form-editor-grid-canvas .form-sheet-row-resizer[data-row-resizer=\"0\"]");
            BoundingBox rowBox = rowResizer0.boundingBox();
            assertNotNull(rowBox);
            double rowStartX = rowBox.x + rowBox.width / 2.0;
            double rowStartY = rowBox.y + rowBox.height / 2.0;
            page.mouse().move(rowStartX, rowStartY);
            page.mouse().down();
            page.mouse().move(rowStartX, rowStartY + 24);
            page.mouse().up();
            assertThat(page.locator("#form-editor-grid-canvas .form-sheet-row-header[data-row-header=\"0\"] .form-sheet-track-size"))
                    .containsText("px");

            // Add an extra row and use spreadsheet-like range selection + Merge / Unmerge
            page.locator("#form-editor-add-row-btn").click();
            int rowCount = page.locator("#form-editor-grid-canvas .form-sheet-row-header").count();
            int lastRow = rowCount - 1;
            Locator cellLast0 = page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + lastRow + "\"][data-col=\"0\"]");
            Locator cellLast1 = page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + lastRow + "\"][data-col=\"1\"]");
            cellLast0.click();
            cellLast1.click(new Locator.ClickOptions().setModifiers(List.of(KeyboardModifier.SHIFT)));
            assertThat(page.locator("#form-editor-sel-badge")).containsText("A" + rowCount + ":B" + rowCount);
            page.locator("#form-editor-merge-btn").click();
            assertThat(cellLast0).hasAttribute("data-col-span", "2");

            // Unmerge restores both cells, then re-merge via Merge and configure subform
            page.locator("#form-editor-unmerge-btn").click();
            assertThat(cellLast0).hasAttribute("data-col-span", "1");
            assertThat(cellLast1).isVisible();

            cellLast0.click();
            cellLast1.click(new Locator.ClickOptions().setModifiers(List.of(KeyboardModifier.SHIFT)));
            page.locator("#form-editor-merge-btn").click();
            page.locator("#cell-insp-kind").selectOption("SUBFORM");
            page.locator("#cell-insp-subform-id").selectOption("contact-card");
            page.locator("#cell-insp-apply-btn").click();
            page.locator("#form-editor-submit-btn").click();

            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-card\"]")).isVisible();

            // 4. Switch to a SQL table, then click on the form in the sidebar -> displays it for use as a form
            page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Locations\"]").click();
            assertThat(page.locator("#grid-title")).hasText("inventory / Locations");
            assertThat(page.locator("#edit-form-btn")).not().isVisible();

            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-card\"]").click();
            assertThat(page.locator("#grid-title")).hasText("Form: Inventory Card (inventory-card)");
            assertThat(page.locator("#form-runtime-view")).isVisible();
            assertThat(page.locator("#form-runtime-view")).containsText("Record 1 of");
            assertThat(page.locator("#form-runtime-view .form-subform-box")).containsText("Contact Card");

            // 5. Use the form interactively: advance to next record, update name, save, and verify in SQL grid
            page.locator("#form-runtime-view button:has-text(\"Next ▶\")").click();
            assertThat(page.locator("#form-runtime-view")).containsText("Record 2 of");
            Locator nameCellInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"1\"] textarea");
            nameCellInput.fill("Form Updated Item");
            page.locator("#form-runtime-view button:has-text(\"Save Record\")").click();
            assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");

            // 6. Bound form supports global filter, per-column expression filter, and sorting
            assertThat(page.locator("#form-filter-global")).isVisible();
            assertThat(page.locator("#form-sort-select")).isVisible();

            // Global filter narrows to matching record, then clear restores all
            page.locator("#form-filter-global").fill("Form Updated Item");
            assertThat(page.locator("#form-runtime-view")).containsText("Record 1 of 1");
            page.locator("#form-filter-global-clear").click();
            assertThat(page.locator("#form-query-stats")).containsText("records");

            // Per-column expression filter (>1 on id)
            page.locator("#form-toggle-filters-btn").click();
            Locator idFilter = page.locator("#form-col-filters-panel input[data-form-col-filter=\"id\"]");
            assertThat(idFilter).isVisible();
            idFilter.fill(">1");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"1\"] textarea"))
                    .hasValue("Form Updated Item");
            page.locator("#form-clear-filters-btn").click();

            // Sort by name asc -> desc -> clear
            page.locator("#form-sort-select").selectOption("name");
            Locator sortChip = page.locator("#form-sort-chips .form-sort-chip[data-sort-col=\"name\"]");
            assertThat(sortChip).hasText("name ▲");
            sortChip.click();
            assertThat(sortChip).hasText("name ▼");
            sortChip.click();
            assertThat(sortChip).not().isVisible();

            // 7. Top bar Edit button edits the active form and toggles filtering / sorting options
            Locator editBtn = page.locator("header.toolbar #edit-form-btn");
            assertThat(editBtn).isVisible();
            assertThat(editBtn).hasText("Edit");
            editBtn.click();

            assertThat(page.locator("#form-editor-panel")).isVisible();
            assertThat(page.locator("#form-editor-id")).hasValue("inventory-card");
            assertThat(page.locator("#form-editor-allow-filter")).isChecked();
            assertThat(page.locator("#form-editor-allow-sort")).isChecked();
            page.locator("#form-editor-title-input").fill("Inventory Card V2");
            page.locator("#form-editor-allow-filter").uncheck();
            page.locator("#form-editor-submit-btn").click();

            assertThat(page.locator("#form-editor-panel")).not().isVisible();
            assertThat(page.locator("#grid-title")).hasText("Form: Inventory Card V2 (inventory-card)");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-card\"]")).containsText("Inventory Card V2");
            assertThat(page.locator("#form-filter-global")).not().isVisible();
            assertThat(page.locator("#form-sort-select")).isVisible();

            // Turning sorting off too hides the query bar completely; turning both back on restores it
            editBtn.click();
            page.locator("#form-editor-allow-sort").uncheck();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-runtime-query-bar")).not().isVisible();

            editBtn.click();
            page.locator("#form-editor-allow-filter").check();
            page.locator("#form-editor-allow-sort").check();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-filter-global")).isVisible();
            assertThat(page.locator("#form-sort-select")).isVisible();

            // 8. Verify form edit persisted to inventory / Inventory table
            page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Inventory\"]").click();
            assertThat(page.locator("#grid-body input.cell-input[data-col-name=\"name\"]").nth(1))
                    .hasValue("Form Updated Item");

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Map<String, Object> body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> resp = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), resp.body());
        return JsonSupport.MAPPER.readTree(resp.body());
    }
}
