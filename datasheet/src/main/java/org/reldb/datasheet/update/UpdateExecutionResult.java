package org.reldb.datasheet.update;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Structured result produced by previewing (dry-run) or executing an {@link UpdateConfig}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UpdateExecutionResult(
        String updateId,
        String operation,
        String sourceDatasourceId,
        String sourceTableName,
        String targetDatasourceId,
        String targetTableName,
        boolean dryRun,
        boolean rolledBack,
        int inputRowCount,
        int insertedCount,
        int updatedCount,
        int deletedCount,
        int unchangedCount,
        int unmatchedCount,
        int rejectedCount,
        int errorCount,
        long durationMs,
        List<String> inputColumns,
        List<String> targetColumns,
        List<String> targetPrimaryKeyColumns,
        List<String> matchedColumns,
        List<String> ignoredColumns,
        Map<String, Object> resolvedParameters,
        List<String> warnings,
        List<RowOutcome> sampleOutcomes,
        boolean outcomesTruncated) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RowOutcome(
            int rowIndex,
            String action,
            String primaryKey,
            Map<String, Object> inputRow,
            Map<String, Object> mappedValues,
            Map<String, Object> existingValues,
            String message,
            String rejectedColumn) {

        public RowOutcome(
                int rowIndex,
                String action,
                String primaryKey,
                Map<String, Object> inputRow,
                Map<String, Object> mappedValues,
                String message,
                String rejectedColumn) {
            this(rowIndex, action, primaryKey, inputRow, mappedValues, null, message, rejectedColumn);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ExecutionSummary(
            int inputRowCount,
            int insertedCount,
            int updatedCount,
            int deletedCount,
            int unchangedCount,
            int unmatchedCount,
            int rejectedCount,
            int errorCount,
            boolean rolledBack,
            long durationMs) {
    }

    public ExecutionSummary toSummary() {
        return new ExecutionSummary(
                inputRowCount,
                insertedCount,
                updatedCount,
                deletedCount,
                unchangedCount,
                unmatchedCount,
                rejectedCount,
                errorCount,
                rolledBack,
                durationMs);
    }

    public boolean hasFailures() {
        return rejectedCount > 0 || errorCount > 0;
    }
}
