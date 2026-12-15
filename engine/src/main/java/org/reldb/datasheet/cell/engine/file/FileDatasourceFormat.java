package org.reldb.datasheet.cell.engine.file;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Supported flat-file and spreadsheet datasource formats.
 */
public enum FileDatasourceFormat {
    AUTO,
    CSV,
    TXT,
    XLS,
    XLSX;

    public static FileDatasourceFormat resolve(FileDatasourceFormat configured, Path filePath) {
        if (configured != null && configured != AUTO) {
            return configured;
        }
        if (filePath == null || filePath.getFileName() == null) {
            throw new IllegalArgumentException("File path must not be blank");
        }
        String name = filePath.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) {
            return CSV;
        }
        if (name.endsWith(".txt")) {
            return TXT;
        }
        if (name.endsWith(".xls")) {
            return XLS;
        }
        if (name.endsWith(".xlsx") || name.endsWith(".xlsm")) {
            return XLSX;
        }
        throw new IllegalArgumentException(
                "Unsupported file extension for '" + filePath.getFileName() + "'. Supported: .csv, .txt, .xls, .xlsx");
    }

    public boolean isExcel() {
        return this == XLS || this == XLSX;
    }
}
