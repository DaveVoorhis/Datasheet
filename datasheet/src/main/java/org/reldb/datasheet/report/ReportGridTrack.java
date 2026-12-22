package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Locale;

/**
 * Column or row track definition for a {@link ReportGridBand}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportGridTrack(
        @JsonProperty("label") String label,
        @JsonProperty("size") Double size,
        @JsonProperty("unit") String unit,
        @JsonProperty("minSize") Double minSize,
        @JsonProperty("maxSize") Double maxSize,
        @JsonProperty("resizable") Boolean resizable) {

    @JsonCreator
    public ReportGridTrack {
        label = (label == null || label.isBlank()) ? null : label.trim();
        unit = normalizeUnit(unit);
        if (size != null && (!Double.isFinite(size) || size < 0.0)) {
            throw new IllegalArgumentException("ReportGridTrack size must be finite and >= 0");
        }
        if (minSize != null && (!Double.isFinite(minSize) || minSize < 0.0)) {
            throw new IllegalArgumentException("ReportGridTrack minSize must be finite and >= 0");
        }
        if (maxSize != null && (!Double.isFinite(maxSize) || maxSize <= 0.0)) {
            throw new IllegalArgumentException("ReportGridTrack maxSize must be finite and > 0");
        }
        if (minSize != null && maxSize != null && minSize > maxSize) {
            throw new IllegalArgumentException("ReportGridTrack minSize must be <= maxSize");
        }
        resizable = resizable == null ? Boolean.TRUE : resizable;
    }

    public static ReportGridTrack defaultColumn() {
        return new ReportGridTrack(null, 1.0, "FR", null, null, Boolean.TRUE);
    }

    public static ReportGridTrack defaultRow() {
        return new ReportGridTrack(null, null, "AUTO", null, null, Boolean.TRUE);
    }

    public static ReportGridTrack columnFr(double weight) {
        return new ReportGridTrack(null, weight, "FR", null, null, Boolean.TRUE);
    }

    @JsonIgnore
    public String effectiveUnit(boolean isColumn) {
        if (unit != null) {
            return unit;
        }
        return isColumn ? "FR" : "AUTO";
    }

    @JsonIgnore
    public boolean isResizable() {
        return !Boolean.FALSE.equals(resizable);
    }

    private static String normalizeUnit(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "FR", "PX", "PERCENT", "AUTO" -> upper;
            default -> throw new IllegalArgumentException("Unsupported ReportGridTrack unit: " + raw);
        };
    }
}
