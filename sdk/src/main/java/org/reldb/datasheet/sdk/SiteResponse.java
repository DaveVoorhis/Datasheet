package org.reldb.datasheet.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Response from a cross-Site invocation via {@link SiteContext#callRemoteSite}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record SiteResponse(
        @JsonProperty("statusCode") int statusCode,
        @JsonProperty("success") boolean success,
        @JsonProperty("body") Object body,
        @JsonProperty("error") String error,
        @JsonProperty("headers") Map<String, String> headers) {

    @JsonCreator
    public SiteResponse {
        headers = (headers == null || headers.isEmpty())
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    public SiteResponse(int statusCode, boolean success, Object body, String error) {
        this(statusCode, success, body, error, null);
    }

    public static SiteResponse ok(Object body) {
        return new SiteResponse(200, true, body, null, null);
    }

    public static SiteResponse failure(int statusCode, String error) {
        return new SiteResponse(statusCode, false, null, error, null);
    }

    public static SiteResponse notModified(String etag) {
        Map<String, String> hdrs = (etag != null && !etag.isBlank()) ? Map.of("ETag", etag) : null;
        return new SiteResponse(304, true, null, null, hdrs);
    }

    public SiteResponse withHeaders(Map<String, String> headers) {
        return new SiteResponse(statusCode, success, body, error, headers);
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
