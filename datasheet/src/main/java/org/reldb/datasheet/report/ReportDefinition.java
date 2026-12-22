package org.reldb.datasheet.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.util.GroupPathSupport;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Persisted summary report definition combining a primary datasource/view, page setup,
 * header/footer bands, formatted/computed columns, multi-level breakpoints with subtotals,
 * rich composable sections, 2D/3D charts, and a grand-total summary bar.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportDefinition(
        @JsonProperty("id") String id,
        @JsonProperty("title") String title,
        @JsonProperty("subtitle") String subtitle,
        @JsonProperty("description") String description,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("viewParameters") Map<String, String> viewParameters,
        @JsonProperty("filter") String filter,
        @JsonProperty("pageSetup") ReportPageSetup pageSetup,
        @JsonProperty("header") ReportBand header,
        @JsonProperty("footer") ReportBand footer,
        @JsonProperty("columns") List<ReportColumn> columns,
        @JsonProperty("breakpoints") List<ReportBreakpoint> breakpoints,
        @JsonProperty("sections") List<ReportSection> sections,
        @JsonProperty("charts") List<ReportChart> charts,
        @JsonProperty("summaryBar") ReportSummaryBar summaryBar,
        @JsonProperty("properties") Map<String, Object> properties,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("updatedAt") String updatedAt,
        @JsonProperty("group") String group,
        @JsonProperty("codeBehind") ReportCodeBehindConfig codeBehind,
        @JsonProperty("definitionMode") ReportDefinitionMode definitionMode,
        @JsonProperty("gridLayout") ReportGridLayout gridLayout) {

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @JsonCreator
    public ReportDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Report id must not be blank");
        }
        id = normalizeId(id);
        if (!SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "Invalid report id '" + id + "' (expected alphanumeric/._- starting with alphanumeric)");
        }
        title = (title == null || title.isBlank()) ? id : title.trim();
        subtitle = trimOrNull(subtitle);
        description = trimOrNull(description);
        datasourceId = trimOrNull(datasourceId);
        tableName = trimOrNull(tableName);
        if ((datasourceId == null) != (tableName == null)) {
            throw new IllegalArgumentException("Report datasourceId and tableName must either both be set or both be omitted");
        }
        viewParameters = normalizeStringMap(viewParameters);
        filter = trimOrNull(filter);
        pageSetup = pageSetup == null ? ReportPageSetup.defaults() : pageSetup;
        header = header == null ? ReportBand.defaultHeader() : header;
        footer = footer == null ? ReportBand.defaultFooter() : footer;
        columns = columns == null ? List.of() : List.copyOf(columns.stream().filter(Objects::nonNull).toList());
        breakpoints = breakpoints == null ? List.of() : List.copyOf(breakpoints.stream().filter(Objects::nonNull).toList());
        sections = sections == null ? List.of() : List.copyOf(sections.stream().filter(Objects::nonNull).toList());
        charts = charts == null ? List.of() : List.copyOf(charts.stream().filter(Objects::nonNull).toList());
        summaryBar = summaryBar == null ? ReportSummaryBar.disabled() : summaryBar;
        properties = (properties == null || properties.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        String now = Instant.now().toString();
        createdAt = (createdAt == null || createdAt.isBlank()) ? now : createdAt.trim();
        updatedAt = (updatedAt == null || updatedAt.isBlank()) ? now : updatedAt.trim();
        group = GroupPathSupport.normalizeGroup(group);
        definitionMode = definitionMode == null ? ReportDefinitionMode.STRUCTURED : definitionMode;
    }

    public ReportDefinition(
            String id,
            String title,
            String subtitle,
            String description,
            String datasourceId,
            String tableName,
            Map<String, String> viewParameters,
            String filter,
            ReportPageSetup pageSetup,
            ReportBand header,
            ReportBand footer,
            List<ReportColumn> columns,
            List<ReportBreakpoint> breakpoints,
            List<ReportSection> sections,
            List<ReportChart> charts,
            ReportSummaryBar summaryBar,
            Map<String, Object> properties,
            String createdAt,
            String updatedAt,
            String group,
            ReportCodeBehindConfig codeBehind) {
        this(id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, updatedAt, group, codeBehind, ReportDefinitionMode.STRUCTURED, null);
    }

    public ReportDefinition(
            String id,
            String title,
            String subtitle,
            String description,
            String datasourceId,
            String tableName,
            Map<String, String> viewParameters,
            String filter,
            ReportPageSetup pageSetup,
            ReportBand header,
            ReportBand footer,
            List<ReportColumn> columns,
            List<ReportBreakpoint> breakpoints,
            List<ReportSection> sections,
            List<ReportChart> charts,
            ReportSummaryBar summaryBar,
            Map<String, Object> properties,
            String createdAt,
            String updatedAt) {
        this(id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, updatedAt, null, null);
    }

    public static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.toLowerCase(Locale.ROOT).startsWith(CellUri.REPORT_PREFIX)
                ? trimmed.substring(CellUri.REPORT_PREFIX.length()).trim()
                : trimmed;
    }

    @JsonIgnore
    public String fullDatasourceId() {
        return CellUri.REPORT_PREFIX + id;
    }

    @JsonIgnore
    public boolean isGridMode() {
        return definitionMode == ReportDefinitionMode.GRID && gridLayout != null;
    }

    @JsonIgnore
    public ReportDefinitionMode effectiveDefinitionMode() {
        return definitionMode == null ? ReportDefinitionMode.STRUCTURED : definitionMode;
    }

    public ReportDefinition withId(String updatedId) {
        return new ReportDefinition(
                updatedId, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withColumns(List<ReportColumn> updatedColumns) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                updatedColumns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withBreakpoints(List<ReportBreakpoint> updatedBreakpoints) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, updatedBreakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withSections(List<ReportSection> updatedSections) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, updatedSections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withCharts(List<ReportChart> updatedCharts) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, updatedCharts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withGroup(String nextGroup) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), nextGroup, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withCodeBehind(ReportCodeBehindConfig nextCodeBehind) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, nextCodeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withTitleAndSubtitle(String nextTitle, String nextSubtitle) {
        return new ReportDefinition(
                id, nextTitle, nextSubtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, updatedAt, group, codeBehind, definitionMode, gridLayout);
    }

    public ReportDefinition withDefinitionMode(ReportDefinitionMode nextMode) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind,
                nextMode == null ? ReportDefinitionMode.STRUCTURED : nextMode, gridLayout);
    }

    public ReportDefinition withGridLayout(ReportGridLayout nextGridLayout) {
        return new ReportDefinition(
                id, title, subtitle, description, datasourceId, tableName,
                viewParameters, filter, pageSetup, header, footer,
                columns, breakpoints, sections, charts, summaryBar, properties,
                createdAt, Instant.now().toString(), group, codeBehind, definitionMode, nextGridLayout);
    }

    private static Map<String, String> normalizeStringMap(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) {
                out.put(k.trim(), v);
            }
        });
        return Collections.unmodifiableMap(out);
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
