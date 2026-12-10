package org.reldb.datasheet.cell.engine.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * Configuration describing a JDBC (or ODBC-bridged / XA transactional) datasource attached to a Cell.
 * Connection secrets stay encapsulated inside the Cell and are never exposed to the Grid UI.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DatasourceConfig(
        @JsonProperty("id") String id,
        @JsonProperty("jdbcUrl") String jdbcUrl,
        @JsonProperty("username") String username,
        @JsonProperty("password") String password,
        @JsonProperty("driverClassName") String driverClassName,
        @JsonProperty("readOnly") boolean readOnly,
        @JsonProperty("maxPoolSize") Integer maxPoolSize,
        @JsonProperty("xaDataSourceClassName") String xaDataSourceClassName,
        @JsonProperty("xaProperties") Map<String, Object> xaProperties) {

    @JsonCreator
    public DatasourceConfig {
    }

    public DatasourceConfig(
            String id,
            String jdbcUrl,
            String username,
            String password,
            String driverClassName,
            boolean readOnly,
            Integer maxPoolSize) {
        this(id, jdbcUrl, username, password, driverClassName, readOnly, maxPoolSize, null, null);
    }

    public static DatasourceConfig sqlite(String id, String filePath) {
        return new DatasourceConfig(id, "jdbc:sqlite:" + filePath, null, null, "org.sqlite.JDBC", false, 5, null, null);
    }

    /**
     * Public summary omitting sensitive credentials and raw connection strings.
     */
    public record Summary(
            @JsonProperty("id") String id,
            @JsonProperty("readOnly") boolean readOnly,
            @JsonProperty("databaseProduct") String databaseProduct) {
    }
}
