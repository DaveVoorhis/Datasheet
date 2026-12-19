package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} implementation backed by {@code .csv}, {@code .txt}, {@code .xls}, and {@code .xlsx}
 * files ({@code file:<id>}), supporting both read-only and update-able modes.
 */
@RequiredArgsConstructor
public class FileGridDataProvider implements GridDataProvider {

    private final FileDatasourceCatalog catalog;
    private final FileDataService dataService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String trimmed = datasourceId.trim();
        return trimmed.regionMatches(true, 0, "file:", 0, 5) && catalog.contains(trimmed);
    }

    @Override
    public String sourceKind() {
        return "FILE";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return "file:" + FileDatasourceCatalog.normalizeId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) throws Exception {
        return dataService.listTables(datasourceId);
    }

    @Override
    public boolean isReadOnly(String datasourceId) {
        return dataService.isReadOnly(datasourceId);
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return dataService.isReadOnly(datasourceId);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) throws Exception {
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
            String sortDir) throws Exception {
        return dataService.listRows(datasourceId, tableName, limit, offset, null, sortBy, sortDir, null, null, true);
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
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception {
        return dataService.insertRow(datasourceId, tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception {
        return dataService.updateRow(datasourceId, tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception {
        return dataService.deleteRow(datasourceId, tableName, primaryKey);
    }
}
