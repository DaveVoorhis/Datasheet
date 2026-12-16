package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing predefined form definitions as datasources
 * ({@code forms} for the form catalog and {@code form:<id>} for individual forms),
 * enabling programmatic generation and manipulation through the uniform Cell grid contract.
 */
@RequiredArgsConstructor
public class FormGridDataProvider implements GridDataProvider {

    private final FormService formService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return formService.supportsDatasource(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "FORM";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return formService.canonicalizeDatasourceId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return formService.listTables(datasourceId);
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return false;
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return formService.inspectTable(datasourceId, tableName);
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
        return formService.listRows(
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
        return formService.listRows(
                datasourceId, tableName, queryParams, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return formService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return formService.insertRow(datasourceId, tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return formService.updateRow(datasourceId, tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return formService.deleteRow(datasourceId, tableName, primaryKey);
    }
}
