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
 * {@link GridDataProvider} exposing derived Views under the {@value DerivedDatasourceConfig#DATASOURCE_ID}
 * datasource uniformly alongside SQL, REST, Git, {@code ds://}, and system datasources.
 */
@RequiredArgsConstructor
public class DerivedGridDataProvider implements GridDataProvider {

    private final DerivedDatasourceCatalog catalog;
    private final DerivedDataService service;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return datasourceId != null
                && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(datasourceId.trim());
    }

    @Override
    public String sourceKind() {
        return "VIEW";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return DerivedDatasourceConfig.DATASOURCE_ID;
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return service.listTables();
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return catalog.get(tableName).effectiveReadOnly();
    }

    @Override
    public boolean supportsQuery(String datasourceId) {
        return true;
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) throws Exception {
        return service.executeQuery(sql, params);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) throws Exception {
        return service.inspectTable(tableName);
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
                tableName, queryParams, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception {
        return service.findByPrimaryKey(tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        return service.insertRow(tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        return service.updateRow(tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return service.deleteRow(tableName, primaryKey);
    }
}
