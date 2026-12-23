package org.reldb.datasheet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

class FormRunUpdateIntegrationAndPlaywrightTest {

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

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> post(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body == null ? Map.of() : body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> put(HttpClient http, String url, Object body) throws Exception {
        String json = JsonSupport.MAPPER.writeValueAsString(body == null ? Map.of() : body);
        return http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> delete(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static JsonNode json(HttpResponse<String> res) throws Exception {
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static void setupThresholdFixture(CellEngineServer server, HttpClient http, String base) throws Exception {
        server.getDataService().executeUpdate("inventory",
                "CREATE TABLE IF NOT EXISTS RunUpdateLog ("
                        + "sku VARCHAR(64) PRIMARY KEY, "
                        + "note VARCHAR(255), "
                        + "stock INT)");

        HttpResponse<String> viewRes = post(http, base + "/datasheets/default/api/v1/views", Map.of(
                "id", "alerts-for-threshold",
                "kind", "SQL_QUERY",
                "sourceDatasourceId", "inventory",
                "sql", "SELECT sku, :note_tag AS note, stock FROM Inventory WHERE stock <= :max_stock ORDER BY sku",
                "materialized", false,
                "readOnly", true,
                "parameters", List.of(
                        Map.of("name", "max_stock", "type", "INTEGER", "required", true),
                        Map.of("name", "note_tag", "type", "STRING", "required", true))));
        assertEquals(201, viewRes.statusCode(), viewRes.body());

        HttpResponse<String> updRes = post(http, base + "/datasheets/default/api/v1/updates", Map.of(
                "id", "merge-threshold-alerts",
                "operation", "MERGE",
                "sourceDatasourceId", "views",
                "sourceTableName", "alerts-for-threshold",
                "targetDatasourceId", "inventory",
                "targetTableName", "RunUpdateLog"));
        assertEquals(201, updRes.statusCode(), updRes.body());

        HttpResponse<String> logSubformRes = post(http, base + "/datasheets/default/api/v1/forms", Map.of(
                "id", "run-update-log-subform",
                "title", "Logged Alerts",
                "datasourceId", "inventory",
                "tableName", "RunUpdateLog",
                "readOnly", true,
                "columns", List.of(
                        Map.of("width", 1, "unit", "FR", "resizable", true),
                        Map.of("width", 1, "unit", "FR", "resizable", true),
                        Map.of("width", 1, "unit", "FR", "resizable", true)),
                "rows", List.of(Map.of("unit", "AUTO", "resizable", true)),
                "cells", List.of(
                        Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                "widget", Map.of("type", "TEXT_INPUT", "fieldName", "sku", "label", "SKU")),
                        Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                "widget", Map.of("type", "TEXT_INPUT", "fieldName", "note", "label", "Note")),
                        Map.of("row", 0, "column", 2, "contentKind", "WIDGET",
                                "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "stock", "label", "Stock")))));
        assertEquals(201, logSubformRes.statusCode(), logSubformRes.body());
    }

    @Test
    void workspaceDesignerRuntimeConfirmationPromptAndRenamePropagation(@TempDir Path tempDir) throws Exception {
        CellConfig cfg = new CellConfig("upd-btn-ws", "127.0.0.1", 0, tempDir.resolve("cell"), true, null);
        try (CellEngineServer server = new CellEngineServer(cfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = server.getSelfUrl();
            setupThresholdFixture(server, http, base);

            // Create form with threshold/note inputs, empty button slot (1,0), and embedded RunUpdateLog subform
            HttpResponse<String> formRes = post(http, base + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "upd-btn-form",
                    "title", "Alert Sync Console",
                    "readOnly", false,
                    "columns", List.of(
                            Map.of("width", 1, "unit", "FR", "resizable", true),
                            Map.of("width", 1, "unit", "FR", "resizable", true)),
                    "rows", List.of(
                            Map.of("unit", "AUTO", "resizable", true),
                            Map.of("unit", "AUTO", "resizable", true),
                            Map.of("unit", "AUTO", "resizable", true)),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "base_threshold",
                                            "label", "Base Threshold", "defaultValue", "20")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "note_tag",
                                            "label", "Note Tag", "defaultValue", "ALPHA")),
                            Map.of("row", 2, "column", 0, "colSpan", 2, "contentKind", "SUBFORM",
                                    "subform", Map.of("formId", "run-update-log-subform",
                                            "displayMode", "TABULAR", "linkMode", "NONE", "readOnly", true)))));
            assertEquals(201, formRes.statusCode(), formRes.body());

            List<String> pageErrors = new ArrayList<>();
            try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 960));
                 Page page = context.newPage()) {
                page.onPageError(pageErrors::add);
                page.navigate(base + "/");

                // Navigate to form via location bar
                page.locator("#ds-location-input").fill("ds://upd-btn-ws/datasheets/default/forms/upd-btn-form");
                page.locator("#ds-location-input").press("Enter");
                assertThat(page.locator("#form-runtime-view")).isVisible();

                // Open visual Form Designer
                page.locator("#edit-form-btn").click();
                assertThat(page.locator("#form-editor-panel")).isVisible();

                // Place BUTTON at (1,0) via Toolbox drawer, configure RUN_UPDATE in Inspector
                page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"1\"][data-col=\"0\"]").click();
                page.locator("#form-editor-palette-btn").click();
                page.locator("#form-editor-palette button[data-palette-widget=\"BUTTON\"]").click();
                page.locator("#form-editor-palette-close-btn").click();
                page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"1\"][data-col=\"0\"]").dblclick();
                assertThat(page.locator("#form-editor-inspector-drawer")).isVisible();

