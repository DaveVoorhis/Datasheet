package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.util.FileTreeSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared argument parsing, JSON merge-patch, and path-confined file helpers for MCP tool handlers.
 */
public final class McpArgs {

    public static final String EXPORTS_DIR_NAME = "exports";

    private McpArgs() {
    }

    public static String requireText(JsonNode node, String field) {
        String val = optText(node, field);
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException("Missing required argument: '" + field + "'");
        }
        return val;
    }

    public static String optText(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value.isContainerNode()) {
            return null;
        }
        String text = value.asText();
        return text.isBlank() ? null : text.trim();
    }

    public static boolean optStrictBoolean(JsonNode node, String field, boolean defaultValue) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return defaultValue;
        }
        JsonNode value = node.get(field);
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(
                    "Argument '" + field + "' must be a JSON boolean (true or false)");
        }
        return value.booleanValue();
    }

    public static Map<String, Object> readObjectMap(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull() || !node.get(field).isObject()) {
            return Map.of();
        }
        return JsonSupport.MAPPER.convertValue(node.get(field), new TypeReference<>() {});
    }

    public static Map<String, String> readStringMap(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull() || !node.get(field).isObject()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : node.get(field).properties()) {
            out.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText());
        }
        return out;
    }

    public static List<String> readStringList(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return List.of();
        }
        JsonNode target = node.get(field);
        if (target.isTextual()) {
            String single = target.asText("").trim();
            return single.isEmpty() ? List.of() : List.of(single);
        }
        if (!target.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode n : target) {
            if (n == null || n.isNull()) {
                continue;
            }
            String s = n.asText("");
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    /**
     * Shallow-copies properties from {@code patch} onto {@code existingTree}, skipping {@code ignoredKeys}.
     */
    public static ObjectNode mergePatch(JsonNode existingTree, JsonNode patch, Set<String> ignoredKeys) {
        ObjectNode merged = (existingTree != null && existingTree.isObject())
                ? existingTree.deepCopy()
                : JsonSupport.MAPPER.createObjectNode();
        if (patch != null && patch.isObject()) {
            for (Map.Entry<String, JsonNode> entry : patch.properties()) {
                String key = entry.getKey();
                if (ignoredKeys == null || !ignoredKeys.contains(key)) {
                    merged.set(key, entry.getValue().deepCopy());
                }
            }
        }
        return merged;
    }

    /**
     * Atomically writes exported bytes inside {@code <activeDatasheetDir>/exports/}, rejecting
     * path traversal and symbolic links.
     */
    public static Path safeWriteExportFile(Path activeDatasheetDir, String requestedPath, byte[] bytes) throws IOException {
        Path exportsRoot = activeDatasheetDir.toAbsolutePath().normalize().resolve(EXPORTS_DIR_NAME);
        Files.createDirectories(exportsRoot);
        Path realRoot = exportsRoot.toRealPath();
        Path requested = Path.of(requestedPath.trim());
        Path resolved = requested.isAbsolute()
                ? requested.normalize()
                : realRoot.resolve(requested).normalize();
        if (!resolved.startsWith(realRoot)) {
            throw new SecurityException("outputPath must stay inside the active Datasheet exports directory: " + realRoot);
        }
        if (Files.exists(resolved) && Files.isSymbolicLink(resolved)) {
            throw new SecurityException("Refusing to write to symbolic link: " + resolved);
        }
        if (resolved.getParent() != null) {
            Files.createDirectories(resolved.getParent());
            Path realParent = resolved.getParent().toRealPath();
            if (!realParent.startsWith(realRoot)) {
                throw new SecurityException("outputPath parent escapes the active Datasheet exports directory");
            }
        }
        FileTreeSupport.writeBytesAtomically(resolved, bytes);
        return resolved;
    }

    /**
     * Reads a local file strictly confined inside {@code activeDatasheetDir}, rejecting traversal and symlinks.
     */
    public static byte[] safeReadConfinedFile(Path activeDatasheetDir, String requestedPath, long maxBytes) throws IOException {
        Path root = activeDatasheetDir.toAbsolutePath().normalize();
        Files.createDirectories(root);
        Path realRoot = root.toRealPath();
        Path requested = Path.of(requestedPath.trim());
        Path candidate = requested.isAbsolute() ? requested.normalize() : realRoot.resolve(requested).normalize();
        if (!candidate.startsWith(realRoot)) {
            throw new SecurityException("File path must stay within the active Datasheet directory");
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new SecurityException("Refusing to read symbolic link: " + requestedPath);
        }
        Path realFile = candidate.toRealPath();
        if (!realFile.startsWith(realRoot) || !Files.isRegularFile(realFile)) {
            throw new IllegalArgumentException("File not found inside active Datasheet directory: " + requestedPath);
        }
        long size = Files.size(realFile);
        if (size > maxBytes) {
            throw new IllegalArgumentException("File exceeds maximum allowed size (" + maxBytes + " bytes)");
        }
        return Files.readAllBytes(realFile);
    }
}
