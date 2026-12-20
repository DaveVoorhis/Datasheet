package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Response from a cross-Cell invocation via {@link CellContext#callRemoteCell}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record CellResponse(
        @JsonProperty("statusCode") int statusCode,
        @JsonProperty("success") boolean success,
        @JsonProperty("body") Object body,
        @JsonProperty("error") String error,
        @JsonProperty("headers") Map<String, String> headers) {

    @JsonCreator
    public CellResponse {
        headers = (headers == null || headers.isEmpty())
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    public CellResponse(int statusCode, boolean success, Object body, String error) {
        this(statusCode, success, body, error, null);
    }

    public static CellResponse ok(Object body) {
        return new CellResponse(200, true, body, null, null);
    }

    public static CellResponse failure(int statusCode, String error) {
        return new CellResponse(statusCode, false, null, error, null);
    }

    public static CellResponse notModified(String etag) {
        Map<String, String> hdrs = (etag != null && !etag.isBlank()) ? Map.of("ETag", etag) : null;
        return new CellResponse(304, true, null, null, hdrs);
    }

    public CellResponse withHeaders(Map<String, String> headers) {
        return new CellResponse(statusCode, success, body, error, headers);
    }

    @JsonIgnore
    public String header(String name) {
        if (name == null || headers == null || headers.isEmpty()) {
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
    public String etag() {
        return header("ETag");
    }
}