                page.locator("#cell-insp-widget-label").fill("Preview Alerts");
                page.locator("#cell-insp-btn-action").selectOption("RUN_UPDATE");
                assertThat(page.locator("#cell-insp-btn-run-update-panel")).isVisible();
                page.locator("#cell-insp-btn-update-id").selectOption("merge-threshold-alerts");

                // Auto-fill should have created rows for max_stock and note_tag
                assertThat(page.locator("#cell-insp-btn-update-params .form-subform-mapping-row")).hasCount(2);
                page.locator("#cell-insp-btn-update-params .form-subform-mapping-row").nth(0)
                        .locator(".cell-insp-upd-param-val").fill("=base_threshold + 10");
                page.locator("#cell-insp-btn-update-params .form-subform-mapping-row").nth(0)
                        .locator(".cell-insp-upd-param-val").press("Tab");
                assertThat(page.locator("#cell-insp-btn-update-params .form-subform-mapping-row").nth(1)
                        .locator(".cell-insp-upd-param-val")).hasValue("{{note_tag}}");
                page.locator("#cell-insp-btn-update-dryrun").check();
                page.locator("#cell-insp-apply-btn").click();
                assertThat(page.locator("#form-editor-inspector-drawer")).not().isVisible();

                // Canvas badge reflects RUN_UPDATE target and preview mode
                assertThat(page.locator("#form-editor-grid-canvas .form-design-cell[data-row=\"1\"][data-col=\"0\"]"))
                        .containsText("↻ merge-threshold-alerts (preview)");

                // Preview tab verifies expression resolution without executing mutation
                page.locator("#form-editor-mode-preview-btn").click();
                page.locator("#form-editor-preview-host button:has-text(\"Preview Alerts\")").click();
                assertThat(page.locator("#form-editor-preview-host .inline-status.ok"))
                        .containsText("Preview RUN_UPDATE 'merge-threshold-alerts' (dry-run preview)");
                assertThat(page.locator("#form-editor-preview-host .inline-status.ok"))
                        .containsText("\"max_stock\":30");
                assertThat(page.locator("#form-editor-preview-host .inline-status.ok"))
                        .containsText("\"note_tag\":\"ALPHA\"");
                page.locator("#form-editor-mode-visual-btn").click();

