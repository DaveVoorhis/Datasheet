package org.reldb.datasheet.cell.engine.erd;

import java.util.Locale;

/**
 * Export formats supported by the ERD subsystem.
 */
public enum ErdOutputFormat {
    HTML("text/html; charset=utf-8", "html"),
    PDF("application/pdf", "pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"),
    DOC("application/msword", "doc"),
    SVG("image/svg+xml; charset=utf-8", "svg");

    private final String mimeType;
    private final String fileExtension;

    ErdOutputFormat(String mimeType, String fileExtension) {
        this.mimeType = mimeType;
        this.fileExtension = fileExtension;
    }

    public String mimeType() {
        return mimeType;
    }

    public String fileExtension() {
        return fileExtension;
    }

    public static ErdOutputFormat parse(String raw) {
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
            case "SVG" -> SVG;
            default -> throw new IllegalArgumentException(
                    "Unsupported ERD output format '" + raw + "' (expected html, pdf, docx, doc, or svg)");
        };
    }
}
