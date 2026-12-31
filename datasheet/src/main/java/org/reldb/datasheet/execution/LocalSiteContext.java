package org.reldb.datasheet.execution;

import lombok.Getter;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.peer.PeerSiteClient;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.sdk.ActionResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.SemanticVersion;
import org.reldb.datasheet.sdk.SiteContext;
import org.reldb.datasheet.sdk.SiteResponse;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.util.SqlReadOnlyGuard;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * In-process {@link SiteContext} implementation backed directly by the host Site's services.
 */
public class LocalSiteContext implements SiteContext {

    @Getter
    private final String siteId;
    private final String defaultDatasourceId;
    private final JdbcDataService dataService;
    private final ExternalDsDataService externalDsDataService;
    private final DataProviderRegistry providerRegistry;
    private final GuardedMutationService mutationService;
    private final PeerSiteClient peerClient;
    private final boolean dryRun;
    private volatile String activeTransactionId;

    public LocalSiteContext(
            String siteId,
            String defaultDatasourceId,
            JdbcDataService dataService,
            ExternalDsDataService externalDsDataService,
            DataProviderRegistry providerRegistry,
            GuardedMutationService mutationService,
            PeerSiteClient peerClient) {
        this(siteId, defaultDatasourceId, dataService, externalDsDataService, providerRegistry,
                mutationService, peerClient, false);
    }

    public LocalSiteContext(
            String siteId,
            String defaultDatasourceId,
            JdbcDataService dataService,
            ExternalDsDataService externalDsDataService,
            DataProviderRegistry providerRegistry,
            GuardedMutationService mutationService,
            PeerSiteClient peerClient,
            boolean dryRun) {
        this.siteId = siteId;
        this.defaultDatasourceId = defaultDatasourceId;
        this.dataService = dataService;
        this.externalDsDataService = externalDsDataService;
        this.providerRegistry = providerRegistry;
        this.mutationService = mutationService;
        this.peerClient = peerClient;
        this.dryRun = dryRun;
    }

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
        if (dryRun) {
            SqlReadOnlyGuard.assertReadOnly(sql, "Dry-run hooks only permit read-only SQL queries");
        }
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
        if (dryRun) {
            return ActionResponse.reject("Dry-run mode prohibits side-effect mutations inside hooks");
        }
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
        if (dryRun) {
            return ActionResponse.reject("Dry-run mode prohibits side-effect mutations inside hooks");
        }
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
        if (dryRun) {
            return ActionResponse.reject("Dry-run mode prohibits side-effect mutations inside hooks");
        }
        try {
            GuardedMutationService.MutationResult result =
                    mutationService.deleteRow(datasourceId, tableName, rowKey, activeTransactionId);
            return toActionResponse(result);
        } catch (Exception e) {
            return ActionResponse.reject("Delete failed: " + e.getMessage());
        }
    }

    @Override
    public SiteResponse callRemoteSite(String siteUri, String function, Object payload) {
        if (dryRun) {
            return SiteResponse.failure(403, "Dry-run mode prohibits mutating remote calls");
        }
        return peerClient.invokeFunction(siteUri, function, payload);
    }

    @Override
    public SiteResponse callEndpoint(String method, String siteUri, Map<String, String> queryParams, Object payload) {
        if (dryRun && isMutatingMethod(method)) {
            return SiteResponse.failure(403, "Dry-run mode prohibits non-GET remote endpoint calls");
        }
        return peerClient.callEndpoint(method, siteUri, queryParams, null, payload, activeTransactionId);
    }

    @Override
    public SiteResponse callEndpoint(
            String method,
            String siteUri,
            Map<String, String> queryParams,
            Map<String, String> headers,
            Object payload) {
        if (dryRun && isMutatingMethod(method)) {
            return SiteResponse.failure(403, "Dry-run mode prohibits non-GET remote endpoint calls");
        }
        return peerClient.callEndpoint(method, siteUri, queryParams, headers, payload, activeTransactionId);
    }

    private static boolean isMutatingMethod(String method) {
        if (method == null) {
            return true;
        }
        String m = method.trim().toUpperCase(Locale.ROOT);
        return !"GET".equals(m) && !"HEAD".equals(m);
    }

    @Override
    public boolean isDryRun() {
        return dryRun;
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
