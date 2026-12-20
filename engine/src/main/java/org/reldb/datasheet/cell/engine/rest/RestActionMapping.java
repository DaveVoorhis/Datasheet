package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        @JsonProperty("sampleBody") Object sampleBody,
        @JsonProperty("pathParams") List<RestQueryParamSpec> pathParams,
        @JsonProperty("requestSchema") Map<String, Object> requestSchema,
        @JsonProperty("responseSchema") Map<String, Object> responseSchema) {

    @JsonCreator
    public RestActionMapping {
        method = (method == null || method.isBlank()) ? "POST" : method.toUpperCase();
        queryParams = queryParams == null ? List.of() : List.copyOf(queryParams);
        pathParams = pathParams == null ? List.of() : List.copyOf(pathParams);
        requestSchema = requestSchema == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(requestSchema));
        responseSchema = responseSchema == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(responseSchema));
    }

    public RestActionMapping(
            String name,
            String method,
            String pathTemplate,
            String description,
            List<RestQueryParamSpec> queryParams,
            Object sampleBody) {
        this(name, method, pathTemplate, description, queryParams, sampleBody, List.of(), null, null);
    }
}
