package org.reldb.datasheet.cell.engine.provider;

import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.report.ReportService;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link GridDataProvider} exposing report definitions as datasources
 * ({@code reports} for the report catalog and {@code report:<id>} for individual reports),
 * enabling programmatic query and modification through the uniform Cell grid contract.
 */
@RequiredArgsConstructor
public class ReportGridDataProvider implements GridDataProvider {

    private final ReportService reportService;

    @Override
    public boolean supportsDatasource(String datasourceId) {
        return reportService.supportsDatasource(datasourceId);
    }

    @Override
    public String sourceKind() {
        return "REPORT";
    }

    @Override
    public String canonicalizeDatasourceId(String datasourceId) {
        return reportService.canonicalizeDatasourceId(datasourceId);
    }

    @Override
    public List<String> listTables(String datasourceId) {
        return reportService.listTables(datasourceId);
    }

    @Override
    public boolean isTableReadOnly(String datasourceId, String tableName) {
        return false;
    }

    @Override
    public TableMetadata inspectTable(String datasourceId, String tableName) {
        return reportService.inspectTable(datasourceId, tableName);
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
        return reportService.listRows(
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
        return reportService.listRows(
                datasourceId, tableName, limit, offset, rawCursor, sortBy, sortDir, filter, filterColumn, includeTotal);
    }

    @Override
    public Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) {
        return reportService.findByPrimaryKey(datasourceId, tableName, primaryKey);
    }

    @Override
    public Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) {
        return reportService.insertRow(datasourceId, tableName, values);
    }

    @Override
    public int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) {
        return reportService.updateRow(datasourceId, tableName, primaryKey, updates);
    }

    @Override
    public int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) {
        return reportService.deleteRow(datasourceId, tableName, primaryKey);
    }
}
