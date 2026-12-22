package org.reldb.datasheet.report;

import java.util.List;

/**
 * Evaluated banded grid intermediate representation consumed uniformly by the browser
 * report viewer, HTML5, PDF, DOCX, DOC, and JSON exporters.
 */
public record EvaluatedGridReport(
        EvaluatedGridBand reportHeader,
        EvaluatedGridBand pageHeader,
        List<EvaluatedGridGroup> groups,
        List<EvaluatedGridBand> bodyRows,
        EvaluatedGridBand pageFooter,
        EvaluatedGridBand reportFooter) {

    public EvaluatedGridReport {
        groups = groups == null ? List.of() : List.copyOf(groups);
        bodyRows = bodyRows == null ? List.of() : List.copyOf(bodyRows);
    }

    public record EvaluatedGridBand(
            String id,
            boolean visible,
            List<ReportGridTrack> columns,
            List<ReportGridTrack> rows,
            List<EvaluatedGridCell> cells,
            String backgroundColor,
            String borderColor,
            boolean showGridLines,
            String alternateRowColor,
            boolean pageBreakBefore,
            boolean pageBreakAfter,
            boolean keepTogether,
            boolean repeatOnEveryPage,
            int gapPx,
            Integer paddingPx) {

        public EvaluatedGridBand {
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : List.copyOf(rows);
            cells = cells == null ? List.of() : List.copyOf(cells);
        }
    }

    public record EvaluatedGridCell(
            int row,
            int column,
            int rowSpan,
            int colSpan,
            ReportGridCellType cellType,
            String label,
            String formattedValue,
            String rawText,
            String chartId,
            EvaluatedReport.EvaluatedChart chart,
            String imageSrc,
            String align,
            String verticalAlign,
            Integer fontSizePt,
            String fontWeight,
            String fontStyle,
            String textColor,
            String backgroundColor,
            String borderStyle,
            String borderColor,
            Integer paddingPx) {
    }

    public record EvaluatedGridGroup(
            int level,
            ReportGridBreakSection breakSection,
            String fieldName,
            String label,
            Object rawValue,
            String displayValue,
            int rowCount,
            EvaluatedGridBand header,
            List<EvaluatedGridGroup> subgroups,
            List<EvaluatedGridBand> bodyRows,
            EvaluatedGridBand footer) {

        public EvaluatedGridGroup {
            subgroups = subgroups == null ? List.of() : List.copyOf(subgroups);
            bodyRows = bodyRows == null ? List.of() : List.copyOf(bodyRows);
        }
    }
}
