package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Definition of a single resizeable column track in a {@link FormDefinition} grid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormColumn(
        @JsonProperty("label") String label,
        @JsonProperty("width") Double width,
        @JsonProperty("unit") FormSizeUnit unit,
        @JsonProperty("minWidth") Double minWidth,
        @JsonProperty("maxWidth") Double maxWidth,
        @JsonProperty("resizable") Boolean resizable) {

    @JsonCreator
    public FormColumn {
        label = (label == null || label.isBlank()) ? null : label.trim();
        if (unit == null) {
            unit = width == null ? FormSizeUnit.FR : FormSizeUnit.PX;
        }
        if (unit == FormSizeUnit.AUTO) {
            if (width != null) {
                validatePositiveFinite("Column width", width);
            }
        } else if (width == null) {
            width = switch (unit) {
                case FR -> 1.0;
                case PERCENT -> 25.0;
                default -> 120.0;
            };
        } else {
            validatePositiveFinite("Column width", width);
        }
        if (minWidth != null) {
            validateNonNegativeMinWidth(minWidth);
        }
        if (maxWidth != null) {
            validatePositiveFinite("Column maxWidth", maxWidth);
            if (minWidth != null && maxWidth < minWidth) {
                throw new IllegalArgumentException("Column maxWidth (" + maxWidth + ") must be >= minWidth (" + minWidth + ")");
            }
        }
        resizable = resizable == null ? Boolean.TRUE : resizable;
    }

    public static FormColumn defaultColumn() {
        return new FormColumn(null, 1.0, FormSizeUnit.FR, null, null, Boolean.TRUE);
    }

    public static FormColumn of(double width, FormSizeUnit unit) {
        return new FormColumn(null, width, unit, null, null, Boolean.TRUE);
    }

    public static FormColumn px(double width) {
        return of(width, FormSizeUnit.PX);
    }

    public static FormColumn fr(double weight) {
        return of(weight, FormSizeUnit.FR);
    }

    public static FormColumn percent(double percent) {
        return of(percent, FormSizeUnit.PERCENT);
    }

    public static FormColumn auto() {
        return new FormColumn(null, null, FormSizeUnit.AUTO, null, null, Boolean.TRUE);
    }

    @JsonIgnore
    public boolean isResizable() {
        return Boolean.TRUE.equals(resizable);
    }

    public FormColumn withSize(Double updatedWidth, FormSizeUnit updatedUnit) {
        FormSizeUnit targetUnit = updatedUnit == null ? this.unit : updatedUnit;
        Double targetWidth = targetUnit == FormSizeUnit.AUTO ? null : updatedWidth;
        return new FormColumn(label, targetWidth, targetUnit, minWidth, maxWidth, resizable);
    }

    public FormColumn withBounds(Double updatedMinWidth, Double updatedMaxWidth) {
        return new FormColumn(label, width, unit, updatedMinWidth, updatedMaxWidth, resizable);
    }

    public FormColumn withResizable(boolean updatedResizable) {
        return new FormColumn(label, width, unit, minWidth, maxWidth, updatedResizable);
    }

    public FormColumn withLabel(String updatedLabel) {
        return new FormColumn(updatedLabel, width, unit, minWidth, maxWidth, resizable);
    }

    private static void validatePositiveFinite(String field, double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(field + " must be a finite positive number, got: " + value);
        }
    }

    private static void validateNonNegativeMinWidth(double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException("Column minWidth must be a finite non-negative number, got: " + value);
        }
    }
}
