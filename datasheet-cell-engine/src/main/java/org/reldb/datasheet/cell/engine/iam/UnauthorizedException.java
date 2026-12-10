package org.reldb.datasheet.cell.engine.iam;

/**
 * Thrown when authentication is required and the caller's JWT is missing, malformed,
 * expired, or fails signature verification (HTTP 401).
 */
public class UnauthorizedException extends SecurityException {
    public UnauthorizedException(String message) {
        super(message);
    }

    public UnauthorizedException(String message, Throwable cause) {
        super(message, cause);
    }
}
