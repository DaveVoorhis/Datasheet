package org.reldb.datasheet.cell.engine.code;

import lombok.Getter;

import java.io.Serial;

/**
 * Thrown when saving a file in {@code code/} fails optimistic concurrency validation
 * because the file on disk changed since it was last read by the editor.
 */
@Getter
public class CodeConflictException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String path;
    private final String diskSha256;
    private final String diskContent;

    public CodeConflictException(String path, String diskSha256, String diskContent) {
        super("File '" + path + "' was modified on disk since it was loaded");
        this.path = path;
        this.diskSha256 = diskSha256;
        this.diskContent = diskContent;
    }
}
