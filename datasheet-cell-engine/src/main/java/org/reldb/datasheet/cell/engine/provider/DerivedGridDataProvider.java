package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing derived datasources ({@code derived:<id>})
 * uniformly alongside SQL, REST, Git, {@code ds://}, and system datasources.
 */
@RequiredArgsConstructor
public class DerivedGridDataProvider implements GridDataProvider {

    private final DerivedDatasourceCatalog catalog;
    private final DerivedDataService service;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return datasourceId != null
                && datasourceId.toLowerCase().startsWith("derived:")
                && catalog.contains(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "DERIVED";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return "derived:" + DerivedDatasourceConfig.normalizeId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return service.listTables(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return catalog.get(datasourceId).effectiveReadOnly();
    }

    @Override
    public boolean supportsQuery(String datasourceId) {
        return true;
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws Exception {
        return service.executeQuery(datasourceId, sql, params);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) throws Exception {
        return service.inspectTable(datasourceId, tableName);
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
        return listRows(datasourceId, tableName, queryParams, limit, offset, null, sortBy, sortDir, null, null, true);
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
        return service.listRows(
                datasourceId, tableName, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception {
        return service.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        return service.insertRow(datasourceId, tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        return service.updateRow(datasourceId, tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return service.deleteRow(datasourceId, tableName, primaryKey);
    }
}
