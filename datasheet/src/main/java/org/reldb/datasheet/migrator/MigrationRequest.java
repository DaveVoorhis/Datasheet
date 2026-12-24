package org.reldb.datasheet.migrator;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.catalog.ForeignKeySpec;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Request payload for planning or executing a datastore/table/view copy or migration.
 * Supports SQL-to-SQL migrations (via Liquibase), non-SQL-to-SQL materialization,
 * brand-new SQL databases, file datastore exports, Datasheet Views, and SQL Views.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record MigrationRequest(
        @JsonProperty("scope") String scope,
        @JsonProperty("mode") String mode,
        @JsonProperty("sourceDatasourceId") String sourceDatasourceId,
        @JsonProperty("targetDatasourceId") String targetDatasourceId,
        @JsonProperty("sourceTable") String sourceTable,
        @JsonProperty("targetTable") String targetTable,
        @JsonProperty("tables") List<String> tables,
        @JsonProperty("ifTableExists") String ifTableExists,
        @JsonProperty("copyData") Boolean copyData,
        @JsonProperty("includeForeignKeys") Boolean includeForeignKeys,
        @JsonProperty("includeIndexes") Boolean includeIndexes,
        @JsonProperty("copyMetadata") Boolean copyMetadata,
        @JsonProperty("updateReferences") Boolean updateReferences,
        @JsonProperty("sourceAction") String sourceAction,
        @JsonProperty("batchSize") Integer batchSize,
        @JsonProperty("targetKind") String targetKind,
        @JsonProperty("includeSqlViews") Boolean includeSqlViews,
        @JsonProperty("sourceParams") Map<String, String> sourceParams,
        @JsonProperty("columnOverrides") List<ColumnOverride> columnOverrides,
        @JsonProperty("additionalForeignKeys") List<ForeignKeySpec> additionalForeignKeys,
        @JsonProperty("newSqlDatabase") NewSqlDatabaseSpec newSqlDatabase,
        @JsonProperty("newFileTarget") NewFileTargetSpec newFileTarget,
        @JsonProperty("newDatasheetView") NewDatasheetViewSpec newDatasheetView) {

    public static final String SCOPE_TABLE = "TABLE";
    public static final String SCOPE_DATABASE = "DATABASE";

    public static final String MODE_COPY = "COPY";
    public static final String MODE_MIGRATE = "MIGRATE";

    public static final String EXISTS_FAIL = "FAIL";
    public static final String EXISTS_SKIP = "SKIP";
    public static final String EXISTS_REPLACE = "REPLACE";
    public static final String EXISTS_APPEND = "APPEND";
    public static final String EXISTS_TRUNCATE_AND_LOAD = "TRUNCATE_AND_LOAD";

    public static final String SOURCE_KEEP = "KEEP";
    public static final String SOURCE_DROP_TABLES = "DROP_TABLES";
    public static final String SOURCE_DISCONNECT = "DISCONNECT_SOURCE";
    public static final String SOURCE_DROP_AND_DISCONNECT = "DROP_TABLES_AND_DISCONNECT";

    public static final String TARGET_SQL_TABLE = "SQL_TABLE";
    public static final String TARGET_NEW_SQL_DATABASE = "NEW_SQL_DATABASE";
    public static final String TARGET_SQL_VIEW = "SQL_VIEW";
    public static final String TARGET_DATASHEET_VIEW = "DATASHEET_VIEW";
    public static final String TARGET_FILE_DATASOURCE = "FILE_DATASOURCE";

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ColumnOverride(
            String sourceColumn,
            String targetName,
            String datasheetType,
            Boolean nullable,
            Boolean primaryKey,
            Integer maxLength,
            String defaultValue) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NewSqlDatabaseSpec(
            String id,
            String jdbcUrl,
            String username,
            String password,
            String driverClassName) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NewFileTargetSpec(
            String id,
            String filePath,
            String format,
            Boolean hasHeader,
            String delimiter,
            String charset,
            String primaryKeyColumn,
            String tableName,
            String description) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NewDatasheetViewSpec(
            String id,
            Boolean materialized,
            Boolean editable,
            String primaryKeyColumn,
            String description,
            String group) {
    }

    @JsonCreator
    public MigrationRequest {
    }

    public String normalizedScope() {
        if (scope == null || scope.isBlank()) {
            return (sourceTable != null && !sourceTable.isBlank()) ? SCOPE_TABLE : SCOPE_DATABASE;
        }
        String norm = scope.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case SCOPE_TABLE, SCOPE_DATABASE -> norm;
            default -> throw new IllegalArgumentException("Invalid migration scope: " + scope + " (expected TABLE or DATABASE)");
        };
    }

    public String normalizedMode() {
        if (mode == null || mode.isBlank()) {
            return MODE_COPY;
        }
        String norm = mode.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case MODE_COPY, MODE_MIGRATE -> norm;
            default -> throw new IllegalArgumentException("Invalid migration mode: " + mode + " (expected COPY or MIGRATE)");
        };
    }

    public String normalizedIfTableExists() {
        if (ifTableExists == null || ifTableExists.isBlank()) {
            return EXISTS_FAIL;
        }
        String norm = ifTableExists.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case EXISTS_FAIL, EXISTS_SKIP, EXISTS_REPLACE, EXISTS_APPEND, EXISTS_TRUNCATE_AND_LOAD -> norm;
            default -> throw new IllegalArgumentException("Invalid ifTableExists policy: " + ifTableExists);
        };
    }

    public String normalizedSourceAction() {
        if (!MODE_MIGRATE.equals(normalizedMode())) {
            return SOURCE_KEEP;
        }
        if (sourceAction == null || sourceAction.isBlank()) {
            return SOURCE_KEEP;
        }
        String norm = sourceAction.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case SOURCE_KEEP, SOURCE_DROP_TABLES, SOURCE_DISCONNECT, SOURCE_DROP_AND_DISCONNECT -> norm;
            default -> throw new IllegalArgumentException("Invalid sourceAction: " + sourceAction);
        };
    }

    public String normalizedTargetKind() {
        if (targetKind == null || targetKind.isBlank()) {
            return TARGET_SQL_TABLE;
        }
        String norm = targetKind.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case TARGET_SQL_TABLE, TARGET_NEW_SQL_DATABASE, TARGET_SQL_VIEW,
                    TARGET_DATASHEET_VIEW, TARGET_FILE_DATASOURCE -> norm;
            default -> throw new IllegalArgumentException("Invalid targetKind: " + targetKind);
        };
    }

    public boolean effectiveCopyData() {
        return copyData == null || copyData;
    }

    public boolean effectiveIncludeForeignKeys() {
        return includeForeignKeys == null || includeForeignKeys;
    }

    public boolean effectiveIncludeIndexes() {
        return includeIndexes == null || includeIndexes;
    }

    public boolean effectiveCopyMetadata() {
        return copyMetadata == null || copyMetadata;
    }

    public boolean effectiveIncludeSqlViews() {
        return Boolean.TRUE.equals(includeSqlViews);
    }

    public boolean effectiveUpdateReferences() {
        if (!MODE_MIGRATE.equals(normalizedMode())) {
            return false;
        }
        return updateReferences == null || updateReferences;
    }

    public int effectiveBatchSize() {
        if (batchSize == null) {
            return 500;
        }
        return Math.clamp(batchSize, 1, 5000);
    }

    public Map<String, String> effectiveSourceParams() {
        return sourceParams == null ? Map.of() : sourceParams;
    }

    public List<ColumnOverride> effectiveColumnOverrides() {
        return columnOverrides == null ? List.of() : columnOverrides;
    }

    public List<ForeignKeySpec> effectiveAdditionalForeignKeys() {
        return additionalForeignKeys == null ? List.of() : additionalForeignKeys;
    }

    public boolean dropsSourceTables() {
        String action = normalizedSourceAction();
        return SOURCE_DROP_TABLES.equals(action) || SOURCE_DROP_AND_DISCONNECT.equals(action);
    }

    public boolean disconnectsSource() {
        String action = normalizedSourceAction();
        return SOURCE_DISCONNECT.equals(action) || SOURCE_DROP_AND_DISCONNECT.equals(action);
    }

    public MigrationRequest withScopeAndSource(String nextScope, String nextSourceDs, String nextSourceTable) {
        return new MigrationRequest(
                nextScope,
                mode,
                nextSourceDs,
                targetDatasourceId,
                nextSourceTable,
                targetTable,
                tables,
                ifTableExists,
                copyData,
                includeForeignKeys,
                includeIndexes,
                copyMetadata,
                updateReferences,
                sourceAction,
                batchSize,
                targetKind,
                includeSqlViews,
                sourceParams,
                columnOverrides,
                additionalForeignKeys,
                newSqlDatabase,
                newFileTarget,
                newDatasheetView);
    }
}
