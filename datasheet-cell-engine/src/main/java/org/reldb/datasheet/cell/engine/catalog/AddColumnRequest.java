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
        @JsonProperty("foreignKey") ForeignKeySpec foreignKey) {

    @JsonCreator
    public AddColumnRequest {
        datasheetType = datasheetType == null ? DatasheetType.STRING : datasheetType;
        nullable = nullable == null ? Boolean.TRUE : nullable;
    }
}
