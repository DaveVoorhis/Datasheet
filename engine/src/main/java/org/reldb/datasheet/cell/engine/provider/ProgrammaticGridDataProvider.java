package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation backed by programmatic {@link org.reldb.datasheet.cell.sdk.DatasourcePlugin}
 * definitions ({@code prog:<id>}), supporting both update-able and read-only datasources.
 */
@RequiredArgsConstructor
public class ProgrammaticGridDataProvider implements GridDataProvider {

    private final ProgrammaticDatasourceCatalog catalog;
    private final ProgrammaticDataService dataService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String trimmed = datasourceId.trim();
        return trimmed.regionMatches(true, 0, "prog:", 0, 5) && catalog.contains(trimmed);
    }

    @Override
    public String sourceKind() {
        return "PROGRAMMATIC";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return "prog:" + ProgrammaticDatasourceCatalog.normalizeId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return dataService.listTables(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return dataService.isReadOnly(datasourceId);
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return dataService.isTableReadOnly(datasourceId, tableName);
    }

    @Override
    public boolean supportsQuery(String datasourceId) {
        return dataService.supportsQuery(datasourceId);
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        return dataService.executeQuery(datasourceId, sql, params);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return dataService.inspectTable(datasourceId, tableName);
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
        return dataService.listRows(
                datasourceId, tableName, queryParams, limit, offset, null, sortBy, sortDir, null, null, true);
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
        return dataService.listRows(
                datasourceId, tableName, queryParams, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return dataService.findByPrimaryKey(datasourceId, tableName, primaryKey, null);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(
            String datasourceId, String tableName, String primaryKey, String txId) {
        return dataService.findByPrimaryKey(datasourceId, tableName, primaryKey, txId);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return dataService.insertRow(datasourceId, tableName, values, txId);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return dataService.updateRow(datasourceId, tableName, primaryKey, updates, methodOverride, txId);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return dataService.deleteRow(datasourceId, tableName, primaryKey, txId);
    }
}
