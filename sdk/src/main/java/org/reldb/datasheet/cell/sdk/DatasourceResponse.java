package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response returned by a {@link DatasourcePlugin#handleDatasource(DatasourceRequest)} invocation.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class DatasourceResponse {

    private final int statusCode;
    private final String error;
    private final Boolean readOnly;
    private final Boolean supportsQuery;
    private final List<String> tables;
    private final TableMetadata tableMetadata;
    private final QueryResult queryResult;
    private final Map<String, Object> row;
    private final Integer affected;

    @JsonCreator
    public DatasourceResponse(
            @JsonProperty("statusCode") int statusCode,
            @JsonProperty("error") String error,
            @JsonProperty("readOnly") Boolean readOnly,
            @JsonProperty("supportsQuery") Boolean supportsQuery,
            @JsonProperty("tables") List<String> tables,
            @JsonProperty("tableMetadata") TableMetadata tableMetadata,
            @JsonProperty("queryResult") QueryResult queryResult,
            @JsonProperty("row") Map<String, Object> row,
            @JsonProperty("affected") Integer affected) {
        this.statusCode = statusCode <= 0 ? 200 : statusCode;
        this.error = error;
        this.readOnly = readOnly;
        this.supportsQuery = supportsQuery;
        this.tables = tables == null ? null : List.copyOf(tables);
        this.tableMetadata = tableMetadata;
        this.queryResult = queryResult;
        this.row = row == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(row));
        this.affected = affected;
    }

    public static DatasourceResponse tables(List<String> tables, boolean readOnly, boolean supportsQuery) {
        return new DatasourceResponse(200, null, readOnly, supportsQuery,
                tables == null ? List.of() : tables, null, null, null, null);
    }

    public static DatasourceResponse schema(TableMetadata metadata) {
        return new DatasourceResponse(200, null, null, null, null, metadata, null, null, null);
    }

    public static DatasourceResponse schema(TableMetadata metadata, boolean readOnly) {
        return new DatasourceResponse(200, null, readOnly, null, null, metadata, null, null, null);
    }

    public static DatasourceResponse rows(QueryResult result) {
        return new DatasourceResponse(200, null, null, null, null, null, result, null, null);
    }

    public static DatasourceResponse row(Map<String, Object> row) {
        return new DatasourceResponse(200, null, null, null, null, null, null, row, null);
    }

    public static DatasourceResponse createdRow(Map<String, Object> row) {
        return new DatasourceResponse(201, null, null, null, null, null, null, row, 1);
    }

    public static DatasourceResponse affected(int count) {
        return new DatasourceResponse(200, null, null, null, null, null, null, null, count);
    }

    public static DatasourceResponse affected(int count, Map<String, Object> row) {
        return new DatasourceResponse(200, null, null, null, null, null, null, row, count);
    }

    public static DatasourceResponse notFound(String message) {
        return error(404, message == null ? "Not found" : message);
    }

    public static DatasourceResponse readOnly(String message) {
        return error(403, message == null ? "Datasource is read-only" : message);
    }

    public static DatasourceResponse error(int statusCode, String message) {
        return new DatasourceResponse(statusCode, message == null ? "" : message,
                null, null, null, null, null, null, null);
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 300;
    }
}
