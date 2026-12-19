package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Definition of a single resizeable row track in a {@link FormDefinition} grid.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormRow(
        @JsonProperty("label") String label,
        @JsonProperty("height") Double height,
        @JsonProperty("unit") FormSizeUnit unit,
        @JsonProperty("minHeight") Double minHeight,
        @JsonProperty("maxHeight") Double maxHeight,
        @JsonProperty("resizable") Boolean resizable) {

    @JsonCreator
    public FormRow {
        label = (label == null || label.isBlank()) ? null : label.trim();
        if (unit == null) {
            unit = height == null ? FormSizeUnit.AUTO : FormSizeUnit.PX;
        }
        if (unit == FormSizeUnit.AUTO) {
            if (height != null) {
                validatePositiveFinite("Row height", height);
            }
        } else if (height == null) {
            height = switch (unit) {
                case FR -> 1.0;
                case PERCENT -> 10.0;
                default -> 36.0;
            };
        } else {
            validatePositiveFinite("Row height", height);
        }
        if (minHeight != null) {
            validateNonNegativeMinHeight(minHeight);
        }
        if (maxHeight != null) {
            validatePositiveFinite("Row maxHeight", maxHeight);
            if (minHeight != null && maxHeight < minHeight) {
                throw new IllegalArgumentException("Row maxHeight (" + maxHeight + ") must be >= minHeight (" + minHeight + ")");
            }
        }
        resizable = resizable == null ? Boolean.TRUE : resizable;
    }

    public static FormRow defaultRow() {
        return new FormRow(null, null, FormSizeUnit.AUTO, null, null, Boolean.TRUE);
    }

    public static FormRow of(double height, FormSizeUnit unit) {
        return new FormRow(null, height, unit, null, null, Boolean.TRUE);
    }

    public static FormRow px(double height) {
        return of(height, FormSizeUnit.PX);
    }

    public static FormRow fr(double weight) {
        return of(weight, FormSizeUnit.FR);
    }

    public static FormRow percent(double percent) {
        return of(percent, FormSizeUnit.PERCENT);
    }

    public static FormRow auto() {
        return defaultRow();
    }

    @JsonIgnore
    public boolean isResizable() {
        return Boolean.TRUE.equals(resizable);
    }

    public FormRow withSize(Double updatedHeight, FormSizeUnit updatedUnit) {
        FormSizeUnit targetUnit = updatedUnit == null ? this.unit : updatedUnit;
        Double targetHeight = targetUnit == FormSizeUnit.AUTO ? null : updatedHeight;
        return new FormRow(label, targetHeight, targetUnit, minHeight, maxHeight, resizable);
    }

    public FormRow withBounds(Double updatedMinHeight, Double updatedMaxHeight) {
        return new FormRow(label, height, unit, updatedMinHeight, updatedMaxHeight, resizable);
    }

    public FormRow withResizable(boolean updatedResizable) {
        return new FormRow(label, height, unit, minHeight, maxHeight, updatedResizable);
    }

    public FormRow withLabel(String updatedLabel) {
        return new FormRow(updatedLabel, height, unit, minHeight, maxHeight, resizable);
    }

    private static void validatePositiveFinite(String field, double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(field + " must be a finite positive number, got: " + value);
        }
    }

    private static void validateNonNegativeMinHeight(double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException("Row minHeight must be a finite non-negative number, got: " + value);
        }
    }
}
