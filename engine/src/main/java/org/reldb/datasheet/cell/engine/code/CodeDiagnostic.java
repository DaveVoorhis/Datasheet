package org.reldb.datasheet.cell.engine.code;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Structured compiler or syntax diagnostic emitted when building a live {@code code/} subproject.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CodeDiagnostic(
        String project,
        String file,
        int line,
        int column,
        String severity,
        String message) {
}
