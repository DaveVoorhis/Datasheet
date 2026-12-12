package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Represents an inbound RESTful HTTP request dispatched to a {@link RestEndpointPlugin}.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class EndpointRequest {

    private final String method;
    private final String path;
    private final String pathTemplate;
    private final Map<String, String> pathParams;
    private final Map<String, String> queryParams;
    private final Map<String, String> headers;
    private final Object body;
    private final String rawBody;
    private final String datasourceId;
    private final String transactionId;

    @JsonCreator
    public EndpointRequest(
            @JsonProperty("method") String method,
            @JsonProperty("path") String path,
            @JsonProperty("pathTemplate") String pathTemplate,
            @JsonProperty("pathParams") Map<String, String> pathParams,
            @JsonProperty("queryParams") Map<String, String> queryParams,
            @JsonProperty("headers") Map<String, String> headers,
            @JsonProperty("body") Object body,
            @JsonProperty("rawBody") String rawBody,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("transactionId") String transactionId) {
        this.method = method == null ? "GET" : method.toUpperCase();
        this.path = path == null ? "/" : path;
        this.pathTemplate = pathTemplate;
        this.pathParams = pathParams == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(pathParams));
        this.queryParams = queryParams == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(queryParams));
        this.headers = headers == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        this.body = body;
        this.rawBody = rawBody;
        this.datasourceId = datasourceId;
        this.transactionId = transactionId;
    }

    public static Builder builder() {
        return new Builder();
    }

    @JsonIgnore
    public String pathParam(String name) {
        return pathParams.get(name);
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
    public String header(String name) {
        if (name == null) {
            return null;
        }
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    @JsonIgnore
    public Map<String, Object> bodyAsMap() {
        if (body instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return Collections.emptyMap();
    }

    public static final class Builder {
        private String method = "GET";
        private String path = "/";
        private String pathTemplate;
        private Map<String, String> pathParams = Collections.emptyMap();
        private Map<String, String> queryParams = Collections.emptyMap();
        private Map<String, String> headers = Collections.emptyMap();
        private Object body;
        private String rawBody;
        private String datasourceId;
        private String transactionId;

        public Builder method(String method) {
            this.method = method;
            return this;
        }

        public Builder path(String path) {
            this.path = path;
            return this;
        }

        public Builder pathTemplate(String pathTemplate) {
            this.pathTemplate = pathTemplate;
            return this;
        }

        public Builder pathParams(Map<String, String> pathParams) {
            this.pathParams = pathParams;
            return this;
        }

        public Builder queryParams(Map<String, String> queryParams) {
            this.queryParams = queryParams;
            return this;
        }

        public Builder headers(Map<String, String> headers) {
            this.headers = headers;
            return this;
        }

        public Builder body(Object body) {
            this.body = body;
            return this;
        }

        public Builder rawBody(String rawBody) {
            this.rawBody = rawBody;
            return this;
        }

        public Builder datasourceId(String datasourceId) {
            this.datasourceId = datasourceId;
            return this;
        }

        public Builder transactionId(String transactionId) {
            this.transactionId = transactionId;
            return this;
        }

        public EndpointRequest build() {
            return new EndpointRequest(
                    method, path, pathTemplate, pathParams, queryParams,
                    headers, body, rawBody, datasourceId, transactionId);
        }
    }
}
