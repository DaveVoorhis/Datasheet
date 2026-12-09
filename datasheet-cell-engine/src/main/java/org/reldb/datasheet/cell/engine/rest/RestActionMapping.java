package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Declares an imperative or RPC-style REST operation bound to an external REST datasource or resource
 * (e.g. {@code POST /orders/{id}/refund} or {@code POST /chat/completions}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestActionMapping(
        @JsonProperty("name") String name,
        @JsonProperty("method") String method,
        @JsonProperty("pathTemplate") String pathTemplate,
        @JsonProperty("description") String description,
        @JsonProperty("queryParams") List<RestQueryParamSpec> queryParams,
        @JsonProperty("sampleBody") Object sampleBody) {

    @JsonCreator
    public RestActionMapping {
        method = (method == null || method.isBlank()) ? "POST" : method.toUpperCase();
        queryParams = queryParams == null ? List.of() : List.copyOf(queryParams);
    }
}
