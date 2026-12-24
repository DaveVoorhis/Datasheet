package org.reldb.datasheet;

import com.fasterxml.jackson.databind.JsonNode;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.BoundingBox;
import com.microsoft.playwright.options.ColorScheme;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.geom.Point2D;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.reldb.datasheet.server.CellEngineServer;

class ReportsIntegrationAndPlaywrightTest {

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
    void restEndpointsMcpCrossSourceViewAndPersistence(@TempDir Path tempDir) throws Exception {
        Path cellDir = tempDir.resolve("cell");
        Path standaloneDir = tempDir.resolve("standalone");

        try (CellEngineServer server = new CellEngineServer(new CellConfig("rpt-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();
            String mcpUrl = baseUrl + "/mcp";

            // 1. Verify all 8 seeded reports in /datasheets/default/api/v1/info & /api/v1/reports
            JsonNode info = getJson(http, baseUrl + "/datasheets/default/api/v1/info");
            List<String> expectedSeededIds = List.of(
                    "inventory-executive-summary",
                    "finance-budget-analysis",
                    "stock-3d-analytics",
                    "warehouse-stock-heatmap",
                    "orders-fulfillment-trends",
                    "fx-currency-exposure",
                    "pricing-distribution-stats",
                    "system-governance-catalog",
                    "fulfillment-dispatch-sheet");
            assertEquals(expectedSeededIds.size(), info.path("reports").size());
            List<String> sysIds = new ArrayList<>();
            info.path("systemDatasources").forEach(n -> sysIds.add(n.path("id").asText()));
            assertTrue(sysIds.contains("reports"), "systemDatasources=" + sysIds);

            JsonNode listRes = getJson(http, baseUrl + "/datasheets/default/api/v1/reports");
            Set<String> seededIds = new HashSet<>();
            listRes.path("reports").forEach(r -> seededIds.add(r.path("id").asText()));
            Map<String, Integer> expectedChartCounts = new HashMap<>();
            for (String seededId : expectedSeededIds) {
                assertTrue(seededIds.contains(seededId), "Missing seeded report: " + seededId);
                HttpResponse<String> rPreview = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/" + seededId + "/preview", Map.of());
                assertEquals(200, rPreview.statusCode(), seededId + ": " + rPreview.body());
                JsonNode rJson = JsonSupport.MAPPER.readTree(rPreview.body());
                assertTrue(rJson.path("totalRowCount").asInt() > 0, "Expected rows for " + seededId);
                assertFalse(rJson.path("charts").isEmpty(), "Expected charts for " + seededId);
                expectedChartCounts.put(seededId, rJson.path("charts").size());
            }

            // Verify PDF (all charts drawn within page bounds) & DOCX (strict valid OOXML + all charts) for all 8 demo reports
            for (String reportId : expectedSeededIds) {
                int expectedCharts = expectedChartCounts.get(reportId);
                HttpResponse<byte[]> rPdf = getBytes(http, baseUrl + "/datasheets/default/api/v1/reports/" + reportId + "/render?format=pdf");
                assertEquals(200, rPdf.statusCode(), "PDF failed for " + reportId);
                try (PDDocument doc = Loader.loadPDF(rPdf.body())) {
                    assertTrue(doc.getNumberOfPages() >= 1);
                    assertEquals(expectedCharts, countDrawnImagesWithinPageBounds(doc, reportId),
                            "Missing or mispositioned charts in PDF for " + reportId);
                }

                HttpResponse<byte[]> rDocx = getBytes(http, baseUrl + "/datasheets/default/api/v1/reports/" + reportId + "/render?format=docx");
                assertEquals(200, rDocx.statusCode(), "DOCX failed for " + reportId);
                try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(rDocx.body()))) {
                    assertEquals(expectedCharts, docx.getAllPictures().size(),
                            "Expected all charts embedded in DOCX for " + reportId);
                }
                assertValidDocxStructure(rDocx.body(), reportId);
            }

            // Verify interactive HTML rendering across diverse View/Programmatic/System/Parametric/Trend reports
            for (String reportId : List.of(
                    "warehouse-stock-heatmap",
                    "orders-fulfillment-trends",
                    "fx-currency-exposure",
                    "pricing-distribution-stats",
                    "system-governance-catalog",
                    "fulfillment-dispatch-sheet")) {
                HttpResponse<String> rHtml = http.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/" + reportId + "/render?format=html")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, rHtml.statusCode(), "HTML failed for " + reportId);
                assertTrue(rHtml.body().contains("Plotly.newPlot"));
                if ("fulfillment-dispatch-sheet".equals(reportId)) {
                    assertTrue(rHtml.body().contains("AT_RISK"), "Expected code-behind AT_RISK flag in " + reportId);
                    assertTrue(rHtml.body().contains("ON_TRACK"), "Expected code-behind ON_TRACK flag in " + reportId);
                }
            }

            // Verify parameterized runtime override narrows 'pricing-distribution-stats' rows
            HttpResponse<String> paramPreview = postJson(
                    http,
                    baseUrl + "/datasheets/default/api/v1/reports/pricing-distribution-stats/preview?param.min_stock=100",
                    Map.of());
            assertEquals(200, paramPreview.statusCode(), paramPreview.body());
            JsonNode paramPreviewJson = JsonSupport.MAPPER.readTree(paramPreview.body());
            assertTrue(paramPreviewJson.path("totalRowCount").asInt() > 0);
            assertTrue(paramPreviewJson.path("totalRowCount").asInt() < 4);

            // 2. Verify local Plotly WebJar bundle served
            HttpResponse<String> plotlyRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/vendor/plotly.min.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, plotlyRes.statusCode());
            assertTrue(plotlyRes.body().length() > 100_000);

            // 3. Preview, render HTML/PDF/DOCX/DOC/JSON, and PNG chart endpoint
            HttpResponse<String> previewRes = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/preview", Map.of());
            assertEquals(200, previewRes.statusCode(), previewRes.body());
            JsonNode previewJson = JsonSupport.MAPPER.readTree(previewRes.body());
            assertEquals(4, previewJson.path("totalRowCount").asInt());

            HttpResponse<byte[]> pdfRes = getBytes(http, baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/render?format=pdf");
            assertEquals(200, pdfRes.statusCode());
            try (PDDocument pdfDoc = Loader.loadPDF(pdfRes.body())) {
                assertTrue(pdfDoc.getNumberOfPages() >= 1);
            }

            HttpResponse<byte[]> docxRes = getBytes(http, baseUrl + "/datasheets/default/api/v1/reports/finance-budget-analysis/render?format=docx");
            assertEquals(200, docxRes.statusCode());
            try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(docxRes.body()))) {
                assertFalse(docx.getAllPictures().isEmpty());
            }

