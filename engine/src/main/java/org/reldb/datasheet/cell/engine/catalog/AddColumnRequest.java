package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.reldb.datasheet.cell.sdk.DatasheetType;

/**
 * Declarative request payload for adding a new column to an existing modifiable SQL table
 * via {@code ALTER TABLE ... ADD COLUMN}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AddColumnRequest(
        @JsonProperty("name") String name,
        @JsonProperty("datasheetType") DatasheetType datasheetType,
        @JsonProperty("nullable") Boolean nullable,
        @JsonProperty("defaultValue") String defaultValue,
        @JsonProperty("foreignKey") ForeignKeySpec foreignKey,
        @JsonProperty("customType") String customType) {

    public AddColumnRequest {
        datasheetType = datasheetType == null ? DatasheetType.STRING : datasheetType;
        nullable = nullable == null ? Boolean.TRUE : nullable;
        customType = (customType == null || customType.isBlank()) ? null : customType.trim().toUpperCase();
    }

    public AddColumnRequest(
            String name,
            DatasheetType datasheetType,
            Boolean nullable,
            String defaultValue,
            ForeignKeySpec foreignKey) {
        this(name, datasheetType, nullable, defaultValue, foreignKey, null);
    }

    @JsonCreator
    public static AddColumnRequest fromJson(
            @JsonProperty("name") String name,
            @JsonProperty("datasheetType") String rawDatasheetType,
            @JsonProperty("nullable") Boolean nullable,
            @JsonProperty("defaultValue") String defaultValue,
            @JsonProperty("foreignKey") ForeignKeySpec foreignKey,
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
        return new AddColumnRequest(name, parsedBase, nullable, defaultValue, foreignKey, resolvedCustom);
    }
}
