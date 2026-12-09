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
        @JsonProperty("columns") List<ColumnSpec> columns) {

    @JsonCreator
    public CreateTableRequest {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ColumnSpec(
            @JsonProperty("name") String name,
            @JsonProperty("datasheetType") DatasheetType datasheetType,
            @JsonProperty("primaryKey") boolean primaryKey,
            @JsonProperty("autoIncrement") boolean autoIncrement,
            @JsonProperty("nullable") Boolean nullable,
            @JsonProperty("defaultValue") String defaultValue) {

        @JsonCreator
        public ColumnSpec {
            datasheetType = datasheetType == null ? DatasheetType.STRING : datasheetType;
            nullable = nullable == null ? !primaryKey : nullable;
        }
    }
}
