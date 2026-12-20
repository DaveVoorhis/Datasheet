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
 * Response returned by a {@link RestEndpointPlugin#handleRequest(EndpointRequest)} invocation.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class EndpointResponse {

    private final int statusCode;
    private final Map<String, String> headers;
    private final Object body;

    @JsonCreator
    public EndpointResponse(
            @JsonProperty("statusCode") int statusCode,
            @JsonProperty("headers") Map<String, String> headers,
            @JsonProperty("body") Object body) {
        this.statusCode = statusCode <= 0 ? 200 : statusCode;
        this.headers = headers == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        this.body = body;
    }

    public static EndpointResponse ok(Object body) {
        return new EndpointResponse(200, Collections.emptyMap(), body);
    }

    public static EndpointResponse created(Object body) {
        return new EndpointResponse(201, Collections.emptyMap(), body);
    }

    public static EndpointResponse noContent() {
        return new EndpointResponse(204, Collections.emptyMap(), null);
    }

    public static EndpointResponse status(int statusCode, Object body) {
        return new EndpointResponse(statusCode, Collections.emptyMap(), body);
    }

    public static EndpointResponse error(int statusCode, String message) {
        return new EndpointResponse(statusCode, Collections.emptyMap(), Map.of("error", message == null ? "" : message));
    }

    public static EndpointResponse notModified(String etag) {
        Map<String, String> headers = (etag != null && !etag.isBlank())
                ? Map.of("ETag", etag)
                : Collections.emptyMap();
        return new EndpointResponse(304, headers, null);
    }

    public static EndpointResponse preconditionFailed(String message) {
        return error(412, message == null || message.isBlank() ? "Precondition Failed" : message);
    }

    public EndpointResponse withHeader(String name, String value) {
        Map<String, String> updated = new LinkedHashMap<>(this.headers);
        updated.put(name, value);
        return new EndpointResponse(this.statusCode, updated, this.body);
    }

    public EndpointResponse withEtag(String etag) {
        if (etag == null || etag.isBlank()) {
            return this;
        }
        return withHeader("ETag", etag);
    }

    @JsonIgnore
    public String header(String name) {
        if (name == null || headers.isEmpty()) {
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
    public String getEtag() {
        return header("ETag");
    }

    @JsonIgnore
    public boolean isNotModified() {
        return statusCode == 304;
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 300;
    }
}
