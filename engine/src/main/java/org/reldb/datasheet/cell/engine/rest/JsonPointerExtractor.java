package org.reldb.datasheet.cell.engine.rest;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Lightweight JSON pointer / JSONPath-subset extractor for unwrapping REST response envelopes.
 *
 * <p>Supports formats such as {@code $.data.items}, {@code /data/items}, or {@code data.items}.</p>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JsonPointerExtractor {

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
                String unescaped = segment.replace("~1", "/").replace("~0", "~");
                current = current.get(unescaped);
            }
        }
        return current;
    }
}
