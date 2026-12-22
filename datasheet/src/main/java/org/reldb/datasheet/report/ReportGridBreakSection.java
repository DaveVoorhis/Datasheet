package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Locale;

/**
 * Grouping break section inside a {@link ReportGridLayout}, owning both a break header
 * grid band and a break footer grid band.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportGridBreakSection(
        @JsonProperty("id") String id,
        @JsonProperty("fieldName") String fieldName,
        @JsonProperty("label") String label,
        @JsonProperty("sortDirection") String sortDirection,
        @JsonProperty("hideDetailRows") Boolean hideDetailRows,
        @JsonProperty("pageBreakBefore") Boolean pageBreakBefore,
        @JsonProperty("pageBreakAfter") Boolean pageBreakAfter,
        @JsonProperty("keepTogether") Boolean keepTogether,
        @JsonProperty("header") ReportGridBand header,
        @JsonProperty("footer") ReportGridBand footer) {

    @JsonCreator
    public ReportGridBreakSection {
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("ReportGridBreakSection fieldName must not be blank");
        }
        fieldName = fieldName.trim();
        id = (id == null || id.isBlank())
                ? "brk-" + fieldName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-")
                : id.trim();
        label = (label == null || label.isBlank()) ? fieldName : label.trim();
        sortDirection = (sortDirection != null && "DESC".equalsIgnoreCase(sortDirection.trim())) ? "DESC" : "ASC";
        hideDetailRows = hideDetailRows == null ? Boolean.FALSE : hideDetailRows;
        pageBreakBefore = pageBreakBefore == null ? Boolean.FALSE : pageBreakBefore;
        pageBreakAfter = pageBreakAfter == null ? Boolean.FALSE : pageBreakAfter;
        keepTogether = keepTogether == null ? Boolean.TRUE : keepTogether;
        header = header == null ? ReportGridBand.empty(id + "-head", 4, 1) : header;
        footer = footer == null ? ReportGridBand.empty(id + "-foot", 4, 1) : footer;
    }

    @JsonIgnore
    public boolean isHideDetailRows() {
        return Boolean.TRUE.equals(hideDetailRows);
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
}
