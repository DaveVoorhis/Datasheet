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
 * Multi-level grouping breakpoint controlling group headers, subtotal bars, and conditional page breaks.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportBreakpoint(
        @JsonProperty("id") String id,
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("label") String label,
        @JsonProperty("sortDirection") String sortDirection,
        @JsonProperty("showGroupHeader") Boolean showGroupHeader,
        @JsonProperty("headerTemplate") String headerTemplate,
        @JsonProperty("showSubtotalBar") Boolean showSubtotalBar,
        @JsonProperty("subtotalLabel") String subtotalLabel,
        @JsonProperty("pageBreakBefore") Boolean pageBreakBefore,
        @JsonProperty("pageBreakAfter") Boolean pageBreakAfter,
        @JsonProperty("keepTogether") Boolean keepTogether,
        @JsonProperty("hideDetailRows") Boolean hideDetailRows,
        @JsonProperty("summaryMetrics") List<ReportSummaryMetric> summaryMetrics,
        @JsonProperty("backgroundColor") String backgroundColor) {

    @JsonCreator
    public ReportBreakpoint {
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("ReportBreakpoint fieldName must not be blank");
        }
        fieldName = fieldName.trim();
        id = (id == null || id.isBlank()) ? "bp-" + fieldName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-") : id.trim();
        label = (label == null || label.isBlank()) ? fieldName : label.trim();
        sortDirection = (sortDirection != null && "DESC".equalsIgnoreCase(sortDirection.trim())) ? "DESC" : "ASC";
        showGroupHeader = showGroupHeader == null ? Boolean.TRUE : showGroupHeader;
        headerTemplate = (headerTemplate == null || headerTemplate.isBlank()) ? "{{label}}: {{value}} ({{count}})" : headerTemplate.trim();
        showSubtotalBar = showSubtotalBar == null ? Boolean.TRUE : showSubtotalBar;
        subtotalLabel = (subtotalLabel == null || subtotalLabel.isBlank()) ? "Subtotal — {{value}}" : subtotalLabel.trim();
        pageBreakBefore = pageBreakBefore == null ? Boolean.FALSE : pageBreakBefore;
        pageBreakAfter = pageBreakAfter == null ? Boolean.FALSE : pageBreakAfter;
        keepTogether = keepTogether == null ? Boolean.TRUE : keepTogether;
        hideDetailRows = hideDetailRows == null ? Boolean.FALSE : hideDetailRows;
        summaryMetrics = summaryMetrics == null ? List.of() : List.copyOf(summaryMetrics.stream().filter(Objects::nonNull).toList());
        backgroundColor = (backgroundColor == null || backgroundColor.isBlank()) ? null : backgroundColor.trim();
    }

    @JsonIgnore
    public boolean isShowGroupHeader() {
        return !Boolean.FALSE.equals(showGroupHeader);
    }

    @JsonIgnore
    public boolean isShowSubtotalBar() {
        return !Boolean.FALSE.equals(showSubtotalBar);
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
    public boolean isHideDetailRows() {
        return Boolean.TRUE.equals(hideDetailRows);
    }
}
