package org.reldb.datasheet.app;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.ForeignKeyMetadata;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.List;

/**
 * Virtual relational schemas projecting Datasheet applications as queryable and editable
 * datasources ({@code applications} for the catalog and {@code app:<id>} for individual applications).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ApplicationSchemas {

    public static final String APPLICATIONS_DATASOURCE_ID = CellUri.APPLICATIONS_SEGMENT;
    public static final String APP_PREFIX = CellUri.APP_PREFIX;

    // Catalog-level ("applications") table names
    public static final String TABLE_APPLICATIONS = "Applications";
    public static final String TABLE_APPLICATION_FORMS = "Application_Forms";
    public static final String TABLE_APPLICATION_REPORTS = "Application_Reports";
    public static final String TABLE_APPLICATION_RELEASES = "Application_Releases";

    // Per-application ("app:<id>") table names
    public static final String TABLE_APPLICATION = "Application";
    public static final String TABLE_FORMS = "Forms";
    public static final String TABLE_REPORTS = "Reports";
    public static final String TABLE_RELEASES = "Releases";

    public static List<String> catalogTables() {
        return List.of(TABLE_APPLICATIONS, TABLE_APPLICATION_FORMS, TABLE_APPLICATION_REPORTS, TABLE_APPLICATION_RELEASES);
    }

    public static List<String> perAppTables() {
        return List.of(TABLE_APPLICATION, TABLE_FORMS, TABLE_REPORTS, TABLE_RELEASES);
    }

    public static String canonicalizeCatalogTable(String tableName) {
        return matchTableName(tableName, catalogTables(), "Unknown applications datasource table: ");
    }

    public static String canonicalizePerAppTable(String tableName) {
        return matchTableName(tableName, perAppTables(), "Unknown application datasource table: ");
    }

    public static TableMetadata schemaForCatalog(String tableName) {
        String canonical = canonicalizeCatalogTable(tableName);
        return switch (canonical) {
            case TABLE_APPLICATIONS -> applicationHeaderSchema(APPLICATIONS_DATASOURCE_ID, TABLE_APPLICATIONS, true);
            case TABLE_APPLICATION_FORMS -> applicationFormsCatalogSchema();
            case TABLE_APPLICATION_REPORTS -> applicationReportsCatalogSchema();
            case TABLE_APPLICATION_RELEASES -> applicationReleasesCatalogSchema();
            default -> throw new IllegalArgumentException("Unknown applications datasource table: " + tableName);
        };
    }

    public static TableMetadata schemaForApp(String appId, String tableName) {
        String canonicalDs = APP_PREFIX + ApplicationDefinition.normalizeId(appId);
        String canonicalTable = canonicalizePerAppTable(tableName);
        return switch (canonicalTable) {
            case TABLE_APPLICATION -> applicationHeaderSchema(canonicalDs, TABLE_APPLICATION, false);
            case TABLE_FORMS -> perAppFormsSchema(canonicalDs);
            case TABLE_REPORTS -> perAppReportsSchema(canonicalDs);
            case TABLE_RELEASES -> perAppReleasesSchema(canonicalDs);
            default -> throw new IllegalArgumentException("Unknown application datasource table: " + tableName);
        };
    }

    private static TableMetadata applicationHeaderSchema(
            String datasourceId,
            String tableName,
            boolean catalogScope) {
        return new TableMetadata(
                datasourceId,
                tableName,
                "APPLICATION_VIRTUAL",
                List.of("id"),
                List.of(
                        new ColumnMetadata("id", "STRING", DatasheetType.STRING, false, true, catalogScope, 128, null),
                        new ColumnMetadata("name", "STRING", DatasheetType.STRING, true, false, true, 255, null),
                        new ColumnMetadata("description", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("group", "STRING", DatasheetType.STRING, true, false, true, 240, null),
                        new ColumnMetadata("version", "STRING", DatasheetType.STRING, true, false, true, 64, "1.0.0"),
                        new ColumnMetadata("versionBumpMode", "STRING", DatasheetType.STRING, false, false, true, 16, "manual"),
                        new ColumnMetadata("lastReleasedVersion", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("releaseCount", "INTEGER", DatasheetType.INTEGER, false, false, false, null, "0"),
                        new ColumnMetadata("homeFormId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                        new ColumnMetadata("formIds", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("reportIds", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("showNavigation", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "true"),
                        new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                        new ColumnMetadata("launchPath", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                        new ColumnMetadata("uri", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                        new ColumnMetadata("properties", "JSON", DatasheetType.JSON, true, false, true, null, null),
                        new ColumnMetadata("icon", "TEXT", DatasheetType.TEXT, true, false, true, null, null),
                        new ColumnMetadata("iconUrl", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                        new ColumnMetadata("createdAt", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("updatedAt", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                        new ColumnMetadata("definition", "JSON", DatasheetType.JSON, true, false, true, null, null)),
                List.of(),
                false);
    }

    private static TableMetadata applicationFormsCatalogSchema() {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("appFormKey", "STRING", DatasheetType.STRING, false, true, false, 260, null),
                new ColumnMetadata("applicationId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                new ColumnMetadata("formId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                new ColumnMetadata("orderIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"),
                new ColumnMetadata("isHome", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"));
        List<ForeignKeyMetadata> fks = List.of(
                new ForeignKeyMetadata(
                        "fk_app_forms_app",
                        List.of("applicationId"),
                        TABLE_APPLICATIONS,
                        List.of("id"),
                        "CASCADE",
                        "CASCADE"));
        return new TableMetadata(
                APPLICATIONS_DATASOURCE_ID,
                TABLE_APPLICATION_FORMS,
                "APPLICATION_VIRTUAL",
                List.of("appFormKey"),
                cols,
                List.of(),
                false,
                fks,
                List.of());
    }

    private static TableMetadata applicationReportsCatalogSchema() {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("appReportKey", "STRING", DatasheetType.STRING, false, true, false, 260, null),
                new ColumnMetadata("applicationId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, false, true, 128, null),
                new ColumnMetadata("orderIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"));
        List<ForeignKeyMetadata> fks = List.of(
                new ForeignKeyMetadata(
                        "fk_app_reports_app",
                        List.of("applicationId"),
                        TABLE_APPLICATIONS,
                        List.of("id"),
                        "CASCADE",
                        "CASCADE"));
        return new TableMetadata(
                APPLICATIONS_DATASOURCE_ID,
                TABLE_APPLICATION_REPORTS,
                "APPLICATION_VIRTUAL",
                List.of("appReportKey"),
                cols,
                List.of(),
                false,
                fks,
                List.of());
    }

    private static TableMetadata perAppReportsSchema(String datasourceId) {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("reportId", "STRING", DatasheetType.STRING, false, true, true, 128, null),
                new ColumnMetadata("orderIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"),
                new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                new ColumnMetadata("chartCount", "INTEGER", DatasheetType.INTEGER, true, false, false, null, "0"));
        return new TableMetadata(
                datasourceId,
                TABLE_REPORTS,
                "APPLICATION_VIRTUAL",
                List.of("reportId"),
                cols,
                List.of(),
                false);
    }

    private static TableMetadata perAppFormsSchema(String datasourceId) {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("formId", "STRING", DatasheetType.STRING, false, true, true, 128, null),
                new ColumnMetadata("orderIndex", "INTEGER", DatasheetType.INTEGER, false, false, true, null, "0"),
                new ColumnMetadata("isHome", "BOOLEAN", DatasheetType.BOOLEAN, false, false, true, null, "false"),
                new ColumnMetadata("title", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                new ColumnMetadata("datasourceId", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                new ColumnMetadata("tableName", "STRING", DatasheetType.STRING, true, false, false, 128, null),
                new ColumnMetadata("readOnly", "BOOLEAN", DatasheetType.BOOLEAN, true, false, false, null, "false"));
        return new TableMetadata(
                datasourceId,
                TABLE_FORMS,
                "APPLICATION_VIRTUAL",
                List.of("formId"),
                cols,
                List.of(),
                false);
    }

    private static TableMetadata applicationReleasesCatalogSchema() {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("releaseKey", "STRING", DatasheetType.STRING, false, true, false, 160, null),
                new ColumnMetadata("applicationId", "STRING", DatasheetType.STRING, false, false, false, 128, null),
                new ColumnMetadata("releaseNumber", "INTEGER", DatasheetType.INTEGER, false, false, false, null, "1"),
                new ColumnMetadata("version", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                new ColumnMetadata("releasedAt", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                new ColumnMetadata("channel", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                new ColumnMetadata("target", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                new ColumnMetadata("notes", "TEXT", DatasheetType.TEXT, true, false, false, null, null));
        List<ForeignKeyMetadata> fks = List.of(
                new ForeignKeyMetadata(
                        "fk_app_releases_app",
                        List.of("applicationId"),
                        TABLE_APPLICATIONS,
                        List.of("id"),
                        "CASCADE",
                        "CASCADE"));
        return new TableMetadata(
                APPLICATIONS_DATASOURCE_ID,
                TABLE_APPLICATION_RELEASES,
                "APPLICATION_VIRTUAL",
                List.of("releaseKey"),
                cols,
                List.of(),
                false,
                fks,
                List.of());
    }

    private static TableMetadata perAppReleasesSchema(String datasourceId) {
        List<ColumnMetadata> cols = List.of(
                new ColumnMetadata("releaseNumber", "INTEGER", DatasheetType.INTEGER, false, true, false, null, "1"),
                new ColumnMetadata("version", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                new ColumnMetadata("releasedAt", "STRING", DatasheetType.STRING, false, false, false, 64, null),
                new ColumnMetadata("channel", "STRING", DatasheetType.STRING, true, false, false, 64, null),
                new ColumnMetadata("target", "STRING", DatasheetType.STRING, true, false, false, 255, null),
                new ColumnMetadata("notes", "TEXT", DatasheetType.TEXT, true, false, false, null, null));
        return new TableMetadata(
                datasourceId,
                TABLE_RELEASES,
                "APPLICATION_VIRTUAL",
                List.of("releaseNumber"),
                cols,
                List.of(),
                false);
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
