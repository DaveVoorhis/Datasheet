package org.reldb.datasheet;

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
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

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
        int baselineFormCount;
        try (CellEngineServer server = new CellEngineServer(new CellConfig("form-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            baselineFormCount = getJson(http, baseUrl + "/datasheets/default/api/v1/forms").path("forms").size();
            assertTrue(baselineFormCount >= 11, "Expected seeded demo forms, got " + baselineFormCount);

            // Create predefined subform via /api/v1/forms/tables/Forms/rows
            HttpResponse<String> createSub = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/tables/Forms/rows", Map.of(
                    "id", "note-subform",
                    "title", "Quick Note",
                    "rowCount", 1,
                    "columnCount", 1));
            assertEquals(201, createSub.statusCode(), createSub.body());

            HttpResponse<String> addWidget = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/note-subform/tables/Cells/rows", Map.of(
                    "rowIndex", 0,
                    "columnIndex", 0,
                    "contentKind", "WIDGET",
                    "widgetType", "TEXT_AREA",
                    "fieldName", "note",
                    "label", "Note"));
            assertEquals(201, addWidget.statusCode(), addWidget.body());

            // Create parent form via /api/v1/forms
            HttpResponse<String> createParent = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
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
            JsonNode info = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertEquals(baselineFormCount + 2, info.path("forms").size());

            HttpResponse<String> sysDs = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/system/tables/Datasources/rows")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertTrue(sysDs.body().contains("\"id\":\"forms\""));
            assertTrue(sysDs.body().contains("\"id\":\"form:item-editor\""));
        }

        // Restart server against same tempDir -> forms are restored from manifest.json
        try (CellEngineServer restarted = new CellEngineServer(new CellConfig("form-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();

            JsonNode formsList = getJson(http, baseUrl + "/datasheets/default/api/v1/forms");
            assertEquals(baselineFormCount + 2, formsList.path("forms").size());

            JsonNode cells = getJson(http, baseUrl + "/datasheets/default/api/v1/forms/item-editor/tables/Cells/rows");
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
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-entry-master-detail\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]")).containsText("CB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:location-detail-subform\"]")).containsText("RO");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:quick-quote-calculator\"]")).containsText("UNBOUND");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-update-console\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-update-console\"]")).containsText("UNBOUND");

            formsToggle.click();
            assertThat(formsToggle).hasAttribute("aria-expanded", "false");
            assertThat(page.locator("#forms-nav")).not().isVisible();
            formsToggle.click();
            assertThat(formsToggle).hasAttribute("aria-expanded", "true");
            assertThat(page.locator("#forms-nav")).isVisible();

            // 2. Create a predefined subform via + Form (metadata lives inside Settings drawer)
            page.locator("#add-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            assertThat(page.locator("#form-editor-settings-drawer")).not().isVisible();
            page.locator("#form-editor-settings-btn").click();
            assertThat(page.locator("#form-editor-settings-drawer")).isVisible();
            page.locator("#form-editor-id").fill("contact-card");
            page.locator("#form-editor-title-input").fill("Contact Card");
            page.locator("#form-editor-settings-close-btn").click();
            assertThat(page.locator("#form-editor-settings-drawer")).not().isVisible();
            page.locator("#form-editor-rem-row-btn").click();
            page.locator("#form-editor-rem-col-btn").click();
            page.locator("#form-editor-properties-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();
            page.locator("#cell-insp-kind").selectOption("WIDGET");
            page.locator("#cell-insp-widget-type").selectOption("TEXT_INPUT");
            page.locator("#cell-insp-widget-label").fill("Owner Email");
            page.locator("#cell-insp-widget-field").fill("ownerEmail");
            page.locator("#cell-insp-apply-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();
            page.locator("#form-editor-submit-btn").click();

            assertThat(page.locator("#form-editor-panel")).not().isVisible();
            Locator contactNav = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:contact-card\"]");
            assertThat(contactNav).isVisible();
            assertThat(contactNav.locator(".ds-badge")).containsText("UNBOUND");
            assertThat(contactNav).not().containsText("×");

            // 3. Create a data-bound form populated from inventory / Inventory + embedding contact-card subform
            page.locator("#add-form-btn").click();
            page.locator("#form-editor-settings-btn").click();
            page.locator("#form-editor-id").fill("inventory-card");
            page.locator("#form-editor-title-input").fill("Inventory Card");
            page.locator("#form-editor-ds").selectOption("inventory");
            page.locator("#form-editor-table").selectOption("Inventory");
            page.locator("#form-editor-populate-btn").click();
            page.locator("#form-editor-settings-close-btn").click();

            // Test spreadsheet-like column and row resizing by dragging borders
            Locator colResizer0 = page.locator("#form-editor-grid-canvas .form-sheet-col-resizer[data-col-resizer=\"0\"]");
            colResizer0.scrollIntoViewIfNeeded();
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
            rowResizer0.scrollIntoViewIfNeeded();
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
            page.locator("#form-editor-properties-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();
            page.locator("#cell-insp-kind").selectOption("SUBFORM");
            page.locator("#cell-insp-subform-id").selectOption("contact-card");
            page.locator("#cell-insp-apply-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();
            page.locator("#form-editor-submit-btn").click();

            Locator invCardNav = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-card\"]");
            assertThat(invCardNav).isVisible();
            assertThat(invCardNav.locator(".ds-badge")).containsText("SUB");
            assertThat(invCardNav).not().containsText("×");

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
            page.locator("#form-editor-settings-btn").click();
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
            page.locator("#form-editor-settings-btn").click();
            page.locator("#form-editor-allow-sort").uncheck();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-runtime-query-bar")).not().isVisible();

            editBtn.click();
            page.locator("#form-editor-settings-btn").click();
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

    @Test
    void generateRelatedTablesDuplicateAndDatasourceRenameSync(@TempDir Path tempDir) throws Exception {
        try (CellEngineServer server = new CellEngineServer(new CellConfig("form-api-cell", "127.0.0.1", 0, tempDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Discover related tables for inventory / Orders -> inbound OrderItems and outbound Locations
            JsonNode rel = getJson(http, baseUrl + "/datasheets/default/api/v1/forms/related-tables?datasourceId=inventory&tableName=Orders");
            assertEquals(1, rel.path("relatedTables").size());
            assertEquals("OrderItems", rel.path("relatedTables").get(0).path("tableName").asText());
            assertEquals("order_id", rel.path("relatedTables").get(0).path("fieldMappings").path("id").asText());
            assertEquals("CHILD_REFERENCES_PARENT", rel.path("relatedTables").get(0).path("direction").asText());
            assertEquals(2, rel.path("referencedTables").size());
            assertTrue(rel.path("referencedTables").toString().contains("Locations"));
            assertTrue(rel.path("referencedTables").toString().contains("Suppliers"));
            assertEquals("id", java.util.stream.StreamSupport.stream(rel.path("referencedTables").spliterator(), false)
                    .filter(n -> "Locations".equals(n.path("tableName").asText()))
                    .findFirst().orElseThrow()
                    .path("fieldMappings").path("location_id").asText());
            assertEquals("PARENT_REFERENCES_CHILD", rel.path("referencedTables").get(0).path("direction").asText());
            assertEquals(3, rel.path("relationships").size());

            // 2. Generate form preview (save=false) then save=true
            HttpResponse<String> genPreview = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "layout", "COMPACT_2COL",
                    "save", false));
            assertEquals(200, genPreview.statusCode(), genPreview.body());
            JsonNode previewJson = JsonSupport.MAPPER.readTree(genPreview.body());
            assertEquals("orders-form", previewJson.path("form").path("id").asText());

            HttpResponse<String> genSaved = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "orders-entry",
                    "title", "Orders Entry",
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "layout", "COMPACT_2COL",
                    "save", true));
            assertEquals(201, genSaved.statusCode(), genSaved.body());

            // 3. Duplicate form
            HttpResponse<String> dupResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/orders-entry/duplicate", Map.of(
                    "newId", "orders-entry-v2",
                    "title", "Orders Entry V2"));
            assertEquals(201, dupResp.statusCode(), dupResp.body());
            JsonNode dupJson = JsonSupport.MAPPER.readTree(dupResp.body());
            assertEquals("orders-entry-v2", dupJson.path("form").path("id").asText());
            assertEquals("Orders Entry V2", dupJson.path("form").path("title").asText());

            // 4. Rename SQL datasource inventory -> warehouse updates form bindings
            HttpResponse<String> renameResp = postJson(http, baseUrl + "/datasheets/default/api/v1/datasources/rename", Map.of(
                    "kind", "SQL",
                    "oldId", "inventory",
                    "newId", "warehouse"));
            assertEquals(200, renameResp.statusCode(), renameResp.body());
            JsonNode renameJson = JsonSupport.MAPPER.readTree(renameResp.body());
            assertTrue(renameJson.path("updatedReferences").path("forms").asInt() >= 2);

            JsonNode updatedForm = getJson(http, baseUrl + "/datasheets/default/api/v1/forms/orders-entry");
            assertEquals("warehouse", updatedForm.path("datasourceId").asText());
        }
    }

    @Test
    void powerDesignerMasterDetailFormulasLookupsValidationAndActions(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("power-forms-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
             HttpClient http = HttpClient.newHttpClient()) {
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

            // 1. Open inventory / Orders in grid -> click one-click "Create Form" in grid bar
            page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]").click();
            Locator createFormBtn = page.locator("#create-form-from-grid-btn");
            assertThat(createFormBtn).isVisible();
            createFormBtn.click();

            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-settings-btn").click();
            assertThat(page.locator("#form-editor-id")).hasValue("orders-form");
            page.locator("#form-editor-settings-close-btn").click();

            // 2. Embed related child OrderItems via Related Tables quick chip in Toolbox drawer
            page.locator("#form-editor-palette-btn").click();
            Locator embedChildBtn = page.locator("#form-editor-palette button[data-related-table=\"OrderItems\"]");
            assertThat(embedChildBtn).isVisible();
            embedChildBtn.click();
            page.locator("#form-editor-palette-close-btn").click();
            assertThat(page.locator("#form-editor-grid-canvas .form-design-cell.is-subform")).isVisible();

            // 3. Add a row for a COMPUTED total-qty formula and test Undo / Redo + Live Preview
            page.locator("#form-editor-add-row-btn").click();
            int rowCountBefore = page.locator("#form-editor-grid-canvas .form-sheet-row-header").count();
            int formulaRow = rowCountBefore - 1;
            page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"0\"]").click();
            page.locator("#form-editor-palette-btn").click();
            page.locator("#form-editor-palette button[data-palette-widget=\"COMPUTED\"]").click();
            page.locator("#form-editor-palette-close-btn").click();
            page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"0\"]").dblclick();
            assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();
            page.locator("#cell-insp-widget-label").fill("Total Line Qty");
            page.locator("#cell-insp-formula").fill("SUBFORM_SUM('orderitems-subform', 'quantity')");
            page.locator("#cell-insp-fmt").selectOption("number");
            page.locator("#cell-insp-apply-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();

            // Place a BADGE in adjacent cell, then verify Undo removes it and Redo restores it
            page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"1\"]").click();
            page.locator("#form-editor-palette-btn").click();
            page.locator("#form-editor-palette button[data-palette-widget=\"BADGE\"]").click();
            page.locator("#form-editor-palette-close-btn").click();
            assertThat(page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"1\"]"))
                    .containsText("BADGE");
            page.locator("#form-editor-undo-btn").click();
            assertThat(page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"1\"]"))
                    .containsText("EMPTY");
            page.locator("#form-editor-redo-btn").click();
            assertThat(page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + formulaRow + "\"][data-col=\"1\"]"))
                    .containsText("BADGE");

            // Check Live Preview tab renders computed formula & subform before saving
            page.locator("#form-editor-mode-preview-btn").click();
            assertThat(page.locator("#form-editor-preview-host .form-runtime-card")).isVisible();
            assertThat(page.locator("#form-editor-preview-host .form-widget-computed")).hasText("70");
            page.locator("#form-editor-mode-visual-btn").click();

            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();

            // 4. Runtime verification: LOOKUP label resolution, Master-Detail OrderItems, live SUBFORM_SUM
            assertThat(page.locator("#form-runtime-view")).isVisible();
            Locator locationSelect = page.locator("#form-runtime-view select[data-lookup-field=\"location_id\"]");
            assertThat(locationSelect).containsText("London Hub");
            assertThat(page.locator("#form-runtime-view .form-widget-computed")).hasText("70");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);

            // Navigate Next to Order 2 -> child OrderItems updates (qty 12) and parent COMPUTED updates to 12
            page.locator("#form-runtime-view button:has-text(\"Next ▶\")").click();
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(1);
            assertThat(page.locator("#form-runtime-view .form-widget-computed")).hasText("12");

            // Add a child OrderItem row inline in the tabular subform -> saves to SQLite and updates parent COMPUTED to 20
            page.locator("#form-runtime-view .form-subform-add-btn").click();
            Locator newChildRow = page.locator("#form-runtime-view .form-subform-table tbody tr").nth(1);
            newChildRow.locator("select[data-subform-field=\"inventory_id\"]").selectOption("1");
            newChildRow.locator("input[data-subform-field=\"quantity\"]").fill("8");
            newChildRow.locator("input[data-subform-field=\"unit_price\"]").fill("50");
            newChildRow.locator("button.form-subform-save-row").click();
            assertThat(page.locator("#form-runtime-status")).containsText("OrderItems row saved.");
            assertThat(page.locator("#form-runtime-view .form-widget-computed")).hasText("20");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);

            // 5. Record List split view + Duplicate Record + Dirty indicator
            page.locator("#form-toggle-list-btn").click();
            assertThat(page.locator("#form-record-list-pane")).isVisible();
            page.locator("#form-record-list-pane tbody tr").first().click();
            assertThat(page.locator("#form-runtime-view .form-widget-computed")).hasText("70");

            page.locator("#form-duplicate-record-btn").click();
            assertThat(page.locator("#form-dirty-pill")).isVisible();
            page.locator("#form-runtime-view button:has-text(\"Reset\")").click();

            // 6. Create an Inventory form testing inline validation, visibleWhen, SET_FIELDS, and CALL_ENDPOINT
            HttpResponse<String> createInv = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "inv-actions",
                    "title", "Inventory Actions",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columns", List.of(Map.of("unit", "FR", "width", 1), Map.of("unit", "FR", "width", 1)),
                    "rows", List.of(Map.of("unit", "AUTO"), Map.of("unit", "AUTO"), Map.of("unit", "AUTO")),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "sku", "label", "SKU", "readOnly", true)),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "stock", "label", "Stock",
                                            "required", true,
                                            "validation", Map.of("min", 0, "max", 500, "message", "Stock must be 0..500"))),
                            Map.of("row", 1, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "status", "label", "Status")),
                            Map.of("row", 1, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "LABEL", "label", "LOW STOCK ALERT",
                                            "properties", Map.of("text", "LOW STOCK ALERT", "visibleWhen", "stock < 50"))),
                            Map.of("row", 2, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "BUTTON", "label", "Mark Review",
                                            "properties", Map.of("action", "SET_FIELDS", "setFields", Map.of("status", "Review")))),
                            Map.of("row", 2, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "BUTTON", "label", "Fetch Quote",
                                            "properties", Map.of("action", "CALL_ENDPOINT", "endpointPath", "/datasheets/default/endpoints/quotes/{{sku}}")))
                    )));
            assertEquals(201, createInv.statusCode(), createInv.body());

            page.reload();
            Locator invActionsNav = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inv-actions\"]");
            assertThat(invActionsNav.locator(".nav-item-badges")).hasCount(0);
            assertThat(invActionsNav).not().containsText("×");
            invActionsNav.click();
            assertThat(page.locator("#form-runtime-view")).isVisible();

            // Stock=120 initially -> LOW STOCK ALERT is hidden; setting stock=999 triggers inline validation error
            Locator lowStockLabel = page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"1\"]");
            assertThat(lowStockLabel).not().isVisible();

            Locator stockInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input");
            stockInput.fill("999");
            page.locator("#form-runtime-view button:has-text(\"Save Record\")").click();
            assertThat(page.locator("#form-runtime-view .form-field-error[data-error-field=\"stock\"]"))
                    .containsText("Stock must be 0..500");

            // Setting stock=25 reveals conditional LOW STOCK ALERT and clears error on edit
            stockInput.fill("25");
            assertThat(lowStockLabel).isVisible();

            // SET_FIELDS updates status field and CALL_ENDPOINT invokes hosted endpoint and renders result drawer
            page.locator("#form-runtime-view button:has-text(\"Mark Review\")").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input"))
                    .hasValue("Review");

            page.locator("#form-runtime-view button:has-text(\"Fetch Quote\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("SKU-1001");

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void supportsCodeBehindParametricViewsPopupEditorAndFieldLookups(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("forms-features-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             HttpClient http = HttpClient.newHttpClient();
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // Item 4 setup: Define a datasource column lookup on Inventory.category
            HttpResponse<String> lkpRes = postJson(http, baseUrl + "/datasheets/default/api/v1/lookups", Map.of(
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "category",
                    "sourceType", "TABLE",
                    "allowCustomValue", true,
                    "targetDatasourceId", "inventory",
                    "targetTable", "Inventory",
                    "valueColumn", "category",
                    "displayColumns", List.of("category")));
            assertEquals(200, lkpRes.statusCode(), lkpRes.body());

            // Item 4 + 5 form: inherited datasource lookup + custom STATIC lookup + NONE override + configurable status cell
            HttpResponse<String> createLookupForm = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "inv-lookup-form",
                    "title", "Inventory Lookup Features",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columns", List.of(Map.of("unit", "FR", "width", 1), Map.of("unit", "FR", "width", 1)),
                    "rows", List.of(Map.of("unit", "AUTO"), Map.of("unit", "AUTO")),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "sku", "label", "SKU",
                                            "lookup", Map.of(
                                                    "sourceType", "STATIC",
                                                    "allowCustomValue", true,
                                                    "staticOptions", List.of(
                                                            Map.of("value", "SKU-1001", "label", "Precision Caliper"),
                                                            Map.of("value", "SKU-CUSTOM", "label", "Custom Part"))))),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "category", "label", "Category (Inherited)")),
                            Map.of("row", 1, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "status", "label", "Status (Editable Lookup)")),
                            Map.of("row", 1, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "category", "label", "Category (Disabled Lookup)",
                                            "lookup", Map.of("sourceType", "NONE"))))));
            assertEquals(201, createLookupForm.statusCode(), createLookupForm.body());

            // Item 3 form: Popup text editor on string TEXT_INPUT and TEXT_AREA
            HttpResponse<String> createNotesForm = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "notes-popup-form",
                    "title", "Popup Text Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columns", List.of(Map.of("unit", "FR", "width", 1), Map.of("unit", "FR", "width", 1)),
                    "rows", List.of(Map.of("unit", "AUTO")),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "name", "label", "Name (String)")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_AREA", "fieldName", "status", "label", "Status Notes")))));
            assertEquals(201, createNotesForm.statusCode(), createNotesForm.body());

            // Item 2 setup: Parametric SQL View + View-backed form with auto-detected write targets
            HttpResponse<String> createView = postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "inv-min-stock",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, category, price, stock FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC",
                    "parameters", List.of(Map.of("name", "min_stock", "type", "INTEGER", "label", "Min Stock", "required", true)),
                    "materialized", false));
            assertEquals(201, createView.statusCode(), createView.body());

            HttpResponse<String> genViewForm = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "view-stock-form",
                    "title", "Stock View Form",
                    "datasourceId", "views",
                    "tableName", "inv-min-stock",
                    "layout", "TABLE_2COL",
                    "save", true));
            assertEquals(201, genViewForm.statusCode(), genViewForm.body());
            JsonNode genViewJson = JsonSupport.MAPPER.readTree(genViewForm.body());
            assertFalse(genViewJson.path("form").path("writeTargets").isEmpty());

            // Item 1 setup: Polyglot Code-Behind form with InventoryFormCodeBehindPlugin
            HttpResponse<String> createCbForm = postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "ui-cb-form",
                    "title", "Code-Behind Inventory Form",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "codeBehind", Map.of(
                            "enabled", true,
                            "pluginName", "InventoryFormCodeBehindPlugin",
                            "runtime", "jvm-inprocess"),
                    "columns", List.of(Map.of("unit", "FR", "width", 1), Map.of("unit", "FR", "width", 1)),
                    "rows", List.of(Map.of("unit", "AUTO"), Map.of("unit", "AUTO")),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "price", "label", "Price")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "stock", "label", "Stock")),
                            Map.of("row", 1, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "BUTTON", "widgetId", "btnApplyDiscount",
                                            "label", "Apply 10% Discount",
                                            "properties", Map.of("action", "CODE_BEHIND"))))));
            assertEquals(201, createCbForm.statusCode(), createCbForm.body());

            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(pageErrors::add);
            page.navigate(baseUrl);

            // --- Verify Items 4 & 5: Datasource Lookup, NONE Override, & Custom Lookup in Cell Inspector ---
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inv-lookup-form\"]").click();
            assertThat(page.locator("#form-runtime-view")).isVisible();

            Locator catPickerBtn = page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-lookup-picker-btn");
            assertThat(catPickerBtn).isVisible();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"1\"] .form-lookup-picker-btn")).hasCount(0);

            catPickerBtn.click();
            assertThat(page.locator(".form-lookup-popover")).isVisible();
            page.locator(".form-lookup-popover .form-lookup-popover-item").first().click();
            assertThat(page.locator(".form-lookup-popover")).hasCount(0);

            // Configure custom STATIC lookup on cell (1,0) via Designer Cell Inspector & Test Lookup
            page.locator("header.toolbar #edit-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"1\"][data-col=\"0\"] .form-cell-edit-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();
            page.locator("#cell-insp-lookup-details > summary").click();
            page.locator("#cell-insp-lookup-mode").selectOption("STATIC");
            page.locator("#cell-insp-lookup-static").fill("Active:Active Stock\nReview:Needs Review");
            page.locator("#cell-insp-lookup-test-btn").click();
            assertThat(page.locator("#cell-insp-lookup-preview")).containsText("2 option(s)");
            page.locator("#cell-insp-apply-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();

            page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"0\"] .form-lookup-picker-btn").click();
            assertThat(page.locator(".form-lookup-popover")).containsText("Needs Review");
            page.locator(".form-lookup-popover .form-lookup-popover-item[data-lookup-value=\"Review\"]").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input")).hasValue("Review");

            // --- Verify Item 3: Popup Text Editor on Multi-line / String Form Fields ---
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:notes-popup-form\"]").click();
            assertThat(page.locator("#form-runtime-view")).isVisible();

            page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"0\"] .form-text-edit-btn").click();
            assertThat(page.locator("#text-cell-modal")).isVisible();
            page.locator("#text-cell-textarea").fill("Precision Caliper\nLine Two");
            page.locator("#text-cell-apply-btn").click();
            assertThat(page.locator("#text-cell-modal")).not().isVisible();
            Locator strNameInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input");
            assertThat(strNameInput).hasClass(java.util.regex.Pattern.compile(".*is-multiline.*"));
            assertThat(strNameInput).hasValue("Precision Caliper ⏎ Line Two");

            page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-text-edit-btn").click();
            assertThat(page.locator("#text-cell-modal")).isVisible();
            page.locator("#text-cell-textarea").fill("Line S1\nLine S2");
            page.locator("#text-cell-apply-btn").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] textarea")).hasValue("Line S1\nLine S2");

            page.locator("#form-runtime-view button:has-text(\"Save Record\")").click();
            assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
            JsonNode invAfterPopupSave = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?filterColumn=id&filter=1");
            assertEquals("Precision Caliper\nLine Two", invAfterPopupSave.path("rows").get(0).path("name").asText());
            assertEquals("Line S1\nLine S2", invAfterPopupSave.path("rows").get(0).path("status").asText());

            // --- Verify Item 2: Parametric View Form with Write Targets & inline parameter entry (Bug #1) ---
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:view-stock-form\"]").click();
            assertThat(page.locator("#view-params-modal")).not().isVisible();
            assertThat(page.locator("#form-view-params-bar")).isVisible();
            assertThat(page.locator("#form-runtime-status")).containsText("Enter required View parameters above");
            page.locator("#form-view-params-bar [data-param-name=\"min_stock\"]").fill("10");
            page.locator("#form-view-params-apply-btn").click();
            assertThat(page.locator("#form-runtime-view")).containsText("Record 1 of");

            Locator priceCellInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"4\"][data-col=\"1\"] input");
            priceCellInput.fill("49.5");
            page.locator("#form-runtime-view button:has-text(\"Save Record\")").click();
            assertThat(page.locator("#form-runtime-status")).containsText("Record saved.");
            JsonNode invAfterViewSave = getJson(http, baseUrl + "/datasheets/default/api/v1/datasources/inventory/tables/Inventory/rows?filterColumn=id&filter=1");
            assertEquals(49.5, invAfterViewSave.path("rows").get(0).path("price").asDouble(), 0.01);

            // Manual Parameters... button still opens the modal on demand and updates loaded records
            String posBeforeModal = page.locator("#form-runtime-toolbar-wrap .form-hint").innerText();
            page.locator("#form-view-params-modal-btn").click();
            assertThat(page.locator("#view-params-modal")).isVisible();
            page.locator("#view-params-fields input[data-param-name=\"min_stock\"]").fill("100");
            page.locator("#view-params-submit").click();
            assertThat(page.locator("#view-params-modal")).not().isVisible();
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).not().hasText(posBeforeModal);

            // --- Verify Item 1: Polyglot Code-Behind Form in Browser UI & Designer ---
            Locator uiCbNav = page.locator("#forms-nav .nav-item[data-nav-key=\"forms:ui-cb-form\"]");
            assertThat(uiCbNav.locator(".ds-badge")).containsText("CB");
            assertThat(uiCbNav).not().containsText("×");
            uiCbNav.click();
            assertThat(page.locator("#form-runtime-view")).isVisible();
            Locator cbPriceInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input");
            assertThat(cbPriceInput).hasValue("49.5");
            page.locator("#form-runtime-view button:has-text(\"Apply 10% Discount\")").click();
            assertThat(page.locator("#form-runtime-status")).containsText("Applied 10% discount");
            assertThat(cbPriceInput).hasValue("44.55");

            cbPriceInput.fill("-5");
            cbPriceInput.blur();
            assertThat(page.locator("#form-runtime-view .form-field-error[data-error-field=\"price\"]"))
                    .containsText("Price must be >= 0");

            page.locator("header.toolbar #edit-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();

            // Open Settings drawer where metadata, binding, and code-behind now live
            page.locator("#form-editor-settings-btn").click();
            Locator settingsDrawer = page.locator("#form-editor-settings-drawer");
            assertThat(settingsDrawer).isVisible();
            page.waitForFunction("() => {"
                    + "const d = document.getElementById('form-editor-settings-drawer');"
                    + "const w = document.querySelector('.form-editor-body-wrap');"
                    + "if (!d || !w || !d.classList.contains('is-open')) return false;"
                    + "return Math.abs(d.getBoundingClientRect().left - w.getBoundingClientRect().left) < 2;"
                    + "}");
            assertThat(page.locator("#form-editor-rename-wrap")).isVisible();
            Object settingsOverflow = page.evaluate("() => {"
                    + "const b = document.querySelector('#form-editor-settings-drawer .form-insp-drawer-body');"
                    + "return b.scrollWidth > b.clientWidth;"
                    + "}");
            assertEquals(Boolean.FALSE, settingsOverflow, "Expected zero horizontal overflow in Settings drawer");

            assertThat(page.locator("#form-editor-codebehind-details > summary")).hasText("Code-Behind Form");
            if (page.locator("#form-editor-codebehind-details[open]").count() == 0) {
                page.locator("#form-editor-codebehind-details > summary").click();
            }
            page.locator("#form-editor-cb-refresh-btn").click();
            assertThat(page.locator("#form-editor-cb-info")).containsText("InventoryFormCodeBehindPlugin");
            page.locator("#form-editor-cb-inspect-btn").click();
            assertThat(page.locator("#form-editor-cb-info")).containsText("btnApplyDiscount_Click");

            Locator cbWidgetClickBox = page.locator("#form-editor-cb-events input[data-cb-event=\"WIDGET_CLICK\"]");
            Locator cbFormOpenBox = page.locator("#form-editor-cb-events input[data-cb-event=\"FORM_OPEN\"]");
            Locator cbPriceFieldBox = page.locator("#form-editor-cb-fields input[data-cb-field=\"price\"]");
            assertThat(cbWidgetClickBox).isVisible();
            assertThat(cbPriceFieldBox).isVisible();

            page.locator("#form-editor-cb-events-all-btn").click();
            assertThat(cbFormOpenBox).isChecked();
            page.locator("#form-editor-cb-events-clear-btn").click();
            assertThat(cbFormOpenBox).not().isChecked();

            cbWidgetClickBox.check();
            cbPriceFieldBox.check();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();

            page.locator("header.toolbar #edit-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();
            page.locator("#form-editor-settings-btn").click();
            assertThat(page.locator("#form-editor-settings-drawer")).isVisible();
            if (page.locator("#form-editor-codebehind-details[open]").count() == 0) {
                page.locator("#form-editor-codebehind-details > summary").click();
            }
            assertThat(page.locator("#form-editor-cb-events input[data-cb-event=\"WIDGET_CLICK\"]")).isChecked();
            assertThat(page.locator("#form-editor-cb-events input[data-cb-event=\"FORM_OPEN\"]")).not().isChecked();
            assertThat(page.locator("#form-editor-cb-fields input[data-cb-field=\"price\"]")).isChecked();

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void masterDetailSubformRestrictionModesRestAndPlaywrightUi(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("subform-modes-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            // 1. Setup child subforms (SQLite OrderItems, SQLite Locations, and parametric SQL View)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "md-orderitems-sub",
                    "title", "Order Items",
                    "datasourceId", "inventory",
                    "tableName", "OrderItems",
                    "layout", "COMPACT_2COL",
                    "save", true)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "md-locations-sub",
                    "title", "Location Detail",
                    "datasourceId", "inventory",
                    "tableName", "Locations",
                    "layout", "COMPACT_2COL",
                    "save", true)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "inv-min-stock-subview",
                    "kind", "SQL_QUERY",
                    "sourceDatasourceId", "inventory",
                    "sql", "SELECT id, sku, name, stock FROM Inventory WHERE stock >= :min_stock ORDER BY id ASC",
                    "parameters", List.of(Map.of("name", "min_stock", "type", "INTEGER", "label", "Min Stock", "required", true)),
                    "materialized", false)).statusCode());
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms/generate", Map.of(
                    "id", "md-stockview-sub",
                    "title", "High Stock View",
                    "datasourceId", "views",
                    "tableName", "inv-min-stock-subview",
                    "layout", "COMPACT_2COL",
                    "save", true)).statusCode());

            // 2. REST API tests across FOREIGN_KEY (inbound & outbound), FIELD_MAPPING (column & param.*), and PREDICATE
            HttpResponse<String> fkInboundResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-orderitems-sub",
                            "linkMode", "FOREIGN_KEY",
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of("id", 1)));
            assertEquals(200, fkInboundResp.statusCode(), fkInboundResp.body());
            JsonNode fkInboundJson = JsonSupport.MAPPER.readTree(fkInboundResp.body());
            assertEquals("FOREIGN_KEY", fkInboundJson.path("linkMode").asText());
            assertFalse(fkInboundJson.path("waitingForParent").asBoolean());
            assertEquals(2, fkInboundJson.path("rows").size());

            HttpResponse<String> fkOutboundResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-locations-sub",
                            "linkMode", "FOREIGN_KEY",
                            "displayMode", "SINGLE"),
                    "parentValues", Map.of("location_id", 1)));
            assertEquals(200, fkOutboundResp.statusCode(), fkOutboundResp.body());
            JsonNode fkOutboundJson = JsonSupport.MAPPER.readTree(fkOutboundResp.body());
            assertEquals("PARENT_REFERENCES_CHILD", fkOutboundJson.path("direction").asText());
            assertEquals(1, fkOutboundJson.path("rows").size());
            assertEquals(1, fkOutboundJson.path("rows").get(0).path("id").asInt());

            HttpResponse<String> waitingMapResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-stockview-sub",
                            "linkMode", "FIELD_MAPPING",
                            "fieldMappings", Map.of("threshold", "param.min_stock"),
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of()));
            assertEquals(200, waitingMapResp.statusCode(), waitingMapResp.body());
            assertTrue(JsonSupport.MAPPER.readTree(waitingMapResp.body()).path("waitingForParent").asBoolean());

            HttpResponse<String> viewParamMapResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-stockview-sub",
                            "linkMode", "FIELD_MAPPING",
                            "fieldMappings", Map.of("threshold", "param.min_stock"),
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of("threshold", 100)));
            assertEquals(200, viewParamMapResp.statusCode(), viewParamMapResp.body());
            JsonNode viewParamJson = JsonSupport.MAPPER.readTree(viewParamMapResp.body());
            assertEquals("100", viewParamJson.path("resolvedViewParams").path("min_stock").asText());
            assertFalse(viewParamJson.path("rows").isEmpty());
            for (JsonNode r : viewParamJson.path("rows")) {
                assertTrue(r.path("stock").asInt() >= 100);
            }

            HttpResponse<String> predResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-orderitems-sub",
                            "linkMode", "PREDICATE",
                            "predicate", "order_id == $parent.id && quantity >= $parent.min_qty",
                            "displayMode", "TABULAR"),
                    "parentValues", Map.of("id", 1, "min_qty", 25)));
            assertEquals(200, predResp.statusCode(), predResp.body());
            JsonNode predJson = JsonSupport.MAPPER.readTree(predResp.body());
            assertEquals("PREDICATE", predJson.path("linkMode").asText());
            assertEquals(1, predJson.path("rows").size());
            assertEquals(50, predJson.path("rows").get(0).path("quantity").asInt());

            HttpResponse<String> badPredResp = postJson(http, baseUrl + "/datasheets/default/api/v1/forms/subforms/query", Map.of(
                    "parentDatasourceId", "inventory",
                    "parentTableName", "Orders",
                    "subform", Map.of(
                            "formId", "md-orderitems-sub",
                            "linkMode", "PREDICATE",
                            "predicate", "order_id == "),
                    "parentValues", Map.of("id", 1)));
            assertEquals(400, badPredResp.statusCode());

            // 3. Create a saved parent form with PREDICATE (using live parent min_qty) and FIELD_MAPPING (location_id -> id)
            assertEquals(201, postJson(http, baseUrl + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "orders-filter-live",
                    "title", "Orders Filter Live",
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "columns", List.of(Map.of("unit", "FR", "width", 1), Map.of("unit", "FR", "width", 1)),
                    "rows", List.of(Map.of("unit", "AUTO"), Map.of("unit", "AUTO"), Map.of("unit", "AUTO")),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "id", "label", "Order ID")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "min_qty", "label", "Min Qty", "defaultValue", 1)),
                            Map.of("row", 1, "column", 0, "colSpan", 2, "contentKind", "SUBFORM",
                                    "subform", Map.of(
                                            "formId", "md-orderitems-sub",
                                            "title", "Filtered Order Items",
                                            "linkMode", "PREDICATE",
                                            "predicate", "order_id == $parent.id && quantity >= $parent.min_qty",
                                            "displayMode", "TABULAR")),
                            Map.of("row", 2, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "location_id", "label", "Location ID")),
                            Map.of("row", 2, "column", 1, "contentKind", "SUBFORM",
                                    "subform", Map.of(
                                            "formId", "md-locations-sub",
                                            "title", "Mapped Location",
                                            "linkMode", "FIELD_MAPPING",
                                            "fieldMappings", Map.of("location_id", "id"),
                                            "displayMode", "SINGLE"))
                    ))).statusCode());

            // 4. Playwright UI verification: Cell Inspector FK/Mapping/Predicate + Test Restriction + Live Refresh
            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(err -> pageErrors.add("pageerror: " + err));
            page.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    pageErrors.add("console.error: " + msg.text());
                }
            });

            page.navigate(baseUrl + "/");
            page.locator("#sql-nav .nav-item[data-nav-key=\"sql:inventory:Orders\"]").click();
            page.locator("#create-form-from-grid-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();

            // Palette drawer exposes both inbound OrderItems and outbound Locations FK chips
            page.locator("#form-editor-palette-btn").click();
            assertThat(page.locator("#form-editor-palette button[data-related-table=\"OrderItems\"]")).isVisible();
            assertThat(page.locator("#form-editor-palette button[data-referenced-table=\"Locations\"]")).isVisible();

            // Embed OrderItems (FK mode), open inspector via edge tab, switch to FIELD_MAPPING, then PREDICATE + Test
            page.locator("#form-editor-palette button[data-related-table=\"OrderItems\"]").click();
            page.locator("#form-editor-inspector-edge-tab").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();
            assertThat(page.locator("#cell-insp-subform-link-mode")).hasValue("FOREIGN_KEY");
            assertThat(page.locator("#cell-insp-subform-fk-summary")).containsText("OrderItems");

            page.locator("#cell-insp-subform-link-mode").selectOption("FIELD_MAPPING");
            assertThat(page.locator("#cell-insp-subform-mapping-rows .cell-insp-sf-map-parent")).hasValue("id");
            assertThat(page.locator("#cell-insp-subform-mapping-rows .cell-insp-sf-map-child")).hasValue("order_id");

            page.locator("#cell-insp-subform-link-mode").selectOption("PREDICATE");
            page.locator("#cell-insp-subform-predicate").fill("order_id == $parent.id && quantity >= 25");
            // Round-trip through Subform Predicate Builder (verifies $parent.* Field RHS parsing)
            page.locator("#cell-insp-sf-pred-toggle [data-fb-mode-btn=\"builder\"]").click();
            assertThat(page.locator("#cell-insp-sf-pred-builder")).isVisible();
            assertThat(page.locator("#cell-insp-sf-pred-builder .rpt-fb-rule")).hasCount(2);
            assertThat(page.locator("#cell-insp-sf-pred-builder [data-fb-rhs-field]").first()).hasValue("$parent.id");
            page.locator("#cell-insp-sf-pred-builder [data-fb-value]").first().fill("20");
            assertThat(page.locator("#cell-insp-sf-pred-builder [data-fb-preview]"))
                    .containsText("order_id = $parent.id AND quantity >= 20");
            page.locator("#cell-insp-sf-pred-builder [data-fb-value]").first().fill("25");
            page.locator("#cell-insp-sf-pred-toggle [data-fb-mode-btn=\"expression\"]").click();
            assertThat(page.locator("#cell-insp-subform-predicate")).containsText("order_id = $parent.id AND quantity >= 25");
            page.locator("#cell-insp-subform-test-btn").click();
            assertThat(page.locator("#cell-insp-subform-test-result")).containsText("Matched 1 row(s)");

            page.locator("#cell-insp-apply-btn").click();
            assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();
            page.locator("#form-editor-submit-btn").click();
            assertThat(page.locator("#form-editor-panel")).not().isVisible();
            assertThat(page.locator("#form-runtime-view .form-subform-link-badge")).containsText("Where:");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(1);

            // Switch to orders-filter-live -> test live parent-field refresh for both PREDICATE and FIELD_MAPPING subforms
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:orders-filter-live\"]").click();
            assertThat(page.locator("#form-runtime-view")).isVisible();
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);

            Locator minQtyInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input");
            minQtyInput.fill("25");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(1);

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void seededDemoFormsCoverAllTypesAndMasterDetailModes(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("demo-forms-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            JsonNode formsList = getJson(http, baseUrl + "/datasheets/default/api/v1/forms").path("forms");
            assertEquals(13, formsList.size());
            JsonNode info = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            assertEquals(6, info.path("derivedDatasources").size());

            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(err -> pageErrors.add("pageerror: " + err));
            page.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    pageErrors.add("console.error: " + msg.text());
                }
            });

            page.navigate(baseUrl + "/");

            // 1. Verify sidebar badges across seeded demo forms
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-entry-master-detail\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-predicate-review\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:cost-center-budgets\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]")).containsText("CB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:location-detail-subform\"]")).containsText("RO");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:quick-quote-calculator\"]")).containsText("UNBOUND");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-update-console\"]")).containsText("SUB");
            assertThat(page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-update-console\"]")).containsText("UNBOUND");

            // 2. Master-Detail Order Entry: Outbound FK Location card + Inbound FK OrderItems + Cross-DB Finance Invoices
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-entry-master-detail\"]").click();
            assertThat(page.locator("#form-runtime-view")).isVisible();
            Locator locSubCell = page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"0\"]");
            Locator itemsSubCell = page.locator("#form-runtime-view .form-grid-cell[data-row=\"3\"][data-col=\"0\"]");
            Locator invSubCell = page.locator("#form-runtime-view .form-grid-cell[data-row=\"4\"][data-col=\"0\"]");
            assertThat(locSubCell.locator("input[aria-label=\"Warehouse Name\"]")).hasValue("London Hub");
            assertThat(itemsSubCell.locator(".form-subform-table tbody tr")).hasCount(2);
            assertThat(invSubCell.locator(".form-subform-table tbody tr")).hasCount(1);
            assertThat(invSubCell.locator(".form-subform-table tbody tr input[data-subform-field=\"invoice_number\"]"))
                    .hasValue("INV-2026-801");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"5\"][data-col=\"0\"] .form-widget-computed")).hasText("2");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"5\"][data-col=\"1\"] .form-widget-computed")).hasText("70");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"5\"][data-col=\"2\"] .form-widget-computed")).hasText("$4,650.00");

            // Next Order -> updates all 3 subforms and aggregates
            page.locator("#form-runtime-view button:has-text(\"Next ▶\")").click();
            assertThat(locSubCell.locator("input[aria-label=\"Warehouse Name\"]")).hasValue("Newark Depot");
            assertThat(itemsSubCell.locator(".form-subform-table tbody tr")).hasCount(1);
            assertThat(invSubCell.locator(".form-subform-table tbody tr input[data-subform-field=\"invoice_number\"]"))
                    .hasValue("INV-2026-802");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"5\"][data-col=\"1\"] .form-widget-computed")).hasText("12");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"5\"][data-col=\"2\"] .form-widget-computed")).hasText("$1,380.00");

            // 3. Predicate Master-Detail form: live-filters embedded subform via $parent.min_qty
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:order-predicate-review\"]").click();
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("70");
            page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"2\"] input").fill("25");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(1);
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("50");

            // 4. Finance domain Cost Center Budgets Master-Detail form
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:cost-center-budgets\"]").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input")).hasValue("CC-OPS");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"3\"][data-col=\"0\"] .form-widget-computed")).hasText("$95,000.00");

            // 5. Polyglot Code-Behind form
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]").click();
            Locator cbPriceInput = page.locator("#form-runtime-view .form-grid-cell[data-row=\"1\"][data-col=\"0\"] input");
            assertThat(cbPriceInput).hasValue("45");
            page.locator("#form-runtime-view button:has-text(\"Apply 10% Discount\")").click();
            assertThat(page.locator("#form-runtime-status")).containsText("Applied 10% discount");
            assertThat(cbPriceInput).hasValue("40.5");

            // 6. Parametric View form with default param & inline parameter bar (no blocking modal)
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-search-view-form\"]").click();
            assertThat(page.locator("#view-params-modal")).not().isVisible();
            assertThat(page.locator("#form-view-params-bar")).isVisible();
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 3");
            page.locator("#form-view-params-bar [data-param-name=\"min_stock\"]").fill("100");
            page.locator("#form-view-params-apply-btn").click();
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");

            // 7. Programmatic datasource form
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:work-notes-form\"]").click();
            assertThat(page.locator("#form-runtime-toolbar-wrap .form-hint")).hasText("Record 1 of 2");

            // 8. Unbound calculated quote estimator with lookup + endpoint action
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:quick-quote-calculator\"]").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"0\"] .form-widget-computed")).hasText("$450.00");
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"2\"][data-col=\"1\"] .form-widget-computed")).hasText("$405.00");
            page.locator("#form-runtime-view button:has-text(\"Fetch Server Quote\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("SKU-1001");

            // 9. Unbound operations console showcasing parameterized RUN_UPDATE preview, confirmation, and subform refresh
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:stock-update-console\"]").click();
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-widget-computed")).hasText("2");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(2);
            page.locator("#form-runtime-view button:has-text(\"Preview Inventory Sync\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
            assertThat(page.locator("#form-action-result")).containsText("min_stock = 100");
            assertThat(page.locator("#form-action-result")).containsText("2");
            page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"0\"] input").fill("200");
            page.locator("#form-runtime-view button:has-text(\"Preview Inventory Sync\")").click();
            assertThat(page.locator("#form-action-result")).containsText("min_stock = 200");
            page.onceDialog(dialog -> {
                assertTrue(dialog.message().contains("Insert current low-stock alerts into Operational Work Notes?"),
                        "Unexpected confirm dialog: " + dialog.message());
                dialog.accept();
            });
            page.locator("#form-runtime-view button:has-text(\"Log Low-Stock Work Notes\")").click();
            assertThat(page.locator("#form-action-result")).isVisible();
            assertThat(page.locator("#form-action-result")).containsText("OK");
            assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr")).hasCount(6);
            assertThat(page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] .form-widget-computed")).hasText("6");

            assertTrue(pageErrors.isEmpty(), "Unexpected browser errors: " + pageErrors);
        }
    }

    @Test
    void cellInspectorSlideOverDrawerLayoutAndNonCutoff(@TempDir Path tempDir) throws Exception {
        CellConfig config = new CellConfig("drawer-layout-cell", "127.0.0.1", 0, tempDir, true, null);
        try (CellEngineServer server = new CellEngineServer(config);
             BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 860))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            Page page = context.newPage();
            List<String> pageErrors = new ArrayList<>();
            page.onPageError(err -> pageErrors.add("pageerror: " + err));
            page.onConsoleMessage(msg -> {
                if ("error".equals(msg.type())) {
                    pageErrors.add("console.error: " + msg.text());
                }
            });

            page.navigate(baseUrl + "/");
            page.locator("#forms-nav .nav-item[data-nav-key=\"forms:inventory-manager-cb\"]").click();
            assertThat(page.locator("#form-runtime-view")).isVisible();
            page.locator("header.toolbar #edit-form-btn").click();
            assertThat(page.locator("#form-editor-panel")).isVisible();

            // Drawers start closed; edge tabs visible; canvas fills the content area with runtime-like previews
            Locator drawer = page.locator("#form-editor-inspector-drawer");
            Locator settingsDrawer = page.locator("#form-editor-settings-drawer");
            Locator paletteDrawer = page.locator("#form-editor-palette-drawer");
            Locator edgeTab = page.locator("#form-editor-inspector-edge-tab");
            assertThat(drawer).not().isVisible();
            assertThat(settingsDrawer).not().isVisible();
            assertThat(paletteDrawer).not().isVisible();
            assertThat(edgeTab).isVisible();
            Locator settingsEdgeTab = page.locator("#form-editor-settings-edge-tab");
            Locator paletteEdgeTab = page.locator("#form-editor-palette-edge-tab");
            Locator sidebarToggleBtn = page.locator("#sidebar-toggle-btn");
            assertThat(settingsEdgeTab).isVisible();
            assertThat(paletteEdgeTab).isVisible();
            assertThat(sidebarToggleBtn).isVisible();

            // Sidebar toggle must not overlap left edge tabs when expanded or collapsed
            for (boolean collapsed : new boolean[]{false, true}) {
                if (collapsed) {
                    sidebarToggleBtn.click();
                    assertThat(page.locator("#app-shell")).hasClass(java.util.regex.Pattern.compile(".*sidebar-collapsed.*"));
                }
                BoundingBox toggleBox = sidebarToggleBtn.boundingBox();
                BoundingBox settingsTabBox = settingsEdgeTab.boundingBox();
                BoundingBox paletteTabBox = paletteEdgeTab.boundingBox();
                assertNotNull(toggleBox);
                assertNotNull(settingsTabBox);
                assertNotNull(paletteTabBox);
                assertFalse(
                        toggleBox.x < settingsTabBox.x + settingsTabBox.width
                                && toggleBox.x + toggleBox.width > settingsTabBox.x
                                && toggleBox.y < settingsTabBox.y + settingsTabBox.height
                                && toggleBox.y + toggleBox.height > settingsTabBox.y,
                        "Sidebar toggle overlaps form settings edge tab (collapsed=" + collapsed + ")");
                assertFalse(
                        toggleBox.x < paletteTabBox.x + paletteTabBox.width
                                && toggleBox.x + toggleBox.width > paletteTabBox.x
                                && toggleBox.y < paletteTabBox.y + paletteTabBox.height
                                && toggleBox.y + toggleBox.height > paletteTabBox.y,
                        "Sidebar toggle overlaps form palette edge tab (collapsed=" + collapsed + ")");
            }
            settingsEdgeTab.click();
            assertThat(settingsDrawer).isVisible();
            page.locator("#form-editor-settings-close-btn").click();
            assertThat(settingsDrawer).not().isVisible();
            sidebarToggleBtn.click();
            assertThat(page.locator("#app-shell")).not().hasClass(java.util.regex.Pattern.compile(".*sidebar-collapsed.*"));

            BoundingBox visualPaneBox = page.locator("#form-editor-visual-pane").boundingBox();
            BoundingBox canvasPaneBox = page.locator(".form-editor-canvas-pane").boundingBox();
            assertNotNull(visualPaneBox);
            assertNotNull(canvasPaneBox);
            assertTrue(canvasPaneBox.width > visualPaneBox.width * 0.95,
                    "Expected full-bleed canvas pane (>95% of visual pane), got " + canvasPaneBox.width + " / " + visualPaneBox.width);
            assertTrue(canvasPaneBox.height > visualPaneBox.height * 0.80,
                    "Expected tall full-bleed canvas pane (>80% of visual pane), got " + canvasPaneBox.height + " / " + visualPaneBox.height);
            assertTrue(page.locator("#form-editor-grid-canvas .form-design-cell-preview").count() > 0,
                    "Expected runtime-like preview inside designer cells");

            // Open Settings drawer -> Description spans full width below Form ID & Title with zero overflow
            page.locator("#form-editor-settings-btn").click();
            assertThat(settingsDrawer).isVisible();
            BoundingBox idBox = page.locator("#form-editor-id").boundingBox();
            BoundingBox titleBox = page.locator("#form-editor-title-input").boundingBox();
            BoundingBox descBox = page.locator("#form-editor-desc").boundingBox();
            assertNotNull(idBox);
            assertNotNull(titleBox);
            assertNotNull(descBox);
            assertTrue(descBox.y > idBox.y && descBox.y > titleBox.y,
                    "Expected Description below Form ID and Title, got id.y=" + idBox.y + ", title.y=" + titleBox.y + ", desc.y=" + descBox.y);
            page.locator("#form-editor-settings-close-btn").click();
            assertThat(settingsDrawer).not().isVisible();

            // Single-click updates selection & edge tab cell badge without opening drawer
            Locator targetWidgetCell = page.locator("#form-editor-grid-canvas .form-design-cell.is-widget").nth(1);
            String rowAttr = targetWidgetCell.getAttribute("data-row");
            String colAttr = targetWidgetCell.getAttribute("data-col");
            assertNotNull(rowAttr);
            assertNotNull(colAttr);
            targetWidgetCell.click();
            String expectedRef = page.locator("#form-editor-sel-badge").innerText().split(":")[0].trim();
            assertThat(page.locator("#form-editor-inspector-edge-cell")).hasText(expectedRef);
            assertThat(drawer).not().isVisible();

            // Double-click widget cell slides drawer in from the right
            targetWidgetCell.dblclick();
            assertThat(drawer).isVisible();
            assertThat(drawer).hasClass(java.util.regex.Pattern.compile(".*\\bis-open\\b.*"));
            assertThat(edgeTab).not().isVisible();

            page.waitForFunction("() => {"
                    + "const d = document.getElementById('form-editor-inspector-drawer');"
                    + "const w = document.querySelector('.form-editor-body-wrap');"
                    + "if (!d || !w || !d.classList.contains('is-open')) return false;"
                    + "return Math.abs(d.getBoundingClientRect().right - w.getBoundingClientRect().right) < 2;"
                    + "}");

            BoundingBox wrapBox = page.locator(".form-editor-body-wrap").boundingBox();
            BoundingBox drawerBox = drawer.boundingBox();
            assertNotNull(wrapBox);
            assertNotNull(drawerBox);
            assertTrue(Math.abs((drawerBox.x + drawerBox.width) - (wrapBox.x + wrapBox.width)) < 2.0,
                    "Expected drawer flush with right edge of body wrap");
            assertTrue(drawerBox.width >= 540.0, "Expected generous drawer width >= 540px, got " + drawerBox.width);

            // Expand Validation Constraints and Conditional Rules -> verify no clipping or horizontal overflow
            page.locator("#cell-insp-validation-details > summary").click();
            page.locator("#cell-insp-conditional-details > summary").click();

            List<String> valControlIds = List.of(
                    "cell-insp-val-minlen", "cell-insp-val-maxlen", "cell-insp-val-customtype",
                    "cell-insp-val-min", "cell-insp-val-max", "cell-insp-val-step",
                    "cell-insp-val-pattern", "cell-insp-val-msg"
            );
            for (String id : valControlIds) {
                BoundingBox box = page.locator("#" + id).boundingBox();
                assertNotNull(box, "Missing bounding box for #" + id);
                assertTrue(box.x >= drawerBox.x && (box.x + box.width) <= (drawerBox.x + drawerBox.width + 0.5),
                        "Control #" + id + " clips outside drawer: " + box.x + ".." + (box.x + box.width)
                                + " vs drawer " + drawerBox.x + ".." + (drawerBox.x + drawerBox.width));
                if (!id.equals("cell-insp-val-pattern") && !id.equals("cell-insp-val-msg")) {
                    assertTrue(box.width >= 140.0, "Expected 3-col validation control #" + id + " width >= 140px, got " + box.width);
                }
            }

            List<String> condControlIds = List.of("cell-insp-cond-visible", "cell-insp-cond-ro", "cell-insp-cond-req");
            for (String id : condControlIds) {
                BoundingBox box = page.locator("#" + id).boundingBox();
                assertNotNull(box, "Missing bounding box for #" + id);
                assertTrue(box.x >= drawerBox.x && (box.x + box.width) <= (drawerBox.x + drawerBox.width + 0.5),
                        "Control #" + id + " clips outside drawer");
                assertTrue(box.width >= 400.0, "Expected full-width conditional rule #" + id + " width >= 400px, got " + box.width);
            }

            Object hasOverflow = page.evaluate("() => {"
                    + "const body = document.querySelector('#form-editor-inspector-drawer .form-insp-drawer-body');"
                    + "const val = document.getElementById('cell-insp-validation-details');"
                    + "const cond = document.getElementById('cell-insp-conditional-details');"
                    + "return (body.scrollWidth > body.clientWidth)"
                    + " || (val.scrollWidth > val.clientWidth)"
                    + " || (cond.scrollWidth > cond.clientWidth);"
                    + "}");
            assertEquals(Boolean.FALSE, hasOverflow, "Expected zero horizontal overflow in drawer body and property sections");

            // Fill validation + conditional rule via Builder mode (zero horizontal overflow even with Builder open)
            page.locator("#cell-insp-val-min").fill("1");
            page.locator("#cell-insp-cond-visible-toggle [data-fb-mode-btn=\"builder\"]").click();
            assertThat(page.locator("#cell-insp-cond-visible-builder")).isVisible();
            page.locator("#cell-insp-cond-visible-builder [data-fb-field]").first().selectOption("stock");
            page.locator("#cell-insp-cond-visible-builder [data-fb-op]").first().selectOption("gt");
            page.locator("#cell-insp-cond-visible-builder [data-fb-value]").first().fill("0");
            assertThat(page.locator("#cell-insp-cond-visible-builder [data-fb-preview]")).containsText("stock > 0");
            Object hasBuilderOverflow = page.evaluate("() => {"
                    + "const body = document.querySelector('#form-editor-inspector-drawer .form-insp-drawer-body');"
                    + "const cond = document.getElementById('cell-insp-conditional-details');"
                    + "return (body.scrollWidth > body.clientWidth) || (cond.scrollWidth > cond.clientWidth);"
                    + "}");
            assertEquals(Boolean.FALSE, hasBuilderOverflow, "Expected zero horizontal overflow with Conditional Rule Builder open");
            page.locator("#cell-insp-cond-visible-toggle [data-fb-mode-btn=\"expression\"]").click();
            assertThat(page.locator("#cell-insp-cond-visible")).hasValue("stock > 0");
            page.locator("#cell-insp-apply-btn").click();
            assertThat(drawer).not().isVisible();
            assertThat(edgeTab).isVisible();
            assertThat(page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"" + rowAttr + "\"][data-col=\"" + colAttr + "\"]"))
                    .containsText("⚡");

            // Escape with focus inside input closes drawer while keeping form editor open
            page.locator("#form-editor-properties-btn").click();
            assertThat(drawer).isVisible();
            page.locator("#cell-insp-widget-label").focus();
            page.keyboard().press("Escape");
            assertThat(drawer).not().isVisible();
            assertThat(page.locator("#form-editor-panel")).isVisible();

            // Header close button (✕) closes drawer
            page.locator("#form-editor-properties-btn").click();
            assertThat(drawer).isVisible();
            page.locator("#cell-insp-close-btn").click();
            assertThat(drawer).not().isVisible();

            // Clicking exposed left side of backdrop closes drawer
            page.locator("#form-editor-properties-btn").click();
            assertThat(drawer).isVisible();
            page.locator("#form-editor-inspector-backdrop").click(new Locator.ClickOptions().setPosition(16, 100));
            assertThat(drawer).not().isVisible();

            // Switching to Live Preview closes drawer and hides edge tab
            page.locator("#form-editor-properties-btn").click();
            assertThat(drawer).isVisible();
            page.locator("#form-editor-mode-preview-btn").click();
            assertThat(drawer).not().isVisible();
            assertThat(edgeTab).not().isVisible();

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