                // Save form
                page.locator("#form-editor-submit-btn").click();
                assertThat(page.locator("#form-editor-panel")).not().isVisible();
                assertEquals(0, server.getDataService().executeQuery("inventory", "SELECT COUNT(*) AS cnt FROM RunUpdateLog")
                        .getValue(0, "cnt").asInt());

                // Runtime: click Preview Alerts -> Dry-run result drawer appears, DB stays untouched
                page.locator("#form-runtime-view button:has-text(\"Preview Alerts\")").click();
                assertThat(page.locator("#form-action-result")).isVisible();
                assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
                assertThat(page.locator("#form-action-result .update-metrics-grid")).isVisible();
                assertThat(page.locator("#form-action-result-summary .update-result-grid")).isVisible();
                List<String> formPreviewHeaders = page.locator("#form-action-result-summary .update-result-grid thead th")
                        .allInnerTexts().stream().map(String::trim).toList();
                assertTrue(formPreviewHeaders.contains("note"), "headers=" + formPreviewHeaders);
                assertTrue(formPreviewHeaders.contains("stock"), "headers=" + formPreviewHeaders);
                assertFalse(formPreviewHeaders.contains("Values"), "Unexpected JSON Values column in " + formPreviewHeaders);
                assertEquals(0, server.getDataService().executeQuery("inventory", "SELECT COUNT(*) AS cnt FROM RunUpdateLog")
                        .getValue(0, "cnt").asInt());

                // Toggle JSON and back to Summary
                page.locator("#form-action-result-json-btn").click();
                assertThat(page.locator("#form-action-result-pre")).isVisible();
                assertThat(page.locator("#form-action-result-pre")).containsText("\"dryRun\": true");
                page.locator("#form-action-result-summary-btn").click();
                assertThat(page.locator("#form-action-result-summary")).isVisible();

