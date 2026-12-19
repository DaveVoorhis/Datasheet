package org.reldb.datasheet.cell.engine.iam;

import lombok.experimental.StandardException;

/**
 * Thrown when authentication is required and the caller's JWT is missing, malformed,
 * expired, or fails signature verification (HTTP 401).
 */
@StandardException
public final class UnauthorizedException extends SecurityException {
}
