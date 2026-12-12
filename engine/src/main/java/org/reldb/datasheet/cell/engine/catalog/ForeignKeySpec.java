package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Declarative specification for a single-column or composite SQL foreign key constraint.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ForeignKeySpec(
        @JsonProperty("name") String name,
        @JsonProperty("columns") List<String> columns,
        @JsonProperty("referencedTable") String referencedTable,
        @JsonProperty("referencedColumns") List<String> referencedColumns,
        @JsonProperty("onDelete") String onDelete,
        @JsonProperty("onUpdate") String onUpdate) {

    private static final Set<String> VALID_ACTIONS = Set.of(
            "CASCADE", "SET NULL", "RESTRICT", "NO ACTION", "SET DEFAULT");

    @JsonCreator
    public ForeignKeySpec {
        name = (name == null || name.isBlank()) ? null : name.trim();
        columns = columns == null ? List.of() : columns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();
        referencedTable = (referencedTable == null || referencedTable.isBlank()) ? null : referencedTable.trim();
        referencedColumns = referencedColumns == null ? List.of() : referencedColumns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .toList();
        onDelete = normalizeAction(onDelete);
        onUpdate = normalizeAction(onUpdate);
    }

    public static String normalizeAction(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NO ACTION";
        }
        String norm = raw.trim().replace('_', ' ').replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        if (!VALID_ACTIONS.contains(norm)) {
            throw new IllegalArgumentException(
                    "Invalid foreign key referential action '" + raw + "'. Expected one of: " + VALID_ACTIONS);
        }
        return norm;
    }

    public String resolvedName(String tableName) {
        if (name != null && !name.isBlank()) {
            return name;
        }
        String colPart = columns.isEmpty() ? "col" : String.join("_", columns);
        return "fk_" + tableName + "_" + colPart;
    }

    public ForeignKeySpec withColumnsIfEmpty(String columnName) {
        if (!columns.isEmpty()) {
            return this;
        }
        return new ForeignKeySpec(name, List.of(columnName), referencedTable, referencedColumns, onDelete, onUpdate);
    }
}
