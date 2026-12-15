package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Unified description of a single column within a Datasheet grid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ColumnMetadata(
        @JsonProperty("name") String name,
        @JsonProperty("nativeType") String nativeType,
        @JsonProperty("datasheetType") DatasheetType datasheetType,
        @JsonProperty("nullable") boolean nullable,
        @JsonProperty("primaryKey") boolean primaryKey,
        @JsonProperty("editable") boolean editable,
        @JsonProperty("maxLength") Integer maxLength,
        @JsonProperty("defaultValue") String defaultValue,
        @JsonProperty("customType") String customType) {

    @JsonCreator
    public ColumnMetadata {
        customType = (customType == null || customType.isBlank()) ? null : customType.trim().toUpperCase();
    }

    public ColumnMetadata(
            String name,
            String nativeType,
            DatasheetType datasheetType,
            boolean nullable,
            boolean primaryKey,
            boolean editable,
            Integer maxLength,
            String defaultValue) {
        this(name, nativeType, datasheetType, nullable, primaryKey, editable, maxLength, defaultValue, null);
    }

    public ColumnMetadata withCustomType(String updatedCustomType) {
        return new ColumnMetadata(
                name, nativeType, datasheetType, nullable, primaryKey, editable,
                maxLength, defaultValue, updatedCustomType);
    }

    @JsonIgnore
    public String effectiveTypeName() {
        if (customType != null && !customType.isBlank()) {
            return customType;
        }
        return datasheetType == null ? DatasheetType.STRING.name() : datasheetType.name();
    }
}
