package org.reldb.datasheet.store;

import java.io.Serial;

/**
 * Thrown when an API, URI, MCP, or internal lookup addresses a datasheet ID that does not exist on this Cell.
 * Mapped to HTTP {@code 404 Not Found} in {@code RouterSupport}.
 */
public class DatasheetNotFoundException extends IllegalArgumentException {

    @Serial
    private static final long serialVersionUID = 1L;

    public DatasheetNotFoundException(String datasheetId) {
        super("Datasheet not found: " + datasheetId);
    }
}
