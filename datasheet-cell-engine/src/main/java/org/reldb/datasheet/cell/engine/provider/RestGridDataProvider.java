package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation backed by external RESTful APIs ({@code rest:<id>}).
 */
@RequiredArgsConstructor
public class RestGridDataProvider implements GridDataProvider {

    private final RestDatasourceCatalog catalog;
    private final RestDataService restDataService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        return catalog.contains(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "REST";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return "rest:" + RestDatasourceCatalog.normalizeId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return restDataService.listResources(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return catalog.get(datasourceId).readOnly();
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return restDataService.inspectResource(datasourceId, tableName);
    }

    @Override
    public QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) {
        return restDataService.listRows(datasourceId, tableName, queryParams, limit, offset, sortBy, sortDir);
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
            boolean includeTotal) {
        return restDataService.listRows(
                datasourceId, tableName, queryParams, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return restDataService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return restDataService.insertRow(datasourceId, tableName, values, txId);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return restDataService.updateRow(datasourceId, tableName, primaryKey, updates, methodOverride, txId);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return restDataService.deleteRow(datasourceId, tableName, primaryKey, txId);
    }
}
