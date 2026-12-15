package org.reldb.datasheet.cell.sdk;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.List;

/**
 * Response payload returned by a {@link DatasheetTypePlugin#handleType(DatasheetTypeRequest)} invocation.
 */
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public final class DatasheetTypeResponse {

    private final int statusCode;
    private final boolean valid;
    private final String error;
    private final Object normalizedValue;
    private final String formattedValue;
    private final DatasheetTypeDefinition definition;
    private final List<DatasheetTypeDefinition> definitions;

    @JsonCreator
    public DatasheetTypeResponse(
            @JsonProperty("statusCode") int statusCode,
            @JsonProperty("valid") Boolean valid,
            @JsonProperty("error") String error,
            @JsonProperty("normalizedValue") Object normalizedValue,
            @JsonProperty("formattedValue") String formattedValue,
            @JsonProperty("definition") DatasheetTypeDefinition definition,
            @JsonProperty("definitions") List<DatasheetTypeDefinition> definitions) {
        this.statusCode = statusCode <= 0 ? 200 : statusCode;
        this.valid = valid == null || valid;
        this.error = error;
        this.normalizedValue = normalizedValue;
        this.formattedValue = formattedValue;
        this.definition = definition;
        this.definitions = definitions == null ? null : List.copyOf(definitions);
    }

    public static DatasheetTypeResponse describe(DatasheetTypeDefinition definition) {
        return new DatasheetTypeResponse(200, true, null, null, null, definition,
                definition == null ? List.of() : List.of(definition));
    }

    public static DatasheetTypeResponse describeAll(List<DatasheetTypeDefinition> definitions) {
        DatasheetTypeDefinition first = (definitions == null || definitions.isEmpty()) ? null : definitions.getFirst();
        return new DatasheetTypeResponse(200, true, null, null, null, first, definitions == null ? List.of() : definitions);
    }

    public static DatasheetTypeResponse valid(Object normalizedValue) {
        return new DatasheetTypeResponse(200, true, null, normalizedValue, null, null, null);
    }

    public static DatasheetTypeResponse invalid(String error) {
        return new DatasheetTypeResponse(422, false, error == null ? "Validation failed" : error, null, null, null, null);
    }

    public static DatasheetTypeResponse formatted(String formattedValue) {
        return new DatasheetTypeResponse(200, true, null, null, formattedValue, null, null);
    }

    public static DatasheetTypeResponse error(int statusCode, String message) {
        return new DatasheetTypeResponse(statusCode, false, message == null ? "" : message, null, null, null, null);
    }

    @JsonIgnore
    public boolean isSuccess() {
        return statusCode >= 200 && statusCode < 300;
    }
}
