package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single selectable lookup option for a table column (supporting single or composite values).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record LookupOption(
        @JsonProperty("value") Object value,
        @JsonProperty("label") String label,
        @JsonProperty("values") Map<String, Object> values) {

    @JsonCreator
    public LookupOption {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public LookupOption(Object value, String label) {
        this(value, label, Map.of());
    }
}
