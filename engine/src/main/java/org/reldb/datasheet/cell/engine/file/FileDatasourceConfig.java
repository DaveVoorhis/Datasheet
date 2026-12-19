package org.reldb.datasheet.cell.engine.file;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Persisted configuration for a file-backed datasource ({@code file:<id>}) targeting
 * a {@code .csv}, {@code .txt}, {@code .xls}, or {@code .xlsx} file in read-only or update-able mode.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record FileDatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("filePath") String filePath,
        @JsonProperty("format") FileDatasourceFormat format,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("hasHeader") Boolean hasHeader,
        @JsonProperty("delimiter") String delimiter,
        @JsonProperty("charset") String charset,
        @JsonProperty("primaryKeyColumn") String primaryKeyColumn,
        @JsonProperty("tableName") String tableName,
        @JsonProperty("sheetName") String sheetName,
        @JsonProperty("startRow") Integer startRow,
        @JsonProperty("startColumn") Integer startColumn,
        @JsonProperty("sheetOffsets") Map<String, SheetOffset> sheetOffsets,
        @JsonProperty("txtMode") String txtMode,
        @JsonProperty("description") String description) {

    /**
     * 1-based starting row/column offset and optional per-tab header setting for an Excel worksheet tab
     * so leading headings and left-side legends can be skipped.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SheetOffset(
            @JsonProperty("startRow") Integer startRow,
            @JsonProperty("startColumn") Integer startColumn,
            @JsonProperty("hasHeader") Boolean hasHeader) {

        @JsonCreator
        public SheetOffset {
            if (startRow != null && startRow < 1) {
                throw new IllegalArgumentException("startRow must be >= 1, got: " + startRow);
            }
            if (startColumn != null && startColumn < 1) {
                throw new IllegalArgumentException("startColumn must be >= 1, got: " + startColumn);
            }
        }

        @JsonIgnore
        public boolean isEmpty() {
            return startRow == null && startColumn == null && hasHeader == null;
        }
    }

    @JsonCreator
    public FileDatasourceConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("File datasource id must not be blank");
        }
        id = FileDatasourceCatalog.normalizeId(id);
        if (id.isBlank()) {
            throw new IllegalArgumentException("File datasource id must not be blank");
        }
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("File datasource filePath must not be blank");
        }
        filePath = filePath.trim();
        format = format == null ? FileDatasourceFormat.AUTO : format;
        hasHeader = hasHeader == null ? Boolean.TRUE : hasHeader;
        delimiter = (delimiter == null || delimiter.isEmpty()) ? null : delimiter;
        charset = (charset == null || charset.isBlank()) ? null : charset.trim();
        primaryKeyColumn = (primaryKeyColumn == null || primaryKeyColumn.isBlank()) ? null : primaryKeyColumn.trim();
        tableName = (tableName == null || tableName.isBlank()) ? null : tableName.trim();
        sheetName = (sheetName == null || sheetName.isBlank()) ? null : sheetName.trim();
        if (startRow != null && startRow < 1) {
            throw new IllegalArgumentException("startRow must be >= 1, got: " + startRow);
        }
        if (startColumn != null && startColumn < 1) {
            throw new IllegalArgumentException("startColumn must be >= 1, got: " + startColumn);
        }
        sheetOffsets = normalizeSheetOffsets(sheetOffsets);
        txtMode = normalizeTxtMode(txtMode);
        description = (description == null || description.isBlank()) ? null : description.trim();
    }

    public FileDatasourceConfig(
            String id,
            String filePath,
            FileDatasourceFormat format,
            boolean readOnly,
            Boolean hasHeader,
            String delimiter,
            String charset,
            String primaryKeyColumn,
            String tableName,
            String sheetName,
            String txtMode,
            String description) {
        this(id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn, tableName,
                sheetName, null, null, null, txtMode, description);
    }

    public FileDatasourceConfig(
            String id,
            String filePath,
            FileDatasourceFormat format,
            boolean readOnly,
            Boolean hasHeader,
            String delimiter,
            String charset,
            String primaryKeyColumn,
            String tableName,
            String sheetName,
            String description) {
        this(id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn, tableName,
                sheetName, null, null, null, null, description);
    }

    public FileDatasourceConfig(
            String id,
            String filePath,
            FileDatasourceFormat format,
            boolean readOnly,
            Boolean hasHeader,
            String delimiter,
            String charset,
            String primaryKeyColumn,
            String tableName,
            String description) {
        this(id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn, tableName,
                null, null, null, null, null, description);
    }

    public FileDatasourceConfig(String id, String filePath, boolean readOnly) {
        this(id, filePath, FileDatasourceFormat.AUTO, readOnly, Boolean.TRUE, null, null, null, null,
                null, null, null, null, null, null);
    }

    public FileDatasourceConfig withId(String nextId) {
        return new FileDatasourceConfig(
                nextId, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description);
    }

    public FileDatasourceConfig withFilePath(String nextFilePath) {
        return new FileDatasourceConfig(
                id, nextFilePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description);
    }

    @JsonIgnore
    public SheetOffset effectiveOffsetForSheet(String targetSheetName) {
        SheetOffset specific = null;
        if (sheetOffsets != null && targetSheetName != null && !targetSheetName.isBlank()) {
            String trimmed = targetSheetName.trim();
            specific = sheetOffsets.get(trimmed);
            if (specific == null) {
                for (Map.Entry<String, SheetOffset> entry : sheetOffsets.entrySet()) {
                    if (entry.getKey().equalsIgnoreCase(trimmed)) {
                        specific = entry.getValue();
                        break;
                    }
                }
            }
        }
        Integer row = (specific != null && specific.startRow() != null) ? specific.startRow() : startRow;
        Integer col = (specific != null && specific.startColumn() != null) ? specific.startColumn() : startColumn;
        Boolean tabHasHeader = (specific != null && specific.hasHeader() != null)
                ? specific.hasHeader()
                : Boolean.valueOf(effectiveHasHeader());
        return new SheetOffset(row, col, tabHasHeader);
    }

    public static Map<String, SheetOffset> normalizeSheetOffsets(Map<String, SheetOffset> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, SheetOffset> cleaned = new LinkedHashMap<>();
        for (Map.Entry<String, SheetOffset> entry : raw.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            SheetOffset val = entry.getValue();
            if (key.isEmpty() || val == null || val.isEmpty()) {
                continue;
            }
            cleaned.put(key, val);
        }
        return cleaned.isEmpty() ? null : Collections.unmodifiableMap(cleaned);
    }

    public static Integer parseRowNumber(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            int n = node.asInt();
            if (n < 1) {
                throw new IllegalArgumentException("startRow must be >= 1, got: " + n);
            }
            return n;
        }
        if (node.isTextual()) {
            String text = node.asText().trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                int n = Integer.parseInt(text);
                if (n < 1) {
                    throw new IllegalArgumentException("startRow must be >= 1, got: " + n);
                }
                return n;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid startRow '" + text + "'. Expected integer >= 1");
            }
        }
        throw new IllegalArgumentException("Invalid startRow value: " + node);
    }

    public static Integer parseColumnNumber(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            int n = node.asInt();
            if (n < 1) {
                throw new IllegalArgumentException("startColumn must be >= 1, got: " + n);
            }
            return n;
        }
        if (node.isTextual()) {
            return parseColumnNumber(node.asText());
        }
        throw new IllegalArgumentException("Invalid startColumn value: " + node);
    }

    public static Integer parseColumnNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        boolean allDigits = trimmed.chars().allMatch(c -> c >= '0' && c <= '9');
        if (allDigits) {
            try {
                int n = Integer.parseInt(trimmed);
                if (n < 1) {
                    throw new IllegalArgumentException("startColumn must be >= 1, got: " + raw);
                }
                return n;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("startColumn out of range: " + raw);
            }
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!upper.matches("[A-Z]+")) {
            throw new IllegalArgumentException(
                    "Invalid startColumn '" + raw + "'. Expected 1-based integer or Excel column letters (e.g. A, B, AA)");
        }
        long col = 0;
        for (int i = 0; i < upper.length(); i++) {
            col = col * 26 + (upper.charAt(i) - 'A' + 1);
            if (col > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("startColumn out of range: " + raw);
            }
        }
        if (col < 1) {
            throw new IllegalArgumentException("startColumn must be >= 1, got: " + raw);
        }
        return (int) col;
    }

    public static Map<String, SheetOffset> parseSheetOffsets(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("sheetOffsets must be an object mapping tab names to {startRow, startColumn}");
        }
        Map<String, SheetOffset> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String sheet = entry.getKey() == null ? "" : entry.getKey().trim();
            JsonNode val = entry.getValue();
            if (sheet.isEmpty() || val == null || val.isNull()) {
                continue;
            }
            if (!val.isObject()) {
                throw new IllegalArgumentException("sheetOffsets['" + sheet + "'] must be an object with startRow/startColumn");
            }
            Integer row = parseRowNumber(val.get("startRow"));
            Integer col = parseColumnNumber(val.has("startColumn") ? val.get("startColumn") : val.get("startCol"));
            Boolean tabHasHeader = val.has("hasHeader") && !val.get("hasHeader").isNull()
                    ? val.get("hasHeader").asBoolean()
                    : null;
            SheetOffset offset = new SheetOffset(row, col, tabHasHeader);
            if (!offset.isEmpty()) {
                out.put(sheet, offset);
            }
        }
        return out.isEmpty() ? null : Collections.unmodifiableMap(out);
    }

    public static String normalizeTxtMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (upper) {
            case "TEXT", "EDITOR" -> "TEXT";
            case "ROWS", "GRID" -> "ROWS";
            default -> throw new IllegalArgumentException("Unsupported txtMode '" + raw + "'. Expected ROWS or TEXT");
        };
    }

    @JsonIgnore
    public String effectiveTxtMode() {
        return "TEXT".equalsIgnoreCase(txtMode) ? "TEXT" : "ROWS";
    }

    @JsonIgnore
    public String fullDatasourceId() {
        return "file:" + id;
    }

    @JsonIgnore
    public boolean effectiveHasHeader() {
        return hasHeader == null || hasHeader;
    }

    @JsonIgnore
    public FileDatasourceFormat effectiveFormat() {
        return format == null ? FileDatasourceFormat.AUTO : format;
    }

    @JsonIgnore
    public char effectiveDelimiter() {
        if (delimiter == null || delimiter.isEmpty()) {
            return ',';
        }
        if ("\\t".equals(delimiter) || "\t".equals(delimiter)) {
            return '\t';
        }
        if (delimiter.length() != 1) {
            throw new IllegalArgumentException("CSV delimiter must be a single character (or \\t), got: " + delimiter);
        }
        return delimiter.charAt(0);
    }

    @JsonIgnore
    public Charset effectiveCharset() {
        if (charset == null || charset.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        return Charset.forName(charset.trim());
    }
}
