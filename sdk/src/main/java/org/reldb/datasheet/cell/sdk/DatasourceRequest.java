package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents a datasource operation dispatched to a {@link DatasourcePlugin}.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class DatasourceRequest {

    public enum Operation {
        LIST_TABLES,
        INSPECT_TABLE,
        LIST_ROWS,
        GET_ROW,
        INSERT_ROW,
        UPDATE_ROW,
        DELETE_ROW,
        QUERY
    }

    private final Operation operation;
    private final String datasourceId;
    private final String tableName;
    private final String primaryKey;
    private final Map<String, String> queryParams;
    private final int limit;
    private final int offset;
    private final String cursor;
    private final String sortBy;
    private final String sortDir;
    private final String filter;
    private final String filterColumn;
    private final boolean includeTotal;
    private final Map<String, Object> values;
    private final String methodOverride;
    private final String sql;
    private final List<Object> params;
    private final Map<String, Object> config;
    private final String transactionId;

    @Builder
    @JsonCreator
    public DatasourceRequest(
            @JsonProperty("operation") Operation operation,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("tableName") String tableName,
            @JsonProperty("primaryKey") String primaryKey,
            @JsonProperty("queryParams") Map<String, String> queryParams,
            @JsonProperty("limit") Integer limit,
            @JsonProperty("offset") Integer offset,
            @JsonProperty("cursor") String cursor,
            @JsonProperty("sortBy") String sortBy,
            @JsonProperty("sortDir") String sortDir,
            @JsonProperty("filter") String filter,
            @JsonProperty("filterColumn") String filterColumn,
            @JsonProperty("includeTotal") Boolean includeTotal,
            @JsonProperty("values") Map<String, Object> values,
            @JsonProperty("methodOverride") String methodOverride,
            @JsonProperty("sql") String sql,
            @JsonProperty("params") List<Object> params,
            @JsonProperty("config") Map<String, Object> config,
            @JsonProperty("transactionId") String transactionId) {
        this.operation = operation == null ? Operation.LIST_TABLES : operation;
        this.datasourceId = datasourceId;
        this.tableName = tableName;
        this.primaryKey = primaryKey;
        this.queryParams = queryParams == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
        this.limit = limit == null || limit <= 0 ? 100 : limit;
        this.offset = offset == null || offset < 0 ? 0 : offset;
        this.cursor = cursor;
        this.sortBy = sortBy;
        this.sortDir = sortDir;
        this.filter = filter;
        this.filterColumn = filterColumn;
        this.includeTotal = includeTotal == null || includeTotal;
        this.values = values == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        this.methodOverride = methodOverride;
        this.sql = sql;
        this.params = params == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(params));
        this.config = config == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(config));
        this.transactionId = transactionId;
    }

    @JsonIgnore
    public String queryParam(String name) {
        return queryParams.get(name);
    }

    @JsonIgnore
    public String queryParam(String name, String defaultValue) {
        String value = queryParams.get(name);
        return (value == null || value.isBlank()) ? defaultValue : value;
    }

    @JsonIgnore
    public Object configValue(String key) {
        return config.get(key);
    }

    @JsonIgnore
    public String configString(String key, String defaultValue) {
        Object val = configValue(key);
        return val == null ? defaultValue : String.valueOf(val);
    }
}
