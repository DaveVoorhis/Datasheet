package org.reldb.datasheet.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.reldb.datasheet.sdk.ColumnMetadata;

import java.util.List;

/**
 * Introspected metadata and definition for a physical SQL database view.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SqlViewMetadata(
        String datasourceId,
        String viewName,
        String rawDdl,
        String selectSql,
        List<ColumnMetadata> columns,
        boolean editable) {

    public SqlViewMetadata {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }
}
