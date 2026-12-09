package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation backed by linked external {@code ds://} resources ({@code ds:<id>}).
 */
@RequiredArgsConstructor
public class DsGridDataProvider implements GridDataProvider {

    private final ExternalDsCatalog catalog;
    private final ExternalDsDataService dsDataService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || !datasourceId.toLowerCase().startsWith("ds:")) {
            return false;
        }
        return catalog.contains(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "DS";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return "ds:" + ExternalDsCatalog.normalizeId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return dsDataService.listTables(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return catalog.get(datasourceId).effectiveReadOnly();
    }

    @Override
    public boolean supportsQuery(String datasourceId) {
        return catalog.get(datasourceId).allowQuery();
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        return dsDataService.executeQuery(datasourceId, sql, params);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return dsDataService.inspectTable(datasourceId, tableName);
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
            boolean includeTotal) {
        return dsDataService.listRows(
                datasourceId, tableName, queryParams, limit, offset,
                rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return dsDataService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return dsDataService.insertRow(datasourceId, tableName, values, txId);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return dsDataService.updateRow(datasourceId, tableName, primaryKey, updates, methodOverride, txId);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return dsDataService.deleteRow(datasourceId, tableName, primaryKey, txId);
    }
}
