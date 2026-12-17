package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Grand-total / summary bar configuration rendered at the top, bottom, or both ends of a report.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportSummaryBar(
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("label") String label,
        @JsonProperty("position") String position,
        @JsonProperty("showRowCount") Boolean showRowCount,
        @JsonProperty("metrics") List<ReportSummaryMetric> metrics,
        @JsonProperty("backgroundColor") String backgroundColor) {

    @JsonCreator
    public ReportSummaryBar {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        label = (label == null || label.isBlank()) ? "Grand Totals" : label.trim();
        position = normalizePosition(position);
        showRowCount = showRowCount == null ? Boolean.TRUE : showRowCount;
        metrics = metrics == null ? List.of() : List.copyOf(metrics.stream().filter(Objects::nonNull).toList());
        backgroundColor = (backgroundColor == null || backgroundColor.isBlank()) ? null : backgroundColor.trim();
    }

    public static ReportSummaryBar disabled() {
        return new ReportSummaryBar(Boolean.FALSE, "Grand Totals", "BOTTOM", Boolean.TRUE, List.of(), null);
    }

    @JsonIgnore
    public boolean isEnabled() {
        return !Boolean.FALSE.equals(enabled);
    }

    @JsonIgnore
    public boolean isShowRowCount() {
        return !Boolean.FALSE.equals(showRowCount);
    }

    @JsonIgnore
    public String effectivePosition() {
        return normalizePosition(position);
    }

    private static String normalizePosition(String raw) {
        if (raw == null || raw.isBlank()) {
            return "BOTTOM";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "TOP" -> "TOP";
            case "BOTH" -> "BOTH";
            default -> "BOTTOM";
        };
    }
}
