package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Single aggregate KPI metric rendered in a report KPI card strip, breakpoint subtotal, or grand total bar.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportSummaryMetric(
        @JsonProperty("id") String id,
        @JsonProperty("label") String label,
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("aggregate") ReportAggregateType aggregate,
        @JsonProperty("format") ReportValueFormat format,
        @JsonProperty("currencySymbol") String currencySymbol,
        @JsonProperty("decimals") Integer decimals,
        @JsonProperty("prefix") String prefix,
        @JsonProperty("suffix") String suffix,
        @JsonProperty("accentColor") String accentColor) {

    @JsonCreator
    public ReportSummaryMetric {
        id = trimOrNull(id);
        fieldName = trimOrNull(fieldName);
        aggregate = aggregate == null ? ReportAggregateType.SUM : aggregate;
        format = format == null ? ReportValueFormat.AUTO : format;
        label = trimOrNull(label);
        if (label == null && fieldName != null) {
            label = aggregate.name() + " (" + fieldName + ")";
        } else if (label == null) {
            label = aggregate.name();
        }
        currencySymbol = (currencySymbol == null || currencySymbol.isBlank()) ? "$" : currencySymbol.trim();
        decimals = decimals == null ? null : Math.clamp(decimals, 0, 8);
        prefix = trimOrNull(prefix);
        suffix = trimOrNull(suffix);
        accentColor = trimOrNull(accentColor);
    }

    @JsonIgnore
    public ReportAggregateType effectiveAggregate() {
        return aggregate == null ? ReportAggregateType.SUM : aggregate;
    }

    @JsonIgnore
    public ReportValueFormat effectiveFormat() {
        return format == null ? ReportValueFormat.AUTO : format;
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
