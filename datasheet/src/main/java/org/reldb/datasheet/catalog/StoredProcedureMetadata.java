package org.reldb.datasheet.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.reldb.datasheet.sdk.DatasheetType;

import java.util.List;

/**
 * Introspected metadata for a SQL stored procedure or user-defined function.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record StoredProcedureMetadata(
        String datasourceId,
        String name,
        String schema,
        String routineType,
        String language,
        String returnType,
        String definitionSql,
        List<ProcedureParameter> parameters,
        boolean editable) {

    public StoredProcedureMetadata {
        routineType = (routineType == null || routineType.isBlank()) ? "PROCEDURE" : routineType.trim().toUpperCase();
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProcedureParameter(
            int position,
            String name,
            String mode,
            String nativeType,
            DatasheetType datasheetType) {
    }
}
