package org.reldb.datasheet.cell.engine.file;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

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
        @JsonProperty("txtMode") String txtMode,
        @JsonProperty("description") String description) {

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
            String description) {
        this(id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn, tableName, sheetName, null, description);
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
        this(id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn, tableName, null, null, description);
    }

    public FileDatasourceConfig(String id, String filePath, boolean readOnly) {
        this(id, filePath, FileDatasourceFormat.AUTO, readOnly, Boolean.TRUE, null, null, null, null, null, null, null);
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
