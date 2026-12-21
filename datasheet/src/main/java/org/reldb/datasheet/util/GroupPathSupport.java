package org.reldb.datasheet.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared utility for normalizing hierarchical group paths (e.g., {@code "Sales/Invoicing"})
 * and converting them into safe Java package suffixes, Python/JS folder subpaths, and module names.
 */
public final class GroupPathSupport {

    public static final int MAX_DEPTH = 12;
    public static final int MAX_LENGTH = 240;

    private static final List<String> CODE_KIND_PREFIXES = List.of(
            "java/src/main/java/org/reldb/datasheet/workspace/forms/",
            "java/src/main/java/org/reldb/datasheet/workspace/reports/",
            "python/forms/",
            "python/reports/",
            "js/forms/",
            "js/reports/"
    );

    private static final Set<String> RESERVED_KEYWORDS = Set.of(
            // Java keywords & literals & restricted identifiers
            "abstract", "assert", "boolean", "break", "byte",
            "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else",
            "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import",
            "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super",
            "switch", "synchronized", "this", "throw", "throws",
            "transient", "try", "void", "volatile", "while",
            "true", "false", "null", "var", "yield",
            "record", "sealed", "permits", "_",
            // Python keywords (lowercase)
            "and", "as", "async", "await", "def",
            "del", "elif", "except", "from", "global",
            "in", "is", "lambda", "none", "nonlocal",
            "not", "or", "pass", "raise", "with"
    );

    private GroupPathSupport() {
    }

    /**
     * Normalizes a hierarchical group path (e.g., {@code " Sales \\ Accounts / Payables "} ->
     * {@code "Sales/Accounts/Payables"}). Returns {@code null} for null or blank inputs.
     */
    public static String normalizeGroup(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String unified = raw.replace('\\', '/');
        String[] parts = unified.split("/");
        List<String> segments = new ArrayList<>();
        for (String part : parts) {
            if (part == null) {
                continue;
            }
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < 0x20) {
                    throw new IllegalArgumentException("Group path must not contain control characters");
                }
            }
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (".".equals(trimmed) || "..".equals(trimmed)) {
                throw new IllegalArgumentException("Group path segment must not be '.' or '..': " + raw);
            }
            segments.add(trimmed);
            if (segments.size() > MAX_DEPTH) {
                throw new IllegalArgumentException("Group path exceeds maximum depth of " + MAX_DEPTH + ": " + raw);
            }
        }
        if (segments.isEmpty()) {
            return null;
        }
        String joined = String.join("/", segments);
        if (joined.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Group path exceeds maximum length of " + MAX_LENGTH + " characters");
        }
        return joined;
    }

    /**
     * Splits a group path into normalized segments, returning an empty list if null or blank.
     */
    public static List<String> splitSegments(String group) {
        String normalized = normalizeGroup(group);
        if (normalized == null) {
            return List.of();
        }
        return List.of(normalized.split("/"));
    }

    /**
     * Converts a single human-readable group segment into a safe Java/Python package identifier segment.
     */
    public static String toPackageSegment(String segment) {
        if (segment == null || segment.isBlank()) {
            return "group";
        }
        String lower = segment.trim().toLowerCase(Locale.ROOT);
        String sanitized = lower.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (sanitized.isEmpty()) {
            sanitized = "group";
        }
        if (sanitized.charAt(0) >= '0' && sanitized.charAt(0) <= '9') {
            sanitized = "_" + sanitized;
        }
        if (RESERVED_KEYWORDS.contains(sanitized)) {
            sanitized = sanitized + "_";
        }
        return sanitized;
    }

    /**
     * Converts a hierarchical group path into safe package/folder segments.
     */
    public static List<String> toPackageSegments(String group) {
        List<String> segments = splitSegments(group);
        if (segments.isEmpty()) {
            return List.of();
        }
        List<String> pkgSegments = new ArrayList<>(segments.size());
        for (String seg : segments) {
            pkgSegments.add(toPackageSegment(seg));
        }
        return List.copyOf(pkgSegments);
    }

    /**
     * Converts a hierarchical group path to a dot-separated Java package suffix (or {@code ""} if ungrouped).
     */
    public static String toJavaPackageSuffix(String group) {
        List<String> segs = toPackageSegments(group);
        return segs.isEmpty() ? "" : String.join(".", segs);
    }

    /**
     * Converts a hierarchical group path to a slash-separated folder subpath (or {@code ""} if ungrouped).
     */
    public static String toFolderSubpath(String group) {
        List<String> segs = toPackageSegments(group);
        return segs.isEmpty() ? "" : String.join("/", segs);
    }

    /**
     * Extracts the subpackage/subfolder path beneath {@code forms/} or {@code reports/} from a code workspace
     * relative path, returning {@code null} if the file sits at the root or outside those directories.
     */
    public static String extractGroupSubpathFromCodePath(String relPath) {
        if (relPath == null || relPath.isBlank()) {
            return null;
        }
        String norm = relPath.replace('\\', '/').trim();
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        for (String prefix : CODE_KIND_PREFIXES) {
            if (norm.startsWith(prefix)) {
                String remainder = norm.substring(prefix.length());
                int slash = remainder.lastIndexOf('/');
                if (slash > 0) {
                    return remainder.substring(0, slash);
                }
                return null;
            }
        }
        return null;
    }
}