            HttpResponse<String> docRes = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports/inventory-executive-summary/render?format=doc")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, docRes.statusCode());
            assertTrue(docRes.body().contains("MIME-Version: 1.0"));

            HttpResponse<byte[]> pngChartRes = getBytes(http, baseUrl + "/datasheets/default/api/v1/reports/stock-3d-analytics/charts/stock-scatter3d.png?dark=true");
            assertEquals(200, pngChartRes.statusCode());
            assertTrue(pngChartRes.body().length > 500);

            // 4. Generate, create, update, duplicate, rename, and query via catalog/per-report REST routes
            HttpResponse<String> genRes = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/generate", Map.of(
                    "id", "rest-generated-report",
                    "title", "Generated REST Report",
                    "datasourceId", "inventory",
                    "tableName", "Orders",
                    "groupByField", "status",
                    "includeCharts", true,
                    "save", true));
            assertEquals(201, genRes.statusCode(), genRes.body());

            HttpResponse<String> patchRes = patchJson(http, baseUrl + "/datasheets/default/api/v1/reports/rest-generated-report", Map.of(
                    "title", "Updated REST Report"));
            assertEquals(200, patchRes.statusCode(), patchRes.body());

            HttpResponse<String> dupRes = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/rest-generated-report/duplicate", Map.of(
                    "newId", "rest-report-copy"));
            assertEquals(201, dupRes.statusCode(), dupRes.body());

            HttpResponse<String> renRes = postJson(http, baseUrl + "/datasheets/default/api/v1/reports/rest-report-copy/rename", Map.of(
                    "newId", "rest-report-renamed"));
            assertEquals(200, renRes.statusCode(), renRes.body());
            assertEquals(200, deleteReq(http, baseUrl + "/datasheets/default/api/v1/reports/rest-report-renamed").statusCode());

            // 5. Query and mutate reports as datasources + Cross-Source SQL View over reports / Reports
            JsonNode catRows = getJson(http, baseUrl + "/datasheets/default/api/v1/reports/tables/Reports/rows");
            assertTrue(catRows.path("rows").size() >= 4);
            JsonNode perRptRows = getJson(http, baseUrl + "/datasheets/default/api/v1/reports/rest-generated-report/tables/Columns/rows");
            assertFalse(perRptRows.path("rows").isEmpty());

            HttpResponse<String> viewCreateRes = postJson(http, baseUrl + "/datasheets/default/api/v1/views", Map.of(
                    "id", "reports-catalog-view",
                    "kind", "CROSS_SOURCE_SQL",
                    "inputs", List.of(Map.of("alias", "rpts", "datasourceId", "reports", "tableName", "Reports")),
                    "sql", "SELECT id, title, datasourceId, tableName FROM rpts ORDER BY id"));
            assertEquals(201, viewCreateRes.statusCode(), viewCreateRes.body());
            JsonNode viewRows = getJson(http, baseUrl + "/datasheets/default/api/v1/views/reports-catalog-view/rows");
            assertTrue(viewRows.path("rows").size() >= 4);

            // 6. MCP manage_report tool, list_datasources, and query_table
            JsonNode toolsRes = rpcCall(http, mcpUrl, 1, "tools/list", Map.of());
            List<String> toolNames = new ArrayList<>();
            toolsRes.path("result").path("tools").forEach(t -> toolNames.add(t.path("name").asText()));
            assertTrue(toolNames.contains("manage_report"));

            JsonNode dsListMcp = callTool(http, mcpUrl, 2, "list_datasources", Map.of("includeTables", true));
            assertTrue(dsListMcp.toString().contains("\"reports\""));
            assertTrue(dsListMcp.toString().contains("report:stock-3d-analytics"));

            JsonNode mcpGen = callTool(http, mcpUrl, 3, "manage_report", Map.of(
                    "action", "generate_from_table",
                    "id", "mcp-generated-report",
                    "datasourceId", "finance",
                    "tableName", "Invoices",
                    "save", true));
            assertFalse(mcpGen.path("isError").asBoolean(), mcpGen.toString());

            JsonNode mcpRender = callTool(http, mcpUrl, 4, "manage_report", Map.of(
                    "action", "render",
                    "id", "mcp-generated-report",
                    "format", "pdf"));
            assertFalse(mcpRender.path("isError").asBoolean(), mcpRender.toString());
            assertTrue(mcpRender.path("structuredContent").path("sizeBytes").asInt() > 1500);
            assertFalse(mcpRender.path("structuredContent").path("base64").asText().isBlank());

            JsonNode mcpDel = callTool(http, mcpUrl, 5, "manage_report", Map.of(
                    "action", "delete",
                    "id", "mcp-generated-report"));
            assertFalse(mcpDel.path("isError").asBoolean(), mcpDel.toString());
        }

        // Restart against same dir -> verify rest-generated-report persisted
        try (CellEngineServer restarted = new CellEngineServer(new CellConfig("rpt-cell", "127.0.0.1", 0, cellDir, true, null));
             HttpClient http = HttpClient.newHttpClient()) {
            restarted.start();
            String baseUrl = "http://127.0.0.1:" + restarted.getActualPort();
            JsonNode fetched = getJson(http, baseUrl + "/datasheets/default/api/v1/reports/rest-generated-report");
            assertEquals("Updated REST Report", fetched.path("title").asText());
        }

        // Standalone App mode must reject /api/v1/reports with 403 STANDALONE_APP_MODE
        try (CellEngineServer standalone = new CellEngineServer(new CellConfig(
                "standalone-cell", "127.0.0.1", 0, standaloneDir, true,
                null, null, null, false, null, null, null, null, null, "operations-portal"));
             HttpClient http = HttpClient.newHttpClient()) {
            standalone.start();
            String baseUrl = "http://127.0.0.1:" + standalone.getActualPort();
            HttpResponse<String> blocked = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/datasheets/default/api/v1/reports")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, blocked.statusCode());
            assertTrue(blocked.body().contains("STANDALONE_APP_MODE"));
        }
    }

    @Test
    void playwrightReportViewerDesignerThemeToggleAndExports(@TempDir Path tempDir) throws Exception {
        try (CellEngineServer server = new CellEngineServer(new CellConfig("pw-rpt-cell", "127.0.0.1", 0, tempDir, true, null))) {
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            try (BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
                    .setViewportSize(1440, 960)
                    .setColorScheme(ColorScheme.DARK))) {
                Page page = ctx.newPage();
                List<String> errors = new ArrayList<>();
                page.onConsoleMessage(msg -> {
                    if ("error".equals(msg.type())) {
                        errors.add("console.error: " + msg.text());
                    }
                });
                page.onPageError(err -> errors.add("pageerror: " + err));

                page.navigate(baseUrl);
                awaitCondition(page, "#reports-nav .nav-item[data-nav-key='report:inventory-executive-summary']");

                // 1. Open seeded Inventory Executive Summary report
                page.locator("#reports-nav .nav-item[data-nav-key='report:inventory-executive-summary']").click();
                assertThat(page.locator("#report-viewer-view")).isVisible();
                awaitCondition(page, "#report-viewer-body .rpt-kpi-card");
                assertThat(page.locator("#report-viewer-body")).containsText("Inventory Grand Totals");
                assertThat(page.locator("#report-viewer-body")).containsText("Approved Suppliers Directory");
                assertThat(page.locator("#report-viewer-body .rpt-group-block")).hasCount(7);
                Locator footerBand = page.locator("#report-viewer-body .rpt-band-footer");
                assertThat(footerBand).isVisible();
                assertThat(footerBand).not().containsText("{{page}}");
                assertThat(footerBand).not().containsText("{{pages}}");
                assertThat(footerBand).not().containsText("Page 1 of 1");

                // 1b. Open diverse seeded reports (Materialized View Heatmap + Parametric Statistical Digest)
                page.locator("#reports-nav .nav-item[data-nav-key='report:warehouse-stock-heatmap']").click();
                awaitCondition(page, "#report-viewer-body .rpt-chart-host");
                assertThat(page.locator("#report-viewer-body")).containsText("Warehouse Stock Rollup by Location");

                page.locator("#reports-nav .nav-item[data-nav-key='report:pricing-distribution-stats']").click();
                awaitCondition(page, "#report-viewer-body .rpt-chart-host");
                assertThat(page.locator("#report-viewer-body")).containsText("Stock Rollup by Status");

                // 2. Open 3D analytics report, test runtime Light / Dark theme toggle
                page.locator("#reports-nav .nav-item[data-nav-key='report:stock-3d-analytics']").click();
                awaitCondition(page, "#report-viewer-body .rpt-chart-host");
                assertThat(page.locator("#report-viewer-body .rpt-chart-card")).hasCount(3);
                page.locator("#theme-mode-light-btn").click();
                assertEquals("light", page.evaluate("document.documentElement.dataset.theme"));
                page.locator("#theme-mode-dark-btn").click();
                assertEquals("dark", page.evaluate("document.documentElement.dataset.theme"));

                // 3. Test PDF, DOCX, DOC, and HTML export buttons return HTTP 200
                Response pdfResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/stock-3d-analytics/render") && r.url().contains("format=pdf"),
                        () -> page.locator("#export-report-pdf-btn").click());
                assertEquals(200, pdfResp.status());

                Response docxResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/stock-3d-analytics/render") && r.url().contains("format=docx"),
                        () -> page.locator("#export-report-docx-btn").click());
                assertEquals(200, docxResp.status());

                Response docResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/stock-3d-analytics/render") && r.url().contains("format=doc"),
                        () -> page.locator("#export-report-doc-btn").click());
                assertEquals(200, docResp.status());

                Response htmlResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/stock-3d-analytics/render") && r.url().contains("format=html"),
                        () -> page.locator("#export-report-html-btn").click());
                assertEquals(200, htmlResp.status());

                // 4. Open inline 6-tab designer, walk tabs, verify filter Builder toggles, edit title & save
                page.locator("#edit-report-btn").click();
                assertThat(page.locator("#report-editor-panel")).isVisible();
                // Exercise Default Filter Expression Builder in General tab
                assertThat(page.locator("#rpt-ed-filter")).isVisible();
                page.locator("#rpt-ed-filter-toggle [data-fb-mode-btn='builder']").click();
                assertThat(page.locator("#rpt-ed-filter-builder")).isVisible();
                assertThat(page.locator("#rpt-ed-filter")).not().isVisible();
                page.locator("#rpt-ed-filter-builder [data-fb-field]").first().selectOption("category");
                page.locator("#rpt-ed-filter-builder [data-fb-op]").first().selectOption("eq");
                page.locator("#rpt-ed-filter-builder [data-fb-value]").first().fill("Hardware");
                assertThat(page.locator("#rpt-ed-filter-builder [data-fb-preview]")).containsText("category = 'Hardware'");
                page.locator("#rpt-ed-filter-toggle [data-fb-mode-btn='expression']").click();
                assertThat(page.locator("#rpt-ed-filter")).isVisible();
                assertThat(page.locator("#rpt-ed-filter")).hasValue("category = 'Hardware'");
                page.locator("#rpt-ed-filter").fill("");
                // Verify Sections and Charts tabs also expose Filter Expression Builder toggles
                page.locator("#report-editor-panel [data-report-tab='sections']").click();
                assertThat(page.locator("#report-editor-panel [data-sec-filter-toggle] [data-fb-mode-btn='builder']").first()).isVisible();
                page.locator("#report-editor-panel [data-report-tab='charts']").click();
                assertThat(page.locator("#report-editor-panel [data-chart-filter-toggle] [data-fb-mode-btn='builder']").first()).isVisible();
                for (String tab : List.of("bands", "columns", "breakpoints", "general")) {
                    page.locator("#report-editor-panel [data-report-tab='" + tab + "']").click();
                }
                page.locator("#rpt-ed-title").fill("3D Inventory Visual Suite Updated");
                page.locator("#report-editor-save-btn").click();
                assertThat(page.locator("#report-editor-panel")).not().isVisible();
                awaitCondition(page, "#report-viewer-body .rpt-chart-host");
                assertThat(page.locator("#grid-title")).containsText("3D Inventory Visual Suite Updated");

                // 5. Inspect Report as queryable virtual datasource via Toolbar button
                page.locator("#open-report-ds-btn").click();
                awaitCondition(page, "#grid-body tr:not(.new-row) input[data-col-name='title']");
                assertThat(page.locator("#grid-title")).hasText("report:stock-3d-analytics / Report");
                Locator titleInput = page.locator("#grid-body tr:not(.new-row) input[data-col-name='title']").first();
                assertThat(titleInput).hasValue("3D Inventory Visual Suite Updated");

                // Edit title directly in the virtual datasource grid & confirm reflection in Report Viewer
                titleInput.fill("3D Inventory Grid-Edited Title");
                titleInput.blur();
                page.locator("#commit-btn").click();
                awaitCondition(page, "#banner.ok");
                page.locator("#reports-nav .nav-item[data-nav-key='report:stock-3d-analytics']").click();
                assertThat(page.locator("#grid-title")).containsText("3D Inventory Grid-Edited Title");

                // 6. Create a brand-new report from SQL table via #create-report-from-grid-btn
                page.locator("#sql-nav .nav-item[data-nav-key='sql:inventory:Inventory']").click();
                awaitCondition(page, "#create-report-from-grid-btn");
                page.locator("#create-report-from-grid-btn").click();
                assertThat(page.locator("#report-editor-panel")).isVisible();
                page.locator("#rpt-ed-id").fill("pw-auto-inventory-rpt");
                page.locator("#report-editor-generate-btn").click();
                awaitCondition(page, "#report-editor-status.ok");
                page.locator("#report-editor-preview-btn").click();
                awaitCondition(page, ".rpt-preview-frame .rpt-doc");
                page.locator("#report-editor-save-btn").click();
                awaitCondition(page, "#reports-nav .nav-item[data-nav-key='report:pw-auto-inventory-rpt']");

                // 7. Navigate via Location Bar using ds://<cellId>/reports/inventory-executive-summary
                Locator locInput = page.locator("#ds-location-input");
                locInput.fill("ds://pw-rpt-cell/datasheets/default/reports/inventory-executive-summary");
                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> locInput.press("Enter"));
                awaitCondition(page, "#report-viewer-body .rpt-kpi-card");
                assertThat(page.locator("#grid-title")).containsText("Inventory Executive Summary");

                // 8. Dual-mode runtime filter: Expression mode + Visual Builder mode round-trip
                String unfilteredMeta = (String) page.waitForFunction(
                        "() => { const t = (document.getElementById('report-viewer-meta')?.textContent || '').trim(); return /\\d+ rows · \\d+ charts · inventory\\.Inventory/.test(t) ? t : false; }")
                        .jsonValue();
                assertNotNull(unfilteredMeta);
                assertThat(page.locator("#report-filter-input")).isVisible();
                assertThat(page.locator("#report-filter-builder-panel")).not().isVisible();
                page.locator("#report-filter-input").fill("category = 'Hardware'");
                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> page.locator("#report-filter-apply-btn").click());
                assertThat(page.locator("#report-filter-clear-btn")).isVisible();
                assertThat(page.locator("#report-viewer-meta")).not().hasText(unfilteredMeta);
                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> page.locator("#report-filter-clear-btn").click());
                assertThat(page.locator("#report-filter-clear-btn")).not().isVisible();
                assertThat(page.locator("#report-viewer-meta")).hasText(unfilteredMeta);

                // Switch to Builder mode and inspect source fields (must exclude computed 'lineValue')
                page.locator("#report-filter-mode-builder-btn").click();
                assertThat(page.locator("#report-filter-builder-panel")).isVisible();
                assertThat(page.locator("#report-filter-input")).not().isVisible();
                assertThat(page.locator("#report-filter-builder-summary")).isVisible();
                Locator firstFieldSel = page.locator("#report-filter-builder-panel [data-fb-field]").first();
                List<String> fieldOptions = firstFieldSel.locator("option").evaluateAll(
                        "els => els.map(e => e.value)") instanceof List<?> list
                        ? list.stream().map(String::valueOf).toList()
                        : List.of();
                assertTrue(fieldOptions.contains("category"), "Expected source field 'category' in " + fieldOptions);
                assertTrue(fieldOptions.contains("stock"), "Expected source field 'stock' in " + fieldOptions);
                assertTrue(fieldOptions.contains("price"), "Expected source field 'price' in " + fieldOptions);
                assertFalse(fieldOptions.contains("lineValue"), "Computed field 'lineValue' must not appear in " + fieldOptions);

                // Build multi-condition filter: category = 'Hardware' AND stock > 10
                firstFieldSel.selectOption("category");
                page.locator("#report-filter-builder-panel [data-fb-op]").first().selectOption("eq");
                page.locator("#report-filter-builder-panel [data-fb-value]").first().fill("Hardware");
                page.locator("#report-filter-builder-panel [data-fb-add-rule]").click();
                page.locator("#report-filter-builder-panel [data-fb-field]").nth(1).selectOption("stock");
                page.locator("#report-filter-builder-panel [data-fb-op]").nth(1).selectOption("gt");
                page.locator("#report-filter-builder-panel [data-fb-value]").nth(1).fill("10");
                assertThat(page.locator("#report-filter-builder-panel [data-fb-preview]"))
                        .containsText("category = 'Hardware' AND stock > 10");

                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> page.locator("#report-filter-apply-btn").click());
                assertThat(page.locator("#report-filter-clear-btn")).isVisible();
                assertThat(page.locator("#report-viewer-body")).containsText("Hardware");
                page.locator("#theme-mode-light-btn").click();
                assertEquals("light", page.evaluate("document.documentElement.dataset.theme"));
                page.locator("#theme-mode-dark-btn").click();
                assertEquals("dark", page.evaluate("document.documentElement.dataset.theme"));

                // Switch back to Expression mode -> verify generated expression synced
                page.locator("#report-filter-mode-expr-btn").click();
                assertThat(page.locator("#report-filter-input")).isVisible();
                assertThat(page.locator("#report-filter-input")).hasValue("category = 'Hardware' AND stock > 10");

                // Mixed structured + raw arithmetic expression round-trip
                page.locator("#report-filter-input").fill("category = 'Hardware' AND price * stock > 100");
                page.locator("#report-filter-mode-builder-btn").click();
                assertThat(page.locator("#report-filter-builder-panel .rpt-fb-rule")).hasCount(1);
                assertThat(page.locator("#report-filter-builder-panel .rpt-fb-raw-row")).hasCount(1);
                assertThat(page.locator("#report-filter-builder-panel [data-fb-raw-input]")).hasValue("price * stock > 100");

                // Malformed expression warning & non-destructive return
                page.locator("#report-filter-mode-expr-btn").click();
                page.locator("#report-filter-input").fill("category = 'unterminated");
                page.locator("#report-filter-mode-builder-btn").click();
                assertThat(page.locator("#report-filter-builder-panel .rpt-fb-warn")).isVisible();
                page.locator("#report-filter-builder-panel [data-fb-return-expr]").click();
                assertThat(page.locator("#report-filter-input")).hasValue("category = 'unterminated");

                // Clear in Builder mode resets builder state and restores unfiltered rows
                page.locator("#report-filter-input").fill("category = 'Hardware'");
                page.locator("#report-filter-mode-builder-btn").click();
                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> page.locator("#report-filter-apply-btn").click());
                assertThat(page.locator("#report-filter-clear-btn")).isVisible();
                page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/preview") && r.status() == 200,
                        () -> page.locator("#report-filter-clear-btn").click());
                assertThat(page.locator("#report-filter-clear-btn")).not().isVisible();
                assertThat(page.locator("#report-filter-builder-panel .rpt-fb-rule")).hasCount(1);
                assertThat(page.locator("#report-filter-builder-panel [data-fb-value]")).hasValue("");
                assertThat(page.locator("#report-filter-builder-panel [data-fb-preview]")).hasText("(none)");
                assertThat(page.locator("#report-viewer-meta")).hasText(unfilteredMeta);

                // 9. Switch inventory-executive-summary to Banded Grid Layout mode, customize break section, preview, save, view & export
                page.locator("#edit-report-btn").click();
                assertThat(page.locator("#report-editor-panel")).isVisible();
                page.locator("#report-editor-mode-grid-btn").click();
                awaitCondition(page, "#rpt-grid-bands-canvas .rpt-grid-band-card");
                assertThat(page.locator("#report-grid-settings-drawer")).not().isVisible();
                assertThat(page.locator("#report-grid-toolbox-drawer")).not().isVisible();
                assertThat(page.locator("#report-grid-inspector-drawer")).not().isVisible();
                Locator reportSettingsEdgeTab = page.locator("#report-grid-settings-edge-tab");
                Locator reportToolboxEdgeTab = page.locator("#report-grid-toolbox-edge-tab");
                Locator sidebarToggleBtn = page.locator("#sidebar-toggle-btn");
                assertThat(reportSettingsEdgeTab).isVisible();
                assertThat(reportToolboxEdgeTab).isVisible();
                assertThat(page.locator("#report-grid-inspector-edge-tab")).isVisible();
                assertThat(sidebarToggleBtn).isVisible();

                // Sidebar toggle must not overlap left edge tabs when expanded or collapsed
                for (boolean collapsed : new boolean[]{false, true}) {
                    if (collapsed) {
                        sidebarToggleBtn.click();
                        assertThat(page.locator("#app-shell")).hasClass(java.util.regex.Pattern.compile(".*sidebar-collapsed.*"));
                    }
                    BoundingBox toggleBox = sidebarToggleBtn.boundingBox();
                    BoundingBox settingsTabBox = reportSettingsEdgeTab.boundingBox();
                    BoundingBox toolboxTabBox = reportToolboxEdgeTab.boundingBox();
                    assertNotNull(toggleBox);
                    assertNotNull(settingsTabBox);
                    assertNotNull(toolboxTabBox);
                    assertFalse(boxesOverlap(toggleBox, settingsTabBox),
                            "Sidebar toggle overlaps report settings edge tab (collapsed=" + collapsed + ")");
                    assertFalse(boxesOverlap(toggleBox, toolboxTabBox),
                            "Sidebar toggle overlaps report toolbox edge tab (collapsed=" + collapsed + ")");
                }
                reportSettingsEdgeTab.click();
                assertThat(page.locator("#report-grid-settings-drawer")).isVisible();
                page.locator("#report-grid-settings-close-btn").click();
                assertThat(page.locator("#report-grid-settings-drawer")).not().isVisible();
                sidebarToggleBtn.click();
                assertThat(page.locator("#app-shell")).not().hasClass(java.util.regex.Pattern.compile(".*sidebar-collapsed.*"));

                // Open Settings drawer -> verify zero horizontal overflow -> update ID & Title to new grid report or keep editing
                page.locator("#report-grid-settings-btn").click();
                assertThat(page.locator("#report-grid-settings-drawer")).isVisible();
                Object gridSettingsOverflow = page.evaluate("() => {"
                        + "const b = document.getElementById('report-grid-settings-body');"
                        + "return b.scrollWidth > b.clientWidth;"
                        + "}");
                assertEquals(Boolean.FALSE, gridSettingsOverflow, "Expected zero horizontal overflow in report grid settings drawer");
                page.locator("#rpt-grid-set-title").fill("Inventory Grid Layout Report");
                page.locator("#report-grid-settings-close-btn").click();
                assertThat(page.locator("#report-grid-settings-drawer")).not().isVisible();

                // Add a Break Section with its own header & footer grids
                int bandsBefore = page.locator("#rpt-grid-bands-canvas .rpt-grid-band-card").count();
                page.locator("#rpt-grid-add-break-btn").click();
                assertEquals(bandsBefore + 2, page.locator("#rpt-grid-bands-canvas .rpt-grid-band-card").count());

                // Open Toolbox drawer, place a LABEL in first cell of Body band, close Toolbox
                page.locator("#rpt-grid-bands-canvas .rpt-grid-band-card[data-band-key='body'] .rpt-grid-design-cell").first().click();
                page.locator("#report-grid-toolbox-btn").click();
                assertThat(page.locator("#report-grid-toolbox-drawer")).isVisible();
                page.locator("#report-grid-toolbox-body button[data-rpt-element='LABEL']").click();
                page.locator("#report-grid-toolbox-close-btn").click();

                // Open Properties drawer via double-click, edit cell text & verify zero overflow
                page.locator("#rpt-grid-bands-canvas .rpt-grid-band-card[data-band-key='body'] .rpt-grid-design-cell").first().dblclick();
                assertThat(page.locator("#report-grid-inspector-drawer")).isVisible();
                Object gridInspOverflow = page.evaluate("() => {"
                        + "const b = document.getElementById('report-grid-inspector-body');"
                        + "return b.scrollWidth > b.clientWidth;"
                        + "}");
                assertEquals(Boolean.FALSE, gridInspOverflow, "Expected zero horizontal overflow in report grid inspector drawer");
                page.locator("#rpt-ci-text").fill("Grid Item");
                page.locator("#rpt-ci-apply").click();
                page.locator("#report-grid-inspector-close-btn").click();

                // Preview inside Grid mode overlay, then Back to Designer
                page.locator("#report-editor-preview-btn").click();
                awaitCondition(page, "#rpt-grid-preview-pane .rpt-grid-band");
                page.locator("#rpt-grid-back-to-designer-btn").click();
                assertThat(page.locator("#rpt-grid-preview-pane")).not().isVisible();

                // Save Grid report & verify Report Viewer renders banded grid output and exports succeed
                page.locator("#report-editor-save-btn").click();
                assertThat(page.locator("#report-editor-panel")).not().isVisible();
                awaitCondition(page, "#report-viewer-body .rpt-grid-band");
                assertThat(page.locator("#grid-title")).containsText("Inventory Grid Layout Report");

                Response gridPdfResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/render") && r.url().contains("format=pdf"),
                        () -> page.locator("#export-report-pdf-btn").click());
                assertEquals(200, gridPdfResp.status());
                Response gridDocxResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/render") && r.url().contains("format=docx"),
                        () -> page.locator("#export-report-docx-btn").click());
                assertEquals(200, gridDocxResp.status());
                Response gridDocResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/render") && r.url().contains("format=doc"),
                        () -> page.locator("#export-report-doc-btn").click());
                assertEquals(200, gridDocResp.status());
                Response gridHtmlResp = page.waitForResponse(
                        r -> r.url().contains("/datasheets/default/api/v1/reports/inventory-executive-summary/render") && r.url().contains("format=html"),
                        () -> page.locator("#export-report-html-btn").click());
                assertEquals(200, gridHtmlResp.status());

                assertEquals(List.of(), errors, "Unexpected browser errors: " + errors);
            }
        }
    }

    private static void awaitCondition(Page page, String selector) {
        page.locator(selector).first().waitFor(new Locator.WaitForOptions().setTimeout(12_000));
    }

    private static JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(res.statusCode() >= 200 && res.statusCode() < 300,
                "GET " + url + " failed (" + res.statusCode() + "): " + res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static HttpResponse<byte[]> getBytes(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patchJson(HttpClient http, String url, Object body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> deleteReq(HttpClient http, String url) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(url)).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode rpcCall(HttpClient http, String mcpUrl, int id, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> res = postJson(http, mcpUrl, Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params));
        assertEquals(200, res.statusCode(), res.body());
        return JsonSupport.MAPPER.readTree(res.body());
    }

    private static JsonNode callTool(HttpClient http, String mcpUrl, int id, String name, Map<String, Object> args) throws Exception {
        JsonNode root = rpcCall(http, mcpUrl, id, "tools/call", Map.of("name", name, "arguments", args));
        return root.path("result");
    }

    private static int countDrawnImagesWithinPageBounds(PDDocument doc, String reportId) throws Exception {
        int total = 0;
        for (PDPage page : doc.getPages()) {
            PDRectangle mb = page.getMediaBox();
            int[] cnt = {0};
            new PDFGraphicsStreamEngine(page) {
                @Override
                public void drawImage(PDImage img) throws IOException {
                    if (img instanceof PDImageXObject ximg) {
                        assertNull(ximg.getSoftMask(), reportId + ": unexpected SMask in PDF image");
                    }
                    Matrix m = getGraphicsState().getCurrentTransformationMatrix();
                    float w = Math.abs(m.getScalingFactorX());
                    float h = Math.abs(m.getScalingFactorY());
                    float x = m.getTranslateX();
                    float y = m.getTranslateY();
                    assertTrue(w > 40f && h > 20f, reportId + ": invalid drawn size " + w + "x" + h);
                    assertTrue(x >= -0.5f && y >= -0.5f
                                    && x + w <= mb.getWidth() + 0.5f
                                    && y + h <= mb.getHeight() + 0.5f,
                            reportId + ": image outside page bounds (" + x + "," + y + " " + w + "x" + h + ")");
                    cnt[0]++;
                }

                @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {}
                @Override public void clip(int windingRule) {}
                @Override public void moveTo(float x, float y) {}
                @Override public void lineTo(float x, float y) {}
                @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {}
                @Override public Point2D getCurrentPoint() { return new Point2D.Float(0, 0); }
                @Override public void closePath() {}
                @Override public void endPath() {}
                @Override public void strokePath() {}
                @Override public void fillPath(int windingRule) {}
                @Override public void fillAndStrokePath(int windingRule) {}
                @Override public void shadingFill(COSName shadingName) {}
            }.processPage(page);
            total += cnt[0];
        }
        return total;
    }

    private static void assertValidDocxStructure(byte[] docxBytes, String reportId) throws Exception {
        byte[] stylesXml = null;
        byte[] docXml = null;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(docxBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/styles.xml".equals(entry.getName())) {
                    stylesXml = zis.readAllBytes();
                } else if ("word/document.xml".equals(entry.getName())) {
                    docXml = zis.readAllBytes();
                }
            }
        }
        assertNotNull(stylesXml, reportId + ": missing word/styles.xml");
        assertNotNull(docXml, reportId + ": missing word/document.xml");

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        Document dom = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(docXml));

        Element body = (Element) dom.getElementsByTagNameNS("*", "body").item(0);
        assertNotNull(body);
        Element lastElem = null;
        for (int i = 0; i < body.getChildNodes().getLength(); i++) {
            Node n = body.getChildNodes().item(i);
            if (n instanceof Element el) {
                lastElem = el;
            }
        }
        assertNotNull(lastElem);
        assertEquals("sectPr", lastElem.getLocalName(), reportId + ": <w:sectPr> must be last in <w:body>");

        NodeList tcs = dom.getElementsByTagNameNS("*", "tc");
        for (int i = 0; i < tcs.getLength(); i++) {
            assertTrue(countDirectElementChildren((Element) tcs.item(i), "tcPr") <= 1,
                    reportId + ": duplicate <w:tcPr>");
        }
        NodeList ps = dom.getElementsByTagNameNS("*", "p");
        for (int i = 0; i < ps.getLength(); i++) {
            assertTrue(countDirectElementChildren((Element) ps.item(i), "pPr") <= 1,
                    reportId + ": duplicate <w:pPr>");
        }
        NodeList tbls = dom.getElementsByTagNameNS("*", "tbl");
        for (int i = 0; i < tbls.getLength(); i++) {
            assertEquals(1, countDirectElementChildren((Element) tbls.item(i), "tblGrid"),
                    reportId + ": missing <w:tblGrid>");
        }
        NodeList shds = dom.getElementsByTagNameNS("*", "shd");
        for (int i = 0; i < shds.getLength(); i++) {
            Element shd = (Element) shds.item(i);
            assertFalse(shd.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val").isBlank()
                    && shd.getAttribute("w:val").isBlank(), reportId + ": <w:shd> missing w:val");
        }

        Set<Long> docPrIds = new HashSet<>();
        NodeList docPrs = dom.getElementsByTagNameNS("*", "docPr");
        for (int i = 0; i < docPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) docPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1 && docPrIds.add(id), reportId + ": invalid/duplicate docPr id " + id);
        }
        Set<Long> cNvPrIds = new HashSet<>();
        NodeList cNvPrs = dom.getElementsByTagNameNS("*", "cNvPr");
        for (int i = 0; i < cNvPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) cNvPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1 && cNvPrIds.add(id), reportId + ": invalid/duplicate cNvPr id " + id);
        }
    }

    private static boolean boxesOverlap(BoundingBox a, BoundingBox b) {
        return a.x < b.x + b.width
                && a.x + a.width > b.x
                && a.y < b.y + b.height
                && a.y + a.height > b.y;
    }

    private static int countDirectElementChildren(Element parent, String localName) {
        int count = 0;
        for (int i = 0; i < parent.getChildNodes().getLength(); i++) {
            Node n = parent.getChildNodes().item(i);
            if (n instanceof Element el && localName.equals(el.getLocalName())) {
                count++;
            }
        }
        return count;
    }
}
