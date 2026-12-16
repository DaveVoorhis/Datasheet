package org.reldb.datasheet.cell.engine.form;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A single grid cell at {@code (row, column)} within a {@link FormDefinition}.
 * Each cell is either {@link FormCellContentKind#EMPTY}, contains a {@link FormWidget},
 * or embeds a predefined form as a {@link SubformRef}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FormCell(
        @JsonProperty("row") int row,
        @JsonProperty("column") int column,
        @JsonProperty("rowSpan") Integer rowSpan,
        @JsonProperty("colSpan") Integer colSpan,
        @JsonProperty("contentKind") FormCellContentKind contentKind,
        @JsonProperty("widget") FormWidget widget,
        @JsonProperty("subform") SubformRef subform) {

    @JsonCreator
    public FormCell {
        if (row < 0) {
            throw new IllegalArgumentException("Cell row index must be >= 0, got: " + row);
        }
        if (column < 0) {
            throw new IllegalArgumentException("Cell column index must be >= 0, got: " + column);
        }
        rowSpan = rowSpan == null ? 1 : rowSpan;
        colSpan = colSpan == null ? 1 : colSpan;
        if (rowSpan < 1) {
            throw new IllegalArgumentException("Cell rowSpan must be >= 1, got: " + rowSpan);
        }
        if (colSpan < 1) {
            throw new IllegalArgumentException("Cell colSpan must be >= 1, got: " + colSpan);
        }

        if (widget != null && subform != null) {
            throw new IllegalArgumentException(
                    "Cell (" + row + "," + column + ") cannot contain both a widget and a subform");
        }
        if (contentKind == null) {
            if (widget != null) {
                contentKind = FormCellContentKind.WIDGET;
            } else if (subform != null) {
                contentKind = FormCellContentKind.SUBFORM;
            } else {
                contentKind = FormCellContentKind.EMPTY;
            }
        }
        switch (contentKind) {
            case EMPTY -> {
                if (widget != null || subform != null) {
                    throw new IllegalArgumentException(
                            "EMPTY cell (" + row + "," + column + ") must not carry widget or subform");
                }
            }
            case WIDGET -> {
                if (widget == null) {
                    throw new IllegalArgumentException(
                            "WIDGET cell (" + row + "," + column + ") requires a non-null widget");
                }
            }
            case SUBFORM -> {
                if (subform == null) {
                    throw new IllegalArgumentException(
                            "SUBFORM cell (" + row + "," + column + ") requires a non-null subform");
                }
            }
        }
    }

    public static FormCell empty(int row, int column) {
        return new FormCell(row, column, 1, 1, FormCellContentKind.EMPTY, null, null);
    }

    public static FormCell widget(int row, int column, FormWidget widget) {
        return new FormCell(row, column, 1, 1, FormCellContentKind.WIDGET, widget, null);
    }

    public static FormCell widget(int row, int column, int rowSpan, int colSpan, FormWidget widget) {
        return new FormCell(row, column, rowSpan, colSpan, FormCellContentKind.WIDGET, widget, null);
    }

    public static FormCell subform(int row, int column, SubformRef subform) {
        return new FormCell(row, column, 1, 1, FormCellContentKind.SUBFORM, null, subform);
    }

    public static FormCell subform(int row, int column, int rowSpan, int colSpan, SubformRef subform) {
        return new FormCell(row, column, rowSpan, colSpan, FormCellContentKind.SUBFORM, null, subform);
    }

    @JsonIgnore
    public int effectiveRowSpan() {
        return rowSpan;
    }

    @JsonIgnore
    public int effectiveColSpan() {
        return colSpan;
    }

    @JsonIgnore
    public boolean isEmpty() {
        return contentKind == FormCellContentKind.EMPTY;
    }

    @JsonIgnore
    public String cellKey() {
        return row + ":" + column;
    }

    public boolean occupies(int r, int c) {
        return r >= row && r < row + effectiveRowSpan()
                && c >= column && c < column + effectiveColSpan();
    }
}
