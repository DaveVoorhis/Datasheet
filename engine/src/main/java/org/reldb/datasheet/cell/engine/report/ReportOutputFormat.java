package org.reldb.datasheet.cell.engine.report;

import java.util.Locale;

/**
 * Output formats supported by the Datasheet reporting subsystem.
 */
public enum ReportOutputFormat {
    HTML("text/html; charset=utf-8", "html"),
    PDF("application/pdf", "pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"),
    DOC("application/msword", "doc"),
    JSON("application/json; charset=utf-8", "json");

    private final String mimeType;
    private final String fileExtension;

    ReportOutputFormat(String mimeType, String fileExtension) {
        this.mimeType = mimeType;
        this.fileExtension = fileExtension;
    }

    public String mimeType() {
        return mimeType;
    }

    public String fileExtension() {
        return fileExtension;
    }

    public static ReportOutputFormat parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return HTML;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if (norm.startsWith(".")) {
            norm = norm.substring(1);
        }
        return switch (norm) {
            case "HTML", "HTM" -> HTML;
            case "PDF" -> PDF;
            case "DOCX", "WORD" -> DOCX;
            case "DOC", "MHT", "MHTML" -> DOC;
            case "JSON" -> JSON;
            default -> throw new IllegalArgumentException(
                    "Unsupported report output format '" + raw + "' (expected html, pdf, docx, doc, or json)");
        };
    }
}