                // Click Run Update Now -> executes update, drawer stays visible past stream debounce, subform refreshes
                page.locator("#form-action-result-run-update-now").click();
                assertThat(page.locator("#form-runtime-status")).containsText("executed:");
                assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr input[data-subform-field=\"note\"]").first())
                        .hasValue("ALPHA");
                page.waitForTimeout(500);
                assertThat(page.locator("#form-action-result")).isVisible();
                assertThat(page.locator("#form-action-result")).containsText("OK");
                assertThat(page.locator("#form-runtime-status")).containsText("executed:");
                assertTrue(server.getDataService().executeQuery("inventory", "SELECT COUNT(*) AS cnt FROM RunUpdateLog")
                        .getValue(0, "cnt").asInt() > 0);

                // Interactive missing parameter prompt when required mapped field is cleared
                page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("");
                page.locator("#form-runtime-view button:has-text(\"Preview Alerts\")").click();
                assertThat(page.locator("#view-params-modal")).isVisible();
                page.locator("#view-params-fields [data-param-name=\"note_tag\"]").fill("PROMPTED");
                page.locator("#view-params-submit").click();
                assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
                assertThat(page.locator("#form-action-result")).containsText("PROMPTED");

                // Add a second confirmed execute button via REST and reload form
                JsonNode existingForm = json(get(http, base + "/datasheets/default/api/v1/forms/upd-btn-form"));
                var updatedCells = new ArrayList<Map<String, Object>>();
                for (JsonNode cell : existingForm.path("cells")) {
                    updatedCells.add(JsonSupport.MAPPER.convertValue(cell, new TypeReference<>() {}));
                }
                updatedCells.add(Map.of(
                        "row", 1, "column", 1, "contentKind", "WIDGET",
                        "widget", Map.of("type", "BUTTON", "label", "Apply Confirmed",
                                "properties", Map.of(
                                        "action", "RUN_UPDATE",
                                        "updateId", "merge-threshold-alerts",
                                        "paramMappings", Map.of("max_stock", "=base_threshold + 10", "note_tag", "{{note_tag}}"),
                                        "confirm", true,
                                        "confirmMessage", "Merge alerts tagged {{note_tag}}?"))));
                Map<String, Object> putBody = JsonSupport.MAPPER.convertValue(existingForm, new TypeReference<>() {});
                putBody.put("cells", updatedCells);
                assertEquals(200, put(http, base + "/datasheets/default/api/v1/forms/upd-btn-form", putBody).statusCode());

                page.reload();
                page.locator("#ds-location-input").fill("ds://upd-btn-ws/datasheets/default/forms/upd-btn-form");
                page.locator("#ds-location-input").press("Enter");
                assertThat(page.locator("#form-runtime-view button:has-text(\"Apply Confirmed\")")).isVisible();
                page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("BETA");

                // Dismiss confirmation -> no mutation
                List<String> dialogMessages = new ArrayList<>();
                page.onceDialog(d -> {
                    dialogMessages.add(d.message());
                    d.dismiss();
                });
                page.locator("#form-runtime-view button:has-text(\"Apply Confirmed\")").click();
                assertEquals(List.of("Merge alerts tagged BETA?"), dialogMessages);
                assertEquals(0, server.getDataService().executeQuery(
                                "inventory", "SELECT COUNT(*) AS cnt FROM RunUpdateLog WHERE note = 'BETA'")
                        .getValue(0, "cnt").asInt());

                // Accept confirmation -> executes, drawer persists, subform refreshes to BETA
                page.onceDialog(Dialog::accept);
                page.locator("#form-runtime-view button:has-text(\"Apply Confirmed\")").click();
                assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr input[data-subform-field=\"note\"]").first())
                        .hasValue("BETA");
                page.waitForTimeout(500);
                assertThat(page.locator("#form-action-result")).isVisible();
                assertTrue(server.getDataService().executeQuery(
                                "inventory", "SELECT COUNT(*) AS cnt FROM RunUpdateLog WHERE note = 'BETA'")
                        .getValue(0, "cnt").asInt() > 0);
            }
            assertTrue(pageErrors.isEmpty(), "Unexpected Playwright page errors: " + pageErrors);

            // Rename propagation updates RUN_UPDATE references in forms
            HttpResponse<String> renameRes = post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/rename",
                    Map.of("newId", "merge-threshold-alerts-v2"));
            assertEquals(200, renameRes.statusCode(), renameRes.body());
            JsonNode renameJson = json(renameRes);
            assertEquals(1, renameJson.path("updatedReferences").path("forms").asInt(), renameRes.body());

            JsonNode formAfterRename = json(get(http, base + "/datasheets/default/api/v1/forms/upd-btn-form"));
            int v2Refs = 0;
            for (JsonNode cell : formAfterRename.path("cells")) {
                JsonNode props = cell.path("widget").path("properties");
                if ("RUN_UPDATE".equals(props.path("action").asText())) {
                    assertEquals("merge-threshold-alerts-v2", props.path("updateId").asText());
                    v2Refs++;
                }
            }
            assertEquals(2, v2Refs);
        }
    }

    @Test
    void standaloneAppReadWriteAndReadOnlySupport(@TempDir Path tempDir) throws Exception {
        Path rwDir = tempDir.resolve("sa-rw");
        CellConfig rwSetupCfg = new CellConfig("sa-upd-rw", "127.0.0.1", 0, rwDir, true, null);
        try (CellEngineServer setup = new CellEngineServer(rwSetupCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            setup.start();
            String base = setup.getSelfUrl();
            setupThresholdFixture(setup, http, base);

            // Extra unreferenced Update that must be blocked in standalone mode
            HttpResponse<String> blockedUpd = post(http, base + "/datasheets/default/api/v1/updates", Map.of(
                    "id", "blocked-upd",
                    "operation", "INSERT",
                    "sourceDatasourceId", "views",
                    "sourceTableName", "alerts-for-threshold",
                    "targetDatasourceId", "inventory",
                    "targetTableName", "RunUpdateLog"));
            assertEquals(201, blockedUpd.statusCode(), blockedUpd.body());

            HttpResponse<String> appForm = post(http, base + "/datasheets/default/api/v1/forms", Map.of(
                    "id", "app-upd-form",
                    "title", "Standalone Alerts",
                    "readOnly", false,
                    "columns", List.of(
                            Map.of("width", 1, "unit", "FR", "resizable", true),
                            Map.of("width", 1, "unit", "FR", "resizable", true)),
                    "rows", List.of(
                            Map.of("unit", "AUTO", "resizable", true),
                            Map.of("unit", "AUTO", "resizable", true),
                            Map.of("unit", "AUTO", "resizable", true)),
                    "cells", List.of(
                            Map.of("row", 0, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "NUMBER_INPUT", "fieldName", "max_stock",
                                            "label", "Max Stock", "defaultValue", "30")),
                            Map.of("row", 0, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "TEXT_INPUT", "fieldName", "note_tag",
                                            "label", "Note Tag", "defaultValue", "SA-INIT")),
                            Map.of("row", 1, "column", 0, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "BUTTON", "label", "Run Alerts",
                                            "properties", Map.of(
                                                    "action", "RUN_UPDATE",
                                                    "updateId", "merge-threshold-alerts",
                                                    "paramMappings", Map.of("max_stock", "{{max_stock}}", "note_tag", "{{note_tag}}")))),
                            Map.of("row", 1, "column", 1, "contentKind", "WIDGET",
                                    "widget", Map.of("type", "BUTTON", "label", "Preview Alerts",
                                            "properties", Map.of(
                                                    "action", "RUN_UPDATE",
                                                    "updateId", "merge-threshold-alerts",
                                                    "dryRun", true,
                                                    "paramMappings", Map.of("max_stock", "{{max_stock}}", "note_tag", "{{note_tag}}")))),
                            Map.of("row", 2, "column", 0, "colSpan", 2, "contentKind", "SUBFORM",
                                    "subform", Map.of("formId", "run-update-log-subform",
                                            "displayMode", "TABULAR", "linkMode", "NONE", "readOnly", true)))));
            assertEquals(201, appForm.statusCode(), appForm.body());

            assertEquals(201, post(http, base + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "alerts-app",
                    "name", "Alerts App",
                    "homeFormId", "app-upd-form",
                    "formIds", List.of("app-upd-form"),
                    "readOnly", false)).statusCode());

            assertEquals(201, post(http, base + "/datasheets/default/api/v1/applications", Map.of(
                    "id", "ro-alerts-app",
                    "name", "RO Alerts App",
                    "homeFormId", "app-upd-form",
                    "formIds", List.of("app-upd-form"),
                    "readOnly", true)).statusCode());
        }

        // 1. Read-write standalone server
        CellConfig rwSaCfg = new CellConfig("sa-upd-rw", "127.0.0.1", 0, rwDir, true, null)
                .withStandaloneApp("alerts-app");
        try (CellEngineServer server = new CellEngineServer(rwSaCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = server.getSelfUrl();

            JsonNode runtime = json(get(http, base + "/datasheets/default/api/v1/applications/alerts-app/runtime"));
            assertEquals(1, runtime.path("allowedUpdateIds").size());
            assertEquals("merge-threshold-alerts", runtime.path("allowedUpdateIds").get(0).asText());
            assertEquals(1, runtime.path("updates").size());
            assertEquals("merge-threshold-alerts", runtime.path("updates").get(0).path("id").asText());

            assertEquals(200, get(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts").statusCode());
            assertEquals(200, post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/preview",
                    Map.of("paramValues", Map.of("max_stock", 30, "note_tag", "API-DRY"))).statusCode());
            assertEquals(200, post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/execute",
                    Map.of("paramValues", Map.of("max_stock", 30, "note_tag", "API-EXEC"))).statusCode());

            for (HttpResponse<String> blocked : List.of(
                    get(http, base + "/datasheets/default/api/v1/updates"),
                    post(http, base + "/datasheets/default/api/v1/updates", Map.of()),
                    delete(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts"),
                    get(http, base + "/datasheets/default/api/v1/updates/blocked-upd"),
                    post(http, base + "/datasheets/default/api/v1/updates/blocked-upd/preview", Map.of()),
                    post(http, base + "/datasheets/default/api/v1/updates/blocked-upd/execute", Map.of()))) {
                assertEquals(403, blocked.statusCode(), blocked.body());
                assertTrue(blocked.body().contains("STANDALONE_APP_MODE"), blocked.body());
            }

            List<String> pageErrors = new ArrayList<>();
            try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 900));
                 Page page = context.newPage()) {
                page.onPageError(pageErrors::add);
                page.navigate(base + "/");
                assertThat(page.locator("#form-runtime-view")).isVisible();
                page.locator("#form-runtime-view .form-grid-cell[data-row=\"0\"][data-col=\"1\"] input").fill("SA-LIVE");
                page.locator("#form-runtime-view button:has-text(\"Run Alerts\")").click();
                assertThat(page.locator("#form-runtime-view .form-subform-table tbody tr input[data-subform-field=\"note\"]").first())
                        .hasValue("SA-LIVE");
                page.waitForTimeout(500);
                assertThat(page.locator("#form-action-result")).isVisible();
                assertThat(page.locator("#form-action-result")).containsText("OK");
                assertThat(page.locator("#form-runtime-status")).containsText("executed:");
            }
            assertTrue(pageErrors.isEmpty(), "Unexpected standalone RW page errors: " + pageErrors);
        }

        // 2. Read-only standalone server
        CellConfig roSaCfg = new CellConfig("sa-upd-rw", "127.0.0.1", 0, rwDir, true, null)
                .withStandaloneApp("ro-alerts-app");
        try (CellEngineServer server = new CellEngineServer(roSaCfg);
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String base = server.getSelfUrl();

            assertEquals(200, post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/preview",
                    Map.of("paramValues", Map.of("max_stock", 30, "note_tag", "RO-DRY"))).statusCode());

            HttpResponse<String> blockedExec = post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/execute",
                    Map.of("paramValues", Map.of("max_stock", 30, "note_tag", "RO-EXEC")));
            assertEquals(403, blockedExec.statusCode(), blockedExec.body());
            assertTrue(blockedExec.body().contains("STANDALONE_APP_MODE"));

            HttpResponse<String> blockedInvoke = post(http, base + "/datasheets/default/api/v1/updates/merge-threshold-alerts/invoke",
                    Map.of("paramValues", Map.of("max_stock", 30, "note_tag", "RO-INV")));
            assertEquals(403, blockedInvoke.statusCode(), blockedInvoke.body());
            assertTrue(blockedInvoke.body().contains("STANDALONE_APP_MODE"));

            List<String> pageErrors = new ArrayList<>();
            try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 900));
                 Page page = context.newPage()) {
                page.onPageError(pageErrors::add);
                page.navigate(base + "/");
                assertThat(page.locator("#form-runtime-view")).isVisible();
                assertThat(page.locator("#form-runtime-view button:has-text(\"Run Alerts\")")).isDisabled();
                assertThat(page.locator("#form-runtime-view button:has-text(\"Preview Alerts\")")).isEnabled();

                page.locator("#form-runtime-view button:has-text(\"Preview Alerts\")").click();
                assertThat(page.locator("#form-action-result")).isVisible();
                assertThat(page.locator("#form-action-result")).containsText("DRY RUN");
                assertThat(page.locator("#form-action-result-run-update-now")).hasCount(0);
            }
            assertTrue(pageErrors.isEmpty(), "Unexpected standalone RO page errors: " + pageErrors);
        }
    }
}
