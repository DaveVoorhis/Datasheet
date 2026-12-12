package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Declares a query parameter supported by a parameterized external REST virtual view.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestQueryParamSpec(
        @JsonProperty("name") String name,
        @JsonProperty("defaultValue") String defaultValue,
        @JsonProperty("description") String description,
        @JsonProperty("required") boolean required) {

    @JsonCreator
    public RestQueryParamSpec {
    }
}
