package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Single positioned (optionally spanned) cell inside a {@link ReportGridBand}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportGridCell(
        @JsonProperty("row") int row,
        @JsonProperty("column") int column,
        @JsonProperty("rowSpan") Integer rowSpan,
        @JsonProperty("colSpan") Integer colSpan,
        @JsonProperty("cellType") ReportGridCellType cellType,
        @JsonProperty("label") String label,
        @JsonProperty("text") String text,
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("expression") String expression,
        @JsonProperty("aggregate") ReportAggregateType aggregate,
        @JsonProperty("format") ReportValueFormat format,
        @JsonProperty("currencySymbol") String currencySymbol,
        @JsonProperty("decimals") Integer decimals,
        @JsonProperty("prefix") String prefix,
        @JsonProperty("suffix") String suffix,
        @JsonProperty("chartId") String chartId,
        @JsonProperty("imageSrc") String imageSrc,
        @JsonProperty("align") String align,
        @JsonProperty("verticalAlign") String verticalAlign,
        @JsonProperty("fontSizePt") Integer fontSizePt,
        @JsonProperty("fontWeight") String fontWeight,
        @JsonProperty("fontStyle") String fontStyle,
        @JsonProperty("textColor") String textColor,
        @JsonProperty("backgroundColor") String backgroundColor,
        @JsonProperty("borderStyle") String borderStyle,
        @JsonProperty("borderColor") String borderColor,
        @JsonProperty("paddingPx") Integer paddingPx,
        @JsonProperty("properties") Map<String, Object> properties) {

    @JsonCreator
    public ReportGridCell {
        if (row < 0) {
            throw new IllegalArgumentException("ReportGridCell row must be >= 0, got: " + row);
        }
        if (column < 0) {
            throw new IllegalArgumentException("ReportGridCell column must be >= 0, got: " + column);
        }
        rowSpan = (rowSpan == null || rowSpan <= 1) ? 1 : rowSpan;
        colSpan = (colSpan == null || colSpan <= 1) ? 1 : colSpan;
        cellType = cellType == null ? ReportGridCellType.EMPTY : cellType;
        label = trimOrNull(label);
        text = (text == null || text.isEmpty()) ? null : text;
        fieldName = trimOrNull(fieldName);
        expression = trimOrNull(expression);
        aggregate = aggregate == null ? ReportAggregateType.NONE : aggregate;
        format = format == null ? ReportValueFormat.AUTO : format;
        currencySymbol = trimOrNull(currencySymbol);
        if (decimals != null) {
            decimals = Math.clamp(decimals, 0, 12);
        }
        prefix = (prefix == null || prefix.isEmpty()) ? null : prefix;
        suffix = (suffix == null || suffix.isEmpty()) ? null : suffix;
        chartId = trimOrNull(chartId);
        imageSrc = trimOrNull(imageSrc);
        align = normalizeAlign(align);
        verticalAlign = normalizeVerticalAlign(verticalAlign);
        if (fontSizePt != null) {
            fontSizePt = Math.clamp(fontSizePt, 6, 72);
        }
        fontWeight = normalizeFontWeight(fontWeight);
        fontStyle = normalizeFontStyle(fontStyle);
        textColor = trimOrNull(textColor);
        backgroundColor = trimOrNull(backgroundColor);
        borderStyle = normalizeBorderStyle(borderStyle);
        borderColor = trimOrNull(borderColor);
        if (paddingPx != null) {
            paddingPx = Math.clamp(paddingPx, 0, 64);
        }
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    @JsonIgnore
    public int effectiveRowSpan() {
        return rowSpan == null ? 1 : Math.max(1, rowSpan);
    }

    @JsonIgnore
    public int effectiveColSpan() {
        return colSpan == null ? 1 : Math.max(1, colSpan);
    }

    @JsonIgnore
    public String effectiveAlign() {
        return align == null ? "LEFT" : align;
    }

    @JsonIgnore
    public String effectiveVerticalAlign() {
        return verticalAlign == null ? "MIDDLE" : verticalAlign;
    }

    @JsonIgnore
    public ReportAggregateType effectiveAggregate() {
        return aggregate == null ? ReportAggregateType.NONE : aggregate;
    }

    @JsonIgnore
    public ReportValueFormat effectiveFormat() {
        return format == null ? ReportValueFormat.AUTO : format;
    }

    @JsonIgnore
    public String effectiveBorderStyle() {
        return borderStyle == null ? "INHERIT" : borderStyle;
    }

    private static String normalizeAlign(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "CENTER" -> "CENTER";
            case "RIGHT" -> "RIGHT";
            default -> "LEFT";
        };
    }

    private static String normalizeVerticalAlign(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "TOP" -> "TOP";
            case "BOTTOM" -> "BOTTOM";
            default -> "MIDDLE";
        };
    }

    private static String normalizeFontWeight(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BOLD", "600", "700", "800" -> "BOLD";
            case "SEMIBOLD", "500" -> "SEMIBOLD";
            default -> "NORMAL";
        };
    }

    private static String normalizeFontStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return "ITALIC".equalsIgnoreCase(raw.trim()) ? "ITALIC" : "NORMAL";
    }

    private static String normalizeBorderStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "NONE" -> "NONE";
            case "ALL" -> "ALL";
            case "TOP" -> "TOP";
            case "BOTTOM" -> "BOTTOM";
            case "TOP_BOTTOM" -> "TOP_BOTTOM";
            case "BOX" -> "BOX";
            default -> "INHERIT";
        };
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
