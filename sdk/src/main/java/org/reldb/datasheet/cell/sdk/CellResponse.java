package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Response from a cross-Cell invocation via {@link CellContext#callRemoteCell}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record CellResponse(
        @JsonProperty("statusCode") int statusCode,
        @JsonProperty("success") boolean success,
        @JsonProperty("body") Object body,
        @JsonProperty("error") String error) {

    @JsonCreator
    public CellResponse {
    }

    public static CellResponse ok(Object body) {
        return new CellResponse(200, true, body, null);
    }

    public static CellResponse failure(int statusCode, String error) {
        return new CellResponse(statusCode, false, null, error);
    }
}
