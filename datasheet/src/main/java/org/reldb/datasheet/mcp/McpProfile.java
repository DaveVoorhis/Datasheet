package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Named least-privilege MCP tool profiles ordered by ascending capability.
 */
public enum McpProfile {
    READONLY("readonly", 0),
    ANALYST("analyst", 1),
    OPERATOR("operator", 2),
    ADMIN("admin", 3);

    private final String wireName;
    private final int rank;

    McpProfile(String wireName, int rank) {
        this.wireName = wireName;
        this.rank = rank;
    }

    @JsonValue
    public String wireName() {
        return wireName;
    }

    public int rank() {
        return rank;
    }

    public boolean includes(McpProfile required) {
        return required == null || this.rank >= required.rank;
    }

    public static McpProfile min(McpProfile a, McpProfile b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.rank <= b.rank ? a : b;
    }

    public static McpProfile max(McpProfile a, McpProfile b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.rank >= b.rank ? a : b;
    }

    /**
     * Parses a profile wire name case-insensitively. Returns {@code null} for null/blank input
     * and throws {@link IllegalArgumentException} for unrecognized non-blank values.
     */
    @JsonCreator
    public static McpProfile parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        for (McpProfile p : values()) {
            if (p.wireName.equals(norm)) {
                return p;
            }
        }
        throw new IllegalArgumentException(
                "Unknown MCP profile '" + raw + "'. Valid profiles: readonly, analyst, operator, admin");
    }
}
