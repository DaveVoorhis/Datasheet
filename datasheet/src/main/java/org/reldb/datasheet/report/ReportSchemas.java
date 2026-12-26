package org.reldb.datasheet.report;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.ArrayList;
import java.util.List;

/**
 * Virtual relational schemas projecting Datasheet summary reports as queryable and editable
 * datasources ({@code reports} for the catalog and {@code report:<id>} for individual reports).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ReportSchemas {

    public static final String REPORTS_DATASOURCE_ID = SiteUri.REPORTS_SEGMENT;
    public static final String REPORT_PREFIX = SiteUri.REPORT_PREFIX;

    // Catalog-level ("reports") table names
    public static final String TABLE_REPORTS = "Reports";
    public static final String TABLE_REPORT_COLUMNS = "Report_Columns";
    public static final String TABLE_REPORT_BREAKPOINTS = "Report_Breakpoints";
    public static final String TABLE_REPORT_SECTIONS = "Report_Sections";
    public static final String TABLE_REPORT_CHARTS = "Report_Charts";

    // Per-report ("report:<id>") table names
    public static final String TABLE_REPORT = "Report";
    public static final String TABLE_COLUMNS = "Columns";
    public static final String TABLE_BREAKPOINTS = "Breakpoints";
    public static final String TABLE_SECTIONS = "Sections";
    public static final String TABLE_CHARTS = "Charts";

    public static List<String> catalogTables() {
        return List.of(
                TABLE_REPORTS,
                TABLE_REPORT_COLUMNS,
                TABLE_REPORT_BREAKPOINTS,
                TABLE_REPORT_SECTIONS,
                TABLE_REPORT_CHARTS);
    }

    public static List<String> perReportTables() {
        return List.of(TABLE_REPORT, TABLE_COLUMNS, TABLE_BREAKPOINTS, TABLE_SECTIONS, TABLE_CHARTS);
    }

    public static String canonicalizeCatalogTable(String tableName) {
        return matchTableName(tableName, catalogTables(), "Unknown reports datasource table: ");
    }

    public static String canonicalizePerReportTable(String tableName) {
        return matchTableName(tableName, perReportTables(), "Unknown report datasource table: ");
    }

    public static TableMetadata schemaForCatalog(String tableName) {
        String canonical = canonicalizeCatalogTable(tableName);
        return switch (canonical) {
            case TABLE_REPORTS -> reportHeaderSchema(REPORTS_DATASOURCE_ID, TABLE_REPORTS, true);
            case TABLE_REPORT_COLUMNS -> columnsSchema(REPORTS_DATASOURCE_ID, TABLE_REPORT_COLUMNS, true);
            case TABLE_REPORT_BREAKPOINTS -> breakpointsSchema(REPORTS_DATASOURCE_ID, TABLE_REPORT_BREAKPOINTS, true);
            case TABLE_REPORT_SECTIONS -> sectionsSchema(REPORTS_DATASOURCE_ID, TABLE_REPORT_SECTIONS, true);
            case TABLE_REPORT_CHARTS -> chartsSchema(REPORTS_DATASOURCE_ID, TABLE_REPORT_CHARTS, true);
            default -> throw new IllegalArgumentException("Unknown reports datasource table: " + tableName);
        };
    }

    public static TableMetadata schemaForReport(String reportId, String tableName) {
        String canonicalDs = REPORT_PREFIX + ReportDefinition.normalizeId(reportId);
        String canonicalTable = canonicalizePerReportTable(tableName);
        return switch (canonicalTable) {
            case TABLE_REPORT -> reportHeaderSchema(canonicalDs, TABLE_REPORT, false);
            case TABLE_COLUMNS -> columnsSchema(canonicalDs, TABLE_COLUMNS, false);
            case TABLE_BREAKPOINTS -> breakpointsSchema(canonicalDs, TABLE_BREAKPOINTS, false);
            case TABLE_SECTIONS -> sectionsSchema(canonicalDs, TABLE_SECTIONS, false);
            case TABLE_CHARTS -> chartsSchema(canonicalDs, TABLE_CHARTS, false);
            default -> throw new IllegalArgumentException("Unknown report datasource table: " + tableName);
        };
    }

    private static TableMetadata reportHeaderSchema(String datasourceId, String tableName, boolean catalogScope) {
        return new TableMetadata(
                datasourceId,
                tableName,
                "REPORT_VIRTUAL",
                List.of("id"),
                List.of(
                        new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, true, catalogScope, 128, null),
                        new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                        new ColumnMetadata("subtitle", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                        new ColumnMetadata("description", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, true, 128, null),
                        new ColumnMetadata("viewParameters", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("filter", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("pageSetup", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("header", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("footer", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("summaryBar", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("group", "STRING", DatasheetType.STRING, true, false, true, 240, null),
                        new ColumnMetadata("codeBehind", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("definitionMode", "ENUM", DatasheetType.STRING, true, false, true, 24, ReportDefinitionMode.STRUCTURED.name()),
                        new ColumnMetadata("gridLayout", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("uri", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                        new ColumnMetadata("createdAt", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("updatedAt", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("definition", "JSON", DatasheetType.JSON, true, false, true, null, null)),
                List.of(),
                false);
    }

    private static TableMetadata columnsSchema(String datasourceId, String tableName, boolean includeReportId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeReportId) {
            pk = List.of("columnKey");
            cols.add(new ColumnMetadata("columnKey", "STRING", DatasheetType.STRING, false, true, false, 260, null));
            cols.add(new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_report_columns_report", List.of("reportId"), TABLE_REPORTS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("fieldName");
        }
        cols.add(new ColumnMetadata("columnOrder", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"));
        cols.add(new ColumnMetadata("fieldName", "STRING", DatasheetType.STRING, false, !includeReportId, true, 128, null));
        cols.add(new ColumnMetadata("label", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("expression", "TEXT", DatasheetType.TEXT, true, false, true, null, null));
        cols.add(new ColumnMetadata("format", "ENUM", DatasheetType.STRING, false, false, true, 24, ReportValueFormat.AUTO.name()));
        cols.add(new ColumnMetadata("currencySymbol", "STRING", DatasheetType.STRING, true, false, true, 8, "$"));
        cols.add(new ColumnMetadata("decimals", "INTEGER", DatasheetType.INTEGER, true, false, true, null, null));
        cols.add(new ColumnMetadata("align", "ENUM", DatasheetType.STRING, true, false, true, 16, "LEFT"));
        cols.add(new ColumnMetadata("widthPercent", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, null));
        cols.add(new ColumnMetadata("visible", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("sortDirection", "ENUM", DatasheetType.STRING, false, false, true, 16, "NONE"));
        cols.add(new ColumnMetadata("sortOrder", "INTEGER", DatasheetType.INTEGER, true, false, true, null, null));
        cols.add(new ColumnMetadata("aggregate", "ENUM", DatasheetType.STRING, false, false, true, 24, ReportAggregateType.NONE.name()));
        return new TableMetadata(datasourceId, tableName, "REPORT_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static TableMetadata breakpointsSchema(String datasourceId, String tableName, boolean includeReportId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeReportId) {
            pk = List.of("breakpointKey");
            cols.add(new ColumnMetadata("breakpointKey", "STRING", DatasheetType.STRING, false, true, false, 260, null));
            cols.add(new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_report_breakpoints_report", List.of("reportId"), TABLE_REPORTS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("id");
        }
        cols.add(new ColumnMetadata("level", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"));
        cols.add(new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, !includeReportId, true, 128, null));
        cols.add(new ColumnMetadata("fieldName", "STRING", DatasheetType.STRING, false, false, true, 128, null));
        cols.add(new ColumnMetadata("label", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("sortDirection", "ENUM", DatasheetType.STRING, false, false, true, 16, "ASC"));
        cols.add(new ColumnMetadata("showGroupHeader", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("headerTemplate", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("showSubtotalBar", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("subtotalLabel", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("pageBreakBefore", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("pageBreakAfter", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("keepTogether", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("hideDetailRows", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("summaryMetrics", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("backgroundColor", "STRING", DatasheetType.STRING, true, false, true, 32, null));
        return new TableMetadata(datasourceId, tableName, "REPORT_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static TableMetadata sectionsSchema(String datasourceId, String tableName, boolean includeReportId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeReportId) {
            pk = List.of("sectionKey");
            cols.add(new ColumnMetadata("sectionKey", "STRING", DatasheetType.STRING, false, true, false, 260, null));
            cols.add(new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_report_sections_report", List.of("reportId"), TABLE_REPORTS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("id");
        }
        cols.add(new ColumnMetadata("sectionOrder", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"));
        cols.add(new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, !includeReportId, true, 128, null));
        cols.add(new ColumnMetadata("sectionType", "ENUM", DatasheetType.STRING, false, false, true, 32, ReportSectionType.RICH_TEXT.name()));
        cols.add(new ColumnMetadata("placement", "ENUM", DatasheetType.STRING, false, false, true, 24, ReportSectionPlacement.BODY.name()));
        cols.add(new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("subtitle", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("content", "TEXT", DatasheetType.TEXT, true, false, true, null, null));
        cols.add(new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("filter", "TEXT", DatasheetType.TEXT, true, false, true, null, null));
        cols.add(new ColumnMetadata("groupByField", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("chartIds", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("metrics", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("columns", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("pageBreakBefore", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("pageBreakAfter", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("visible", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null));
        return new TableMetadata(datasourceId, tableName, "REPORT_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static TableMetadata chartsSchema(String datasourceId, String tableName, boolean includeReportId) {
        List<ColumnMetadata> cols = new ArrayList<>();
        List<String> pk;
        List<ForeignKeyMetadata> fks = List.of();
        if (includeReportId) {
            pk = List.of("chartKey");
            cols.add(new ColumnMetadata("chartKey", "STRING", DatasheetType.STRING, false, true, false, 260, null));
            cols.add(new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, false, true, 128, null));
            fks = List.of(new ForeignKeyMetadata(
                    "fk_report_charts_report", List.of("reportId"), TABLE_REPORTS, List.of("id"), "CASCADE", "CASCADE"));
        } else {
            pk = List.of("id");
        }
        cols.add(new ColumnMetadata("chartOrder", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"));
        cols.add(new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, !includeReportId, true, 128, null));
        cols.add(new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("subtitle", "STRING", DatasheetType.STRING, true, false, true, 255, null));
        cols.add(new ColumnMetadata("chartType", "ENUM", DatasheetType.STRING, false, false, true, 32, ReportChartType.BAR.name()));
        cols.add(new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("filter", "TEXT", DatasheetType.TEXT, true, false, true, null, null));
        cols.add(new ColumnMetadata("categoryField", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("seriesField", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("valueFields", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("zField", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("aggregate", "ENUM", DatasheetType.STRING, false, false, true, 24, ReportAggregateType.SUM.name()));
        cols.add(new ColumnMetadata("xAxisLabel", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("yAxisLabel", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("zAxisLabel", "STRING", DatasheetType.STRING, true, false, true, 128, null));
        cols.add(new ColumnMetadata("width", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "720"));
        cols.add(new ColumnMetadata("height", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "400"));
        cols.add(new ColumnMetadata("showLegend", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"));
        cols.add(new ColumnMetadata("showDataLabels", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        cols.add(new ColumnMetadata("palette", "JSON", DatasheetType.JSON, true, false, true, null, null));
        cols.add(new ColumnMetadata("cameraElevation", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, "24"));
        cols.add(new ColumnMetadata("cameraAzimuth", "DECIMAL", DatasheetType.DECIMAL, true, false, true, null, "36"));
        cols.add(new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null));
        return new TableMetadata(datasourceId, tableName, "REPORT_VIRTUAL", pk, cols, List.of(), false, fks, List.of());
    }

    private static String matchTableName(String tableName, List<String> candidates, String errorPrefix) {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("Table name must not be blank");
        }
        String trimmed = tableName.trim();
        for (String candidate : candidates) {
            if (candidate.equalsIgnoreCase(trimmed)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(errorPrefix + tableName);
    }
}
