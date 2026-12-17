package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Locale;

/**
 * Column projection, computed expression, formatting, alignment, sort order, and aggregation settings in a report.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportColumn(
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("label") String label,
        @JsonProperty("expression") String expression,
        @JsonProperty("format") ReportValueFormat format,
        @JsonProperty("currencySymbol") String currencySymbol,
        @JsonProperty("decimals") Integer decimals,
        @JsonProperty("align") String align,
        @JsonProperty("widthPercent") Double widthPercent,
        @JsonProperty("visible") Boolean visible,
        @JsonProperty("sortDirection") String sortDirection,
        @JsonProperty("sortOrder") Integer sortOrder,
        @JsonProperty("aggregate") ReportAggregateType aggregate) {

    @JsonCreator
    public ReportColumn {
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("ReportColumn fieldName must not be blank");
        }
        fieldName = fieldName.trim();
        label = (label == null || label.isBlank()) ? fieldName : label.trim();
        expression = (expression == null || expression.isBlank()) ? null : expression.trim();
        format = format == null ? ReportValueFormat.AUTO : format;
        currencySymbol = (currencySymbol == null || currencySymbol.isBlank()) ? "$" : currencySymbol.trim();
        decimals = decimals == null ? null : Math.clamp(decimals, 0, 8);
        align = normalizeAlign(align);
        widthPercent = (widthPercent == null || Double.isNaN(widthPercent) || Double.isInfinite(widthPercent) || widthPercent <= 0)
                ? null
                : Math.min(100.0, widthPercent);
        visible = visible == null ? Boolean.TRUE : visible;
        sortDirection = normalizeSortDirection(sortDirection);
        aggregate = aggregate == null ? ReportAggregateType.NONE : aggregate;
    }

    public static ReportColumn simple(String fieldName) {
        return new ReportColumn(fieldName, fieldName, null, ReportValueFormat.AUTO, "$", null, "LEFT", null, Boolean.TRUE, "NONE", null, ReportAggregateType.NONE);
    }

    @JsonIgnore
    public boolean isVisible() {
        return !Boolean.FALSE.equals(visible);
    }

    @JsonIgnore
    public ReportValueFormat effectiveFormat() {
        return format == null ? ReportValueFormat.AUTO : format;
    }

    @JsonIgnore
    public ReportAggregateType effectiveAggregate() {
        return aggregate == null ? ReportAggregateType.NONE : aggregate;
    }

    @JsonIgnore
    public String effectiveAlign() {
        if (align != null) {
            return align;
        }
        return switch (effectiveFormat()) {
            case INTEGER, DECIMAL, CURRENCY, PERCENT -> "RIGHT";
            case BOOLEAN -> "CENTER";
            default -> "LEFT";
        };
    }

    private static String normalizeAlign(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "RIGHT" -> "RIGHT";
            case "CENTER", "CENTRE" -> "CENTER";
            default -> "LEFT";
        };
    }

    private static String normalizeSortDirection(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NONE";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "ASC" -> "ASC";
            case "DESC" -> "DESC";
            default -> "NONE";
        };
    }
}
