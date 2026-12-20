package org.reldb.datasheet.cell.engine.api;

import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Raised when an HTTP conditional precondition ({@code If-Match}) fails ({@code 412})
 * or is required by an upstream server ({@code 428}).
 */
@Getter
public class PreconditionFailedException extends RuntimeException {

    private final int statusCode;
    private final String currentEtag;
    private final Map<String, Object> details;

    public PreconditionFailedException(int statusCode, String currentEtag, String message) {
        this(statusCode, currentEtag, message, null);
    }

    public PreconditionFailedException(
            int statusCode,
            String currentEtag,
            String message,
            Map<String, Object> details) {
        super(message == null || message.isBlank() ? "Precondition Failed" : message);
        this.statusCode = (statusCode == 428) ? 428 : 412;
        this.currentEtag = (currentEtag == null || currentEtag.isBlank()) ? null : currentEtag.trim();
        this.details = (details == null || details.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }
}
