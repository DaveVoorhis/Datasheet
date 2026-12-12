package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.sdk.DatasheetType;

import java.util.List;

/**
 * Declarative request payload for creating a new SQL table in a connected datasource.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CreateTableRequest(
        @JsonProperty("tableName") String tableName,
        @JsonProperty("columns") List<ColumnSpec> columns,
        @JsonProperty("foreignKeys") List<ForeignKeySpec> foreignKeys) {

    @JsonCreator
    public CreateTableRequest {
        columns = columns == null ? List.of() : List.copyOf(columns);
        foreignKeys = foreignKeys == null ? List.of() : List.copyOf(foreignKeys);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ColumnReferenceSpec(
            @JsonProperty("table") String table,
            @JsonProperty("column") String column,
            @JsonProperty("name") String name,
            @JsonProperty("onDelete") String onDelete,
            @JsonProperty("onUpdate") String onUpdate) {
        @JsonCreator
        public ColumnReferenceSpec {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ColumnSpec(
            @JsonProperty("name") String name,
            @JsonProperty("datasheetType") DatasheetType datasheetType,
            @JsonProperty("primaryKey") boolean primaryKey,
            @JsonProperty("autoIncrement") boolean autoIncrement,
            @JsonProperty("nullable") Boolean nullable,
            @JsonProperty("defaultValue") String defaultValue,
            @JsonProperty("references") ColumnReferenceSpec references) {

        @JsonCreator
        public ColumnSpec {
            datasheetType = datasheetType == null ? DatasheetType.STRING : datasheetType;
            nullable = nullable == null ? !primaryKey : nullable;
        }
    }
}
