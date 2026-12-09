package org.reldb.datasheet.cell.engine.resource;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Request payload for exposing (or updating) a datasource as a named {@code ds://} resource.
 */
public record ExposedResourceRequest(
        @JsonProperty("resourceName") String resourceName,
        @JsonProperty("datasourceId") String datasourceId,
        @JsonProperty("description") String description,
        @JsonProperty("includedTables") List<String> includedTables,
        @JsonProperty("readOnly") Boolean readOnly,
        @JsonProperty("allowQuery") Boolean allowQuery,
        @JsonProperty("enabled") Boolean enabled) {

    @JsonCreator
    public ExposedResourceRequest {
    }
}
