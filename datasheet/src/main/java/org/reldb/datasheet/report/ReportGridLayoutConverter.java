package org.reldb.datasheet.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Converts {@link ReportDefinition} objects between {@link ReportDefinitionMode#STRUCTURED}
 * and {@link ReportDefinitionMode#GRID} layouts.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportGridLayoutConverter {

    /**
     * Result of converting a grid report back to structured mode.
     */
    public record ConversionResult(ReportDefinition report, List<String> warnings) {
        public ConversionResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public static ReportGridLayout fromStructured(ReportDefinition report) {
        if (report == null) {
            return ReportGridLayout.defaultEmpty();
        }
        ReportPageSetup ps = report.pageSetup() == null ? ReportPageSetup.defaults() : report.pageSetup();
        String accent = ps.effectiveAccentColor();

        List<ReportColumn> visibleCols = report.columns().stream()
                .filter(ReportColumn::isVisible)
                .toList();
        int colCount = visibleCols.isEmpty() ? 4 : Math.min(ReportGridBand.MAX_COLUMNS, visibleCols.size());

        List<ReportGridTrack> bodyCols = new ArrayList<>(colCount);
        if (visibleCols.isEmpty()) {
            for (int i = 0; i < colCount; i++) {
                bodyCols.add(ReportGridTrack.defaultColumn());
            }
        } else {
            for (int i = 0; i < colCount; i++) {
                ReportColumn col = visibleCols.get(i);
                if (col.widthPercent() != null && col.widthPercent() > 0.0) {
                    bodyCols.add(new ReportGridTrack(col.label(), col.widthPercent(), "PERCENT", null, null, Boolean.TRUE));
                } else {
                    bodyCols.add(new ReportGridTrack(col.label(), 1.0, "FR", null, null, Boolean.TRUE));
                }
            }
        }

        // 1. Report Header band
        ReportGridBand reportHeader = buildReportHeaderBand(report, bodyCols, colCount, accent);

        // 2. Page Header band
        ReportGridBand pageHeader = buildPageHeaderBand(report, visibleCols, bodyCols, colCount);

        // 3. Break Sections (each owns its own header & footer band)
        List<ReportGridBreakSection> breakSections = new ArrayList<>(report.breakpoints().size());
        for (ReportBreakpoint bp : report.breakpoints()) {
            breakSections.add(buildBreakSection(bp, visibleCols, bodyCols, colCount, accent));
        }

        // 4. Body (repeating detail row) band
        List<ReportGridCell> bodyCells = new ArrayList<>(visibleCols.size());
        for (int c = 0; c < Math.min(colCount, visibleCols.size()); c++) {
            ReportColumn col = visibleCols.get(c);
            boolean hasExpr = col.expression() != null && !col.expression().isBlank();
            bodyCells.add(new ReportGridCell(
                    0, c, 1, 1,
                    hasExpr ? ReportGridCellType.EXPRESSION : ReportGridCellType.FIELD,
                    col.label(),
                    null,
                    col.fieldName(),
                    hasExpr ? col.expression() : null,
                    ReportAggregateType.NONE,
                    col.effectiveFormat(),
                    col.currencySymbol(),
                    col.decimals(),
                    null,
                    null,
                    null,
                    null,
                    col.effectiveAlign(),
                    "MIDDLE",
                    9,
                    "NORMAL",
                    "NORMAL",
                    "#0f172a",
                    null,
                    "INHERIT",
                    null,
                    5,
                    Map.of()));
        }
        ReportGridBand body = new ReportGridBand(
                "body",
                Boolean.TRUE,
                bodyCols,
                List.of(ReportGridTrack.defaultRow()),
                bodyCells,
                null,
                "#e2e8f0",
                Boolean.TRUE,
                "#f8fafc",
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.FALSE,
                0,
                null);

        // 5. Report Footer band (grand totals + optional charts)
        ReportGridBand reportFooter = buildReportFooterBand(report, visibleCols, bodyCols, colCount, accent);

        // 6. Page Footer band (3 columns)
        ReportGridBand pageFooter = buildPageFooterBand(report);

        return new ReportGridLayout(
                reportHeader,
                pageHeader,
                breakSections,
                body,
                pageFooter,
                reportFooter,
                Boolean.TRUE);
    }

    public static ConversionResult toStructured(ReportDefinition report) {
        if (report == null) {
            throw new IllegalArgumentException("Report definition must not be null");
        }
        List<String> warnings = new ArrayList<>();
        ReportGridLayout layout = report.gridLayout();
        if (layout == null) {
            return new ConversionResult(report.withDefinitionMode(ReportDefinitionMode.STRUCTURED), warnings);
        }

        List<ReportBreakpoint> nextBreakpoints = new ArrayList<>(layout.breakSections().size());
        for (ReportGridBreakSection bs : layout.breakSections()) {
            nextBreakpoints.add(new ReportBreakpoint(
                    bs.id(),
                    bs.fieldName(),
                    bs.label(),
                    bs.sortDirection(),
                    bs.header() != null && bs.header().isVisible(),
                    "{{label}}: {{value}} ({{count}})",
                    bs.footer() != null && bs.footer().isVisible(),
                    "Subtotal — {{value}}",
                    bs.isPageBreakBefore(),
                    bs.isPageBreakAfter(),
                    bs.isKeepTogether(),
                    bs.isHideDetailRows(),
                    List.of(),
                    bs.header() != null ? bs.header().backgroundColor() : null));
        }

        List<ReportColumn> nextColumns = report.columns();
        if (nextColumns.isEmpty() && layout.body() != null) {
            List<ReportColumn> inferred = new ArrayList<>();
            for (ReportGridCell cell : layout.body().cells()) {
                if ((cell.cellType() == ReportGridCellType.FIELD || cell.cellType() == ReportGridCellType.EXPRESSION)
                        && cell.fieldName() != null && !cell.fieldName().isBlank()) {
                    inferred.add(new ReportColumn(
                            cell.fieldName(),
                            cell.label() != null ? cell.label() : cell.fieldName(),
                            cell.cellType() == ReportGridCellType.EXPRESSION ? cell.expression() : null,
                            cell.effectiveFormat(),
                            cell.currencySymbol() != null ? cell.currencySymbol() : "$",
                            cell.decimals(),
                            cell.effectiveAlign(),
                            null,
                            Boolean.TRUE,
                            "NONE",
                            null,
                            ReportAggregateType.NONE));
                }
            }
            if (!inferred.isEmpty()) {
                nextColumns = inferred;
            }
        }

        if (hasCustomGridStyling(layout)) {
            warnings.add("Custom banded grid cell placements, merged spans, and cell-level styling are preserved in gridLayout but are not rendered in Structured mode.");
        }

        ReportDefinition updated = report
                .withColumns(nextColumns)
                .withBreakpoints(nextBreakpoints)
                .withDefinitionMode(ReportDefinitionMode.STRUCTURED);
        return new ConversionResult(updated, warnings);
    }

    private static ReportGridBand buildReportHeaderBand(
            ReportDefinition report,
            List<ReportGridTrack> cols,
            int colCount,
            String accent) {
        List<ReportGridTrack> rows = new ArrayList<>();
        List<ReportGridCell> cells = new ArrayList<>();

        rows.add(ReportGridTrack.defaultRow());
        cells.add(styledLabelCell(0, 0, colCount, "{{report.title}}", "LEFT", 16, "BOLD", "#ffffff", accent, "NONE", 10));
        int nextRow = 1;

        if (report.subtitle() != null && !report.subtitle().isBlank()) {
            rows.add(ReportGridTrack.defaultRow());
            cells.add(styledLabelCell(nextRow, 0, colCount, "{{report.subtitle}}", "LEFT", 10, "NORMAL", "#e2e8f0", accent, "NONE", 6));
            nextRow++;
        }

        ReportSummaryBar sb = report.summaryBar();
        if (sb != null && sb.isEnabled() && !sb.metrics().isEmpty()) {
            rows.add(ReportGridTrack.defaultRow());
            int metricCount = Math.min(colCount, sb.metrics().size());
            int baseSpan = Math.max(1, colCount / metricCount);
            int curCol = 0;
            for (int i = 0; i < metricCount && curCol < colCount; i++) {
                ReportSummaryMetric m = sb.metrics().get(i);
                int span = (i == metricCount - 1) ? (colCount - curCol) : Math.min(baseSpan, colCount - curCol);
                cells.add(new ReportGridCell(
                        nextRow, curCol, 1, span,
                        ReportGridCellType.AGGREGATE,
                        m.label(),
                        null,
                        m.fieldName(),
                        null,
                        m.effectiveAggregate(),
                        m.effectiveFormat(),
                        m.currencySymbol(),
                        m.decimals(),
                        m.prefix(),
                        m.suffix(),
                        null,
                        null,
                        "LEFT",
                        "MIDDLE",
                        11,
                        "BOLD",
                        "NORMAL",
                        "#0f172a",
                        "#f8fafc",
                        "BOX",
                        "#cbd5e1",
                        8,
                        Map.of()));
                curCol += span;
            }
        }

        return new ReportGridBand(
                "report-header",
                Boolean.TRUE,
                cols,
                rows,
                cells,
                null,
                null,
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.FALSE,
                2,
                null);
    }

    private static ReportGridBand buildPageHeaderBand(
            ReportDefinition report,
            List<ReportColumn> visibleCols,
            List<ReportGridTrack> cols,
            int colCount) {
        List<ReportGridTrack> rows = new ArrayList<>();
        List<ReportGridCell> cells = new ArrayList<>();
        int r = 0;

        ReportBand hdr = report.header();
        if (hdr != null && hdr.isVisible() && (notBlank(hdr.leftText()) || notBlank(hdr.rightText()))) {
            rows.add(ReportGridTrack.defaultRow());
            int leftSpan = Math.max(1, colCount / 2);
            int rightSpan = Math.max(1, colCount - leftSpan);
            if (notBlank(hdr.leftText())) {
                cells.add(styledLabelCell(r, 0, leftSpan, hdr.leftText(), "LEFT", 8, "NORMAL", "#475569", null, "BOTTOM", 4));
            }
            if (notBlank(hdr.rightText()) && leftSpan < colCount) {
                cells.add(styledLabelCell(r, leftSpan, rightSpan, hdr.rightText(), "RIGHT", 8, "NORMAL", "#475569", null, "BOTTOM", 4));
            }
            r++;
        }

        rows.add(ReportGridTrack.defaultRow());
        if (!visibleCols.isEmpty()) {
            for (int c = 0; c < Math.min(colCount, visibleCols.size()); c++) {
                ReportColumn col = visibleCols.get(c);
                cells.add(styledLabelCell(r, c, 1, col.label(), col.effectiveAlign(), 9, "BOLD", "#ffffff", "#1e293b", "ALL", 6));
            }
        } else {
            cells.add(styledLabelCell(r, 0, colCount, "Detail Columns", "LEFT", 9, "BOLD", "#ffffff", "#1e293b", "ALL", 6));
        }

        return new ReportGridBand(
                "page-header",
                Boolean.TRUE,
                cols,
                rows,
                cells,
                null,
                "#334155",
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.TRUE,
                0,
                null);
    }

    private static ReportGridBreakSection buildBreakSection(
            ReportBreakpoint bp,
            List<ReportColumn> visibleCols,
            List<ReportGridTrack> cols,
            int colCount,
            String accent) {
        String headerBg = bp.backgroundColor() != null ? bp.backgroundColor() : "#e2e8f0";
        List<ReportGridCell> headCells = List.of(
                styledLabelCell(0, 0, colCount, bp.headerTemplate(), "LEFT", 10, "BOLD", "#0f172a", headerBg, "BOTTOM", 6));
        ReportGridBand headBand = new ReportGridBand(
                bp.id() + "-head",
                bp.isShowGroupHeader(),
                cols,
                List.of(ReportGridTrack.defaultRow()),
                headCells,
                headerBg,
                accent,
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.FALSE,
                0,
                null);

        List<ReportGridCell> footCells = new ArrayList<>();
        boolean placedLabel = false;
        for (int c = 0; c < Math.min(colCount, visibleCols.size()); c++) {
            ReportColumn col = visibleCols.get(c);
            if (col.effectiveAggregate() != ReportAggregateType.NONE) {
                footCells.add(new ReportGridCell(
                        0, c, 1, 1,
                        ReportGridCellType.AGGREGATE,
                        null,
                        null,
                        col.fieldName(),
                        null,
                        col.effectiveAggregate(),
                        col.effectiveFormat(),
                        col.currencySymbol(),
                        col.decimals(),
                        null,
                        null,
                        null,
                        null,
                        col.effectiveAlign(),
                        "MIDDLE",
                        9,
                        "BOLD",
                        "NORMAL",
                        "#0f172a",
                        "#f1f5f9",
                        "TOP_BOTTOM",
                        "#94a3b8",
                        5,
                        Map.of()));
            } else if (!placedLabel) {
                footCells.add(styledLabelCell(0, c, 1, bp.subtotalLabel(), "LEFT", 9, "BOLD", "#0f172a", "#f1f5f9", "TOP_BOTTOM", 5));
                placedLabel = true;
            }
        }
        if (footCells.isEmpty()) {
            footCells.add(styledLabelCell(0, 0, colCount, bp.subtotalLabel(), "LEFT", 9, "BOLD", "#0f172a", "#f1f5f9", "TOP_BOTTOM", 5));
        }

        ReportGridBand footBand = new ReportGridBand(
                bp.id() + "-foot",
                bp.isShowSubtotalBar(),
                cols,
                List.of(ReportGridTrack.defaultRow()),
                footCells,
                "#f1f5f9",
                "#94a3b8",
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.FALSE,
                0,
                null);

        return new ReportGridBreakSection(
                bp.id(),
                bp.fieldName(),
                bp.label(),
                bp.sortDirection(),
                bp.isHideDetailRows(),
                bp.isPageBreakBefore(),
                bp.isPageBreakAfter(),
                bp.isKeepTogether(),
                headBand,
                footBand);
    }

    private static ReportGridBand buildReportFooterBand(
            ReportDefinition report,
            List<ReportColumn> visibleCols,
            List<ReportGridTrack> cols,
            int colCount,
            String accent) {
        List<ReportGridTrack> rows = new ArrayList<>();
        List<ReportGridCell> cells = new ArrayList<>();
        int r = 0;

        ReportSummaryBar sb = report.summaryBar();
        String totalTitle = (sb != null && notBlank(sb.label()) ? sb.label() : "Grand Totals") + " ({{rowCount}} rows)";
        rows.add(ReportGridTrack.defaultRow());
        boolean placedLabel = false;
        for (int c = 0; c < Math.min(colCount, visibleCols.size()); c++) {
            ReportColumn col = visibleCols.get(c);
            if (col.effectiveAggregate() != ReportAggregateType.NONE) {
                cells.add(new ReportGridCell(
                        r, c, 1, 1,
                        ReportGridCellType.AGGREGATE,
                        null,
                        null,
                        col.fieldName(),
                        null,
                        col.effectiveAggregate(),
                        col.effectiveFormat(),
                        col.currencySymbol(),
                        col.decimals(),
                        null,
                        null,
                        null,
                        null,
                        col.effectiveAlign(),
                        "MIDDLE",
                        9,
                        "BOLD",
                        "NORMAL",
                        "#0f172a",
                        "#e2e8f0",
                        "TOP_BOTTOM",
                        accent,
                        6,
                        Map.of()));
            } else if (!placedLabel) {
                cells.add(styledLabelCell(r, c, 1, totalTitle, "LEFT", 9, "BOLD", "#0f172a", "#e2e8f0", "TOP_BOTTOM", 6));
                placedLabel = true;
            }
        }
        if (!placedLabel && visibleCols.isEmpty()) {
            cells.add(styledLabelCell(r, 0, colCount, totalTitle, "LEFT", 9, "BOLD", "#0f172a", "#e2e8f0", "TOP_BOTTOM", 6));
        }
        r++;

        List<ReportChart> charts = report.charts();
        if (!charts.isEmpty()) {
            if (charts.size() == 1 || colCount < 2) {
                for (ReportChart ch : charts) {
                    rows.add(ReportGridTrack.defaultRow());
                    cells.add(chartCell(r, 0, colCount, ch.id(), ch.title()));
                    r++;
                }
            } else {
                int leftSpan = colCount / 2;
                int rightSpan = colCount - leftSpan;
                for (int i = 0; i < charts.size(); i += 2) {
                    rows.add(ReportGridTrack.defaultRow());
                    ReportChart left = charts.get(i);
                    cells.add(chartCell(r, 0, i + 1 < charts.size() ? leftSpan : colCount, left.id(), left.title()));
                    if (i + 1 < charts.size()) {
                        ReportChart right = charts.get(i + 1);
                        cells.add(chartCell(r, leftSpan, rightSpan, right.id(), right.title()));
                    }
                    r++;
                }
            }
        }

        return new ReportGridBand(
                "report-footer",
                Boolean.TRUE,
                cols,
                rows,
                cells,
                null,
                null,
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.FALSE,
                4,
                null);
    }

    private static ReportGridBand buildPageFooterBand(ReportDefinition report) {
        ReportBand ftr = report.footer();
        String left = (ftr != null && notBlank(ftr.leftText())) ? ftr.leftText() : "{{report.title}}";
        String center = (ftr != null && notBlank(ftr.centerText())) ? ftr.centerText() : "Generated {{date}}";
        String right = (ftr != null && notBlank(ftr.rightText())) ? ftr.rightText() : "Page {{page}} of {{pages}}";

        List<ReportGridTrack> cols = List.of(
                ReportGridTrack.columnFr(1.0),
                ReportGridTrack.columnFr(1.0),
                ReportGridTrack.columnFr(1.0));
        List<ReportGridCell> cells = List.of(
                styledLabelCell(0, 0, 1, left, "LEFT", 8, "NORMAL", "#64748b", null, "TOP", 4),
                styledLabelCell(0, 1, 1, center, "CENTER", 8, "NORMAL", "#64748b", null, "TOP", 4),
                new ReportGridCell(
                        0, 2, 1, 1,
                        ReportGridCellType.PAGE_NUMBER,
                        null,
                        right,
                        null,
                        null,
                        ReportAggregateType.NONE,
                        ReportValueFormat.AUTO,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "RIGHT",
                        "MIDDLE",
                        8,
                        "NORMAL",
                        "NORMAL",
                        "#64748b",
                        null,
                        "TOP",
                        "#cbd5e1",
                        4,
                        Map.of()));
        return new ReportGridBand(
                "page-footer",
                ftr == null || ftr.isVisible(),
                cols,
                List.of(ReportGridTrack.defaultRow()),
                cells,
                null,
                "#cbd5e1",
                Boolean.FALSE,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                Boolean.TRUE,
                0,
                null);
    }

    private static ReportGridCell styledLabelCell(
            int row,
            int col,
            int colSpan,
            String text,
            String align,
            int fontSizePt,
            String fontWeight,
            String textColor,
            String bgColor,
            String borderStyle,
            int paddingPx) {
        return new ReportGridCell(
                row, col, 1, colSpan,
                ReportGridCellType.LABEL,
                null,
                text,
                null,
                null,
                ReportAggregateType.NONE,
                ReportValueFormat.AUTO,
                null,
                null,
                null,
                null,
                null,
                null,
                align,
                "MIDDLE",
                fontSizePt,
                fontWeight,
                "NORMAL",
                textColor,
                bgColor,
                borderStyle,
                "#1e293b".equalsIgnoreCase(bgColor) ? "#334155" : "#cbd5e1",
                paddingPx,
                Map.of());
    }

    private static ReportGridCell chartCell(int row, int col, int colSpan, String chartId, String label) {
        return new ReportGridCell(
                row, col, 1, colSpan,
                ReportGridCellType.CHART,
                label,
                null,
                null,
                null,
                ReportAggregateType.NONE,
                ReportValueFormat.AUTO,
                null,
                null,
                null,
                null,
                chartId,
                null,
                "CENTER",
                "MIDDLE",
                9,
                "NORMAL",
                "NORMAL",
                "#0f172a",
                "#ffffff",
                "BOX",
                "#cbd5e1",
                6,
                Map.of());
    }

    private static boolean hasCustomGridStyling(ReportGridLayout layout) {
        if (layout.reportHeader() != null && !layout.reportHeader().cells().isEmpty()) {
            return true;
        }
        if (layout.reportFooter() != null && !layout.reportFooter().cells().isEmpty()) {
            return true;
        }
        return layout.breakSections().stream().anyMatch(bs ->
                (bs.header() != null && bs.header().cells().size() > 1)
                        || (bs.footer() != null && bs.footer().cells().size() > 1));
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
