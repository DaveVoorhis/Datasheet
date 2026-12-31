package org.reldb.datasheet.mcp;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlObjectService;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.endpoint.EndpointDispatcher;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.form.FormCodeBehindService;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormViewWriteService;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.lookup.LookupService;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DatabaseMigratorService;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.pending.PendingChangeService;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.report.ReportCodeBehindService;
import org.reldb.datasheet.report.ReportExportService;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;

import java.io.Serial;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared Site-level service container and per-request {@link DatasheetRuntime} delegator
 * for modular MCP tool implementations.
 */
@RequiredArgsConstructor
public class McpServerContext {

    public static final class ToolExecutionException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient Map<String, Object> details;

        public ToolExecutionException(String message, Map<String, Object> details) {
            super(message);
            this.details = details;
        }

        public Map<String, Object> details() {
            return details;
        }
    }

    public enum TransportKind {
        STDIO,
        HTTP,
        SSE
    }

    public record SessionState(
            AtomicReference<String> selectedDatasheetId,
            boolean fixedDatasheet,
            TransportKind transport,
            AtomicReference<String> clientName) {

        public SessionState {
            transport = transport == null ? TransportKind.HTTP : transport;
            clientName = clientName == null ? new AtomicReference<>() : clientName;
        }

        public String currentDatasheetId(DatasheetManager dm) {
            String sel = selectedDatasheetId == null ? null : selectedDatasheetId.get();
            return (sel != null && !sel.isBlank()) ? sel : dm.getDefaultDatasheetId();
        }

        public String currentClientName() {
            return clientName == null ? null : clientName.get();
        }
    }

    private static final ThreadLocal<SessionState> SESSION_STATE = new ThreadLocal<>();

    public static SessionState getSessionState() {
        return SESSION_STATE.get();
    }

    public static void setSessionState(SessionState state) {
        if (state == null) {
            SESSION_STATE.remove();
        } else {
            SESSION_STATE.set(state);
        }
    }

    @Getter private final SiteConfig config;
    @Getter private final DatasheetManager datasheetManager;
    @Getter private final DatasheetBackupService datasheetBackupService;
    @Getter private final IamService iamService;
    @Getter private final WorkerPoolRegistry workerPool;
    @Getter private final TransactionCoordinator txCoordinator;

    public String getCurrentDatasheetId() {
        String ctxId = DatasheetContext.currentId();
        if (ctxId != null && !ctxId.isBlank()) {
            return ctxId;
        }
        SessionState session = SESSION_STATE.get();
        if (session != null) {
            return session.currentDatasheetId(datasheetManager);
        }
        return datasheetManager.getDefaultDatasheetId();
    }

    public boolean canSwitchSessionDatasheet() {
        SessionState session = SESSION_STATE.get();
        return session == null || !session.fixedDatasheet();
    }

    public void setSessionDatasheetId(String id) {
        SessionState session = SESSION_STATE.get();
        if (session != null && session.fixedDatasheet()) {
            String fixed = session.currentDatasheetId(datasheetManager);
            if (!fixed.equalsIgnoreCase(id)) {
                throw new IllegalArgumentException(
                        "This MCP session is pinned to datasheet '" + fixed + "' and cannot switch to '" + id + "'");
            }
            return;
        }
        if (session != null && session.selectedDatasheetId() != null) {
            session.selectedDatasheetId().set(id);
        }
    }

    public DatasheetRuntime getRuntime() {
        DatasheetRuntime rt = DatasheetContext.current();
        if (rt != null) {
            return rt;
        }
        return datasheetManager.getOrLoadRuntime(getCurrentDatasheetId());
    }

    // Delegating per-datasheet getters resolved against the bound DatasheetRuntime
    public DatasourceCatalog getCatalog() { return getRuntime().getCatalog(); }
    public RestDatasourceCatalog getRestCatalog() { return getRuntime().getRestCatalog(); }
    public ExternalDsCatalog getExternalDsCatalog() { return getRuntime().getExternalDsCatalog(); }
    public DerivedDatasourceCatalog getDerivedCatalog() { return getRuntime().getDerivedCatalog(); }
    public SchemaIntrospector getIntrospector() { return getRuntime().getIntrospector(); }
    public SqlObjectService getSqlObjectService() { return getRuntime().getSqlObjectService(); }
    public JdbcDataService getDataService() { return getRuntime().getDataService(); }
    public RestDataService getRestDataService() { return getRuntime().getRestDataService(); }
    public ExternalDsDataService getExternalDsDataService() { return getRuntime().getExternalDsDataService(); }
    public DerivedDataService getDerivedDataService() { return getRuntime().getDerivedDataService(); }
    public ExposedResourceService getExposedResourceService() { return getRuntime().getExposedResourceService(); }
    public DataProviderRegistry getProviderRegistry() { return getRuntime().getProviderRegistry(); }
    public GitRepositoryManager getGitManager() { return getRuntime().getGitManager(); }
    public HookRegistry getHookRegistry() { return getRuntime().getHookRegistry(); }
    public LogicExecutor getLogicExecutor() { return getRuntime().getLogicExecutor(); }
    public GuardedMutationService getMutationService() { return getRuntime().getMutationService(); }
    public EndpointRegistry getEndpointRegistry() { return getRuntime().getEndpointRegistry(); }
    public EndpointDispatcher getEndpointDispatcher() { return getRuntime().getEndpointDispatcher(); }
    public GitEndpointManifestLoader getManifestLoader() { return getRuntime().getManifestLoader(); }
    public SiteRegistry getSiteRegistry() { return getRuntime().getSiteRegistry(); }
    public GitArtifactService getArtifactService() { return getRuntime().getGitArtifactService(); }
    public LiquibaseMigrationService getMigrationService() { return getRuntime().getMigrationService(); }
    public DatabaseMigratorService getDatabaseMigratorService() { return getRuntime().getDatabaseMigratorService(); }
    public LookupRegistry getLookupRegistry() { return getRuntime().getLookupRegistry(); }
    public LookupService getLookupService() { return getRuntime().getLookupService(); }
    public ProgrammaticDatasourceCatalog getProgrammaticCatalog() { return getRuntime().getProgrammaticCatalog(); }
    public ProgrammaticDataService getProgrammaticDataService() { return getRuntime().getProgrammaticDataService(); }
    public FileDatasourceCatalog getFileCatalog() { return getRuntime().getFileCatalog(); }
    public FileDataService getFileDataService() { return getRuntime().getFileDataService(); }
    public DatasheetTypeService getTypeService() { return getRuntime().getTypeService(); }
    public FormService getFormService() { return getRuntime().getFormService(); }
    public FormCodeBehindService getFormCodeBehindService() { return getRuntime().getFormCodeBehindService(); }
    public FormViewWriteService getFormViewWriteService() { return getRuntime().getFormViewWriteService(); }
    public SubformQueryService getSubformQueryService() { return getRuntime().getSubformQueryService(); }
    public ApplicationService getApplicationService() { return getRuntime().getApplicationService(); }
    public ApplicationPackageService getApplicationPackageService() { return getRuntime().getApplicationPackageService(); }
    public CodeWorkspaceManager getCodeWorkspaceManager() { return getRuntime().getCodeWorkspaceManager(); }
    public ReportService getReportService() { return getRuntime().getReportService(); }
    public ReportExportService getReportExportService() { return getRuntime().getReportExportService(); }
    public ReportCodeBehindService getReportCodeBehindService() { return getRuntime().getReportCodeBehindService(); }
    public UpdateCatalog getUpdateCatalog() { return getRuntime().getUpdateCatalog(); }
    public UpdateService getUpdateService() { return getRuntime().getUpdateService(); }
    public PendingChangeService getPendingChangeService() { return getRuntime().getPendingChangeService(); }

    public boolean isApprovalRequired() {
        boolean authEnabled = isAuthEnabled();
        java.util.Set<String> roles = java.util.Set.of();
        if (authEnabled && iamService != null) {
            roles = iamService.resolveEffectiveRoles(iamService.currentPrincipalOrDefault());
        }
        McpPolicyConfig sitePolicy = config != null ? config.mcpPolicy() : null;
        if (sitePolicy != null && sitePolicy.isApprovalRequired(authEnabled, roles)) {
            return true;
        }
        McpPolicyConfig dsPolicy = getRuntime().getMcpPolicy();
        return dsPolicy != null && dsPolicy.isApprovalRequired(authEnabled, roles);
    }

    public String currentPrincipalSubject() {
        if (iamService == null) {
            return "anonymous";
        }
        try {
            var p = iamService.currentPrincipalOrDefault();
            return (p == null || p.subject() == null || p.subject().isBlank()) ? "anonymous" : p.subject();
        } catch (Exception e) {
            return "anonymous";
        }
    }

    public void requireAdmin() {
        if (iamService != null) {
            iamService.requireAdmin();
        }
    }

    public void requireResourcePermission(IamResourceType type, String resourceId, IamAction action) {
        if (iamService != null) {
            iamService.requireResourcePermission(type, resourceId, action);
        }
    }

    public void requireNotExplicitlyDenied(IamResourceType type, String resourceId, IamAction action) {
        if (iamService != null) {
            iamService.requireNotExplicitlyDenied(type, resourceId, action);
        }
    }

    public void requireDatasourcePermission(String datasourceId, IamAction action) {
        if (iamService != null) {
            iamService.requireDatasourcePermission(canonicalizeDatasourceId(datasourceId), action);
        }
    }

    public boolean canReadResource(IamResourceType type, String resourceId) {
        return iamService == null || !iamService.isAuthEnabled()
                || iamService.hasResourcePermission(iamService.currentPrincipalOrDefault(), type, resourceId, IamAction.READ);
    }

    public boolean isAuthEnabled() {
        return iamService != null && iamService.isAuthEnabled();
    }

    public boolean isAdmin() {
        return iamService == null || !iamService.isAuthEnabled() || iamService.isAdmin(iamService.currentPrincipalOrDefault());
    }

    public String canonicalizeDatasourceId(String dsId) {
        if (dsId == null || dsId.isBlank()) {
            return dsId;
        }
        try {
            GridDataProvider provider = getProviderRegistry().resolve(dsId);
            return provider.canonicalizeDatasourceId(dsId);
        } catch (IllegalArgumentException ignored) {
            return dsId;
        }
    }

    public void requireTablePermission(String dsId, String tableName, String action) {
        if (iamService != null) {
            String canonical = canonicalizeDatasourceId(dsId);
            iamService.requireTablePermission(canonical, tableName, action);
        }
    }

    public List<String> filterReadableTables(String dsId, List<String> tables) {
        if (iamService == null || !iamService.isAuthEnabled() || tables == null) {
            return tables;
        }
        var principal = iamService.currentPrincipalOrDefault();
        String canonical = canonicalizeDatasourceId(dsId);
        return tables.stream()
                .filter(t -> iamService.hasTablePermission(principal, canonical, t, "read"))
                .toList();
    }

    public TableMetadata enrichSchema(TableMetadata meta) {
        TableMetadata enriched = getLookupService().enrichSchema(meta);
        return getTypeService().enrichSchema(enriched);
    }

    public DatasheetType parseDatasheetType(String raw, String customType) {
        DatasheetTypeService ts = getTypeService();
        if (raw == null || raw.isBlank()) {
            if (customType != null && !customType.isBlank()) {
                return ts.resolveBaseType(customType);
            }
            return DatasheetType.STRING;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (DatasheetType t : DatasheetType.values()) {
            if (t.name().equals(norm)) {
                return t;
            }
        }
        return ts.resolveBaseType(norm);
    }

    public static boolean shouldPersistCatalogMutation(String dsId) {
        if (dsId == null) {
            return false;
        }
        String trimmed = dsId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return EndpointRegistry.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(FormSchemas.FORM_PREFIX)
                || ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ApplicationSchemas.APP_PREFIX)
                || ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ReportSchemas.REPORT_PREFIX);
    }
}
