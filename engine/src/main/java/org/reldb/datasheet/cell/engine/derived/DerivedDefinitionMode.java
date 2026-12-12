package org.reldb.datasheet.cell.engine.derived;

/**
 * Authoring/editing mode for a derived datasource definition.
 *
 * <p>All three modes produce and share the same underlying derived datasource semantics
 * and can be switched interchangeably on the fly.</p>
 */
public enum DerivedDefinitionMode {
    /** Direct SQL ({@code SQL_QUERY} or {@code CROSS_SOURCE_SQL}). */
    SQL,
    /** Icons-on-strings graphical relational algebra pipeline (Date &amp; Darwen / Rel / KNIME style). */
    GRAPH,
    /** Tabular Query-by-Example (Zloof QBE) specification. */
    QBE
}
