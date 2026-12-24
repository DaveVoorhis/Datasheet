package org.reldb.datasheet.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.reldb.datasheet.sdk.ColumnMetadata;

import java.util.List;
import java.util.Map;

/**
 * Execution outcome from running a SQL stored procedure or user-defined function.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProcedureExecutionResult(
        String datasourceId,
        String name,
        String routineType,
        @JsonInclude(JsonInclude.Include.ALWAYS) Object returnValue,
        Map<String, Object> outParameters,
        List<ResultSetPayload> resultSets,
        List<Integer> updateCounts,
        long executionTimeMs,
        boolean hasReturnValue) {

    public ProcedureExecutionResult {
        outParameters = outParameters == null ? Map.of() : outParameters;
        resultSets = resultSets == null ? List.of() : List.copyOf(resultSets);
        updateCounts = updateCounts == null ? List.of() : List.copyOf(updateCounts);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResultSetPayload(
            List<ColumnMetadata> columns,
            List<Map<String, Object>> rows,
            boolean truncated) {

        public ResultSetPayload {
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }
}
