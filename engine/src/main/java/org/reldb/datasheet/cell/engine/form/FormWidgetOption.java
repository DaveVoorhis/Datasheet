package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Selectable option item for choice widgets such as {@link FormWidgetType#SELECT}
 * and {@link FormWidgetType#RADIO_GROUP}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormWidgetOption(
        @JsonProperty("value") String value,
        @JsonProperty("label") String label,
        @JsonProperty("disabled") Boolean disabled) {

    @JsonCreator
    public FormWidgetOption {
        if (value == null) {
            throw new IllegalArgumentException("Form widget option value must not be null");
        }
        label = (label == null || label.isBlank()) ? value : label.trim();
        disabled = disabled == null ? Boolean.FALSE : disabled;
    }

    public static FormWidgetOption of(String value, String label) {
        return new FormWidgetOption(value, label, Boolean.FALSE);
    }

    public static FormWidgetOption of(String value) {
        return new FormWidgetOption(value, value, Boolean.FALSE);
    }

    @JsonIgnore
    public boolean isDisabled() {
        return Boolean.TRUE.equals(disabled);
    }
}
