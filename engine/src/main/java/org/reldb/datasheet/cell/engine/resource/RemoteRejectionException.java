package org.reldb.datasheet.cell.engine.resource;

import lombok.Getter;

/**
 * Propagates a remote {@code 422 REJECTED} verdict from a peer Datasheet Cell's
 * {@code CellPlugin} hook across {@code ds://} resource mutations.
 */
@Getter
public class RemoteRejectionException extends RuntimeException {

    private final int statusCode;
    private final String rejectedColumn;
    private final String reason;

    public RemoteRejectionException(int statusCode, String rejectedColumn, String reason) {
        super(reason);
        this.statusCode = statusCode;
        this.rejectedColumn = rejectedColumn;
        this.reason = reason;
    }
}
