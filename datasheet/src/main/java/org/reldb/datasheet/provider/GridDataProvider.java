package org.reldb.datasheet.provider;

import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Unified abstraction over pluggable Datasheet backing stores (JDBC databases, Git repositories,
 * external RESTful services, linked {@code ds://} resources, and system virtual grids).
 */
public interface GridDataProvider {

    boolean supportsDatasource(String datasourceId);

    /**
     * Short logical kind identifier for this provider (e.g. {@code SQL}, {@code REST}, {@code GIT}, {@code DS}).
     */
    default String sourceKind() {
        return "CUSTOM";
    }

    /**
     * Normalizes a supported datasource identifier to its canonical form.
     */
    default String canonicalizeDatasourceId(String datasourceId) {
        return datasourceId == null ? "" : datasourceId.trim();
    }

    /**
     * Lists all tables / virtual resources exposed by the given datasource.
     */
    default List<String> listTables(String datasourceId) throws Exception {
        return List.of();
    }

    /**
     * Whether the underlying datasource is inherently or configured read-only.
     */
    default boolean isReadOnly(String datasourceId) {
        return false;
    }

    /**
     * Whether a specific table/view within a datasource is read-only.
     */
    default boolean isTableReadOnly(String datasourceId, String tableName) {
        return isReadOnly(datasourceId);
    }

    /**
     * Whether {@link #executeQuery(String, String, Object...)} is supported for this datasource.
     */
    default boolean supportsQuery(String datasourceId) {
        return false;
    }

    /**
     * Executes a parameterized SQL query against the datasource when {@link #supportsQuery(String)} is true.
     */
    default QueryResult executeQuery(String datasourceId, String sql, Object... params) throws Exception {
        throw new UnsupportedOperationException(
                "SQL queries are not supported on " + sourceKind() + " datasource '" + datasourceId + "'");
    }

    TableMetadata inspectTable(String datasourceId, String tableName) throws Exception;

    QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws Exception;

    default QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String rawCursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) throws Exception {
        return listRows(datasourceId, tableName, queryParams, limit, offset, sortBy, sortDir);
    }

    Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception;

    default Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception;

    int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception;

    default int updateRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            Map<String, Object> expectedSnapshot,
            String methodOverride,
            String txId) throws Exception {
        return updateRow(datasourceId, tableName, primaryKey, updates, methodOverride, txId);
    }

    int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception;

    default int deleteRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> expectedSnapshot,
            String txId) throws Exception {
        return deleteRow(datasourceId, tableName, primaryKey, txId);
    }
}
