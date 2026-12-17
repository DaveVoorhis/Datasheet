package org.reldb.datasheet.cell.engine.report;

/**
 * Summary aggregation functions supported across report columns, breakpoints, summary bars, and charts.
 */
public enum ReportAggregateType {
    NONE,
    SUM,
    AVG,
    MIN,
    MAX,
    COUNT,
    DISTINCT_COUNT,
    MEDIAN,
    STDDEV
}
