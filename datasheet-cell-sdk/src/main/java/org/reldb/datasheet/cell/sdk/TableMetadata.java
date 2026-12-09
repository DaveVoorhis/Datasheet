package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Optional;

/**
 * Unified Schema Definition Object and capability map describing a table or virtual grid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TableMetadata(
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("tableType") String tableType,
        @JsonProperty("primaryKeyColumns") List<String> primaryKeyColumns,
        @JsonProperty("columns") List<ColumnMetadata> columns,
        @JsonProperty("attachedPlugins") List<PluginMetadata> attachedPlugins,
        @JsonProperty("canAddColumns") boolean canAddColumns) {

    @JsonCreator
    public TableMetadata {
        primaryKeyColumns = primaryKeyColumns == null ? List.of() : List.copyOf(primaryKeyColumns);
        columns = columns == null ? List.of() : List.copyOf(columns);
        attachedPlugins = attachedPlugins == null ? List.of() : List.copyOf(attachedPlugins);
    }

    public TableMetadata(
            String datasourceId,
            String tableName,
            String tableType,
            List<String> primaryKeyColumns,
            List<ColumnMetadata> columns,
            List<PluginMetadata> attachedPlugins) {
        this(datasourceId, tableName, tableType, primaryKeyColumns, columns, attachedPlugins, false);
    }

    public Optional<ColumnMetadata> findColumn(String columnName) {
        if (columnName == null) {
            return Optional.empty();
        }
        return columns.stream()
                .filter(c -> c.name().equalsIgnoreCase(columnName))
                .findFirst();
    }
}
