package org.reldb.datasheet.cell.sdk;

/**
 * Standardized logical column types mapped from DBMS-specific JDBC/ODBC types.
 */
public enum DatasheetType {
    STRING,
    TEXT,
    INTEGER,
    DECIMAL,
    BOOLEAN,
    DATE,
    TIMESTAMP,
    UUID,
    BINARY,
    JSON,
    UNKNOWN
}
