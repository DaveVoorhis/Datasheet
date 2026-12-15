package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request payload dispatched to a {@link DatasheetTypePlugin}.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class DatasheetTypeRequest {

    public enum Operation {
        DESCRIBE,
        VALIDATE,
        PARSE,
        FORMAT
    }

    private final Operation operation;
    private final String typeName;
    private final Object value;
    private final Map<String, Object> config;
    private final String datasourceId;
    private final String tableName;
    private final String columnName;
    private final Map<String, Object> row;

    @Builder
    @JsonCreator
    public DatasheetTypeRequest(
            @JsonProperty("operation") Operation operation,
            @JsonProperty("typeName") String typeName,
            @JsonProperty("value") Object value,
            @JsonProperty("config") Map<String, Object> config,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("columnName") String columnName,
            @JsonProperty("row") Map<String, Object> row) {
        this.operation = operation == null ? Operation.DESCRIBE : operation;
        this.typeName = typeName;
        this.value = value;
        this.config = config == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(config));
        this.datasourceId = datasourceId;
        this.tableName = tableName;
        this.columnName = columnName;
        this.row = row == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(row));
    }

    @JsonIgnore
    public String configString(String key, String defaultValue) {
        Object v = config.get(key);
        return v == null ? defaultValue : String.valueOf(v);
    }

    @JsonIgnore
    public Integer configInt(String key, Integer defaultValue) {
        Object v = config.get(key);
        if (v == null) {
            return defaultValue;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
