package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Configuration for an external RESTful API mounted into a Cell as a virtual Datasheet datasource.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestDatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("baseUrl") String baseUrl,
        @JsonProperty("authType") String authType,
        @JsonProperty("authToken") String authToken,
        @JsonProperty("authHeader") String authHeader,
        @JsonProperty("defaultHeaders") Map<String, String> defaultHeaders,
        @JsonProperty("resources") List<RestResourceMapping> resources,
        @JsonProperty("operations") List<RestActionMapping> operations,
        @JsonProperty("readOnly") boolean readOnly) {

    @JsonCreator
    public RestDatasourceConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("REST datasource id must not be blank");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("REST datasource baseUrl must not be blank");
        }
        baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        authType = (authType == null || authType.isBlank()) ? "NONE" : authType.toUpperCase();
        defaultHeaders = defaultHeaders == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(defaultHeaders));
        resources = resources == null ? List.of() : List.copyOf(resources);
        operations = operations == null ? List.of() : List.copyOf(operations);
    }

    public RestDatasourceConfig(
            String id,
            String baseUrl,
            String authType,
            String authToken,
            String authHeader,
            Map<String, String> defaultHeaders,
            List<RestResourceMapping> resources,
            boolean readOnly) {
        this(id, baseUrl, authType, authToken, authHeader, defaultHeaders, resources, List.of(), readOnly);
    }

    public Optional<RestResourceMapping> findResource(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return resources.stream()
                .filter(r -> r.name().equalsIgnoreCase(name))
                .findFirst();
    }
}
