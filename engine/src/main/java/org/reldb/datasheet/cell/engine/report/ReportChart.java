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

/**
 * 2D or 3D chart definition embedded inside a {@link ReportDefinition}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportChart(
        @JsonProperty("id") String id,
        @JsonProperty("title") String title,
        @JsonProperty("subtitle") String subtitle,
        @JsonProperty("chartType") ReportChartType chartType,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("filter") String filter,
        @JsonProperty("categoryField") String categoryField,
        @JsonProperty("seriesField") String seriesField,
        @JsonProperty("valueFields") List<String> valueFields,
        @JsonProperty("zField") String zField,
        @JsonProperty("aggregate") ReportAggregateType aggregate,
        @JsonProperty("xAxisLabel") String xAxisLabel,
        @JsonProperty("yAxisLabel") String yAxisLabel,
        @JsonProperty("zAxisLabel") String zAxisLabel,
        @JsonProperty("width") Integer width,
        @JsonProperty("height") Integer height,
        @JsonProperty("showLegend") Boolean showLegend,
        @JsonProperty("showDataLabels") Boolean showDataLabels,
        @JsonProperty("palette") List<String> palette,
        @JsonProperty("cameraElevation") Double cameraElevation,
        @JsonProperty("cameraAzimuth") Double cameraAzimuth,
        @JsonProperty("properties") Map<String, Object> properties) {

    @JsonCreator
    public ReportChart {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ReportChart id must not be blank");
        }
        id = id.trim();
        title = trimOrNull(title);
        if (title == null) {
            title = id;
        }
        subtitle = trimOrNull(subtitle);
        chartType = chartType == null ? ReportChartType.BAR : chartType;
        datasourceId = trimOrNull(datasourceId);
        tableName = trimOrNull(tableName);
        filter = trimOrNull(filter);
        categoryField = trimOrNull(categoryField);
        seriesField = trimOrNull(seriesField);
        valueFields = valueFields == null ? List.of() : List.copyOf(valueFields.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList());
        zField = trimOrNull(zField);
        aggregate = aggregate == null ? ReportAggregateType.SUM : aggregate;
        xAxisLabel = trimOrNull(xAxisLabel);
        yAxisLabel = trimOrNull(yAxisLabel);
        zAxisLabel = trimOrNull(zAxisLabel);
        width = width == null ? 720 : Math.clamp(width, 280, 1600);
        height = height == null ? 400 : Math.clamp(height, 200, 1200);
        showLegend = showLegend == null ? Boolean.TRUE : showLegend;
        showDataLabels = showDataLabels == null ? Boolean.FALSE : showDataLabels;
        palette = palette == null ? List.of() : List.copyOf(palette.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList());
        cameraElevation = cameraElevation == null ? 24.0 : Math.clamp(cameraElevation, 5.0, 85.0);
        cameraAzimuth = cameraAzimuth == null ? 36.0 : cameraAzimuth;
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    @JsonIgnore
    public boolean is3D() {
        return chartType != null && chartType.is3D();
    }

    @JsonIgnore
    public int effectiveWidth() {
        return width == null ? 720 : width;
    }

    @JsonIgnore
    public int effectiveHeight() {
        return height == null ? 400 : height;
    }

    @JsonIgnore
    public boolean isShowLegend() {
        return !Boolean.FALSE.equals(showLegend);
    }

    @JsonIgnore
    public boolean isShowDataLabels() {
        return Boolean.TRUE.equals(showDataLabels);
    }

    public ReportChart withTarget(String updatedDatasourceId, String updatedTableName) {
        return new ReportChart(
                id, title, subtitle, chartType, updatedDatasourceId, updatedTableName, filter,
                categoryField, seriesField, valueFields, zField, aggregate,
                xAxisLabel, yAxisLabel, zAxisLabel, width, height,
                showLegend, showDataLabels, palette, cameraElevation, cameraAzimuth, properties);
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
