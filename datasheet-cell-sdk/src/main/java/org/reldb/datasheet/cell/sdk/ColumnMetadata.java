package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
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
        @JsonProperty("defaultValue") String defaultValue) {

    @JsonCreator
    public ColumnMetadata {
    }
}
