package org.reldb.datasheet.mcp;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.store.DatasheetManager;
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
import org.reldb.datasheet.peer.CellRegistry;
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
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.TableMetadata;

import java.io.Serial;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared service container and IAM/schema helper context for modular MCP tool implementations.
 */
@Getter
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

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final DerivedDatasourceCatalog derivedCatalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final DerivedDataService derivedDataService;
    private final ExposedResourceService exposedResourceService;
    private final DataProviderRegistry providerRegistry;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    private final EndpointRegistry endpointRegistry;
    private final EndpointDispatcher endpointDispatcher;
    private final GitEndpointManifestLoader manifestLoader;
    private final CellRegistry cellRegistry;
    private final DatasheetManager datasheetManager;

    @Setter private volatile IamService iamService;
    @Setter private volatile GitArtifactService artifactService;
    @Setter private volatile WorkerPoolRegistry workerPool;
    @Setter private volatile TransactionCoordinator txCoordinator;
    @Setter private volatile LiquibaseMigrationService migrationService;
    @Setter private volatile DatabaseMigratorService databaseMigratorService;
    @Setter private volatile LookupRegistry lookupRegistry;
    @Setter private volatile LookupService lookupService;
    @Setter private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter private volatile ProgrammaticDataService programmaticDataService;
    @Setter private volatile FileDatasourceCatalog fileCatalog;
    @Setter private volatile FileDataService fileDataService;
    @Setter private volatile DatasheetTypeService typeService;
    @Setter private volatile FormService formService;
    @Setter private volatile FormCodeBehindService formCodeBehindService;
    @Setter private volatile FormViewWriteService formViewWriteService;
    @Setter private volatile SubformQueryService subformQueryService;
    @Setter private volatile ApplicationService applicationService;
    @Setter private volatile ApplicationPackageService applicationPackageService;
    @Setter private volatile DatasheetBackupService datasheetBackupService;
    @Setter private volatile CodeWorkspaceManager codeWorkspaceManager;
    @Setter private volatile ReportService reportService;
    @Setter private volatile ReportExportService reportExportService;
    @Setter private volatile ReportCodeBehindService reportCodeBehindService;
    @Setter private volatile UpdateCatalog updateCatalog;
    @Setter private volatile UpdateService updateService;

    public void requireAdmin() {
        IamService iam = this.iamService;
        if (iam != null) {
            iam.requireAdmin();
        }
    }

    public void requireResourcePermission(IamResourceType type, String resourceId, IamAction action) {
        IamService iam = this.iamService;
        if (iam != null) {
            iam.requireResourcePermission(type, resourceId, action);
        }
    }

    public void requireNotExplicitlyDenied(IamResourceType type, String resourceId, IamAction action) {
        IamService iam = this.iamService;
        if (iam != null) {
            iam.requireNotExplicitlyDenied(type, resourceId, action);
        }
    }

    public void requireDatasourcePermission(String datasourceId, IamAction action) {
        IamService iam = this.iamService;
        if (iam != null) {
            iam.requireDatasourcePermission(canonicalizeDatasourceId(datasourceId), action);
        }
    }

    public boolean canReadResource(IamResourceType type, String resourceId) {
        IamService iam = this.iamService;
        return iam == null || !iam.isAuthEnabled()
                || iam.hasResourcePermission(iam.currentPrincipalOrDefault(), type, resourceId, IamAction.READ);
    }

    public boolean isAuthEnabled() {
        IamService iam = this.iamService;
        return iam != null && iam.isAuthEnabled();
    }

    public boolean isAdmin() {
        IamService iam = this.iamService;
        return iam == null || !iam.isAuthEnabled() || iam.isAdmin(iam.currentPrincipalOrDefault());
    }

    public String canonicalizeDatasourceId(String dsId) {
        if (dsId == null || dsId.isBlank()) {
            return dsId;
        }
        try {
            GridDataProvider provider = providerRegistry.resolve(dsId);
            return provider.canonicalizeDatasourceId(dsId);
        } catch (Exception ignored) {
            return dsId;
        }
    }

    public void requireTablePermission(String dsId, String tableName, String action) {
        IamService iam = this.iamService;
        if (iam != null) {
            String canonical = canonicalizeDatasourceId(dsId);
            iam.requireTablePermission(canonical, tableName, action);
        }
    }

    public List<String> filterReadableTables(String dsId, List<String> tables) {
        IamService iam = this.iamService;
        if (iam == null || !iam.isAuthEnabled() || tables == null) {
            return tables;
        }
        var principal = iam.currentPrincipalOrDefault();
        String canonical = canonicalizeDatasourceId(dsId);
        return tables.stream()
                .filter(t -> iam.hasTablePermission(principal, canonical, t, "read"))
                .toList();
    }

    public TableMetadata enrichSchema(TableMetadata meta) {
        LookupService ls = this.lookupService;
        TableMetadata enriched = ls != null ? ls.enrichSchema(meta) : meta;
        DatasheetTypeService ts = this.typeService;
        return ts != null ? ts.enrichSchema(enriched) : enriched;
    }

    public DatasheetType parseDatasheetType(String raw, String customType) {
        DatasheetTypeService ts = this.typeService;
        if (raw == null || raw.isBlank()) {
            if (customType != null && !customType.isBlank() && ts != null) {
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
        if (ts != null) {
            return ts.resolveBaseType(norm);
        }
        return DatasheetType.STRING;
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
