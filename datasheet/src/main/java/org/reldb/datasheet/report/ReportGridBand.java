package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Grid layout band representing a report header, page header, break header/footer,
 * body detail row, page footer, or report footer.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportGridBand(
        @JsonProperty("id") String id,
        @JsonProperty("visible") Boolean visible,
        @JsonProperty("columns") List<ReportGridTrack> columns,
        @JsonProperty("rows") List<ReportGridTrack> rows,
        @JsonProperty("cells") List<ReportGridCell> cells,
        @JsonProperty("backgroundColor") String backgroundColor,
        @JsonProperty("borderColor") String borderColor,
        @JsonProperty("showGridLines") Boolean showGridLines,
        @JsonProperty("alternateRowColor") String alternateRowColor,
        @JsonProperty("pageBreakBefore") Boolean pageBreakBefore,
        @JsonProperty("pageBreakAfter") Boolean pageBreakAfter,
        @JsonProperty("keepTogether") Boolean keepTogether,
        @JsonProperty("repeatOnEveryPage") Boolean repeatOnEveryPage,
        @JsonProperty("gapPx") Integer gapPx,
        @JsonProperty("paddingPx") Integer paddingPx) {

    public static final int MAX_COLUMNS = 50;
    public static final int MAX_ROWS = 100;

    @JsonCreator
    public ReportGridBand {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ReportGridBand id must not be blank");
        }
        id = id.trim();
        visible = visible == null ? Boolean.TRUE : visible;
        columns = columns == null ? List.of() : List.copyOf(columns.stream().filter(Objects::nonNull).toList());
        rows = rows == null ? List.of() : List.copyOf(rows.stream().filter(Objects::nonNull).toList());
        if (columns.size() > MAX_COLUMNS) {
            throw new IllegalArgumentException("ReportGridBand '" + id + "' column count " + columns.size() + " exceeds maximum " + MAX_COLUMNS);
        }
        if (rows.size() > MAX_ROWS) {
            throw new IllegalArgumentException("ReportGridBand '" + id + "' row count " + rows.size() + " exceeds maximum " + MAX_ROWS);
        }

        List<ReportGridCell> sorted = new ArrayList<>();
        if (cells != null) {
            for (ReportGridCell c : cells) {
                if (c != null) {
                    sorted.add(c);
                }
            }
            sorted.sort(Comparator.comparingInt(ReportGridCell::row).thenComparingInt(ReportGridCell::column));
        }

        Map<String, ReportGridCell> occupied = new HashMap<>();
        for (ReportGridCell cell : sorted) {
            if (cell.row() + cell.effectiveRowSpan() > rows.size()) {
                throw new IllegalArgumentException(
                        "Cell (" + cell.row() + "," + cell.column() + ") with rowSpan=" + cell.effectiveRowSpan()
                                + " exceeds band '" + id + "' row count " + rows.size());
            }
            if (cell.column() + cell.effectiveColSpan() > columns.size()) {
                throw new IllegalArgumentException(
                        "Cell (" + cell.row() + "," + cell.column() + ") with colSpan=" + cell.effectiveColSpan()
                                + " exceeds band '" + id + "' column count " + columns.size());
            }
            for (int r = cell.row(); r < cell.row() + cell.effectiveRowSpan(); r++) {
                for (int c = cell.column(); c < cell.column() + cell.effectiveColSpan(); c++) {
                    String key = r + ":" + c;
                    ReportGridCell prior = occupied.put(key, cell);
                    if (prior != null) {
                        throw new IllegalArgumentException(
                                "Overlapping cells in band '" + id + "' at (" + r + "," + c + "): ("
                                        + prior.row() + "," + prior.column() + ") and ("
                                        + cell.row() + "," + cell.column() + ")");
                    }
                }
            }
        }
        cells = List.copyOf(sorted);
        backgroundColor = trimOrNull(backgroundColor);
        borderColor = trimOrNull(borderColor);
        showGridLines = showGridLines == null ? Boolean.FALSE : showGridLines;
        alternateRowColor = trimOrNull(alternateRowColor);
        pageBreakBefore = pageBreakBefore == null ? Boolean.FALSE : pageBreakBefore;
        pageBreakAfter = pageBreakAfter == null ? Boolean.FALSE : pageBreakAfter;
        keepTogether = keepTogether == null ? Boolean.TRUE : keepTogether;
        repeatOnEveryPage = repeatOnEveryPage == null ? Boolean.FALSE : repeatOnEveryPage;
        gapPx = gapPx == null ? 0 : Math.clamp(gapPx, 0, 48);
        if (paddingPx != null) {
            paddingPx = Math.clamp(paddingPx, 0, 64);
        }
    }

    public static ReportGridBand empty(String id, int colCount, int rowCount) {
        return empty(id, colCount, rowCount, false, false);
    }

    public static ReportGridBand empty(
            String id,
            int colCount,
            int rowCount,
            boolean showGridLines,
            boolean repeatOnEveryPage) {
        int safeCols = Math.clamp(colCount, 1, MAX_COLUMNS);
        int safeRows = Math.clamp(rowCount, 1, MAX_ROWS);
        List<ReportGridTrack> cols = new ArrayList<>(safeCols);
        for (int i = 0; i < safeCols; i++) {
            cols.add(ReportGridTrack.defaultColumn());
        }
        List<ReportGridTrack> rows = new ArrayList<>(safeRows);
        for (int i = 0; i < safeRows; i++) {
            rows.add(ReportGridTrack.defaultRow());
        }
        return new ReportGridBand(
                id,
                Boolean.TRUE,
                cols,
                rows,
                List.of(),
                null,
                null,
                showGridLines,
                null,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                repeatOnEveryPage,
                0,
                null);
    }

    @JsonIgnore
    public boolean isVisible() {
        return !Boolean.FALSE.equals(visible);
    }

    @JsonIgnore
    public boolean isShowGridLines() {
        return Boolean.TRUE.equals(showGridLines);
    }

    @JsonIgnore
    public boolean isPageBreakBefore() {
        return Boolean.TRUE.equals(pageBreakBefore);
    }

    @JsonIgnore
    public boolean isPageBreakAfter() {
        return Boolean.TRUE.equals(pageBreakAfter);
    }

    @JsonIgnore
    public boolean isKeepTogether() {
        return !Boolean.FALSE.equals(keepTogether);
    }

    @JsonIgnore
    public boolean isRepeatOnEveryPage() {
        return Boolean.TRUE.equals(repeatOnEveryPage);
    }

    @JsonIgnore
    public int effectiveGapPx() {
        return gapPx == null ? 0 : Math.max(0, gapPx);
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
