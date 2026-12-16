package org.reldb.datasheet.cell.engine.form;

/**
 * Supported widget types that can occupy a cell in a {@link FormDefinition}.
 */
public enum FormWidgetType {
    /** Static or bound display text / heading. */
    LABEL,
    /** Single-line text input. */
    TEXT_INPUT,
    /** Multi-line text input. */
    TEXT_AREA,
    /** Integer or decimal numeric input. */
    NUMBER_INPUT,
    /** Boolean checkbox. */
    CHECKBOX,
    /** Boolean toggle switch. */
    TOGGLE,
    /** Dropdown selector (static options or datasource lookup). */
    SELECT,
    /** Radio button group. */
    RADIO_GROUP,
    /** Calendar date picker. */
    DATE_PICKER,
    /** Date and time picker. */
    DATETIME_PICKER,
    /** UUID input with optional auto-generation. */
    UUID_INPUT,
    /** Structured JSON editor. */
    JSON_EDITOR,
    /** Binary / file attachment input. */
    FILE_INPUT,
    /** Interactive action button. */
    BUTTON,
    /** Image display widget. */
    IMAGE,
    /** Visual divider / separator. */
    DIVIDER,
    /** Extensible custom widget defined via {@code properties.customWidgetType}. */
    CUSTOM,
    /** Calculated/formula read-only display widget. */
    COMPUTED,
    /** Searchable foreign-key / datasource lookup selector. */
    LOOKUP,
    /** Numeric range slider with live value readout. */
    SLIDER,
    /** Interactive star rating widget. */
    RATING,
    /** Styled status pill / KPI badge with template and color rules. */
    BADGE,
    /** Visual progress bar bound to a field or formula. */
    PROGRESS
}
