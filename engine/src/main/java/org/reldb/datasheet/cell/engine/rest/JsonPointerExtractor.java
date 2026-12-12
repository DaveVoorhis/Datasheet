package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Lightweight JSON pointer / JSONPath-subset extractor for unwrapping REST response envelopes.
 *
 * <p>Supports formats such as {@code $.data.items}, {@code /data/items}, or {@code data.items}.</p>
 */
public final class JsonPointerExtractor {

    private JsonPointerExtractor() {
    }

    public static JsonNode extract(JsonNode root, String pointer) {
        if (root == null || pointer == null || pointer.isBlank() || "$".equals(pointer.trim()) || "/".equals(pointer.trim())) {
            return root;
        }
        String normalized = pointer.trim();
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        } else if (normalized.startsWith("$")) {
            normalized = normalized.substring(1);
        }
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        String[] segments = normalized.contains("/") ? normalized.split("/") : normalized.split("\\.");
        JsonNode current = root;
        for (String segment : segments) {
            if (segment.isBlank() || current == null || current.isMissingNode() || current.isNull()) {
                continue;
            }
            if (current.isArray()) {
                try {
                    int idx = Integer.parseInt(segment);
                    current = current.get(idx);
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                current = current.get(segment);
            }
        }
        return current;
    }
}
