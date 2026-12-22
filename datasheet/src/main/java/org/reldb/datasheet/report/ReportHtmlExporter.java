package org.reldb.datasheet.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.util.HtmlXmlEscaper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Renders an {@link EvaluatedReport} to either interactive responsive HTML5 (with optional
 * embedded or linked Plotly.js 2D/3D hydration and HiDPI PNG fallbacks) or strict CSS 2.1 XHTML
 * tailored for OpenHTMLToPDF.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportHtmlExporter {

    public static final String PLOTLY_WEBJAR_RESOURCE =
            "META-INF/resources/webjars/plotly.js-dist-min/4.3.1/plotly.min.js";

    enum PageTokenMode {
        OMIT,
        PRINT_CSS,
        WORD_MHTML
    }

    private static final Pattern PAGE_PHRASE_PATTERN = Pattern.compile(
            "(?i)(?:\\b(?:page|p\\.)\\s*)?\\{\\{page}}(?:\\s*(?:of|/)\\s*\\{\\{pages}})?"
                    + "|(?:\\b(?:pages|total\\s+pages)\\s*:?\\s*)?\\{\\{pages}}");
    private static final Pattern DUPLICATE_SEPARATOR_PATTERN = Pattern.compile("\\s*([·|—–/\\-])\\s*\\1\\s*");
    private static final Pattern EDGE_SEPARATOR_PATTERN = Pattern.compile("^[\\s·|—–\\-/:,]+|[\\s·|—–\\-/:,]+$");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s{2,}");
    private static volatile String cachedPlotlyScript;
    private static volatile boolean plotlyScriptLoaded;

    public static byte[] renderHtmlBytes(
            EvaluatedReport evaluated,
            boolean interactive,
            boolean embedPlotlyScript,
            String plotlyScriptUrl) throws IOException {
        return renderHtml(evaluated, interactive, embedPlotlyScript, plotlyScriptUrl).getBytes(StandardCharsets.UTF_8);
    }

    public static String renderHtml(
            EvaluatedReport evaluated,
            boolean interactive,
            boolean embedPlotlyScript,
            String plotlyScriptUrl) throws IOException {
        return renderHtml(evaluated, interactive, embedPlotlyScript, plotlyScriptUrl, PageTokenMode.OMIT, null);
    }

    static String renderWordHtml(EvaluatedReport evaluated, Map<String, byte[]> renderedChartSink) throws IOException {
        return renderHtml(evaluated, false, false, null, PageTokenMode.WORD_MHTML, renderedChartSink);
    }

    private static String renderHtml(
            EvaluatedReport evaluated,
            boolean interactive,
            boolean embedPlotlyScript,
            String plotlyScriptUrl,
            PageTokenMode tokenMode,
            Map<String, byte[]> renderedChartSink) throws IOException {
        StringBuilder sb = new StringBuilder(16_384);
        ReportDefinition def = evaluated.report();
        ReportPageSetup ps = def.pageSetup() == null ? ReportPageSetup.defaults() : def.pageSetup();
        String accent = HtmlXmlEscaper.sanitizeHexColor(ps.effectiveAccentColor(), "#1d4ed8");
        String fontStack = resolveCssFontStack(ps.effectiveFontFamily());
        boolean hasCharts = !evaluated.charts().isEmpty();
        boolean darkThemeCharts = Boolean.TRUE.equals(def.properties().get("darkThemeCharts"));

        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\"/>\n");
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"/>\n");
        sb.append("<title>").append(esc(def.title())).append("</title>\n");
        sb.append("<style>\n");
        sb.append(buildPrintAndReportCss(ps, accent, fontStack, false));
        sb.append("\n</style>\n");
        if (interactive && hasCharts) {
            if (embedPlotlyScript) {
                String plotlyJs = loadBundledPlotlyScript();
                if (plotlyJs != null) {
                    sb.append("<script>").append(plotlyJs).append("</script>\n");
                }
            } else if (plotlyScriptUrl != null && !plotlyScriptUrl.isBlank()) {
                sb.append("<script src=\"").append(esc(plotlyScriptUrl)).append("\"></script>\n");
            }
        }
        sb.append("</head>\n<body class=\"rpt-body theme-").append(esc(ps.effectiveTheme().toLowerCase(Locale.ROOT))).append("\">\n");
        sb.append("<div class=\"rpt-sheet\">\n");

        if (evaluated.evaluatedGrid() != null) {
            appendGridReportHtml(sb, evaluated.evaluatedGrid(), interactive, false, darkThemeCharts, tokenMode, renderedChartSink);
        } else {
            appendHeaderBandHtml(sb, evaluated.resolvedHeader(), false, tokenMode);

            if (evaluated.truncated()) {
                sb.append("<div class=\"rpt-truncation-notice\">Showing the first ")
                        .append(evaluated.totalRowCount())
                        .append(" records (dataset exceeded report row limit).</div>\n");
            }

            if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                    && ("TOP".equalsIgnoreCase(evaluated.summaryBar().position())
                    || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                appendSummaryBarHtml(sb, evaluated.summaryBar());
            }

            for (EvaluatedReport.EvaluatedSection sec : evaluated.sections()) {
                appendSectionHtml(sb, evaluated, sec, interactive, false, darkThemeCharts, renderedChartSink);
            }

            if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                    && ("BOTTOM".equalsIgnoreCase(evaluated.summaryBar().position())
                    || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                appendSummaryBarHtml(sb, evaluated.summaryBar());
            }

            appendFooterBandHtml(sb, evaluated.resolvedFooter(), false, tokenMode);
        }
        sb.append("</div>\n");

        if (interactive && hasCharts) {
            sb.append("<script>\n");
            sb.append("(function(){\n");
            sb.append("  if (typeof window.Plotly === 'undefined') return;\n");
            sb.append("  var nodes = document.querySelectorAll('.rpt-plotly-chart[data-plotly-spec]');\n");
            sb.append("  for (var i = 0; i < nodes.length; i++) {\n");
            sb.append("    try {\n");
            sb.append("      var el = nodes[i];\n");
            sb.append("      var spec = JSON.parse(el.getAttribute('data-plotly-spec'));\n");
            sb.append("      var img = el.parentElement ? el.parentElement.querySelector('.rpt-chart-fallback-img') : null;\n");
            sb.append("      el.style.display = 'block';\n");
            sb.append("      window.Plotly.newPlot(el, spec.data || [], spec.layout || {}, spec.config || {responsive: true, displaylogo: false});\n");
            sb.append("      if (img) img.style.display = 'none';\n");
            sb.append("    } catch (e) {}\n");
            sb.append("  }\n");
            sb.append("})();\n");
            sb.append("</script>\n");
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /**
     * Generates strict XHTML + CSS 2.1 print layout tailored for OpenHTMLToPDF PDF generation.
     */
    public static String renderPrintXhtml(EvaluatedReport evaluated) throws IOException {
        StringBuilder sb = new StringBuilder(16_384);
        ReportDefinition def = evaluated.report();
        ReportPageSetup ps = def.pageSetup() == null ? ReportPageSetup.defaults() : def.pageSetup();
        String accent = HtmlXmlEscaper.sanitizeHexColor(ps.effectiveAccentColor(), "#1d4ed8");
        String fontStack = resolvePrintFontStack(ps.effectiveFontFamily());
        boolean darkThemeCharts = Boolean.TRUE.equals(def.properties().get("darkThemeCharts"));

        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<html xmlns=\"http://www.w3.org/1999/xhtml\">\n<head>\n");
        sb.append("<meta charset=\"UTF-8\"/>\n");
        sb.append("<title>").append(esc(def.title())).append("</title>\n");
        sb.append("<style>\n");
        sb.append(buildPrintAndReportCss(ps, accent, fontStack, true));
        sb.append("\n</style>\n</head>\n");
        sb.append("<body class=\"rpt-print-body theme-").append(esc(ps.effectiveTheme().toLowerCase(Locale.ROOT))).append("\">\n");

        if (evaluated.evaluatedGrid() != null) {
            appendGridReportHtml(sb, evaluated.evaluatedGrid(), false, true, darkThemeCharts, PageTokenMode.PRINT_CSS, null);
        } else {
            // Running page header & footer elements for OpenHTMLToPDF CSS Paged Media
            appendHeaderBandHtml(sb, evaluated.resolvedHeader(), true, PageTokenMode.PRINT_CSS);
            appendFooterBandHtml(sb, evaluated.resolvedFooter(), true, PageTokenMode.PRINT_CSS);

            if (evaluated.truncated()) {
                sb.append("<div class=\"rpt-truncation-notice\">Showing the first ")
                        .append(evaluated.totalRowCount())
                        .append(" records (dataset exceeded report row limit).</div>\n");
            }

            if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                    && ("TOP".equalsIgnoreCase(evaluated.summaryBar().position())
                    || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                appendSummaryBarHtml(sb, evaluated.summaryBar());
            }

            for (EvaluatedReport.EvaluatedSection sec : evaluated.sections()) {
                appendSectionHtml(sb, evaluated, sec, false, true, darkThemeCharts, null);
            }

            if (evaluated.summaryBar() != null && evaluated.summaryBar().enabled()
                    && ("BOTTOM".equalsIgnoreCase(evaluated.summaryBar().position())
                    || "BOTH".equalsIgnoreCase(evaluated.summaryBar().position()))) {
                appendSummaryBarHtml(sb, evaluated.summaryBar());
            }
        }

        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    public static String loadBundledPlotlyScript() {
        if (plotlyScriptLoaded) {
            return cachedPlotlyScript;
        }
        synchronized (ReportHtmlExporter.class) {
            if (plotlyScriptLoaded) {
                return cachedPlotlyScript;
            }
            try (InputStream is = ReportHtmlExporter.class.getClassLoader().getResourceAsStream(PLOTLY_WEBJAR_RESOURCE)) {
                cachedPlotlyScript = (is == null) ? null : new String(is.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                cachedPlotlyScript = null;
            }
            plotlyScriptLoaded = true;
            return cachedPlotlyScript;
        }
    }

    // ==================== HTML Section Rendering ====================

    private static void appendHeaderBandHtml(
            StringBuilder sb,
            EvaluatedReport.EvaluatedBand hdr,
            boolean printMode,
            PageTokenMode tokenMode) {
        if (hdr == null || !hdr.visible()) {
            return;
        }
        String left = renderBandTextHtml(hdr.leftText(), tokenMode);
        String center = renderBandTextHtml(hdr.centerText(), tokenMode);
        String right = renderBandTextHtml(hdr.rightText(), tokenMode);
        String styleAttr = buildBandInlineStyle(hdr.backgroundColor(), hdr.textColor());

        if (printMode) {
            sb.append("<div class=\"rpt-running-header\"").append(styleAttr).append(">");
            sb.append("<table class=\"rpt-band-table\"><tr>");
            sb.append("<td class=\"rpt-band-left\">").append(left).append("</td>");
            sb.append("<td class=\"rpt-band-center\">").append(center).append("</td>");
            sb.append("<td class=\"rpt-band-right\">").append(right).append("</td>");
            sb.append("</tr></table>");
            if (hdr.richContentHtml() != null && !hdr.richContentHtml().isBlank()) {
                sb.append("<div class=\"rpt-band-rich\">").append(hdr.richContentHtml()).append("</div>");
            }
            sb.append("</div>\n");
            return;
        }
        if (left.isEmpty() && center.isEmpty() && right.isEmpty()
                && (hdr.richContentHtml() == null || hdr.richContentHtml().isBlank())) {
            return;
        }
        sb.append("<header class=\"rpt-page-header\"").append(styleAttr).append(">");
        sb.append("<table class=\"rpt-band-table\"><tr>");
        sb.append("<td class=\"rpt-band-left\">").append(left).append("</td>");
        sb.append("<td class=\"rpt-band-center\">").append(center).append("</td>");
        sb.append("<td class=\"rpt-band-right\">").append(right).append("</td>");
        sb.append("</tr></table>");
        if (hdr.richContentHtml() != null && !hdr.richContentHtml().isBlank()) {
            sb.append("<div class=\"rpt-band-rich\">").append(hdr.richContentHtml()).append("</div>");
        }
        sb.append("</header>\n");
    }

    private static void appendFooterBandHtml(
            StringBuilder sb,
            EvaluatedReport.EvaluatedBand ftr,
            boolean printMode,
            PageTokenMode tokenMode) {
        if (ftr == null || !ftr.visible()) {
            return;
        }
        String left = renderBandTextHtml(ftr.leftText(), tokenMode);
        String center = renderBandTextHtml(ftr.centerText(), tokenMode);
        String right = renderBandTextHtml(ftr.rightText(), tokenMode);
        String styleAttr = buildBandInlineStyle(ftr.backgroundColor(), ftr.textColor());

        if (printMode) {
            sb.append("<div class=\"rpt-running-footer\"").append(styleAttr).append(">");
            sb.append("<table class=\"rpt-band-table\"><tr>");
            sb.append("<td class=\"rpt-band-left\">").append(left).append("</td>");
            sb.append("<td class=\"rpt-band-center\">").append(center).append("</td>");
            sb.append("<td class=\"rpt-band-right\">").append(right).append("</td>");
            sb.append("</tr></table>");
            if (ftr.richContentHtml() != null && !ftr.richContentHtml().isBlank()) {
                sb.append("<div class=\"rpt-band-rich\">").append(ftr.richContentHtml()).append("</div>");
            }
            sb.append("</div>\n");
            return;
        }
        if (left.isEmpty() && center.isEmpty() && right.isEmpty()
                && (ftr.richContentHtml() == null || ftr.richContentHtml().isBlank())) {
            return;
        }
        sb.append("<footer class=\"rpt-page-footer\"").append(styleAttr).append(">");
        sb.append("<table class=\"rpt-band-table\"><tr>");
        sb.append("<td class=\"rpt-band-left\">").append(left).append("</td>");
        sb.append("<td class=\"rpt-band-center\">").append(center).append("</td>");
        sb.append("<td class=\"rpt-band-right\">").append(right).append("</td>");
        sb.append("</tr></table>");
        if (ftr.richContentHtml() != null && !ftr.richContentHtml().isBlank()) {
            sb.append("<div class=\"rpt-band-rich\">").append(ftr.richContentHtml()).append("</div>");
        }
        sb.append("</footer>\n");
    }

    private static void appendSectionHtml(
            StringBuilder sb,
            EvaluatedReport evaluated,
            EvaluatedReport.EvaluatedSection evalSec,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            Map<String, byte[]> renderedChartSink) throws IOException {
        ReportSection sec = evalSec.section();
        if (sec.isPageBreakBefore() || sec.sectionType() == ReportSectionType.PAGE_BREAK) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
            if (sec.sectionType() == ReportSectionType.PAGE_BREAK) {
                return;
            }
        }
        if (sec.sectionType() == ReportSectionType.DIVIDER) {
            sb.append("<hr class=\"rpt-section-divider\"/>\n");
            return;
        }

        sb.append("<section class=\"rpt-section rpt-section-")
                .append(sec.sectionType().name().toLowerCase(Locale.ROOT)).append("\">\n");

        switch (sec.sectionType()) {
            case TITLE_BANNER -> {
                String bannerTitle = evalSec.resolvedTitle() != null ? evalSec.resolvedTitle() : evaluated.report().title();
                String bannerSub = evalSec.resolvedSubtitle() != null ? evalSec.resolvedSubtitle() : evaluated.report().subtitle();
                sb.append("<div class=\"rpt-title-banner\">");
                sb.append("<h1 class=\"rpt-title\">").append(esc(bannerTitle)).append("</h1>");
                if (bannerSub != null && !bannerSub.isBlank()) {
                    sb.append("<div class=\"rpt-subtitle\">").append(esc(bannerSub)).append("</div>");
                }
                if (evaluated.report().description() != null && !evaluated.report().description().isBlank()) {
                    sb.append("<p class=\"rpt-description\">").append(esc(evaluated.report().description())).append("</p>");
                }
                sb.append("</div>\n");
            }
            case KPI_SUMMARY_BAR -> {
                appendSectionHeading(sb, evalSec);
                appendKpiCardsHtml(sb, evalSec.metrics());
            }
            case RICH_TEXT -> {
                appendSectionHeading(sb, evalSec);
                if (evalSec.resolvedContentHtml() != null && !evalSec.resolvedContentHtml().isBlank()) {
                    sb.append("<div class=\"rpt-rich-text\">").append(evalSec.resolvedContentHtml()).append("</div>\n");
                }
            }
            case DETAIL_TABLE -> {
                appendSectionHeading(sb, evalSec);
                appendDetailSectionHtml(sb, evaluated);
            }
            case SUMMARY_TABLE, SUB_DATASET_TABLE -> {
                appendSectionHeading(sb, evalSec);
                appendFlatTableHtml(sb, evalSec.columns(), evalSec.rows(), evalSec.formattedSummaryTotals(),
                        sec.sectionType() == ReportSectionType.SUMMARY_TABLE ? "Summary Total" : "Section Total");
            }
            case CHART -> {
                appendSectionHeading(sb, evalSec);
                appendChartsGridHtml(sb, evalSec.charts(), interactive, printMode, darkThemeCharts, renderedChartSink);
            }
            default -> { }
        }

        sb.append("</section>\n");
        if (sec.isPageBreakAfter()) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
    }

    private static void appendSectionHeading(StringBuilder sb, EvaluatedReport.EvaluatedSection evalSec) {
        if (evalSec.resolvedTitle() != null && !evalSec.resolvedTitle().isBlank()) {
            sb.append("<div class=\"rpt-sec-head\">");
            sb.append("<h2 class=\"rpt-sec-title\">").append(esc(evalSec.resolvedTitle())).append("</h2>");
            if (evalSec.resolvedSubtitle() != null && !evalSec.resolvedSubtitle().isBlank()) {
                sb.append("<div class=\"rpt-sec-subtitle\">").append(esc(evalSec.resolvedSubtitle())).append("</div>");
            }
            sb.append("</div>\n");
        }
    }

    private static void appendKpiCardsHtml(StringBuilder sb, List<EvaluatedReport.EvaluatedMetric> metrics) {
        if (metrics == null || metrics.isEmpty()) {
            return;
        }
        int perRow = Math.min(4, metrics.size());
        double gapPct = perRow > 1 ? 2.0 : 0.0;
        double cellPct = (100.0 - (perRow - 1) * gapPct) / perRow;
        for (int rowStart = 0; rowStart < metrics.size(); rowStart += perRow) {
            sb.append("<table class=\"rpt-kpi-grid\"><tr>");
            for (int col = 0; col < perRow; col++) {
                if (col > 0) {
                    sb.append("<td class=\"rpt-kpi-gap\" style=\"width: ").append(gapPct).append("%;\"></td>");
                }
                int idx = rowStart + col;
                sb.append("<td class=\"rpt-kpi-cell\" style=\"width: ").append(cellPct).append("%;\">");
                if (idx < metrics.size()) {
                    EvaluatedReport.EvaluatedMetric m = metrics.get(idx);
                    String safeAccent = HtmlXmlEscaper.sanitizeHexColor(m.accentColor(), null);
                    String borderStyle = safeAccent != null
                            ? " style=\"border-top-color: " + esc(safeAccent) + ";\""
                            : "";
                    sb.append("<div class=\"rpt-kpi-card\"").append(borderStyle).append(">");
                    sb.append("<div class=\"rpt-kpi-label\">").append(esc(m.label())).append("</div>");
                    sb.append("<div class=\"rpt-kpi-value\">").append(esc(m.formattedValue())).append("</div>");
                    sb.append("</div>");
                }
                sb.append("</td>");
            }
            sb.append("</tr></table>\n");
        }
    }

    private static void appendDetailSectionHtml(StringBuilder sb, EvaluatedReport evaluated) {
        List<ReportColumn> visibleCols = evaluated.columns().stream().filter(ReportColumn::isVisible).toList();
        if (visibleCols.isEmpty()) {
            sb.append("<p class=\"rpt-empty\">No columns configured.</p>\n");
            return;
        }
        if (evaluated.flatRows().isEmpty()) {
            sb.append("<p class=\"rpt-empty\">No matching records.</p>\n");
            return;
        }
        if (evaluated.groups().isEmpty()) {
            appendFlatTableHtml(sb, visibleCols, evaluated.flatRows(),
                    evaluated.summaryBar() != null ? evaluated.summaryBar().formattedColumnAggregates() : Map.of(),
                    evaluated.summaryBar() != null ? evaluated.summaryBar().label() : "Totals");
            return;
        }
        for (int i = 0; i < evaluated.groups().size(); i++) {
            appendGroupHtml(sb, evaluated.groups().get(i), visibleCols, i == 0);
        }
    }

    private static void appendGroupHtml(
            StringBuilder sb,
            EvaluatedReport.EvaluatedGroup group,
            List<ReportColumn> visibleCols,
            boolean isFirstGroup) {
        ReportBreakpoint bp = group.breakpoint();
        if (bp.isPageBreakBefore() && !isFirstGroup) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
        String groupCls = "rpt-group rpt-group-lvl-" + group.level() + (bp.isKeepTogether() ? " rpt-keep-together" : "");
        sb.append("<div class=\"").append(groupCls).append("\">\n");

        if (bp.isShowGroupHeader()) {
            String safeBg = HtmlXmlEscaper.sanitizeHexColor(bp.backgroundColor(), null);
            String bgStyle = safeBg != null
                    ? " style=\"background-color: " + esc(safeBg) + ";\""
                    : "";
            sb.append("<div class=\"rpt-group-header\"").append(bgStyle).append(">");
            sb.append("<table class=\"rpt-bar-layout\"><tr>");
            sb.append("<td class=\"rpt-bar-left\"><span class=\"rpt-group-header-title\">")
                    .append(esc(group.headerText())).append("</span></td>");
            if (!group.metrics().isEmpty()) {
                sb.append("<td class=\"rpt-bar-right\"><span class=\"rpt-group-header-metrics\">");
                for (int i = 0; i < group.metrics().size(); i++) {
                    if (i > 0) sb.append(" · ");
                    EvaluatedReport.EvaluatedMetric m = group.metrics().get(i);
                    sb.append(esc(m.label())).append(": <strong>").append(esc(m.formattedValue())).append("</strong>");
                }
                sb.append("</span></td>");
            }
            sb.append("</tr></table></div>\n");
        }

        if (!group.subgroups().isEmpty()) {
            for (int i = 0; i < group.subgroups().size(); i++) {
                appendGroupHtml(sb, group.subgroups().get(i), visibleCols, i == 0);
            }
        } else if (!bp.isHideDetailRows()) {
            appendFlatTableHtml(sb, visibleCols, group.rows(), Map.of(), null);
        }

        if (bp.isShowSubtotalBar()) {
            List<String> items = new java.util.ArrayList<>();
            items.add("Rows: <strong>" + group.rowCount() + "</strong>");
            for (EvaluatedReport.EvaluatedMetric m : group.metrics()) {
                items.add(esc(m.label()) + ": <strong>" + esc(m.formattedValue()) + "</strong>");
            }
            for (ReportColumn c : visibleCols) {
                if (c.effectiveAggregate() != ReportAggregateType.NONE) {
                    String formatted = group.formattedColumnAggregates().get(c.fieldName());
                    if (formatted != null) {
                        items.add(esc(c.label()) + ": <strong>" + esc(formatted) + "</strong>");
                    }
                }
            }
            String joinedItems = String.join(" &#160;|&#160; ", items);
            sb.append("<div class=\"rpt-subtotal-bar\">");
            if (items.size() <= 3) {
                sb.append("<table class=\"rpt-bar-layout\"><tr>");
                sb.append("<td class=\"rpt-bar-left\"><span class=\"rpt-subtotal-label\">")
                        .append(esc(group.subtotalLabel())).append("</span></td>");
                sb.append("<td class=\"rpt-bar-right\"><span class=\"rpt-subtotal-values-inline\">")
                        .append(joinedItems).append("</span></td>");
                sb.append("</tr></table>");
            } else {
                sb.append("<div class=\"rpt-subtotal-label\">").append(esc(group.subtotalLabel())).append("</div>");
                sb.append("<div class=\"rpt-subtotal-values\">").append(joinedItems).append("</div>");
            }
            sb.append("</div>\n");
        }

        sb.append("</div>\n");
        if (bp.isPageBreakAfter()) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
    }

    private static void appendFlatTableHtml(
            StringBuilder sb,
            List<ReportColumn> columns,
            List<Map<String, Object>> rows,
            Map<String, String> columnTotals,
            String totalLabel) {
        List<ReportColumn> visibleCols = columns.stream().filter(ReportColumn::isVisible).toList();
        if (visibleCols.isEmpty()) {
            return;
        }
        sb.append("<table class=\"rpt-table\">\n<thead><tr>");
        for (ReportColumn col : visibleCols) {
            String align = col.effectiveAlign().toLowerCase(Locale.ROOT);
            String wAttr = col.widthPercent() != null
                    ? " style=\"width: " + col.widthPercent() + "%;\""
                    : "";
            sb.append("<th class=\"align-").append(align).append("\"").append(wAttr).append(">")
                    .append(esc(col.label())).append("</th>");
        }
        sb.append("</tr></thead>\n<tbody>\n");
        for (int rIdx = 0; rIdx < rows.size(); rIdx++) {
            Map<String, Object> row = rows.get(rIdx);
            sb.append("<tr class=\"").append(rIdx % 2 == 1 ? "is-alt" : "is-even").append("\">");
            for (ReportColumn col : visibleCols) {
                Object val = ReportExpressionEvaluator.resolveFieldValue(row, col.fieldName());
                String formatted = ReportExpressionEvaluator.formatValue(
                        val, col.effectiveFormat(), col.currencySymbol(), col.decimals());
                String align = col.effectiveAlign().toLowerCase(Locale.ROOT);
                sb.append("<td class=\"align-").append(align).append("\">").append(esc(formatted)).append("</td>");
            }
            sb.append("</tr>\n");
        }
        sb.append("</tbody>\n");

        boolean hasTotals = columnTotals != null && !columnTotals.isEmpty()
                && visibleCols.stream().anyMatch(c -> columnTotals.containsKey(c.fieldName()));
        if (hasTotals) {
            sb.append("<tfoot><tr class=\"rpt-table-total-row\">");
            for (int cIdx = 0; cIdx < visibleCols.size(); cIdx++) {
                ReportColumn col = visibleCols.get(cIdx);
                String align = col.effectiveAlign().toLowerCase(Locale.ROOT);
                String cell = columnTotals.get(col.fieldName());
                if (cell == null && cIdx == 0) {
                    cell = (totalLabel == null || totalLabel.isBlank()) ? "Total" : totalLabel;
                }
                sb.append("<td class=\"align-").append(align).append("\">")
                        .append(esc(cell == null ? "" : cell)).append("</td>");
            }
            sb.append("</tr></tfoot>\n");
        }
        sb.append("</table>\n");
    }

    private static void appendSummaryBarHtml(StringBuilder sb, EvaluatedReport.EvaluatedSummaryBar bar) {
        String safeBg = HtmlXmlEscaper.sanitizeHexColor(bar.backgroundColor(), null);
        String style = safeBg != null
                ? " style=\"background-color: " + esc(safeBg) + ";\""
                : "";
        sb.append("<div class=\"rpt-summary-bar\"").append(style).append(">");
        sb.append("<div class=\"rpt-summary-bar-title\">").append(esc(bar.label())).append("</div>");
        sb.append("<table class=\"rpt-summary-bar-table\"><tr>");
        if (bar.showRowCount()) {
            sb.append("<td class=\"rpt-summary-item\"><span class=\"rpt-summary-lbl\">Total Records</span>")
                    .append("<span class=\"rpt-summary-val\">").append(bar.totalRowCount()).append("</span></td>");
        }
        for (EvaluatedReport.EvaluatedMetric m : bar.metrics()) {
            sb.append("<td class=\"rpt-summary-item\"><span class=\"rpt-summary-lbl\">").append(esc(m.label()))
                    .append("</span><span class=\"rpt-summary-val\">").append(esc(m.formattedValue())).append("</span></td>");
        }
        sb.append("</tr></table></div>\n");
    }

    private static void appendChartsGridHtml(
            StringBuilder sb,
            List<EvaluatedReport.EvaluatedChart> charts,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            Map<String, byte[]> renderedChartSink) throws IOException {
        if (charts == null || charts.isEmpty()) {
            return;
        }
        if (charts.size() == 1) {
            sb.append("<table class=\"rpt-chart-row\"><tr>");
            sb.append("<td class=\"rpt-chart-cell\" style=\"width: 100%;\">");
            appendSingleChartCardHtml(sb, charts.getFirst(), interactive, printMode, darkThemeCharts, renderedChartSink);
            sb.append("</td></tr></table>\n");
            return;
        }
        for (int i = 0; i < charts.size(); i += 2) {
            sb.append("<table class=\"rpt-chart-row\"><tr>");
            sb.append("<td class=\"rpt-chart-cell\" style=\"width: 49%;\">");
            appendSingleChartCardHtml(sb, charts.get(i), interactive, printMode, darkThemeCharts, renderedChartSink);
            sb.append("</td>");
            sb.append("<td class=\"rpt-chart-gap\" style=\"width: 2%;\"></td>");
            sb.append("<td class=\"rpt-chart-cell\" style=\"width: 49%;\">");
            if (i + 1 < charts.size()) {
                appendSingleChartCardHtml(sb, charts.get(i + 1), interactive, printMode, darkThemeCharts, renderedChartSink);
            }
            sb.append("</td></tr></table>\n");
        }
    }

    private static void appendSingleChartCardHtml(
            StringBuilder sb,
            EvaluatedReport.EvaluatedChart ch,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            Map<String, byte[]> renderedChartSink) throws IOException {
        String chartId = ch.chart().id();
        byte[] png = (renderedChartSink != null && renderedChartSink.containsKey(chartId))
                ? renderedChartSink.get(chartId)
                : ReportChartRenderer.renderPng(ch, darkThemeCharts && !printMode);
        if (renderedChartSink != null) {
            renderedChartSink.putIfAbsent(chartId, png);
        }
        String b64 = Base64.getEncoder().encodeToString(png);
        sb.append("<div class=\"rpt-chart-card\">");
        if (interactive && !printMode) {
            String specJson = JsonSupport.MAPPER.writeValueAsString(ch.plotlySpec());
            sb.append("<div class=\"rpt-plotly-chart\" style=\"display: none; height: ")
                    .append(ch.chart().effectiveHeight()).append("px;\" data-plotly-spec=\"")
                    .append(esc(specJson)).append("\"></div>");
        }
        sb.append("<img class=\"rpt-chart-fallback-img\" alt=\"").append(esc(ch.resolvedTitle()))
                .append("\" src=\"data:image/png;base64,").append(b64).append("\"/>");
        sb.append("</div>");
    }

    // ==================== Banded Grid Rendering ====================

    private static void appendGridReportHtml(
            StringBuilder sb,
            EvaluatedGridReport grid,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            PageTokenMode tokenMode,
            Map<String, byte[]> renderedChartSink) throws IOException {
        if (printMode) {
            if (grid.pageHeader() != null && grid.pageHeader().visible() && !grid.pageHeader().cells().isEmpty()) {
                sb.append("<div class=\"rpt-running-header\">");
                appendGridBandHtml(sb, grid.pageHeader(), "page-header", null, interactive, true, darkThemeCharts, tokenMode, renderedChartSink);
                sb.append("</div>\n");
            }
            if (grid.pageFooter() != null && grid.pageFooter().visible() && !grid.pageFooter().cells().isEmpty()) {
                sb.append("<div class=\"rpt-running-footer\">");
                appendGridBandHtml(sb, grid.pageFooter(), "page-footer", null, interactive, true, darkThemeCharts, tokenMode, renderedChartSink);
                sb.append("</div>\n");
            }
        }

        appendGridBandHtml(sb, grid.reportHeader(), "report-header", null, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
        if (!printMode) {
            appendGridBandHtml(sb, grid.pageHeader(), "page-header", null, interactive, false, darkThemeCharts, tokenMode, renderedChartSink);
        }

        if (!grid.groups().isEmpty()) {
            for (int i = 0; i < grid.groups().size(); i++) {
                appendGridGroupHtml(sb, grid.groups().get(i), i == 0, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
            }
        } else {
            for (int i = 0; i < grid.bodyRows().size(); i++) {
                EvaluatedGridReport.EvaluatedGridBand rowBand = grid.bodyRows().get(i);
                String rowBg = (i % 2 == 1 && rowBand.alternateRowColor() != null)
                        ? rowBand.alternateRowColor()
                        : null;
                appendGridBandHtml(sb, rowBand, "body", rowBg, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
            }
        }

        appendGridBandHtml(sb, grid.reportFooter(), "report-footer", null, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
        if (!printMode) {
            appendGridBandHtml(sb, grid.pageFooter(), "page-footer", null, interactive, false, darkThemeCharts, tokenMode, renderedChartSink);
        }
    }

    private static void appendGridGroupHtml(
            StringBuilder sb,
            EvaluatedGridReport.EvaluatedGridGroup group,
            boolean isFirst,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            PageTokenMode tokenMode,
            Map<String, byte[]> renderedChartSink) throws IOException {
        ReportGridBreakSection bs = group.breakSection();
        if (bs.isPageBreakBefore() && !isFirst) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
        String cls = "rpt-grid-group rpt-grid-group-lvl-" + group.level() + (bs.isKeepTogether() ? " rpt-keep-together" : "");
        sb.append("<div class=\"").append(cls).append("\">\n");
        appendGridBandHtml(sb, group.header(), "break-header", null, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
        if (!group.subgroups().isEmpty()) {
            for (int i = 0; i < group.subgroups().size(); i++) {
                appendGridGroupHtml(sb, group.subgroups().get(i), i == 0, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
            }
        } else {
            for (int i = 0; i < group.bodyRows().size(); i++) {
                EvaluatedGridReport.EvaluatedGridBand rowBand = group.bodyRows().get(i);
                String rowBg = (i % 2 == 1 && rowBand.alternateRowColor() != null)
                        ? rowBand.alternateRowColor()
                        : null;
                appendGridBandHtml(sb, rowBand, "body", rowBg, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
            }
        }
        appendGridBandHtml(sb, group.footer(), "break-footer", null, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
        sb.append("</div>\n");
        if (bs.isPageBreakAfter()) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
    }

    private static void appendGridBandHtml(
            StringBuilder sb,
            EvaluatedGridReport.EvaluatedGridBand band,
            String roleClass,
            String rowBgOverride,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            PageTokenMode tokenMode,
            Map<String, byte[]> renderedChartSink) throws IOException {
        if (band == null || !band.visible() || band.columns().isEmpty() || band.rows().isEmpty()) {
            return;
        }
        if (band.pageBreakBefore()) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
        int colCount = band.columns().size();
        int rowCount = band.rows().size();
        double[] pcts = computeGridColumnPercentages(band.columns());

        StringBuilder tblStyle = new StringBuilder();
        String effBandBg = rowBgOverride != null ? rowBgOverride : band.backgroundColor();
        String safeBandBg = HtmlXmlEscaper.sanitizeHexColor(effBandBg, null);
        if (safeBandBg != null) {
            tblStyle.append("background-color: ").append(esc(safeBandBg)).append(';');
        }
        if (band.paddingPx() != null && band.paddingPx() > 0) {
            tblStyle.append("padding: ").append(band.paddingPx()).append("px;");
        }
        String keepCls = band.keepTogether() ? " rpt-keep-together" : "";
        sb.append("<table class=\"rpt-grid-table rpt-grid-").append(roleClass).append(keepCls).append("\"");
        if (!tblStyle.isEmpty()) {
            sb.append(" style=\"").append(tblStyle).append('"');
        }
        sb.append(">\n<colgroup>");
        for (double p : pcts) {
            sb.append("<col style=\"width: ").append(String.format(Locale.US, "%.2f%%", p)).append(";\"/>");
        }
        sb.append("</colgroup>\n<tbody>\n");

        boolean[][] occupied = new boolean[rowCount][colCount];
        EvaluatedGridReport.EvaluatedGridCell[][] anchors = new EvaluatedGridReport.EvaluatedGridCell[rowCount][colCount];
        for (EvaluatedGridReport.EvaluatedGridCell cell : band.cells()) {
            if (cell.row() < rowCount && cell.column() < colCount) {
                anchors[cell.row()][cell.column()] = cell;
            }
        }
        String defaultBorderCol = HtmlXmlEscaper.sanitizeHexColor(band.borderColor(), "#cbd5e1");

        for (int r = 0; r < rowCount; r++) {
            ReportGridTrack rt = band.rows().get(r);
            String rowStyle = "";
            if ("PX".equalsIgnoreCase(rt.effectiveUnit(false)) && rt.size() != null && rt.size() > 0) {
                rowStyle = " style=\"height: " + Math.round(rt.size()) + "px;\"";
            }
            sb.append("<tr").append(rowStyle).append(">");
            for (int c = 0; c < colCount; c++) {
                if (occupied[r][c]) {
                    continue;
                }
                EvaluatedGridReport.EvaluatedGridCell cell = anchors[r][c];
                int rs = cell == null ? 1 : Math.clamp(cell.rowSpan(), 1, rowCount - r);
                int cs = cell == null ? 1 : Math.clamp(cell.colSpan(), 1, colCount - c);
                for (int rr = r; rr < r + rs; rr++) {
                    for (int cc = c; cc < c + cs; cc++) {
                        occupied[rr][cc] = true;
                    }
                }
                sb.append("<td");
                if (rs > 1) sb.append(" rowspan=\"").append(rs).append('"');
                if (cs > 1) sb.append(" colspan=\"").append(cs).append('"');
                String tdStyle = buildGridCellStyle(cell, band.showGridLines(), defaultBorderCol);
                if (!tdStyle.isEmpty()) {
                    sb.append(" style=\"").append(tdStyle).append('"');
                }
                sb.append(">");
                if (cell != null) {
                    appendGridCellContentHtml(sb, cell, interactive, printMode, darkThemeCharts, tokenMode, renderedChartSink);
                }
                sb.append("</td>");
            }
            sb.append("</tr>\n");
        }
        sb.append("</tbody></table>\n");
        if (band.pageBreakAfter()) {
            sb.append("<div class=\"rpt-page-break\"></div>\n");
        }
    }

    private static void appendGridCellContentHtml(
            StringBuilder sb,
            EvaluatedGridReport.EvaluatedGridCell cell,
            boolean interactive,
            boolean printMode,
            boolean darkThemeCharts,
            PageTokenMode tokenMode,
            Map<String, byte[]> renderedChartSink) throws IOException {
        String formattedVal = cell.formattedValue() == null ? "" : cell.formattedValue();
        switch (cell.cellType()) {
            case LABEL, PAGE_NUMBER -> {
                String txt = cell.rawText() != null ? cell.rawText() : formattedVal;
                sb.append(renderBandTextHtml(txt, tokenMode));
            }
            case FIELD, EXPRESSION -> sb.append(esc(formattedVal));
            case AGGREGATE -> {
                if (cell.label() != null && !cell.label().isBlank()) {
                    sb.append("<div class=\"rpt-grid-cell-lbl\">").append(esc(cell.label())).append("</div>");
                }
                sb.append("<div class=\"rpt-grid-cell-val\">").append(esc(formattedVal)).append("</div>");
            }
            case CHART -> {
                if (cell.chart() != null) {
                    appendSingleChartCardHtml(sb, cell.chart(), interactive, printMode, darkThemeCharts, renderedChartSink);
                } else if (cell.chartId() != null) {
                    sb.append("<span class=\"rpt-empty\">Chart: ").append(esc(cell.chartId())).append("</span>");
                }
            }
            case IMAGE -> {
                String safeSrc = sanitizeImageSrc(cell.imageSrc());
                if (safeSrc != null) {
                    sb.append("<img class=\"rpt-grid-img\" src=\"").append(esc(safeSrc)).append("\" alt=\"")
                            .append(esc(cell.label() == null ? "" : cell.label())).append("\"/>");
                } else if (cell.label() != null) {
                    sb.append(esc(cell.label()));
                }
            }
            case DIVIDER -> sb.append("<hr class=\"rpt-grid-divider\"/>");
            case EMPTY -> { }
        }
    }

    private static String buildGridCellStyle(
            EvaluatedGridReport.EvaluatedGridCell cell,
            boolean showGridLines,
            String defaultBorderCol) {
        StringBuilder s = new StringBuilder();
        if (cell == null) {
            if (showGridLines) {
                s.append("border: 1px solid ").append(esc(defaultBorderCol)).append("; padding: 4px 6px;");
            } else {
                s.append("border: none; padding: 2px 4px;");
            }
            return s.toString();
        }
        String align = cell.align() == null ? "left" : cell.align().toLowerCase(Locale.ROOT);
        String vAlign = switch (cell.verticalAlign() == null ? "MIDDLE" : cell.verticalAlign().toUpperCase(Locale.ROOT)) {
            case "TOP" -> "top";
            case "BOTTOM" -> "bottom";
            default -> "middle";
        };
        s.append("text-align: ").append(align).append("; vertical-align: ").append(vAlign).append(';');
        int pad = cell.paddingPx() != null ? cell.paddingPx() : 4;
        s.append("padding: ").append(pad).append("px;");
        if (cell.fontSizePt() != null) {
            s.append("font-size: ").append(cell.fontSizePt()).append("pt;");
        }
        if ("BOLD".equalsIgnoreCase(cell.fontWeight())) {
            s.append("font-weight: 700;");
        } else if ("SEMIBOLD".equalsIgnoreCase(cell.fontWeight())) {
            s.append("font-weight: 600;");
        }
        if ("ITALIC".equalsIgnoreCase(cell.fontStyle())) {
            s.append("font-style: italic;");
        }
        String safeFg = HtmlXmlEscaper.sanitizeHexColor(cell.textColor(), null);
        if (safeFg != null) {
            s.append("color: ").append(esc(safeFg)).append(';');
        }
        String safeBg = HtmlXmlEscaper.sanitizeHexColor(cell.backgroundColor(), null);
        if (safeBg != null) {
            s.append("background-color: ").append(esc(safeBg)).append(';');
        }
        String bColor = HtmlXmlEscaper.sanitizeHexColor(cell.borderColor(), defaultBorderCol);
        String bStyle = cell.borderStyle() == null ? "INHERIT" : cell.borderStyle().toUpperCase(Locale.ROOT);
        switch (bStyle) {
            case "ALL", "BOX" -> s.append("border: 1px solid ").append(esc(bColor)).append(';');
            case "TOP" -> s.append("border: none; border-top: 1px solid ").append(esc(bColor)).append(';');
            case "BOTTOM" -> s.append("border: none; border-bottom: 1px solid ").append(esc(bColor)).append(';');
            case "TOP_BOTTOM" -> s.append("border: none; border-top: 1px solid ").append(esc(bColor))
                    .append("; border-bottom: 1px solid ").append(esc(bColor)).append(';');
            case "NONE" -> s.append("border: none;");
            default -> {
                if (showGridLines) {
                    s.append("border: 1px solid ").append(esc(bColor)).append(';');
                } else {
                    s.append("border: none;");
                }
            }
        }
        return s.toString();
    }

    static double[] computeGridColumnPercentages(List<ReportGridTrack> cols) {
        int n = cols.size();
        double[] weights = new double[n];
        double total = 0.0;
        for (int i = 0; i < n; i++) {
            ReportGridTrack t = cols.get(i);
            double sz = (t.size() != null && t.size() > 0.0) ? t.size() : 1.0;
            String unit = t.effectiveUnit(true);
            weights[i] = "PX".equals(unit) ? Math.max(0.5, sz / 120.0) : sz;
            total += weights[i];
        }
        double[] out = new double[n];
        double running = 0.0;
        for (int i = 0; i < n; i++) {
            if (i == n - 1) {
                out[i] = Math.max(0.5, 100.0 - running);
            } else {
                out[i] = Math.round((weights[i] / Math.max(0.001, total)) * 10000.0) / 100.0;
                running += out[i];
            }
        }
        return out;
    }

    private static String sanitizeImageSrc(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")
                || lower.startsWith("data:image/") || trimmed.startsWith("/")) {
            return trimmed;
        }
        return null;
    }

    // ==================== CSS & Utilities ====================

    private static String buildPrintAndReportCss(
            ReportPageSetup ps,
            String accent,
            String fontStack,
            boolean printMode) {
        String pageSizeCss = switch (ps.effectivePageSize()) {
            case "LETTER" -> "letter";
            case "LEGAL" -> "legal";
            case "TABLOID" -> "11in 17in";
            default -> "A4";
        };
        String orientCss = ps.isLandscape() ? "landscape" : "portrait";
        String bannerBg = switch (ps.effectiveTheme()) {
            case "MODERN" -> "#0f766e";
            case "CLASSIC" -> "#1e293b";
            case "MINIMAL" -> "#f1f5f9";
            case "SLATE" -> "#312e81";
            default -> accent;
        };
        String bannerFg = "MINIMAL".equals(ps.effectiveTheme()) ? "#0f172a" : "#ffffff";

        StringBuilder css = new StringBuilder();
        css.append("@page {\n");
        css.append("  size: ").append(pageSizeCss).append(' ').append(orientCss).append(";\n");
        css.append("  margin: ").append(ps.marginTopOrDefault()).append("mm ")
                .append(ps.marginRightOrDefault()).append("mm ")
                .append(ps.marginBottomOrDefault()).append("mm ")
                .append(ps.marginLeftOrDefault()).append("mm;\n");
        if (printMode) {
            css.append("  @top-center { content: element(rptRunningHeader); width: 100%; }\n");
            css.append("  @bottom-center { content: element(rptRunningFooter); width: 100%; }\n");
        }
        css.append("}\n");

        if (printMode) {
            css.append(".rpt-running-header { position: running(rptRunningHeader); width: 100%; border-bottom: 1px solid #cbd5e1; padding-bottom: 4px; font-size: 8.5pt; color: #475569; }\n");
            css.append(".rpt-running-footer { position: running(rptRunningFooter); width: 100%; border-top: 1px solid #cbd5e1; padding-top: 4px; font-size: 8.5pt; color: #475569; }\n");
            css.append(".rpt-page-num:after { content: counter(page); }\n");
            css.append(".rpt-page-count:after { content: counter(pages); }\n");
        }

        css.append("body { margin: 0; padding: ").append(printMode ? "0" : "24px")
                .append("; font-family: ").append(fontStack)
                .append("; font-size: ").append(printMode ? "9.5pt" : "13px")
                .append("; line-height: 1.45; color: #0f172a; background: ").append(printMode ? "#ffffff" : "#f1f5f9").append("; }\n");
        css.append(".rpt-sheet { width: 100%; box-sizing: border-box; background: #ffffff; border: 1px solid #e2e8f0; border-radius: 10px; padding: 28px 32px; box-shadow: 0 8px 28px rgba(15,23,42,0.08); }\n");
        css.append(".rpt-band-table { width: 100%; border-collapse: collapse; }\n");
        css.append(".rpt-band-left { text-align: left; width: 34%; }\n");
        css.append(".rpt-band-center { text-align: center; width: 32%; }\n");
        css.append(".rpt-band-right { text-align: right; width: 34%; }\n");
        css.append(".rpt-page-header { border-bottom: 1px solid #cbd5e1; padding-bottom: 8px; margin-bottom: 16px; font-size: 11px; color: #64748b; }\n");
        css.append(".rpt-page-footer { border-top: 1px solid #cbd5e1; padding-top: 8px; margin-top: 20px; font-size: 11px; color: #64748b; }\n");
        css.append(".rpt-title-banner { background: ").append(bannerBg).append("; color: ").append(bannerFg).append("; padding: 18px 22px; border-radius: 8px; margin-bottom: 16px; }\n");
        css.append(".rpt-title { margin: 0; font-size: ").append(printMode ? "18pt" : "24px").append("; font-weight: 700; line-height: 1.2; }\n");
        css.append(".rpt-subtitle { margin-top: 4px; font-size: ").append(printMode ? "10.5pt" : "14px").append("; opacity: 0.9; }\n");
        css.append(".rpt-description { margin: 8px 0 0 0; font-size: ").append(printMode ? "9.5pt" : "12.5px").append("; opacity: 0.85; }\n");
        css.append(".rpt-section { margin-bottom: 16px; }\n");
        css.append(".rpt-sec-head { margin: 0 0 8px 0; border-bottom: 2px solid ").append(accent).append("; padding-bottom: 4px; page-break-after: avoid; break-after: avoid; }\n");
        css.append(".rpt-sec-title { margin: 0; font-size: ").append(printMode ? "12pt" : "16px").append("; color: #0f172a; }\n");
        css.append(".rpt-sec-subtitle { font-size: ").append(printMode ? "9pt" : "12px").append("; color: #64748b; margin-top: 2px; }\n");
        css.append(".rpt-kpi-grid { width: 100%; table-layout: fixed; border-collapse: collapse; margin: 0 0 8px 0; page-break-inside: avoid; break-inside: avoid; }\n");
        css.append(".rpt-kpi-cell { vertical-align: top; padding: 0; }\n");
        css.append(".rpt-kpi-gap { padding: 0; }\n");
        css.append(".rpt-kpi-card { border: 1px solid #cbd5e1; border-top: 3px solid ").append(accent).append("; border-radius: 6px; background: #f8fafc; padding: 10px 12px; }\n");
        css.append(".rpt-kpi-label { font-size: ").append(printMode ? "8pt" : "11px").append("; text-transform: uppercase; letter-spacing: 0.04em; color: #64748b; font-weight: 600; }\n");
        css.append(".rpt-kpi-value { font-size: ").append(printMode ? "14pt" : "20px").append("; font-weight: 700; color: #0f172a; margin-top: 4px; }\n");
        css.append(".rpt-rich-text { background: #f8fafc; border-left: 3px solid ").append(accent).append("; padding: 10px 14px; border-radius: 4px; }\n");
        css.append(".rpt-md-p { margin: 0 0 6px 0; } .rpt-md-list { margin: 4px 0 6px 18px; padding: 0; } .rpt-md-quote { margin: 6px 0; padding: 6px 10px; background: #eef2ff; border-left: 3px solid ").append(accent).append("; }\n");
        css.append(".rpt-md-hr { border: none; border-top: 1px solid #cbd5e1; margin: 8px 0; }\n");
        css.append(".rpt-group { margin-bottom: 14px; }\n");
        css.append(".rpt-keep-together { page-break-inside: avoid; }\n");
        css.append(".rpt-bar-layout { width: 100%; border-collapse: collapse; }\n");
        css.append(".rpt-bar-left { text-align: left; vertical-align: middle; padding: 0; }\n");
        css.append(".rpt-bar-right { text-align: right; vertical-align: middle; padding: 0; }\n");
        css.append(".rpt-group-header { background: #e2e8f0; border-left: 4px solid ").append(accent).append("; padding: 6px 10px; font-weight: 700; color: #0f172a; margin-bottom: 4px; page-break-after: avoid; break-after: avoid; }\n");
        css.append(".rpt-group-header-metrics { font-weight: 400; font-size: 90%; color: #334155; }\n");
        css.append(".rpt-subtotal-bar { background: #f1f5f9; border-top: 1px solid #94a3b8; border-bottom: 2px solid #94a3b8; padding: 6px 10px; font-size: 92%; margin-top: 2px; page-break-inside: avoid; break-inside: avoid; }\n");
        css.append(".rpt-subtotal-label { font-weight: 700; color: #0f172a; }\n");
        css.append(".rpt-subtotal-values-inline { color: #1e293b; }\n");
        css.append(".rpt-subtotal-values { display: block; margin-top: 2px; color: #1e293b; }\n");
        css.append(".rpt-table { width: 100%; border-collapse: collapse; margin: 4px 0; font-size: ").append(printMode ? "8.5pt" : "12.5px").append("; }\n");
        css.append(".rpt-table thead { display: table-header-group; }\n");
        css.append(".rpt-table tr { page-break-inside: avoid; }\n");
        css.append(".rpt-table th { background: #1e293b; color: #ffffff; padding: 6px 8px; font-weight: 600; border: 1px solid #334155; }\n");
        css.append(".rpt-table td { padding: 5px 8px; border: 1px solid #e2e8f0; }\n");
        css.append(".rpt-table tr.is-alt td { background: #f8fafc; }\n");
        css.append(".rpt-table-total-row td { background: #e2e8f0; font-weight: 700; border-top: 2px solid #475569; }\n");
        css.append(".align-left { text-align: left; } .align-right { text-align: right; } .align-center { text-align: center; }\n");
        css.append(".rpt-summary-bar { background: #eff6ff; border: 1px solid ").append(accent).append("; border-left: 5px solid ").append(accent).append("; border-radius: 6px; padding: 10px 14px; margin: 12px 0; page-break-inside: avoid; }\n");
        css.append(".rpt-summary-bar-title { font-weight: 700; color: ").append(accent).append("; margin-bottom: 6px; text-transform: uppercase; font-size: 90%; }\n");
        css.append(".rpt-summary-bar-table { width: 100%; border-collapse: collapse; }\n");
        css.append(".rpt-summary-item { padding: 4px 10px 4px 0; }\n");
        css.append(".rpt-summary-lbl { display: block; font-size: 82%; color: #475569; }\n");
        css.append(".rpt-summary-val { display: block; font-size: 115%; font-weight: 700; color: #0f172a; }\n");
        css.append(".rpt-chart-row { width: 100%; table-layout: fixed; border-collapse: collapse; margin: 0 0 10px 0; page-break-inside: avoid; break-inside: avoid; }\n");
        css.append(".rpt-chart-cell { vertical-align: top; padding: 0; }\n");
        css.append(".rpt-chart-gap { padding: 0; }\n");
        css.append(".rpt-chart-card { border: 1px solid #cbd5e1; border-radius: 6px; padding: 6px; background: #ffffff; }\n");
        css.append(".rpt-chart-fallback-img { display: block; width: 100%; height: auto; }\n");
        css.append(".rpt-page-break { page-break-before: always; }\n");
        css.append(".rpt-section-divider { border: none; border-top: 2px solid #cbd5e1; margin: 16px 0; }\n");
        css.append(".rpt-empty { color: #64748b; font-style: italic; }\n");
        css.append(".rpt-truncation-notice { background: #fef3c7; color: #92400e; border: 1px solid #f59e0b; border-radius: 6px; padding: 6px 10px; margin: 0 0 12px 0; font-size: 90%; }\n");
        css.append(".rpt-grid-table { width: 100%; table-layout: fixed; border-collapse: collapse; margin: 0; }\n");
        css.append(".rpt-grid-table td { word-wrap: break-word; box-sizing: border-box; }\n");
        css.append(".rpt-grid-cell-lbl { font-size: 7.5pt; text-transform: uppercase; letter-spacing: 0.04em; color: #64748b; font-weight: 600; }\n");
        css.append(".rpt-grid-cell-val { font-weight: 700; }\n");
        css.append(".rpt-grid-divider { border: none; border-top: 1px solid #94a3b8; margin: 2px 0; }\n");
        css.append(".rpt-grid-img { max-width: 100%; height: auto; display: block; }\n");
        css.append(".rpt-grid-report-header { margin-bottom: 6px; }\n");
        css.append(".rpt-grid-report-footer { margin-top: 6px; }\n");
        css.append(".rpt-grid-page-footer { margin-top: 8px; }\n");
        css.append(".rpt-grid-group { margin: 0; }\n");
        if (!printMode) {
            css.append("@media print { body { background: #fff; padding: 0; } .rpt-sheet { border: none; box-shadow: none; padding: 0; max-width: none; } .rpt-plotly-chart { display: none !important; } .rpt-chart-fallback-img { display: block !important; } }\n");
        }
        return css.toString();
    }

    private static String renderBandTextHtml(String raw, PageTokenMode tokenMode) {
        return switch (tokenMode) {
            case OMIT -> esc(stripPageTokensForHtml(raw));
            case PRINT_CSS -> renderTokenizedHtml(
                    raw,
                    "<span class=\"rpt-page-num\"></span>",
                    "<span class=\"rpt-page-count\"></span>");
            case WORD_MHTML -> renderTokenizedHtml(
                    raw,
                    "<span style='mso-field-code:\" PAGE \"'>1</span>",
                    "<span style='mso-field-code:\" NUMPAGES \"'>1</span>");
        };
    }

    private static String renderTokenizedHtml(String raw, String pageReplacement, String pagesReplacement) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String markerPage = "__RPT_PAGE_TOKEN__";
        String markerPages = "__RPT_PAGES_TOKEN__";
        String replaced = raw.replace("{{page}}", markerPage).replace("{{pages}}", markerPages);
        return esc(replaced)
                .replace(markerPage, pageReplacement)
                .replace(markerPages, pagesReplacement);
    }

    static String stripPageTokensForHtml(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        if (!raw.contains("{{page}}") && !raw.contains("{{pages}}")) {
            return raw.trim();
        }
        String cleaned = PAGE_PHRASE_PATTERN.matcher(raw).replaceAll("");
        cleaned = DUPLICATE_SEPARATOR_PATTERN.matcher(cleaned).replaceAll(" $1 ");
        cleaned = EDGE_SEPARATOR_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ");
        return cleaned.trim();
    }

    private static String buildBandInlineStyle(String bg, String fg) {
        StringBuilder s = new StringBuilder();
        String safeBg = HtmlXmlEscaper.sanitizeHexColor(bg, null);
        if (safeBg != null) {
            s.append("background-color: ").append(esc(safeBg)).append("; padding: 6px 10px;");
        }
        String safeFg = HtmlXmlEscaper.sanitizeHexColor(fg, null);
        if (safeFg != null) {
            s.append("color: ").append(esc(safeFg)).append(";");
        }
        return s.isEmpty() ? "" : " style=\"" + s + "\"";
    }

    private static String resolveCssFontStack(String fontFamily) {
        return switch (fontFamily == null ? "SANS" : fontFamily.toUpperCase(Locale.ROOT)) {
            case "SERIF" -> "Georgia, 'Times New Roman', serif";
            case "MONO" -> "'JetBrains Mono', 'Fira Code', ui-monospace, monospace";
            default -> "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif";
        };
    }

    private static String resolvePrintFontStack(String fontFamily) {
        return switch (fontFamily == null ? "SANS" : fontFamily.toUpperCase(Locale.ROOT)) {
            case "SERIF" -> "serif";
            case "MONO" -> "monospace";
            default -> "sans-serif";
        };
    }

    private static String esc(String raw) {
        return ReportExpressionEvaluator.escapeHtml(raw);
    }
}
