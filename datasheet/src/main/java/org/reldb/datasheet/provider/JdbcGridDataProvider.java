package org.reldb.datasheet.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation backed by JDBC/ODBC datasources.
 */
@RequiredArgsConstructor
public class JdbcGridDataProvider implements GridDataProvider {

    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return datasourceId != null && catalog.exists(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "SQL";
    }

    @Override
    public List<String> listTables(String datasourceId) throws Exception {
        return introspector.listTables(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return catalog.getConfig(datasourceId).readOnly();
    }

    @Override
    public boolean supportsQuery(String datasourceId) {
        return true;
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws Exception {
        return dataService.executeQuery(datasourceId, sql, params);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) throws Exception {
        return introspector.inspectTable(datasourceId, tableName);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws Exception {
        return dataService.listRows(datasourceId, tableName, limit, offset, sortBy, sortDir);
    }

    @Override
    public QueryResult listRows(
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
        return dataService.listRows(
                datasourceId, tableName, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception {
        return dataService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return dataService.findByPrimaryKey(datasourceId, tableName, primaryKey, txId);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        return dataService.insertRow(datasourceId, tableName, values, txId);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        return dataService.updateRow(datasourceId, tableName, primaryKey, updates, txId);
    }

    @Override
    public int updateRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            Map<String, Object> expectedSnapshot,
            String methodOverride,
            String txId) throws Exception {
        return dataService.updateRowIfMatches(datasourceId, tableName, primaryKey, updates, expectedSnapshot, txId);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return dataService.deleteRow(datasourceId, tableName, primaryKey, txId);
    }

    @Override
    public int deleteRowIfMatches(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> expectedSnapshot,
            String txId) throws Exception {
        return dataService.deleteRowIfMatches(datasourceId, tableName, primaryKey, expectedSnapshot, txId);
    }
}
