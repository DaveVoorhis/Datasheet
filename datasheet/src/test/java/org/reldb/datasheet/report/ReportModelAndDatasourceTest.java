package org.reldb.datasheet.report;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.provider.ReportGridDataProvider;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportModelAndDatasourceTest {

    private static final String SALES_DS = "sales";
    private static final String ORDERS_TABLE = "Orders";

    private static final List<Map<String, Object>> SAMPLE_ORDERS = List.of(
            Map.of("id", 1, "region", "North", "quarter", "Q1", "product", "Alpha", "qty", 10, "unit_price", 25.50, "active", true),
            Map.of("id", 2, "region", "North", "quarter", "Q2", "product", "Beta", "qty", 20, "unit_price", 40.00, "active", true),
            Map.of("id", 3, "region", "South", "quarter", "Q1", "product", "Alpha", "qty", 15, "unit_price", 30.00, "active", false),
            Map.of("id", 4, "region", "South", "quarter", "Q2", "product", "Gamma", "qty", 30, "unit_price", 18.00, "active", true),
            Map.of("id", 5, "region", "East", "quarter", "Q1", "product", "Beta", "qty", 12, "unit_price", 52.00, "active", true)
    );

    private static final List<Map<String, Object>> SAMPLE_TARGETS = List.of(
            Map.of("region", "North", "target_usd", 2000.00),
            Map.of("region", "South", "target_usd", 1500.00),
            Map.of("region", "East", "target_usd", 1000.00)
    );

    @Test
    void serviceCrudGenerateAndVirtualDatasourceCrudRoundTrip() {
        ReportCatalog catalog = new ReportCatalog();
        ReportService service = new ReportService("test-site", catalog);
        DataProviderRegistry registry = createSampleRegistry(service);
        service.setProviderRegistry(registry);

        ReportDefinition generated = service.generateReportFromTable(
                "orders-summary",
                "Orders Summary",
                SALES_DS,
                ORDERS_TABLE,
                "region",
                true,
                true);
        assertEquals("orders-summary", generated.id());
        assertFalse(generated.columns().isEmpty());
        assertEquals(1, generated.breakpoints().size());
        assertFalse(generated.charts().isEmpty());
        assertEquals("ds://test-site/datasheets/default/reports/orders-summary", SiteUri.forReport("test-site", "default", generated.id()).toString());

        ReportGridDataProvider provider = new ReportGridDataProvider(service);
        assertEquals("REPORT", provider.sourceKind());
        assertEquals(5, provider.listTables("reports").size());
        assertEquals(5, provider.listTables("report:orders-summary").size());

        // Insert a new report row directly via catalog grid datasource
        Map<String, Object> inserted = provider.insertRow(
                "reports",
                ReportSchemas.TABLE_REPORTS,
                Map.of(
                        "id", "grid-created-report",
                        "title", "Created Via Grid",
                        "datasourceId", SALES_DS,
                        "tableName", ORDERS_TABLE),
                null);
        assertEquals("grid-created-report", inserted.get("id"));
        assertTrue(service.findReport("grid-created-report").isPresent());

        // Insert a column, breakpoint, section, and chart via per-report virtual tables
        String perReportDs = "report:grid-created-report";
        provider.insertRow(perReportDs, ReportSchemas.TABLE_COLUMNS, Map.of(
                "fieldName", "totalAmount",
                "label", "Total Amount",
                "expression", "qty * unit_price",
                "format", "CURRENCY",
                "align", "RIGHT",
                "aggregate", "SUM"), null);
        provider.insertRow(perReportDs, ReportSchemas.TABLE_BREAKPOINTS, Map.of(
                "id", "bp-reg",
                "fieldName", "region",
                "label", "Region"), null);
        provider.insertRow(perReportDs, ReportSchemas.TABLE_SECTIONS, Map.of(
                "id", "sec-note",
                "sectionType", "RICH_TEXT",
                "title", "Executive Note",
                "content", "Total rows: **{{rowCount}}**"), null);
        provider.insertRow(perReportDs, ReportSchemas.TABLE_CHARTS, Map.of(
                "id", "ch-3d",
                "title", "3D Regional Sales",
                "chartType", "BAR_3D",
                "categoryField", "region",
                "valueFields", List.of("totalAmount")), null);

        // Mutate report title through per-report Report table
        assertEquals(1, provider.updateRow(
                perReportDs,
                ReportSchemas.TABLE_REPORT,
                "grid-created-report",
                Map.of("title", "Updated Title From Grid"),
                null,
                null));

        ReportDefinition reloaded = service.getReport("grid-created-report");
        assertEquals("Updated Title From Grid", reloaded.title());
        assertEquals(1, reloaded.columns().size());
        assertEquals("qty * unit_price", reloaded.columns().getFirst().expression());
        assertEquals(1, reloaded.breakpoints().size());
        assertEquals(1, reloaded.sections().size());
        assertEquals(1, reloaded.charts().size());
        assertEquals(ReportChartType.BAR_3D, reloaded.charts().getFirst().chartType());

        // Query catalog child tables
        QueryResult catCols = provider.listRows("reports", ReportSchemas.TABLE_REPORT_COLUMNS, Map.of(), 50, 0, null, null);
        assertTrue(catCols.getRows().stream().anyMatch(r -> "grid-created-report:totalAmount".equals(r.get("columnKey"))));
        QueryResult catCharts = provider.listRows("reports", ReportSchemas.TABLE_REPORT_CHARTS, Map.of(), 50, 0, null, null);
        assertTrue(catCharts.getRows().stream().anyMatch(r -> "grid-created-report:ch-3d".equals(r.get("chartKey"))));

        // Duplicate & rename
        ReportDefinition dup = service.duplicateReport("grid-created-report", "grid-copy", "Grid Copy");
        assertEquals("grid-copy", dup.id());
        ReportDefinition renamed = service.renameReport("grid-copy", "grid-renamed");
        assertEquals("grid-renamed", renamed.id());
        assertTrue(service.findReport("grid-copy").isEmpty());

        // Delete row from catalog table unregisters report
        assertEquals(1, provider.deleteRow("reports", ReportSchemas.TABLE_REPORTS, "grid-renamed", null));
        assertTrue(service.findReport("grid-renamed").isEmpty());
    }

    @Test
    void executionExpressionsBreakpointsAndAll2DAnd3DChartTypesAndExporters() throws Exception {
        ReportCatalog catalog = new ReportCatalog();
        ReportService service = new ReportService("export-cell", catalog);
        DataProviderRegistry registry = createSampleRegistry(service);
        service.setProviderRegistry(registry);

        ReportExecutionEngine engine = new ReportExecutionEngine(registry, null);
        ReportExportService exportService = new ReportExportService(engine);

        // Verify expression evaluator basics
        Object evalVal = ReportExpressionEvaluator.evaluateExpression("qty * unit_price", SAMPLE_ORDERS.getFirst(), Map.of());
        assertNotNull(evalVal);
        assertEquals(0, new BigDecimal("255.0").compareTo(ReportExpressionEvaluator.toNumericOrNull(evalVal)));

        // Build chart specs covering all 16 2D + 6 3D chart types
        List<ReportChart> allCharts = java.util.Arrays.stream(ReportChartType.values())
                .map(type -> new ReportChart(
                        "ch-" + type.name().toLowerCase(),
                        type.name() + " Chart",
                        "Test " + type.name(),
                        type,
                        null,
                        null,
                        null,
                        type == ReportChartType.SCATTER || type == ReportChartType.BUBBLE
                                || type == ReportChartType.SCATTER_3D || type == ReportChartType.LINE_3D
                                ? "qty"
                                : "region",
                        type == ReportChartType.SURFACE_3D || type == ReportChartType.HEATMAP
                                || type == ReportChartType.STACKED_BAR_3D || type == ReportChartType.SCATTER_3D
                                ? "quarter"
                                : null,
                        type == ReportChartType.RADAR || type == ReportChartType.STACKED_BAR
                                || type == ReportChartType.BAR_3D || type == ReportChartType.STACKED_BAR_3D
                                ? List.of("qty", "lineTotal")
                                : List.of("lineTotal"),
                        type == ReportChartType.SCATTER_3D || type == ReportChartType.LINE_3D ? "unit_price" : null,
                        type == ReportChartType.GAUGE ? ReportAggregateType.AVG : ReportAggregateType.SUM,
                        "X",
                        "Y",
                        "Z",
                        600,
                        320,
                        true,
                        true,
                        List.of("#2563eb", "#059669", "#d97706"),
                        28.0,
                        40.0,
                        Map.of("min", 0, "max", 2000)))
                .toList();

        ReportDefinition report = new ReportDefinition(
                "comprehensive-test",
                "Regional Sales Comprehensive Report",
                "Grouped by region and quarter",
                "Tests all chart types and export formats",
                SALES_DS,
                ORDERS_TABLE,
                Map.of(),
                null,
                new ReportPageSetup("A4", "LANDSCAPE", 14.0, 12.0, 14.0, 12.0, "EXECUTIVE", "#1d4ed8", "SANS"),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                List.of(
                        new ReportColumn("region", "Region", null, ReportValueFormat.TEXT, "$", null, "LEFT", null, true, "NONE", null, ReportAggregateType.COUNT),
                        new ReportColumn("quarter", "Quarter", null, ReportValueFormat.TEXT, "$", null, "CENTER", null, true, "NONE", null, ReportAggregateType.NONE),
                        new ReportColumn("product", "Product", null, ReportValueFormat.TEXT, "$", null, "LEFT", null, true, "ASC", 1, ReportAggregateType.NONE),
                        new ReportColumn("qty", "Qty", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM),
                        new ReportColumn("unit_price", "Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", null, true, "NONE", null, ReportAggregateType.AVG),
                        new ReportColumn("lineTotal", "Line Total", "qty * unit_price", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM)),
                List.of(
                        new ReportBreakpoint(
                                "bp-region", "region", "Region", "ASC",
                                true, "{{label}}: {{value}} ({{count}})",
                                true, "Subtotal — {{value}}",
                                false, false, true, false,
                                List.of(new ReportSummaryMetric("m-reg", "Total", "lineTotal", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null)),
                                null)),
                List.of(
                        new ReportSection("sec-title", ReportSectionType.TITLE_BANNER, ReportSectionPlacement.REPORT_HEADER, "{{report.title}}", "{{report.subtitle}}", null, null, null, null, null, List.of(), List.of(), List.of(), false, false, true, Map.of()),
                        new ReportSection("sec-md", ReportSectionType.RICH_TEXT, ReportSectionPlacement.REPORT_HEADER, "Summary", null, "Evaluated **{{rowCount}}** rows totaling **{{agg:SUM(lineTotal)}}**.", null, null, null, null, List.of(), List.of(), List.of(), false, false, true, Map.of()),
                        new ReportSection("sec-detail", ReportSectionType.DETAIL_TABLE, ReportSectionPlacement.BODY, "Order Detail", null, null, null, null, null, null, List.of(), List.of(), List.of(), false, false, true, Map.of()),
                        new ReportSection("sec-charts", ReportSectionType.CHART, ReportSectionPlacement.BODY, "All 2D & 3D Charts", null, null, null, null, null, null, allCharts.stream().map(ReportChart::id).toList(), List.of(), List.of(), false, false, true, Map.of()),
                        new ReportSection("sec-targets", ReportSectionType.SUB_DATASET_TABLE, ReportSectionPlacement.REPORT_FOOTER, "Regional Targets", null, null, SALES_DS, "Targets", null, null, List.of(), List.of(), List.of(), false, false, true, Map.of())),
                allCharts,
                new ReportSummaryBar(true, "Grand Totals", "BOTH", true, List.of(
                        new ReportSummaryMetric("g-rows", "Orders", "region", ReportAggregateType.COUNT, ReportValueFormat.INTEGER, "$", 0, null, null, null),
                        new ReportSummaryMetric("g-rev", "Revenue", "lineTotal", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null)),
                        null),
                Map.of(),
                "2026-04-10T00:00:00Z",
                "2026-04-10T00:00:00Z");

        EvaluatedReport evaluated = exportService.preview(report, Map.of(), null, false);
        assertEquals(5, evaluated.totalRowCount());
        assertEquals(3, evaluated.groups().size()); // East, North, South
        assertEquals(ReportChartType.values().length, evaluated.charts().size());

        // Validate every single 2D and 3D chart renders a valid opaque non-empty PNG and Plotly spec
        for (ReportChartType type : ReportChartType.values()) {
            String chartId = "ch-" + type.name().toLowerCase();
            EvaluatedReport.EvaluatedChart ch = evaluated.charts().get(chartId);
            assertNotNull(ch, "Missing evaluated chart for " + type);
            assertNotNull(ch.plotlySpec(), "Missing plotlySpec for " + type);
            byte[] png = ReportChartRenderer.renderPng(ch, false);
            assertTrue(png.length > 500, "PNG too small for " + type);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
            assertNotNull(img, "Unreadable PNG for " + type);
            assertTrue(img.getWidth() > 100 && img.getHeight() > 100);
            assertFalse(img.getColorModel().hasAlpha(), "Expected opaque RGB PNG for " + type);
            int nonWhiteCenter = countNonWhiteCenterPixels(img);
            assertTrue(nonWhiteCenter >= 300,
                    "Expected visible plot content in center of " + type + ", got nonWhiteCenter=" + nonWhiteCenter);
            if (type == ReportChartType.BAR_3D || type == ReportChartType.STACKED_BAR_3D || type == ReportChartType.PIE_3D) {
                assertSolidOutwardMesh3DSpec(ch.plotlySpec(), type);
            }
            if (type.is3D()) {
                assertAligned3DChartSpec(ch);
            }
        }

        // Validate PDF export via PDFBox: text, all 22 chart images drawn cleanly within page bounds, no SMask
        ReportExportService.RenderedReport pdfOut = exportService.render(evaluated, ReportOutputFormat.PDF, ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.PDF));
        assertTrue(pdfOut.bytes().length > 2000);
        try (PDDocument doc = Loader.loadPDF(pdfOut.bytes())) {
            assertTrue(doc.getNumberOfPages() >= 1);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String pdfText = stripper.getText(doc);
            assertTrue(pdfText.contains("Regional Sales Comprehensive Report"));
            assertTrue(pdfText.contains("North"));
            assertTrue(pdfText.contains("Regional Targets"));
            assertTrue(pdfText.contains("Page 1 of"), "PDF export should render dynamic page numbers");
            assertEquals(ReportChartType.values().length, countValidPdfDrawnImages(doc));
        }

        // Validate DOCX export via Apache POI XWPFDocument & strict OOXML XML validation
        ReportExportService.RenderedReport docxOut = exportService.render(evaluated, ReportOutputFormat.DOCX, ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.DOCX));
        try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(docxOut.bytes()))) {
            assertFalse(docx.getParagraphs().isEmpty());
            assertFalse(docx.getTables().isEmpty());
            assertEquals(ReportChartType.values().length, docx.getAllPictures().size());
        }
        assertValidDocxOoxml(docxOut.bytes());

        // Validate Word .doc MHTML export
        ReportExportService.RenderedReport docOut = exportService.render(evaluated, ReportOutputFormat.DOC, ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.DOC));
        String docStr = new String(docOut.bytes(), StandardCharsets.UTF_8);
        assertTrue(docStr.contains("MIME-Version: 1.0"));
        assertTrue(docStr.contains("multipart/related"));
        assertTrue(docStr.contains("Regional Sales Comprehensive Report"));
        assertTrue(docStr.contains("mso-field-code:\" PAGE \""), "DOC export should preserve Word PAGE field");
        assertTrue(docStr.contains("mso-field-code:\" NUMPAGES \""), "DOC export should preserve Word NUMPAGES field");

        // Validate HTML export (with embedded Plotly)
        ReportExportService.RenderedReport htmlOut = exportService.render(evaluated, ReportOutputFormat.HTML, new ReportExportService.ExportOptions(true, true, "/vendor/plotly.min.js", true));
        String htmlStr = new String(htmlOut.bytes(), StandardCharsets.UTF_8);
        assertTrue(htmlStr.contains("Plotly.newPlot"));
        assertTrue(htmlStr.contains("Regional Sales Comprehensive Report"));
        assertTrue(htmlStr.contains("data-plotly-spec="));
        assertTrue(htmlStr.contains("theme-executive"));
        assertFalse(htmlStr.contains("{{page}}"), "HTML export must omit unresolved {{page}} tokens");
        assertFalse(htmlStr.contains("{{pages}}"), "HTML export must omit unresolved {{pages}} tokens");
        assertFalse(htmlStr.contains("Page 1 of 1"), "HTML export should omit static 'Page 1 of 1' placeholder");
    }

    @Test
    void htmlPageTokenStrippingHandlesStandaloneAndCompoundFooterStrings() {
        assertEquals("", ReportHtmlExporter.stripPageTokensForHtml("Page {{page}} of {{pages}}"));
        assertEquals("Summary", ReportHtmlExporter.stripPageTokensForHtml("Summary · Page {{page}} of {{pages}}"));
        assertEquals("Confidential", ReportHtmlExporter.stripPageTokensForHtml("Page {{page}} / {{pages}} | Confidential"));
        assertEquals("Totals · Confidential", ReportHtmlExporter.stripPageTokensForHtml("Totals · Page {{page}} of {{pages}} · Confidential"));
        assertEquals("2026-Q2 / 2026-Q3 · Overview", ReportHtmlExporter.stripPageTokensForHtml("2026-Q2 / 2026-Q3 · Overview"));
    }

    @Test
    void all6ThreeDChartTypesAlignAxisMappingAndCameraWithStaticRenderer() throws Exception {
        ReportCatalog catalog = new ReportCatalog();
        ReportService service = new ReportService("orient-cell", catalog);
        DataProviderRegistry registry = createSampleRegistry(service);
        service.setProviderRegistry(registry);
        ReportExecutionEngine engine = new ReportExecutionEngine(registry, null);
        ReportExportService exportService = new ReportExportService(engine);

        List<ReportChart> charts3D = List.of(
                new ReportChart("d-bar3d", "3D Bar", null, ReportChartType.BAR_3D, null, null, null,
                        "region", null, List.of("qty", "lineTotal"), null, ReportAggregateType.SUM,
                        "Region", "Amount", "Metric", 640, 360, true, false, List.of(), 26.0, 38.0, Map.of()),
                new ReportChart("d-stacked3d", "3D Stacked", null, ReportChartType.STACKED_BAR_3D, null, null, null,
                        "region", null, List.of("qty", "lineTotal"), null, ReportAggregateType.SUM,
                        "Region", "Amount", "Metric", 640, 360, true, false, List.of(), 26.0, 38.0, Map.of()),
                new ReportChart("d-pie3d", "3D Pie", null, ReportChartType.PIE_3D, null, null, null,
                        "region", null, List.of("lineTotal"), null, ReportAggregateType.SUM,
                        null, null, null, 640, 360, true, true, List.of(), 32.0, 42.0, Map.of()),
                new ReportChart("d-surface3d", "3D Surface", null, ReportChartType.SURFACE_3D, null, null, null,
                        "region", "quarter", List.of("lineTotal"), null, ReportAggregateType.SUM,
                        "Region", "Quarter", "Revenue ($)", 640, 360, true, false, List.of(), 34.0, 42.0, Map.of()),
                new ReportChart("d-scatter3d", "3D Scatter", null, ReportChartType.SCATTER_3D, null, null, null,
                        "qty", "region", List.of("unit_price"), "lineTotal", ReportAggregateType.NONE,
                        "Qty", "Unit Price ($)", "Line Total ($)", 640, 360, true, false, List.of(), 28.0, 45.0, Map.of()),
                new ReportChart("d-line3d", "3D Line", null, ReportChartType.LINE_3D, null, null, null,
                        "id", null, List.of("qty"), "lineTotal", ReportAggregateType.NONE,
                        "Order ID", "Quantity", "Line Total ($)", 640, 360, false, false, List.of(), 28.0, 42.0, Map.of()));

        ReportDefinition report = new ReportDefinition(
                "orient-test", "3D Orientation Parity", null, null,
                SALES_DS, ORDERS_TABLE, Map.of(), null,
                ReportPageSetup.defaults(), ReportBand.defaultHeader(), ReportBand.defaultFooter(),
                List.of(
                        new ReportColumn("id", "ID", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", null, true, "ASC", 1, ReportAggregateType.NONE),
                        new ReportColumn("region", "Region", null, ReportValueFormat.TEXT, "$", null, "LEFT", null, true, "NONE", null, ReportAggregateType.NONE),
                        new ReportColumn("quarter", "Quarter", null, ReportValueFormat.TEXT, "$", null, "CENTER", null, true, "NONE", null, ReportAggregateType.NONE),
                        new ReportColumn("qty", "Qty", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM),
                        new ReportColumn("unit_price", "Price", null, ReportValueFormat.CURRENCY, "$", 2, "RIGHT", null, true, "NONE", null, ReportAggregateType.AVG),
                        new ReportColumn("lineTotal", "Total", "qty * unit_price", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM)),
                List.of(),
                List.of(new ReportSection("sec-3d", ReportSectionType.CHART, ReportSectionPlacement.BODY, "Charts", null, null,
                        null, null, null, null, charts3D.stream().map(ReportChart::id).toList(), List.of(), List.of(), false, false, true, Map.of())),
                charts3D,
                ReportSummaryBar.disabled(),
                Map.of(), "2026-04-10T00:00:00Z", "2026-04-10T00:00:00Z");

        EvaluatedReport evaluated = exportService.preview(report, Map.of(), null, false);
        for (ReportChart cfg : charts3D) {
            EvaluatedReport.EvaluatedChart ch = evaluated.charts().get(cfg.id());
            assertNotNull(ch);
            assertAligned3DChartSpec(ch);
            byte[] png = Report3DChartRenderer.renderPng(ch, false);
            assertTrue(png.length > 500);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
            assertNotNull(img);
            assertTrue(countNonWhiteCenterPixels(img) >= 300);
        }
    }

    @Test
    void evaluatedReportExposesSourceFilterableFieldsAndPreservesSamplesAcrossRuntimeFilter() throws Exception {
        ReportCatalog catalog = new ReportCatalog();
        ReportService service = new ReportService("test-site", catalog);
        DataProviderRegistry registry = createSampleRegistry(service);
        service.setProviderRegistry(registry);

        ReportDefinition report = new ReportDefinition(
                "filter-fields-rpt",
                "Filter Fields Test",
                null,
                null,
                SALES_DS,
                ORDERS_TABLE,
                Map.of(),
                null,
                ReportPageSetup.defaults(),
                ReportBand.defaultHeader(),
                ReportBand.defaultFooter(),
                List.of(
                        new ReportColumn("region", "Sales Region", null, ReportValueFormat.TEXT, "$", null, "LEFT", null, true, "NONE", null, ReportAggregateType.NONE),
                        new ReportColumn("qty", "Quantity", null, ReportValueFormat.INTEGER, "$", 0, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM),
                        new ReportColumn("lineValue", "Line Value", "qty * unit_price", ReportValueFormat.CURRENCY, "$", 2, "RIGHT", null, true, "NONE", null, ReportAggregateType.SUM)),
                List.of(),
                List.of(),
                List.of(),
                ReportSummaryBar.disabled(),
                Map.of(),
                null,
                null);

        ReportExportService exportService = new ReportExportService(new ReportExecutionEngine(registry, null));
        EvaluatedReport unfiltered = exportService.preview(report, Map.of(), null, false);
        List<EvaluatedReport.FilterableField> fields = unfiltered.filterFields();
        assertFalse(fields.isEmpty());

        Map<String, EvaluatedReport.FilterableField> byName = new java.util.LinkedHashMap<>();
        fields.forEach(f -> byName.put(f.name(), f));
        assertTrue(byName.containsKey("region"));
        assertTrue(byName.containsKey("qty"));
        assertTrue(byName.containsKey("id"), "Expected omitted source column 'id'");
        assertTrue(byName.containsKey("active"), "Expected omitted source column 'active'");
        assertFalse(byName.containsKey("lineValue"), "Computed column must be excluded from filterFields");

        EvaluatedReport.FilterableField regionField = byName.get("region");
        assertEquals("Sales Region", regionField.label());
        assertEquals("STRING", regionField.dataType());
        assertEquals(List.of("East", "North", "South"), regionField.sampleValues());

        assertEquals("INTEGER", byName.get("qty").dataType());
        assertEquals(List.of("10", "12", "15", "20", "30"), byName.get("qty").sampleValues());
        assertEquals("BOOLEAN", byName.get("active").dataType());
        assertEquals(List.of("false", "true"), byName.get("active").sampleValues());

        // Narrow to zero rows via runtime filter -> pre-runtime-filter sample values must be retained
        EvaluatedReport emptyFiltered = exportService.preview(report, Map.of(), "region = 'Nowhere'", false);
        assertEquals(0, emptyFiltered.totalRowCount());
        EvaluatedReport.FilterableField regionAfterFilter = emptyFiltered.filterFields().stream()
                .filter(f -> "region".equals(f.name()))
                .findFirst()
                .orElseThrow();
        assertEquals(List.of("East", "North", "South"), regionAfterFilter.sampleValues());
    }

    private static DataProviderRegistry createSampleRegistry(ReportService reportService) {
        DataProviderRegistry registry = new DataProviderRegistry();
        registry.register(new ReportGridDataProvider(reportService));
        registry.register(new GridDataProvider() {
            @Override
            public String sourceKind() {
                return "MOCK_SQL";
            }

            @Override
            public boolean supportsDatasource(String datasourceId) {
                return SALES_DS.equalsIgnoreCase(datasourceId);
            }

            @Override
            public List<String> listTables(String datasourceId) {
                return List.of(ORDERS_TABLE, "Targets");
            }

            @Override
            public TableMetadata inspectTable(String datasourceId, String tableName) {
                if ("Targets".equalsIgnoreCase(tableName)) {
                    return new TableMetadata(SALES_DS, "Targets", "TABLE", List.of("region"), List.of(
                            new ColumnMetadata("region", "STRING", DatasheetType.STRING, false, true, false, 64, null),
                            new ColumnMetadata("target_usd", "DECIMAL", DatasheetType.DECIMAL, false, false, false, null, null)),
                            List.of(), true);
                }
                return new TableMetadata(SALES_DS, ORDERS_TABLE, "TABLE", List.of("id"), List.of(
                        new ColumnMetadata("id", "INTEGER", DatasheetType.INTEGER, false, true, false, null, null),
                        new ColumnMetadata("region", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                        new ColumnMetadata("quarter", "STRING", DatasheetType.STRING, false, false, false, 16, null),
                        new ColumnMetadata("product", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                        new ColumnMetadata("qty", "INTEGER", DatasheetType.INTEGER, false, false, false, null, null),
                        new ColumnMetadata("unit_price", "DECIMAL", DatasheetType.DECIMAL, false, false, false, null, null),
                        new ColumnMetadata("active", "BOOLEAN", DatasheetType.BOOLEAN, false, false, false, null, null)),
                        List.of(), true);
            }

            @Override
            public QueryResult listRows(String datasourceId, String tableName, Map<String, String> queryParams, int limit, int offset, String sortBy, String sortDir) {
                boolean isTargets = "Targets".equalsIgnoreCase(tableName);
                List<Map<String, Object>> rows = isTargets ? SAMPLE_TARGETS : SAMPLE_ORDERS;
                List<String> cols = isTargets
                        ? List.of("region", "target_usd")
                        : List.of("id", "region", "quarter", "product", "qty", "unit_price", "active");
                return new QueryResult(cols, rows);
            }

            @Override
            public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
                return Optional.empty();
            }

            @Override
            public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int updateRow(String datasourceId, String tableName, String primaryKey, Map<String, Object> updates, String methodOverride, String txId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
                throw new UnsupportedOperationException();
            }
        });
        assertEquals("reports", SiteUri.REPORTS_SEGMENT);
        return registry;
    }

    private static int countNonWhiteCenterPixels(BufferedImage img) {
        int x0 = img.getWidth() / 6;
        int x1 = (img.getWidth() * 5) / 6;
        int y0 = img.getHeight() / 5;
        int y1 = (img.getHeight() * 4) / 5;
        int count = 0;
        for (int y = y0; y < y1; y += 2) {
            for (int x = x0; x < x1; x += 2) {
                int rgb = img.getRGB(x, y) & 0x00FFFFFF;
                if (rgb != 0xFFFFFF) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int countValidPdfDrawnImages(PDDocument doc) throws IOException {
        int total = 0;
        for (PDPage page : doc.getPages()) {
            PDRectangle mb = page.getMediaBox();
            int[] pageCount = {0};
            new PDFGraphicsStreamEngine(page) {
                @Override
                public void drawImage(PDImage img) throws IOException {
                    if (img instanceof PDImageXObject ximg) {
                        assertNull(ximg.getSoftMask(), "Expected opaque RGB chart image without SMask in PDF");
                    }
                    Matrix m = getGraphicsState().getCurrentTransformationMatrix();
                    float w = Math.abs(m.getScalingFactorX());
                    float h = Math.abs(m.getScalingFactorY());
                    float x = m.getTranslateX();
                    float y = m.getTranslateY();
                    assertTrue(w > 40f && h > 20f, "Degenerate drawn image size: " + w + "x" + h);
                    assertTrue(x >= -0.5f && y >= -0.5f
                                    && x + w <= mb.getWidth() + 0.5f
                                    && y + h <= mb.getHeight() + 0.5f,
                            "Chart drawn outside page bounds: (" + x + "," + y + " " + w + "x" + h + ")");
                    pageCount[0]++;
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
            total += pageCount[0];
        }
        return total;
    }

    private static void assertValidDocxOoxml(byte[] docxBytes) throws Exception {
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
        assertNotNull(stylesXml, "DOCX missing word/styles.xml");
        assertNotNull(docXml, "DOCX missing word/document.xml");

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
        assertEquals("sectPr", lastElem.getLocalName(), "Expected <w:sectPr> as final element of <w:body>");

        NodeList tcs = dom.getElementsByTagNameNS("*", "tc");
        for (int i = 0; i < tcs.getLength(); i++) {
            assertTrue(countDirectChildren((Element) tcs.item(i), "tcPr") <= 1, "Duplicate <w:tcPr> inside <w:tc>");
        }
        NodeList ps = dom.getElementsByTagNameNS("*", "p");
        for (int i = 0; i < ps.getLength(); i++) {
            assertTrue(countDirectChildren((Element) ps.item(i), "pPr") <= 1, "Duplicate <w:pPr> inside <w:p>");
        }
        NodeList shds = dom.getElementsByTagNameNS("*", "shd");
        for (int i = 0; i < shds.getLength(); i++) {
            Element shd = (Element) shds.item(i);
            assertFalse(shd.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val").isBlank()
                    && shd.getAttribute("w:val").isBlank(), "<w:shd> missing w:val");
        }
        NodeList tbls = dom.getElementsByTagNameNS("*", "tbl");
        for (int i = 0; i < tbls.getLength(); i++) {
            Element tbl = (Element) tbls.item(i);
            assertEquals(1, countDirectChildren(tbl, "tblGrid"), "Every <w:tbl> must have a <w:tblGrid>");
            assertTrue(tbl.getElementsByTagNameNS("*", "tblLayout").getLength() >= 1);
            assertTrue(tbl.getElementsByTagNameNS("*", "tblW").getLength() >= 1);
        }

        Set<Long> docPrIds = new HashSet<>();
        NodeList docPrs = dom.getElementsByTagNameNS("*", "docPr");
        for (int i = 0; i < docPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) docPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1, "Expected positive docPr id, got " + id);
            assertTrue(docPrIds.add(id), "Duplicate docPr id: " + id);
        }
        Set<Long> cNvPrIds = new HashSet<>();
        NodeList cNvPrs = dom.getElementsByTagNameNS("*", "cNvPr");
        for (int i = 0; i < cNvPrs.getLength(); i++) {
            long id = Long.parseLong(((Element) cNvPrs.item(i)).getAttribute("id"));
            assertTrue(id >= 1, "Expected positive cNvPr id, got " + id);
            assertTrue(cNvPrIds.add(id), "Duplicate cNvPr id: " + id);
        }
    }

    private static void assertSolidOutwardMesh3DSpec(Map<String, Object> spec, ReportChartType type) {
        List<?> data = assertInstanceOf(List.class, spec.get("data"));
        int meshCount = 0;
        for (Object item : data) {
            Map<?, ?> trace = assertInstanceOf(Map.class, item);
            if (!"mesh3d".equals(trace.get("type"))) {
                continue;
            }
            meshCount++;
            assertEquals(1.0, ((Number) trace.get("opacity")).doubleValue(), 1e-6,
                    type + " mesh3d must use opaque opacity=1.0 so WebGL depth buffer prevents inside-out rendering");
            if (type == ReportChartType.BAR_3D || type == ReportChartType.STACKED_BAR_3D) {
                List<?> xs = (List<?>) trace.get("x");
                List<?> ys = (List<?>) trace.get("y");
                List<?> zs = (List<?>) trace.get("z");
                List<?> is = (List<?>) trace.get("i");
                List<?> js = (List<?>) trace.get("j");
                List<?> ks = (List<?>) trace.get("k");
                assertTrue(xs.size() >= 8 && xs.size() % 8 == 0);
                assertEquals((xs.size() / 8) * 12, is.size());
                int cuboids = xs.size() / 8;
                for (int c = 0; c < cuboids; c++) {
                    int vBase = c * 8;
                    double cx = 0;
                    double cy = 0;
                    double cz = 0;
                    for (int v = 0; v < 8; v++) {
                        cx += ((Number) xs.get(vBase + v)).doubleValue();
                        cy += ((Number) ys.get(vBase + v)).doubleValue();
                        cz += ((Number) zs.get(vBase + v)).doubleValue();
                    }
                    cx /= 8.0;
                    cy /= 8.0;
                    cz /= 8.0;
                    for (int t = 0; t < 12; t++) {
                        int triIdx = c * 12 + t;
                        int i0 = ((Number) is.get(triIdx)).intValue();
                        int i1 = ((Number) js.get(triIdx)).intValue();
                        int i2 = ((Number) ks.get(triIdx)).intValue();
                        double x0 = ((Number) xs.get(i0)).doubleValue();
                        double y0 = ((Number) ys.get(i0)).doubleValue();
                        double z0 = ((Number) zs.get(i0)).doubleValue();
                        double ux = ((Number) xs.get(i1)).doubleValue() - x0;
                        double uy = ((Number) ys.get(i1)).doubleValue() - y0;
                        double uz = ((Number) zs.get(i1)).doubleValue() - z0;
                        double vx = ((Number) xs.get(i2)).doubleValue() - x0;
                        double vy = ((Number) ys.get(i2)).doubleValue() - y0;
                        double vz = ((Number) zs.get(i2)).doubleValue() - z0;
                        double nx = uy * vz - uz * vy;
                        double ny = uz * vx - ux * vz;
                        double nz = ux * vy - uy * vx;
                        double fcx = (x0 + ((Number) xs.get(i1)).doubleValue() + ((Number) xs.get(i2)).doubleValue()) / 3.0;
                        double fcy = (y0 + ((Number) ys.get(i1)).doubleValue() + ((Number) ys.get(i2)).doubleValue()) / 3.0;
                        double fcz = (z0 + ((Number) zs.get(i1)).doubleValue() + ((Number) zs.get(i2)).doubleValue()) / 3.0;
                        double dot = nx * (fcx - cx) + ny * (fcy - cy) + nz * (fcz - cz);
                        assertTrue(dot > 0.0, type + " cuboid " + c + " triangle " + t + " has inward normal");
                    }
                }
            }
        }
        assertTrue(meshCount >= 1, "Expected mesh3d trace(s) for " + type);

        Map<?, ?> layout = (Map<?, ?>) spec.get("layout");
        Map<?, ?> scene = (Map<?, ?>) layout.get("scene");
        assertNotNull(scene);
        if (type == ReportChartType.BAR_3D || type == ReportChartType.STACKED_BAR_3D) {
            for (String axisKey : List.of("xaxis", "yaxis", "zaxis")) {
                Map<?, ?> axis = (Map<?, ?>) scene.get(axisKey);
                assertInstanceOf(Map.class, axis.get("title"),
                        axisKey + ".title must be Plotly v4 object with 'text'");
            }
        } else {
            assertEquals("manual", scene.get("aspectmode"));
            assertInstanceOf(Map.class, scene.get("aspectratio"));
        }
    }

    private static void assertAligned3DChartSpec(EvaluatedReport.EvaluatedChart ch) {
        ReportChart cfg = ch.chart();
        ReportChartType type = cfg.chartType();
        Map<String, Object> spec = ch.plotlySpec();
        Map<?, ?> layout = (Map<?, ?>) spec.get("layout");
        Map<?, ?> scene = (Map<?, ?>) layout.get("scene");
        assertNotNull(scene, type + " missing scene");
        Map<?, ?> camera = (Map<?, ?>) scene.get("camera");
        Map<?, ?> eye = (Map<?, ?>) camera.get("eye");
        double cx = ((Number) eye.get("x")).doubleValue();
        double cy = ((Number) eye.get("y")).doubleValue();
        double cz = ((Number) eye.get("z")).doubleValue();

        if (type == ReportChartType.PIE_3D) {
            double expectedEl = Math.toRadians(Math.clamp(
                    cfg.cameraElevation() == null ? 32.0 : cfg.cameraElevation(), 18.0, 60.0));
            assertEquals(0.0, cx, 1e-6, "PIE_3D camera must face straight front (+X right, angle 0 at 3 o'clock)");
            assertTrue(cy < 0.0 && cz > 0.0, "PIE_3D camera must view from (-Y, +Z)");
            assertEquals(Math.tan(expectedEl), cz / (-cy), 1e-4, "PIE_3D elevation tilt mismatch");
            return;
        }

        double expectedEl = Math.toRadians(Math.clamp(
                cfg.cameraElevation() == null ? 24.0 : cfg.cameraElevation(), 15.0, 55.0));
        double expectedAz = Math.toRadians(Math.clamp(
                cfg.cameraAzimuth() == null ? 36.0 : cfg.cameraAzimuth(), 18.0, 58.0));
        assertTrue(cx > 0.0 && cy < 0.0 && cz > 0.0,
                type + " camera must lie in (+X, -Y, +Z) octant so +X runs left-to-right like PDF/DOCX");
        assertEquals(Math.tan(expectedAz), cx / (-cy), 1e-4, type + " azimuth mismatch");
        assertEquals(Math.tan(expectedEl), cz / Math.hypot(cx, cy), 1e-4, type + " elevation mismatch");
        assertEquals("manual", scene.get("aspectmode"), type + " should fix stage aspectmode");
        assertInstanceOf(Map.class, scene.get("aspectratio"));

        Map<?, ?> xAxis = (Map<?, ?>) scene.get("xaxis");
        Map<?, ?> yAxis = (Map<?, ?>) scene.get("yaxis");
        Map<?, ?> zAxis = (Map<?, ?>) scene.get("zaxis");
        String xTitle = String.valueOf(((Map<?, ?>) xAxis.get("title")).get("text"));
        String yTitle = String.valueOf(((Map<?, ?>) yAxis.get("title")).get("text"));
        String zTitle = String.valueOf(((Map<?, ?>) zAxis.get("title")).get("text"));

        if (type == ReportChartType.SURFACE_3D) {
            assertEquals(cfg.xAxisLabel() == null ? "X" : cfg.xAxisLabel(), xTitle);
            assertEquals(cfg.yAxisLabel() == null ? "Y" : cfg.yAxisLabel(), yTitle);
            assertEquals(cfg.zAxisLabel() == null ? "Value" : cfg.zAxisLabel(), zTitle);
        } else if (type == ReportChartType.SCATTER_3D || type == ReportChartType.LINE_3D) {
            assertEquals(cfg.xAxisLabel() == null ? "X" : cfg.xAxisLabel(), xTitle);
            assertEquals(cfg.zAxisLabel() == null ? "Z" : cfg.zAxisLabel(), yTitle);
            assertEquals(cfg.yAxisLabel() == null ? "Y" : cfg.yAxisLabel(), zTitle);

            List<?> traces = (List<?>) spec.get("data");
            assertFalse(traces.isEmpty());
            List<Double> expectedX = ch.points3D().stream().map(EvaluatedReport.EvaluatedPoint3D::x).toList();
            List<Double> expectedYDepth = ch.points3D().stream().map(EvaluatedReport.EvaluatedPoint3D::z).toList();
            List<Double> expectedZVert = ch.points3D().stream().map(EvaluatedReport.EvaluatedPoint3D::y).toList();
            List<Double> actualX = new java.util.ArrayList<>();
            List<Double> actualY = new java.util.ArrayList<>();
            List<Double> actualZ = new java.util.ArrayList<>();
            for (Object item : traces) {
                Map<?, ?> tr = (Map<?, ?>) item;
                for (Object v : (List<?>) tr.get("x")) actualX.add(((Number) v).doubleValue());
                for (Object v : (List<?>) tr.get("y")) actualY.add(((Number) v).doubleValue());
                for (Object v : (List<?>) tr.get("z")) actualZ.add(((Number) v).doubleValue());
            }
            assertEquals(expectedX.size(), actualX.size());
            assertTrue(actualX.containsAll(expectedX) && expectedX.containsAll(actualX));
            assertTrue(actualY.containsAll(expectedYDepth) && expectedYDepth.containsAll(actualY),
                    type + " depth (Plotly y) must hold pt.z()");
            assertTrue(actualZ.containsAll(expectedZVert) && expectedZVert.containsAll(actualZ),
                    type + " vertical height (Plotly z) must hold pt.y()");
        } else if (type == ReportChartType.STACKED_BAR_3D) {
            assertEquals(List.of(-0.90, 0.90), yAxis.get("range"));
            assertEquals(Boolean.FALSE, yAxis.get("showticklabels"));
        }
    }

    private static int countDirectChildren(Element parent, String localName) {
        int count = 0;
        for (int i = 0; i < parent.getChildNodes().getLength(); i++) {
            Node n = parent.getChildNodes().item(i);
            if (n instanceof Element el && localName.equals(el.getLocalName())) {
                count++;
            }
        }
        return count;
    }

    @Test
    void bandedGridLayoutValidationConversionExecutionAndExports() throws Exception {
        // 1. Validate bounds and overlap checks on ReportGridBand
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new ReportGridBand("bad-bounds", true,
                        List.of(ReportGridTrack.defaultColumn(), ReportGridTrack.defaultColumn()),
                        List.of(ReportGridTrack.defaultRow()),
                        List.of(new ReportGridCell(0, 1, 1, 2, ReportGridCellType.LABEL,
                                null, "Wide", null, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, null, null, null, null, null, null, Map.of())),
                        null, null, false, null, false, false, true, false, 0, null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new ReportGridBand("bad-overlap", true,
                        List.of(ReportGridTrack.defaultColumn(), ReportGridTrack.defaultColumn()),
                        List.of(ReportGridTrack.defaultRow()),
                        List.of(
                                new ReportGridCell(0, 0, 1, 2, ReportGridCellType.LABEL,
                                        null, "First", null, null, null, null, null, null, null, null,
                                        null, null, null, null, null, null, null, null, null, null, null, null, Map.of()),
                                new ReportGridCell(0, 1, 1, 1, ReportGridCellType.LABEL,
                                        null, "Overlap", null, null, null, null, null, null, null, null,
                                        null, null, null, null, null, null, null, null, null, null, null, null, Map.of())),
                        null, null, false, null, false, false, true, false, 0, null));

        // 2. Auto-convert structured report to GRID and back to STRUCTURED
        ReportCatalog catalog = new ReportCatalog();
        ReportService service = new ReportService("grid-cell", catalog);
        DataProviderRegistry registry = createSampleRegistry(service);
        service.setProviderRegistry(registry);

        ReportDefinition structured = service.generateReportFromTable(
                "orders-grid", "Orders Grid Report", SALES_DS, ORDERS_TABLE, "region", true, false);
        ReportGridLayout convertedGrid = ReportGridLayoutConverter.fromStructured(structured);
        assertNotNull(convertedGrid.reportHeader());
        assertNotNull(convertedGrid.body());
        assertEquals(1, convertedGrid.breakSections().size());
        assertEquals("region", convertedGrid.breakSections().getFirst().fieldName());

        ReportDefinition roundTripSrc = structured.withGridLayout(convertedGrid).withDefinitionMode(ReportDefinitionMode.GRID);
        ReportGridLayoutConverter.ConversionResult back = ReportGridLayoutConverter.toStructured(roundTripSrc);
        assertEquals(ReportDefinitionMode.STRUCTURED, back.report().definitionMode());
        assertFalse(back.report().columns().isEmpty());
        assertEquals(1, back.report().breakpoints().size());

        // 3. Build explicit banded GRID report with 2-level break sections, expressions, aggregates, merged cells & chart
        ReportChart regChart = new ReportChart(
                "ch-region", "Sales by Region", null, ReportChartType.BAR,
                null, null, null, "region", null, List.of("qty"), null,
                ReportAggregateType.SUM, "Region", "Qty", null,
                560, 280, true, true, List.of("#1d4ed8"), 28.0, 40.0, Map.of());

        List<ReportGridTrack> cols4 = List.of(
                ReportGridTrack.columnFr(1.5),
                ReportGridTrack.columnFr(1.5),
                ReportGridTrack.columnFr(1.0),
                ReportGridTrack.columnFr(1.2));
        ReportGridBand rptHdr = new ReportGridBand("report-header", true, cols4,
                List.of(ReportGridTrack.defaultRow(), ReportGridTrack.defaultRow()),
                List.of(
                        new ReportGridCell(0, 0, 1, 4, ReportGridCellType.LABEL,
                                "Title", "{{report.title}}", null, null, null, null, null, null, null, null,
                                null, null, "LEFT", "MIDDLE", 16, "BOLD", "NORMAL", "#0f172a", "#eff6ff",
                                "BOTTOM", "#1d4ed8", 8, Map.of()),
                        new ReportGridCell(1, 0, 1, 2, ReportGridCellType.LABEL,
                                null, "Rows: {{rowCount}}", null, null, null, null, null, null, null, null,
                                null, null, "LEFT", "MIDDLE", 9, "NORMAL", "NORMAL", "#475569", null,
                                "NONE", null, 4, Map.of()),
                        new ReportGridCell(1, 2, 1, 2, ReportGridCellType.DIVIDER,
                                null, null, null, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, null, null, null,
                                "BOTTOM", "#cbd5e1", 2, Map.of())),
                null, null, false, null, false, false, true, false, 0, 4);
        ReportGridBand pgHdr = new ReportGridBand("page-header", true, cols4,
                List.of(ReportGridTrack.defaultRow()),
                List.of(
                        new ReportGridCell(0, 0, 1, 2, ReportGridCellType.LABEL, null, "Product", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 9, "BOLD", null, null, "#e2e8f0", "BOTTOM", "#94a3b8", 4, Map.of()),
                        new ReportGridCell(0, 2, 1, 1, ReportGridCellType.LABEL, null, "Qty", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 9, "BOLD", null, null, "#e2e8f0", "BOTTOM", "#94a3b8", 4, Map.of()),
                        new ReportGridCell(0, 3, 1, 1, ReportGridCellType.LABEL, null, "Line Total", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 9, "BOLD", null, null, "#e2e8f0", "BOTTOM", "#94a3b8", 4, Map.of())),
                null, null, false, null, false, false, true, true, 0, 0);
        ReportGridBand body = new ReportGridBand("body", true, cols4,
                List.of(ReportGridTrack.defaultRow()),
                List.of(
                        new ReportGridCell(0, 0, 1, 2, ReportGridCellType.FIELD, null, null, "product", null, null, ReportValueFormat.TEXT, null, null, null, null, null, null, "LEFT", "MIDDLE", 9, "NORMAL", null, null, null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 2, 1, 1, ReportGridCellType.FIELD, null, null, "qty", null, null, ReportValueFormat.INTEGER, null, 0, null, null, null, null, "RIGHT", "MIDDLE", 9, "NORMAL", null, null, null, "INHERIT", null, 4, Map.of()),
                        new ReportGridCell(0, 3, 1, 1, ReportGridCellType.EXPRESSION, null, null, null, "qty * unit_price", null, ReportValueFormat.CURRENCY, "$", 2, null, null, null, null, "RIGHT", "MIDDLE", 9, "NORMAL", null, null, null, "INHERIT", null, 4, Map.of())),
                null, "#cbd5e1", true, "#f8fafc", false, false, true, false, 0, 0);
        ReportGridBreakSection brkRegion = new ReportGridBreakSection(
                "brk-region", "region", "Region", "ASC", false, false, false, true,
                new ReportGridBand("brk-region-head", true, cols4, List.of(ReportGridTrack.defaultRow()),
                        List.of(new ReportGridCell(0, 0, 1, 4, ReportGridCellType.LABEL, null, "Region: {{group.value}} ({{group.count}})", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 10, "BOLD", null, "#1e3a8a", "#dbeafe", "TOP_BOTTOM", "#93c5fd", 5, Map.of())),
                        null, null, false, null, false, false, true, false, 0, 0),
                new ReportGridBand("brk-region-foot", true, cols4, List.of(ReportGridTrack.defaultRow()),
                        List.of(
                                new ReportGridCell(0, 0, 1, 2, ReportGridCellType.LABEL, null, "Subtotal {{group.value}}", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 9, "BOLD", null, null, "#f1f5f9", "TOP", "#94a3b8", 4, Map.of()),
                                new ReportGridCell(0, 2, 1, 1, ReportGridCellType.AGGREGATE, null, null, "qty", null, ReportAggregateType.SUM, ReportValueFormat.INTEGER, null, 0, null, null, null, null, "RIGHT", "MIDDLE", 9, "BOLD", null, null, "#f1f5f9", "TOP", "#94a3b8", 4, Map.of()),
                                new ReportGridCell(0, 3, 1, 1, ReportGridCellType.AGGREGATE, null, null, null, "qty * unit_price", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, null, null, null, null, "RIGHT", "MIDDLE", 9, "BOLD", null, null, "#f1f5f9", "TOP", "#94a3b8", 4, Map.of())),
                        null, null, false, null, false, false, true, false, 0, 0));
        ReportGridBreakSection brkQuarter = new ReportGridBreakSection(
                "brk-quarter", "quarter", "Quarter", "ASC", false, false, false, true,
                new ReportGridBand("brk-quarter-head", true, cols4, List.of(ReportGridTrack.defaultRow()),
                        List.of(new ReportGridCell(0, 0, 1, 4, ReportGridCellType.LABEL, null, "Quarter: {{group.value}}", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 9, "SEMIBOLD", "ITALIC", "#334155", "#f1f5f9", "NONE", null, 3, Map.of())),
                        null, null, false, null, false, false, true, false, 0, 0),
                new ReportGridBand("brk-quarter-foot", true, cols4, List.of(ReportGridTrack.defaultRow()),
                        List.of(new ReportGridCell(0, 0, 1, 4, ReportGridCellType.LABEL, null, "End Q {{group.value}}", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 8, "NORMAL", "ITALIC", "#64748b", null, "NONE", null, 2, Map.of())),
                        null, null, false, null, false, false, true, false, 0, 0));
        ReportGridBand rptFtr = new ReportGridBand("report-footer", true, cols4,
                List.of(ReportGridTrack.defaultRow(), ReportGridTrack.defaultRow()),
                List.of(
                        new ReportGridCell(0, 0, 1, 2, ReportGridCellType.LABEL, null, "Grand Total", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 10, "BOLD", null, null, "#e0e7ff", "ALL", "#6366f1", 5, Map.of()),
                        new ReportGridCell(0, 2, 1, 1, ReportGridCellType.AGGREGATE, null, null, "qty", null, ReportAggregateType.SUM, ReportValueFormat.INTEGER, null, 0, null, null, null, null, "RIGHT", "MIDDLE", 10, "BOLD", null, null, "#e0e7ff", "ALL", "#6366f1", 5, Map.of()),
                        new ReportGridCell(0, 3, 1, 1, ReportGridCellType.AGGREGATE, null, null, null, "qty * unit_price", ReportAggregateType.SUM, ReportValueFormat.CURRENCY, "$", 2, "Total: ", null, null, null, "RIGHT", "MIDDLE", 10, "BOLD", null, null, "#e0e7ff", "ALL", "#6366f1", 5, Map.of()),
                        new ReportGridCell(1, 0, 1, 4, ReportGridCellType.CHART, "Region Chart", null, null, null, null, null, null, null, null, null, "ch-region", null, "CENTER", "MIDDLE", null, null, null, null, null, "NONE", null, 4, Map.of())),
                null, null, false, null, false, false, true, false, 0, 4);
        ReportGridBand pgFtr = new ReportGridBand("page-footer", true,
                List.of(ReportGridTrack.defaultColumn(), ReportGridTrack.defaultColumn()),
                List.of(ReportGridTrack.defaultRow()),
                List.of(
                        new ReportGridCell(0, 0, 1, 1, ReportGridCellType.LABEL, null, "Datasheet Grid Report", null, null, null, null, null, null, null, null, null, null, "LEFT", "MIDDLE", 8, "NORMAL", null, "#64748b", null, "NONE", null, 2, Map.of()),
                        new ReportGridCell(0, 1, 1, 1, ReportGridCellType.PAGE_NUMBER, null, "Page {{page}} of {{pages}}", null, null, null, null, null, null, null, null, null, null, "RIGHT", "MIDDLE", 8, "NORMAL", null, "#64748b", null, "NONE", null, 2, Map.of())),
                null, null, false, null, false, false, true, true, 0, 0);

        ReportGridLayout layout = new ReportGridLayout(
                rptHdr, pgHdr, List.of(brkRegion, brkQuarter), body, pgFtr, rptFtr, Boolean.TRUE);
        ReportDefinition gridReport = new ReportDefinition(
                "multi-break-grid", "Multi-Break Grid Report", "2-level grouping", "Test grid mode",
                SALES_DS, ORDERS_TABLE, Map.of(), null,
                new ReportPageSetup("A4", "PORTRAIT", 14.0, 12.0, 14.0, 12.0, "EXECUTIVE", "#1d4ed8", "SANS"),
                ReportBand.defaultHeader(), ReportBand.defaultFooter(),
                List.of(), List.of(), List.of(), List.of(regChart),
                new ReportSummaryBar(false, "Grand Totals", "BOTTOM", false, List.of(), null),
                Map.of(), "2026-04-10T00:00:00Z", "2026-04-10T00:00:00Z",
                null, null, ReportDefinitionMode.GRID, layout);

        // 4. Persist and reload via ReportService + virtual datasource
        service.saveReport(gridReport);
        ReportDefinition loaded = service.getReport("multi-break-grid");
        assertEquals(ReportDefinitionMode.GRID, loaded.definitionMode());
        assertNotNull(loaded.gridLayout());
        assertEquals(2, loaded.gridLayout().breakSections().size());

        ReportGridDataProvider provider = new ReportGridDataProvider(service);
        QueryResult catRows = provider.listRows("reports", ReportSchemas.TABLE_REPORTS, Map.of(), 50, 0, null, null);
        assertTrue(catRows.getRows().stream().anyMatch(r ->
                "multi-break-grid".equals(r.get("id")) && "GRID".equals(r.get("definitionMode"))));
        QueryResult perReportRows = provider.listRows("report:multi-break-grid", ReportSchemas.TABLE_REPORT, Map.of(), 10, 0, null, null);
        assertEquals(1, perReportRows.getRows().size());
        assertEquals("GRID", perReportRows.getRows().getFirst().get("definitionMode"));

        // 5. Execute and verify 2-level groups & grand totals
        ReportExecutionEngine engine = new ReportExecutionEngine(registry, null);
        ReportExportService exportService = new ReportExportService(engine);
        EvaluatedReport evaluated = exportService.preview(loaded, Map.of(), null, false);
        assertNotNull(evaluated.evaluatedGrid());
        assertEquals(3, evaluated.evaluatedGrid().groups().size()); // East, North, South
        EvaluatedGridReport.EvaluatedGridGroup north = evaluated.evaluatedGrid().groups().stream()
                .filter(g -> "North".equals(g.displayValue())).findFirst().orElseThrow();
        assertEquals(2, north.subgroups().size()); // Q1, Q2
        assertTrue(evaluated.evaluatedGrid().reportFooter().cells().stream()
                .anyMatch(c -> c.formattedValue() != null && c.formattedValue().startsWith("Total: $")));

        // 6. Export HTML, PDF, DOCX (strict OOXML validation!), DOC, JSON
        String htmlStr = new String(exportService.render(evaluated, ReportOutputFormat.HTML,
                new ReportExportService.ExportOptions(true, true, "/vendor/plotly.min.js", true)).bytes(), StandardCharsets.UTF_8);
        assertTrue(htmlStr.contains("Multi-Break Grid Report"));
        assertTrue(htmlStr.contains("Plotly.newPlot"));
        assertFalse(htmlStr.contains("{{page}}"));

        byte[] pdfBytes = exportService.render(evaluated, ReportOutputFormat.PDF,
                ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.PDF)).bytes();
        try (PDDocument pdf = Loader.loadPDF(pdfBytes)) {
            assertTrue(pdf.getNumberOfPages() >= 1);
            String txt = new PDFTextStripper().getText(pdf);
            assertTrue(txt.contains("Multi-Break Grid Report"));
            assertTrue(txt.contains("Region: North"));
            assertTrue(txt.contains("Grand Total"));
            assertEquals(1, countValidPdfDrawnImages(pdf));
        }

        byte[] docxBytes = exportService.render(evaluated, ReportOutputFormat.DOCX,
                ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.DOCX)).bytes();
        try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            assertFalse(docx.getTables().isEmpty());
            assertEquals(1, docx.getAllPictures().size());
        }
        assertValidDocxOoxml(docxBytes);

        String docStr = new String(exportService.render(evaluated, ReportOutputFormat.DOC,
                ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.DOC)).bytes(), StandardCharsets.UTF_8);
        assertTrue(docStr.contains("MIME-Version: 1.0"));
        assertTrue(docStr.contains("Multi-Break Grid Report"));

        String jsonStr = new String(exportService.render(evaluated, ReportOutputFormat.JSON,
                ReportExportService.ExportOptions.defaultFor(ReportOutputFormat.JSON)).bytes(), StandardCharsets.UTF_8);
        assertTrue(jsonStr.contains("\"evaluatedGrid\""));
    }
}
