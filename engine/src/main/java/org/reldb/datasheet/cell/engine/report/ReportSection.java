package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Composable section block within a {@link ReportDefinition} (title banners, KPI strips,
 * rich Markdown text, detail tables, group summary tables, chart grids, secondary datasets, or page breaks).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportSection(
        @JsonProperty("id") String id,
        @JsonProperty("sectionType") ReportSectionType sectionType,
        @JsonProperty("placement") ReportSectionPlacement placement,
        @JsonProperty("title") String title,
        @JsonProperty("subtitle") String subtitle,
        @JsonProperty("content") String content,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("filter") String filter,
        @JsonProperty("groupByField") String groupByField,
        @JsonProperty("chartIds") List<String> chartIds,
        @JsonProperty("metrics") List<ReportSummaryMetric> metrics,
        @JsonProperty("columns") List<ReportColumn> columns,
        @JsonProperty("pageBreakBefore") Boolean pageBreakBefore,
        @JsonProperty("pageBreakAfter") Boolean pageBreakAfter,
        @JsonProperty("visible") Boolean visible,
        @JsonProperty("properties") Map<String, Object> properties) {

    @JsonCreator
    public ReportSection {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ReportSection id must not be blank");
        }
        id = id.trim();
        sectionType = sectionType == null ? ReportSectionType.RICH_TEXT : sectionType;
        placement = placement == null ? ReportSectionPlacement.BODY : placement;
        title = trimOrNull(title);
        subtitle = trimOrNull(subtitle);
        content = (content == null || content.isBlank()) ? null : content;
        datasourceId = trimOrNull(datasourceId);
        tableName = trimOrNull(tableName);
        filter = trimOrNull(filter);
        groupByField = trimOrNull(groupByField);
        chartIds = chartIds == null ? List.of() : List.copyOf(chartIds.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList());
        metrics = metrics == null ? List.of() : List.copyOf(metrics.stream().filter(Objects::nonNull).toList());
        columns = columns == null ? List.of() : List.copyOf(columns.stream().filter(Objects::nonNull).toList());
        pageBreakBefore = pageBreakBefore == null ? Boolean.FALSE : pageBreakBefore;
        pageBreakAfter = pageBreakAfter == null ? Boolean.FALSE : pageBreakAfter;
        visible = visible == null ? Boolean.TRUE : visible;
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    @JsonIgnore
    public boolean isVisible() {
        return !Boolean.FALSE.equals(visible);
    }

    @JsonIgnore
    public boolean isPageBreakBefore() {
        return Boolean.TRUE.equals(pageBreakBefore);
    }

    @JsonIgnore
    public boolean isPageBreakAfter() {
        return Boolean.TRUE.equals(pageBreakAfter);
    }

    public ReportSection withTarget(String updatedDatasourceId, String updatedTableName) {
        return new ReportSection(
                id, sectionType, placement, title, subtitle, content,
                updatedDatasourceId, updatedTableName, filter, groupByField,
                chartIds, metrics, columns, pageBreakBefore, pageBreakAfter, visible, properties);
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
