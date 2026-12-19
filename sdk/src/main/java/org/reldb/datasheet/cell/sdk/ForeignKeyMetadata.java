package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Locale;

/**
 * Unified description of a single-column or composite foreign key relationship.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ForeignKeyMetadata(
        @JsonProperty("name") String name,
        @JsonProperty("columns") List<String> columns,
        @JsonProperty("referencedTable") String referencedTable,
        @JsonProperty("referencedColumns") List<String> referencedColumns,
        @JsonProperty("onDelete") String onDelete,
        @JsonProperty("onUpdate") String onUpdate) {

    @JsonCreator
    public ForeignKeyMetadata {
        columns = columns == null ? List.of() : List.copyOf(columns);
        referencedColumns = referencedColumns == null ? List.of() : List.copyOf(referencedColumns);
        onDelete = (onDelete == null || onDelete.isBlank()) ? "NO ACTION" : onDelete.trim().toUpperCase(Locale.ROOT);
        onUpdate = (onUpdate == null || onUpdate.isBlank()) ? "NO ACTION" : onUpdate.trim().toUpperCase(Locale.ROOT);
    }

    public boolean includesColumn(String columnName) {
        if (columnName == null) {
            return false;
        }
        return columns.stream().anyMatch(c -> c != null && c.equalsIgnoreCase(columnName));
    }

    public boolean isComposite() {
        return columns.size() > 1;
    }
}
