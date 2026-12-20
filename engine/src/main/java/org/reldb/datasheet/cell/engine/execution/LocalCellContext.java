package org.reldb.datasheet.cell.engine.execution;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.EngineVersion;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.SemanticVersion;
import org.reldb.datasheet.cell.sdk.TableMetadata;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

/**
 * In-process {@link CellContext} implementation backed directly by the host Cell's services.
 */
@RequiredArgsConstructor
public class LocalCellContext implements CellContext {

    @Getter
    private final String cellId;
    private final String defaultDatasourceId;
    private final JdbcDataService dataService;
    private final ExternalDsDataService externalDsDataService;
    private final DataProviderRegistry providerRegistry;
    private final GuardedMutationService mutationService;
    private final PeerCellClient peerClient;
    private volatile String activeTransactionId;

    @Override
    public Optional<SemanticVersion> getEngineVersion() {
        return Optional.of(EngineVersion.current());
    }

    @Override
    public QueryResult executeQuery(String sql, Object... params) {
        return executeQuery(defaultDatasourceId, sql, params);
    }

    @Override
    public QueryResult executeQuery(String datasourceId, String sql, Object... params) {
        if (datasourceId != null && datasourceId.toLowerCase().startsWith("ds:") && externalDsDataService != null) {
            return externalDsDataService.executeQuery(datasourceId, sql, params);
        }
        if (datasourceId != null && (datasourceId.toLowerCase().startsWith("prog:")
                || "views".equalsIgnoreCase(datasourceId.trim()))) {
            try {
                return providerRegistry.resolve(datasourceId).executeQuery(datasourceId, sql, params);
            } catch (Exception e) {
                throw new RuntimeException("Query execution failed on datasource " + datasourceId, e);
            }
        }
        try {
            return dataService.executeQueryWithTx(datasourceId, sql, activeTransactionId, params);
        } catch (SQLException e) {
            throw new RuntimeException("Query execution failed on datasource " + datasourceId, e);
        }
    }

    @Override
    public TableMetadata getTableMetadata(String tableName) {
        return getTableMetadata(defaultDatasourceId, tableName);
    }

    @Override
    public TableMetadata getTableMetadata(String datasourceId, String tableName) {
        try {
            return providerRegistry.resolve(datasourceId).inspectTable(datasourceId, tableName);
        } catch (Exception e) {
            throw new RuntimeException("Schema lookup failed for " + datasourceId + "." + tableName, e);
        }
    }

    @Override
    public ActionResponse insertRow(String tableName, Map<String, Object> values) {
        return insertRow(defaultDatasourceId, tableName, values);
    }

    @Override
    public ActionResponse insertRow(String datasourceId, String tableName, Map<String, Object> values) {
        try {
            GuardedMutationService.MutationResult result =
                    mutationService.insertRow(datasourceId, tableName, values, activeTransactionId);
            return toActionResponse(result);
        } catch (Exception e) {
            return ActionResponse.reject("Insert failed: " + e.getMessage());
        }
    }

    @Override
    public ActionResponse updateRow(String tableName, String rowKey, Map<String, Object> updates) {
        return updateRow(defaultDatasourceId, tableName, rowKey, updates);
    }

    @Override
    public ActionResponse updateRow(String datasourceId, String tableName, String rowKey, Map<String, Object> updates) {
        try {
            GuardedMutationService.MutationResult result =
                    mutationService.updateRow(datasourceId, tableName, rowKey, updates, null, activeTransactionId);
            return toActionResponse(result);
        } catch (Exception e) {
            return ActionResponse.reject("Update failed: " + e.getMessage());
        }
    }

    @Override
    public ActionResponse deleteRow(String tableName, String rowKey) {
        return deleteRow(defaultDatasourceId, tableName, rowKey);
    }

    @Override
    public ActionResponse deleteRow(String datasourceId, String tableName, String rowKey) {
        try {
            GuardedMutationService.MutationResult result =
                    mutationService.deleteRow(datasourceId, tableName, rowKey, activeTransactionId);
            return toActionResponse(result);
        } catch (Exception e) {
            return ActionResponse.reject("Delete failed: " + e.getMessage());
        }
    }

    @Override
    public CellResponse callRemoteCell(String cellUri, String function, Object payload) {
        return peerClient.invokeFunction(cellUri, function, payload);
    }

    @Override
    public CellResponse callEndpoint(String method, String cellUri, Map<String, String> queryParams, Object payload) {
        return peerClient.callEndpoint(method, cellUri, queryParams, null, payload, activeTransactionId);
    }

    @Override
    public CellResponse callEndpoint(
            String method,
            String cellUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload) {
        return peerClient.callEndpoint(method, cellUri, queryParams, headers, payload, activeTransactionId);
    }

    @Override
    public void joinTransaction(String txId) {
        this.activeTransactionId = txId;
    }

    @Override
    public Optional<String> getActiveTransactionId() {
        return Optional.ofNullable(activeTransactionId);
    }

    private static ActionResponse toActionResponse(GuardedMutationService.MutationResult result) {
        if (!result.approved()) {
            return ActionResponse.reject(result.rejectionReason());
        }
        Map<String, Object> meta = result.row() != null
                ? Map.of("affected", result.affected(), "row", result.row())
                : Map.of("affected", result.affected());
        return new ActionResponse(ActionResponse.Status.APPROVED, null, result.row(), meta);
    }
}
