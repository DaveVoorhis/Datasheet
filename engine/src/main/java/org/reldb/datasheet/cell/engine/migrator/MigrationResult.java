package org.reldb.datasheet.cell.engine.migrator;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Execution report returned after running a cross-DBMS table or database copy/migration.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MigrationResult(
        String status,
        String scope,
        String mode,
        String sourceDatasourceId,
        String sourceDialect,
        String targetDatasourceId,
        String targetDialect,
        String startedAt,
        String finishedAt,
        long durationMs,
        int tablesMigrated,
        int tablesSkipped,
        long totalRowsCopied,
        int foreignKeysCreated,
        int indexesCreated,
        Map<String, Integer> metadataCopied,
        int sourceTablesDropped,
        boolean sourceDisconnected,
        Map<String, Integer> updatedReferences,
        List<TableMigrationResult> tableResults,
        List<String> warnings,
        String ddlScript) {

    public record TableMigrationResult(
            String sourceTable,
            String targetTable,
            String action,
            long sourceRows,
            long rowsCopied,
            long targetRowsAfter,
            boolean countVerified,
            int foreignKeysCreated,
            int indexesCreated,
            boolean sourceDropped,
            String note) {
    }
}
