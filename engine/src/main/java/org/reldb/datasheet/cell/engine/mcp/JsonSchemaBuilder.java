package org.reldb.datasheet.cell.engine.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Helpers for constructing valid JSON Schema 2020-12 objects for MCP tool descriptors.
 * Ensures every {@code array} property declares an {@code items} schema.
 */
public final class JsonSchemaBuilder {

    private JsonSchemaBuilder() {
    }

    public static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", properties);
        if (required != null && !required.isEmpty()) {
            s.put("required", required);
        }
        return s;
    }

    public static Map<String, Object> prop(String type, String description) {
        if ("array".equals(type)) {
            return arrayProp(description, Map.of());
        }
        return Map.of("type", type, "description", description);
    }

    public static Map<String, Object> stringArrayProp(String description) {
        return arrayProp(description, Map.of("type", "string"));
    }

    public static Map<String, Object> objectArrayProp(String description) {
        return arrayProp(description, Map.of("type", "object"));
    }

    public static Map<String, Object> arrayProp(String description, Map<String, Object> itemsSchema) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "array");
        m.put("description", description);
        m.put("items", itemsSchema == null ? Map.of() : itemsSchema);
        return m;
    }

    public static Map<String, Object> enumProp(String description, List<String> values) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "string");
        m.put("enum", values);
        m.put("description", description);
        return m;
    }

    public static Map<String, Object> readOnlyHints() {
        return Map.of("readOnlyHint", true, "idempotentHint", true);
    }

    public static Map<String, Object> writeHints(boolean destructive) {
        return Map.of("readOnlyHint", false, "destructiveHint", destructive);
    }
}
