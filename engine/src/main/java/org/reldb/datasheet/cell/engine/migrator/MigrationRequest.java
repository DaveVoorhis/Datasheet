package org.reldb.datasheet.cell.engine.migrator;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Locale;

/**
 * Request payload for planning or executing a cross-DBMS database or table copy/migration.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record MigrationRequest(
        String scope,
        String mode,
        String sourceDatasourceId,
        String targetDatasourceId,
        String sourceTable,
        String targetTable,
        List<String> tables,
        String ifTableExists,
        Boolean copyData,
        Boolean includeForeignKeys,
        Boolean includeIndexes,
        Boolean copyMetadata,
        Boolean updateReferences,
        String sourceAction,
        Integer batchSize) {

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
                batchSize);
    }
}
