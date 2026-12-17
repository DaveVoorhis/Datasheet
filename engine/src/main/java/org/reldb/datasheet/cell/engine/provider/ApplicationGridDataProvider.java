package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing Datasheet applications as queryable and editable datasources
 * ({@code applications} for the application catalog and {@code app:<id>} for individual applications).
 */
@RequiredArgsConstructor
public class ApplicationGridDataProvider implements GridDataProvider {

    private final ApplicationService applicationService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return applicationService.supportsDatasource(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "APPLICATION";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return applicationService.canonicalizeDatasourceId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return applicationService.listTables(datasourceId);
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        String trimmed = tableName == null ? "" : tableName.trim();
        return ApplicationSchemas.TABLE_APPLICATION_RELEASES.equalsIgnoreCase(trimmed)
                || ApplicationSchemas.TABLE_RELEASES.equalsIgnoreCase(trimmed);
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return applicationService.inspectTable(datasourceId, tableName);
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
        return applicationService.listRows(
                datasourceId, tableName, limit, offset, null, sortBy, sortDir, null, null, true);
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
        return applicationService.listRows(
                datasourceId, tableName, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return applicationService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return applicationService.insertRow(datasourceId, tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return applicationService.updateRow(datasourceId, tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return applicationService.deleteRow(datasourceId, tableName, primaryKey);
    }
}
