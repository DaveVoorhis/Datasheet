package org.reldb.datasheet.cell.engine.erd;

import java.util.Locale;

/**
 * Display density modes for entity-relationship diagrams.
 */
public enum ErdMode {
    DETAILED("detailed"),
    OVERVIEW("overview");

    private final String key;

    ErdMode(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static ErdMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return DETAILED;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "detailed", "full" -> DETAILED;
            case "overview", "compact", "summary" -> OVERVIEW;
            default -> throw new IllegalArgumentException(
                    "Unsupported ERD mode '" + raw + "' (expected detailed or overview)");
        };
    }
}
