package org.reldb.datasheet.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * Configuration describing a JDBC (or ODBC-bridged / XA transactional) datasource attached to a Cell.
 * Connection secrets stay encapsulated inside the Cell and are never exposed to the Grid UI.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record DatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("jdbcUrl") String jdbcUrl,
        @JsonProperty("username") String username,
        @JsonProperty("password") String password,
        @JsonProperty("driverClassName") String driverClassName,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("maxPoolSize") Integer maxPoolSize,
        @JsonProperty("xaDataSourceClassName") String xaDataSourceClassName,
        @JsonProperty("xaProperties") Map<String, Object> xaProperties,
        @JsonProperty("autoIncludeTables") Boolean autoIncludeTables,
        @JsonProperty("includedTables") List<String> includedTables) {

    @JsonCreator
    public DatasourceConfig {
        autoIncludeTables = autoIncludeTables == null ? Boolean.TRUE : autoIncludeTables;
        includedTables = includedTables == null
                ? List.of()
                : includedTables.stream()
                        .filter(t -> t != null && !t.isBlank())
                        .map(String::trim)
                        .distinct()
                        .toList();
    }

    public DatasourceConfig(
            String id,
            String jdbcUrl,
            String username,
            String password,
            String driverClassName,
            boolean readOnly,
            Integer maxPoolSize,
            String xaDataSourceClassName,
            Map<String, Object> xaProperties) {
        this(id, jdbcUrl, username, password, driverClassName, readOnly, maxPoolSize,
                xaDataSourceClassName, xaProperties, Boolean.TRUE, List.of());
    }

    public DatasourceConfig(
            String id,
            String jdbcUrl,
            String username,
            String password,
            String driverClassName,
            boolean readOnly,
            Integer maxPoolSize) {
        this(id, jdbcUrl, username, password, driverClassName, readOnly, maxPoolSize, null, null, Boolean.TRUE, List.of());
    }

    @JsonIgnore
    public boolean effectiveAutoIncludeTables() {
        return autoIncludeTables == null || autoIncludeTables;
    }

    @JsonIgnore
    public boolean isTableIncluded(String tableName) {
        if (effectiveAutoIncludeTables()) {
            return true;
        }
        if (tableName == null || tableName.isBlank()) {
            return false;
        }
        return includedTables.stream().anyMatch(t -> t.equalsIgnoreCase(tableName.trim()));
    }

    public DatasourceConfig withTableSelection(boolean nextAutoInclude, List<String> nextIncludedTables) {
        return new DatasourceConfig(
                id, jdbcUrl, username, password, driverClassName, readOnly, maxPoolSize,
                xaDataSourceClassName, xaProperties, nextAutoInclude,
                nextAutoInclude ? List.of() : nextIncludedTables);
    }

    public static DatasourceConfig sqlite(String id, String filePath) {
        return new DatasourceConfig(id, "jdbc:sqlite:" + filePath, null, null, "org.sqlite.JDBC", false, 5, null, null, Boolean.TRUE, List.of());
    }

    public static DatasourceConfig h2File(String id, String relativePath) {
        String clean = relativePath == null ? "" : relativePath.trim();
        if (clean.endsWith(".mv.db")) {
            clean = clean.substring(0, clean.length() - ".mv.db".length());
        }
        return new DatasourceConfig(
                id,
                "jdbc:h2:file:" + clean + ";AUTO_SERVER=FALSE",
                "sa",
                "",
                "org.h2.Driver",
                false,
                5,
                null,
                null,
                Boolean.TRUE,
                List.of());
    }

    /**
     * Public summary omitting sensitive credentials and raw connection strings.
     */
    public record Summary(
            @JsonProperty("id") String id,
            @JsonProperty("readOnly") boolean readOnly,
            @JsonProperty("databaseProduct") String databaseProduct,
            @JsonProperty("autoIncludeTables") boolean autoIncludeTables,
            @JsonProperty("includedTables") List<String> includedTables) {
    }
}
