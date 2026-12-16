package org.reldb.datasheet.cell.engine.form;

/**
 * Sizing units for form grid columns and rows.
 */
public enum FormSizeUnit {
    /** Fixed pixel dimension. */
    PX,
    /** Proportional fractional track weight. */
    FR,
    /** Percentage of available container space. */
    PERCENT,
    /** Automatic content-based sizing. */
    AUTO
}
