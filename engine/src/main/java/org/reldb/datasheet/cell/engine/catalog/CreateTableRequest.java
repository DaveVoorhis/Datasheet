package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonAlias;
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
            @JsonProperty("references") ColumnReferenceSpec references,
            @JsonProperty("customType") String customType) {

        public ColumnSpec {
            datasheetType = datasheetType == null ? DatasheetType.STRING : datasheetType;
            nullable = nullable == null ? !primaryKey : nullable;
            customType = (customType == null || customType.isBlank()) ? null : customType.trim().toUpperCase();
        }

        public ColumnSpec(
                String name,
                DatasheetType datasheetType,
                boolean primaryKey,
                boolean autoIncrement,
                Boolean nullable,
                String defaultValue,
                ColumnReferenceSpec references) {
            this(name, datasheetType, primaryKey, autoIncrement, nullable, defaultValue, references, null);
        }

        @JsonCreator
        public static ColumnSpec fromJson(
                @JsonProperty("name") String name,
                @JsonProperty("datasheetType") String rawDatasheetType,
                @JsonProperty("primaryKey") boolean primaryKey,
                @JsonProperty("autoIncrement") @JsonAlias("autoGenerate") boolean autoIncrement,
                @JsonProperty("nullable") Boolean nullable,
                @JsonProperty("defaultValue") String defaultValue,
                @JsonProperty("references") ColumnReferenceSpec references,
                @JsonProperty("customType") String customType) {
            DatasheetType parsedBase = DatasheetType.STRING;
            String resolvedCustom = (customType == null || customType.isBlank()) ? null : customType.trim().toUpperCase();
            if (rawDatasheetType != null && !rawDatasheetType.isBlank()) {
                String norm = rawDatasheetType.trim().toUpperCase();
                boolean matchedBuiltin = false;
                for (DatasheetType candidate : DatasheetType.values()) {
                    if (candidate.name().equals(norm)) {
                        parsedBase = candidate;
                        matchedBuiltin = true;
                        break;
                    }
                }
                if (!matchedBuiltin) {
                    parsedBase = DatasheetType.UNKNOWN;
                    if (resolvedCustom == null) {
                        resolvedCustom = norm;
                    }
                }
            }
            return new ColumnSpec(name, parsedBase, primaryKey, autoIncrement, nullable, defaultValue, references, resolvedCustom);
        }
    }
}
