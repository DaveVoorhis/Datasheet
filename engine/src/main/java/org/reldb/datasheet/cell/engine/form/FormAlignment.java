package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Alignment configuration for content placed inside a {@link FormCell}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormAlignment(
        @JsonProperty("horizontal") Horizontal horizontal,
        @JsonProperty("vertical") Vertical vertical) {

    public enum Horizontal {
        LEFT,
        CENTER,
        RIGHT,
        STRETCH
    }

    public enum Vertical {
        TOP,
        MIDDLE,
        BOTTOM,
        STRETCH
    }

    @JsonCreator
    public FormAlignment {
        horizontal = horizontal == null ? Horizontal.STRETCH : horizontal;
        vertical = vertical == null ? Vertical.MIDDLE : vertical;
    }

    public static FormAlignment of(Horizontal horizontal, Vertical vertical) {
        return new FormAlignment(horizontal, vertical);
    }
}
