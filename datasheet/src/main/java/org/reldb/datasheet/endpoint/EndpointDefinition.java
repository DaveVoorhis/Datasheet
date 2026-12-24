package org.reldb.datasheet.endpoint;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * First-class Cell definition for a hosted RESTful endpoint ({@code GET}, {@code POST},
 * {@code PUT}, {@code PATCH}, {@code DELETE}).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record EndpointDefinition(
        @JsonProperty("endpointId") String endpointId,
        @JsonProperty("method") String method,
        @JsonProperty("pathTemplate") String pathTemplate,
        @JsonProperty("handlerKind") HandlerKind handlerKind,
        @JsonProperty("pluginName") String pluginName,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("sqlTemplate") String sqlTemplate,
        @JsonProperty("defaultParams") Map<String, Object> defaultParams,
        @JsonProperty("gitRepo") String gitRepo,
        @JsonProperty("gitCommitHash") String gitCommitHash,
        @JsonProperty("runtime") String runtime,
        @JsonProperty("description") String description,
        @JsonProperty("requestSchema") Map<String, Object> requestSchema,
        @JsonProperty("responseSchema") Map<String, Object> responseSchema,
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("managedByGit") Boolean managedByGit) {

    public enum HandlerKind {
        PLUGIN,
        SQL,
        TABLE_RESOURCE,
        PROCEDURE
    }

    @JsonCreator
    public EndpointDefinition {
        method = (method == null || method.isBlank()) ? "GET" : method.trim().toUpperCase();
        pathTemplate = normalizeTemplate(pathTemplate);
        handlerKind = handlerKind == null ? inferHandlerKind(sqlTemplate, tableName) : handlerKind;
        defaultParams = defaultParams == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(defaultParams));
        requestSchema = requestSchema == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(requestSchema));
        responseSchema = responseSchema == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(responseSchema));
        enabled = enabled == null ? Boolean.TRUE : enabled;
        managedByGit = managedByGit == null ? Boolean.FALSE : managedByGit;
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    public boolean isManagedByGit() {
        return Boolean.TRUE.equals(managedByGit);
    }

    private static HandlerKind inferHandlerKind(String sqlTemplate, String tableName) {
        if (sqlTemplate != null && !sqlTemplate.isBlank()) {
            return HandlerKind.SQL;
        }
        if (tableName != null && !tableName.isBlank()) {
            return HandlerKind.TABLE_RESOURCE;
        }
        return HandlerKind.PLUGIN;
    }

    public static String normalizeTemplate(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        if (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
