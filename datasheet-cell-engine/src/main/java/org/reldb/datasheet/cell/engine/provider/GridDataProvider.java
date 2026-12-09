package org.reldb.datasheet.cell.engine.provider;

import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.util.Map;
import java.util.Optional;

/**
 * Unified abstraction over pluggable Datasheet backing stores (JDBC databases, Git repositories,
 * external RESTful services, and system virtual grids).
 */
public interface GridDataProvider {

    boolean supportsDatasource(String datasourceId);

    TableMetadata inspectTable(String datasourceId, String tableName) throws Exception;

    QueryResult listRows(
            String datasourceId,
            String tableName,
            Map<String, String> queryParams,
            int limit,
            int offset,
            String sortBy,
            String sortDir) throws Exception;

    Optional<Map<String, Object>> findByPrimaryKey(String datasourceId, String tableName, String primaryKey) throws Exception;

    Map<String, Object> insertRow(String datasourceId, String tableName, Map<String, Object> values, String txId) throws Exception;

    int updateRow(
            String datasourceId,
            String tableName,
            String primaryKey,
            Map<String, Object> updates,
            String methodOverride,
            String txId) throws Exception;

    int deleteRow(String datasourceId, String tableName, String primaryKey, String txId) throws Exception;
}
