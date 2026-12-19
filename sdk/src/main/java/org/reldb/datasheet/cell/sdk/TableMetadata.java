package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Optional;

/**
 * Unified Schema Definition Object and capability map describing a table or virtual grid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record TableMetadata(
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("tableType") String tableType,
        @JsonProperty("primaryKeyColumns") List<String> primaryKeyColumns,
        @JsonProperty("columns") List<ColumnMetadata> columns,
        @JsonProperty("attachedPlugins") List<PluginMetadata> attachedPlugins,
        @JsonProperty("canAddColumns") boolean canAddColumns,
        @JsonProperty("foreignKeys") List<ForeignKeyMetadata> foreignKeys,
        @JsonProperty("lookups") List<ColumnLookupMetadata> lookups) {

    @JsonCreator
    public TableMetadata {
        primaryKeyColumns = primaryKeyColumns == null ? List.of() : List.copyOf(primaryKeyColumns);
        columns = columns == null ? List.of() : List.copyOf(columns);
        attachedPlugins = attachedPlugins == null ? List.of() : List.copyOf(attachedPlugins);
        foreignKeys = foreignKeys == null ? List.of() : List.copyOf(foreignKeys);
        lookups = lookups == null ? List.of() : List.copyOf(lookups);
    }

    public TableMetadata(
            String datasourceId,
            String tableName,
            String tableType,
            List<String> primaryKeyColumns,
            List<ColumnMetadata> columns,
            List<PluginMetadata> attachedPlugins) {
        this(datasourceId, tableName, tableType, primaryKeyColumns, columns, attachedPlugins, false, List.of(), List.of());
    }

    public TableMetadata(
            String datasourceId,
            String tableName,
            String tableType,
            List<String> primaryKeyColumns,
            List<ColumnMetadata> columns,
            List<PluginMetadata> attachedPlugins,
            boolean canAddColumns) {
        this(datasourceId, tableName, tableType, primaryKeyColumns, columns, attachedPlugins, canAddColumns, List.of(), List.of());
    }

    public TableMetadata withLookups(List<ColumnLookupMetadata> updatedLookups) {
        return new TableMetadata(
                datasourceId, tableName, tableType, primaryKeyColumns,
                columns, attachedPlugins, canAddColumns, foreignKeys, updatedLookups);
    }

    public Optional<ColumnMetadata> findColumn(String columnName) {
        if (columnName == null) {
            return Optional.empty();
        }
        return columns.stream()
                .filter(c -> c != null && c.name() != null && c.name().equalsIgnoreCase(columnName))
                .findFirst();
    }

    public List<ForeignKeyMetadata> findForeignKeysForColumn(String columnName) {
        if (columnName == null) {
            return List.of();
        }
        return foreignKeys.stream()
                .filter(fk -> fk != null && fk.includesColumn(columnName))
                .toList();
    }

    public Optional<ColumnLookupMetadata> findLookupForColumn(String columnName) {
        if (columnName == null) {
            return Optional.empty();
        }
        return lookups.stream()
                .filter(l -> l != null && l.columnName() != null && l.columnName().equalsIgnoreCase(columnName))
                .findFirst();
    }
}
