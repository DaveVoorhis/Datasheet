package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Objects;

/**
 * Complete banded grid layout definition for a {@link ReportDefinition} when
 * {@link ReportDefinition#definitionMode()} is {@link ReportDefinitionMode#GRID}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportGridLayout(
        @JsonProperty("reportHeader") ReportGridBand reportHeader,
        @JsonProperty("pageHeader") ReportGridBand pageHeader,
        @JsonProperty("breakSections") List<ReportGridBreakSection> breakSections,
        @JsonProperty("body") ReportGridBand body,
        @JsonProperty("pageFooter") ReportGridBand pageFooter,
        @JsonProperty("reportFooter") ReportGridBand reportFooter,
        @JsonProperty("syncColumnWidths") Boolean syncColumnWidths) {

    @JsonCreator
    public ReportGridLayout {
        reportHeader = reportHeader == null ? ReportGridBand.empty("report-header", 4, 2) : reportHeader;
        pageHeader = pageHeader == null ? ReportGridBand.empty("page-header", 4, 1, false, true) : pageHeader;
        breakSections = breakSections == null
                ? List.of()
                : List.copyOf(breakSections.stream().filter(Objects::nonNull).toList());
        body = body == null ? ReportGridBand.empty("body", 4, 1, true, false) : body;
        pageFooter = pageFooter == null ? ReportGridBand.empty("page-footer", 3, 1, false, true) : pageFooter;
        reportFooter = reportFooter == null ? ReportGridBand.empty("report-footer", 4, 1) : reportFooter;
        syncColumnWidths = syncColumnWidths == null ? Boolean.TRUE : syncColumnWidths;
    }

    public static ReportGridLayout defaultEmpty() {
        return new ReportGridLayout(
                ReportGridBand.empty("report-header", 4, 2, false, false),
                ReportGridBand.empty("page-header", 4, 1, false, true),
                List.of(),
                ReportGridBand.empty("body", 4, 1, true, false),
                ReportGridBand.empty("page-footer", 3, 1, false, true),
                ReportGridBand.empty("report-footer", 4, 1, false, false),
                Boolean.TRUE);
    }
}
