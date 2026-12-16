package org.reldb.datasheet.cell.engine.form;

/**
 * Discriminator for the content of a {@link FormCell}.
 */
public enum FormCellContentKind {
    /** Cell has no widget and no subform. */
    EMPTY,
    /** Cell contains a single {@link FormWidget}. */
    WIDGET,
    /** Cell embeds a predefined form via {@link SubformRef}. */
    SUBFORM
}
