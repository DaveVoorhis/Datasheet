package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Declares a query or path parameter supported by a parameterized external REST virtual view or operation.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RestQueryParamSpec(
        @JsonProperty("name") String name,
        @JsonProperty("defaultValue") String defaultValue,
        @JsonProperty("description") String description,
        @JsonProperty("required") boolean required,
        @JsonProperty("type") String type,
        @JsonProperty("format") String format,
        @JsonProperty("enum") List<String> enumValues) {

    @JsonCreator
    public RestQueryParamSpec {
        enumValues = (enumValues == null || enumValues.isEmpty()) ? null : List.copyOf(enumValues);
    }

    public RestQueryParamSpec(String name, String defaultValue, String description, boolean required) {
        this(name, defaultValue, description, required, null, null, null);
    }
}
