package org.reldb.datasheet.store;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlObjectService;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.debug.CodeDebugService;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.endpoint.EndpointDispatcher;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.endpoint.SqlTemplateExecutor;
import org.reldb.datasheet.erd.ErdExportService;
import org.reldb.datasheet.erd.ErdService;
import org.reldb.datasheet.execution.CompositeLogicExecutor;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormCodeBehindService;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormViewWriteService;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.lookup.LookupService;
import org.reldb.datasheet.mcp.McpAccessPolicy;
import org.reldb.datasheet.mcp.McpPolicyConfig;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DatabaseMigratorService;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.pending.PendingChangeService;
import org.reldb.datasheet.peer.PeerSiteClient;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.provider.ApplicationGridDataProvider;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.DerivedGridDataProvider;
import org.reldb.datasheet.provider.DsGridDataProvider;
import org.reldb.datasheet.provider.FileGridDataProvider;
import org.reldb.datasheet.provider.FormGridDataProvider;
import org.reldb.datasheet.provider.GitGridDataProvider;
import org.reldb.datasheet.provider.JdbcGridDataProvider;
import org.reldb.datasheet.provider.ProgrammaticGridDataProvider;
import org.reldb.datasheet.provider.ReportGridDataProvider;
import org.reldb.datasheet.provider.RestGridDataProvider;
import org.reldb.datasheet.provider.SystemGridDataProvider;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportCodeBehindService;
import org.reldb.datasheet.report.ReportExecutionEngine;
import org.reldb.datasheet.report.ReportExportService;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.resource.ExposedDatasourceResource;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.rest.RestDatasourceConfig;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.server.DemoBootstrapper;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.util.UrlPathSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Isolated runtime holding all per-datasheet catalogs, registries, execution services,
 * code workspace, Git repositories, and peer directory for a single active datasheet.
 */
@Slf4j
public final class DatasheetRuntime implements AutoCloseable {

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    @Getter
    private final String id;
    @Getter
    private final Path dataDir;
    private final SiteConfig config;
    private final String runtimeMode;
    private final DatasheetManager datasheetManager;

    @Getter
    private final DatasourceCatalog catalog;
    @Getter
    private final RestDatasourceCatalog restCatalog;
    @Getter
    private final ExternalDsCatalog externalDsCatalog;
    @Getter
    private final DerivedDatasourceCatalog derivedCatalog;
    @Getter
    private final UpdateCatalog updateCatalog;
    @Getter
    private final ProgrammaticDatasourceCatalog programmaticCatalog;
    @Getter
    private final FileDatasourceCatalog fileCatalog;
    @Getter
    private final FormCatalog formCatalog;
    @Getter
    private final ApplicationCatalog applicationCatalog;
    @Getter
    private final ReportCatalog reportCatalog;
    @Getter
    private final HookRegistry hookRegistry;
    @Getter
    private final LookupRegistry lookupRegistry;
    @Getter
    private final EndpointRegistry endpointRegistry;
    @Getter
    private final SiteRegistry siteRegistry;
    @Getter
    private final SchemaIntrospector introspector;
    @Getter
    private final JdbcDataService dataService;
    @Getter
    private final SqlObjectService sqlObjectService;
    @Getter
    private final SqlSessionManager sqlSessionManager;
    @Getter
    private final LiquibaseMigrationService migrationService;
    @Getter
    private final RestDataService restDataService;
    @Getter
    private final ExternalDsDataService externalDsDataService;
    @Getter
    private final DerivedDataService derivedDataService;
    @Getter
    private final UpdateService updateService;
    @Getter
    private final PendingChangeService pendingChangeService;
    @Getter
    private final ProgrammaticDataService programmaticDataService;
    @Getter
    private final FileDataService fileDataService;
    @Getter
    private final FormService formService;
    @Getter
    private final FormCodeBehindService formCodeBehindService;
    @Getter
    private final FormViewWriteService formViewWriteService;
    @Getter
    private final SubformQueryService subformQueryService;
    @Getter
    private final ApplicationService applicationService;
    @Getter
    private final ApplicationPackageService applicationPackageService;
    @Getter
    private final ReportService reportService;
    @Getter
    private final ReportExecutionEngine reportExecutionEngine;
    @Getter
    private final ReportExportService reportExportService;
    @Getter
    private final ReportCodeBehindService reportCodeBehindService;
    @Getter
    private final ErdService erdService;
    @Getter
    private final ErdExportService erdExportService;
    @Getter
    private final DatabaseMigratorService databaseMigratorService;
    @Getter
    private final ExposedResourceService exposedResourceService;
    @Getter
    private final DataProviderRegistry providerRegistry;
    @Getter
    private final GitRepositoryManager gitManager;
    @Getter
    private final GitArtifactService gitArtifactService;
    @Getter
    private final CodeWorkspaceManager codeWorkspaceManager;
    @Getter
    private final CodeDebugService codeDebugService;
    private final CompositeLogicExecutor compositeExecutor;
    @Getter
    private final LogicExecutor logicExecutor;
    @Getter
    private final PeerSiteClient peerClient;
    @Getter
    private final GuardedMutationService mutationService;
    @Getter
    private final LookupService lookupService;
    @Getter
    private final EndpointDispatcher endpointDispatcher;
    @Getter
    private final GitEndpointManifestLoader manifestLoader;
    @Getter
    private final DatasheetTypeService typeService;

    @Getter
    private volatile String name;
    @Getter
    private volatile String description;
    private volatile String defaultDatasourceId;
    private volatile String codeDir;
    @Getter
    private volatile McpPolicyConfig mcpPolicy;
    @Getter
    private volatile String createdAt = Instant.now().toString();
    @Getter
    private volatile String updatedAt = createdAt;
    private final List<DatasourceRenameRecord> renames = new ArrayList<>();
    @Getter
    private volatile boolean closed;

    public DatasheetRuntime(
            String id,
            Path dataDir,
            SiteConfig config,
            String runtimeMode,
            DatasheetManager datasheetManager,
            GridEventBus siteEventBus,
            RowEditingRegistry rowEditingRegistry,
            IamService iamService,
            WorkerPoolRegistry workerPool,
            LocalWorkerManager localWorkerManager,
            TxBranchManager txBranchManager,
            TransactionCoordinator txCoordinator) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir must not be null").toAbsolutePath().normalize();
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.runtimeMode = (runtimeMode == null || runtimeMode.isBlank()) ? "jvm-inprocess" : runtimeMode;
        this.datasheetManager = Objects.requireNonNull(datasheetManager, "datasheetManager must not be null");
        GridEventBus eventBus = Objects.requireNonNull(siteEventBus, "siteEventBus must not be null").forDatasheet(id);
        this.name = "Default Datasheet";

        boolean strictContainer = "jvm-container".equals(this.runtimeMode);

        this.catalog = new DatasourceCatalog();
        this.restCatalog = new RestDatasourceCatalog();
        this.restCatalog.setDatasheetId(id);
        this.externalDsCatalog = new ExternalDsCatalog();
        this.derivedCatalog = new DerivedDatasourceCatalog();
        this.programmaticCatalog = new ProgrammaticDatasourceCatalog();
        this.fileCatalog = new FileDatasourceCatalog();
        this.formCatalog = new FormCatalog();
        this.formService = new FormService(formCatalog);
        this.applicationCatalog = new ApplicationCatalog();
        this.applicationService = new ApplicationService(config.siteId(), applicationCatalog, formCatalog);
        this.applicationService.setDatasheetId(id);
        this.reportCatalog = new ReportCatalog();
        this.reportService = new ReportService(config.siteId(), reportCatalog);
        this.reportService.setDatasheetId(id);
        this.applicationService.setReportCatalog(reportCatalog);
        this.formService.setBeforeFormDelete(applicationService::handleFormDeletion);
        this.reportService.setOnReportDeleted(applicationService::handleReportDeletion);

        this.hookRegistry = new HookRegistry();
        this.lookupRegistry = new LookupRegistry();
        this.introspector = new SchemaIntrospector(catalog, hookRegistry);
        this.dataService = new JdbcDataService(catalog, introspector);
        this.sqlSessionManager = new SqlSessionManager(catalog);
        this.sqlSessionManager.setIamService(iamService);
        this.sqlSessionManager.setEventBus(eventBus);
        this.migrationService = new LiquibaseMigrationService(
                catalog, introspector, this.dataDir.resolve("migrations"));
        this.dataService.setMigrationService(migrationService);
        this.sqlObjectService = new SqlObjectService(catalog, introspector);
        this.sqlObjectService.setMigrationService(migrationService);

        this.restDataService = new RestDataService(restCatalog, hookRegistry);
        this.gitManager = new GitRepositoryManager();
        this.gitArtifactService = new GitArtifactService(config.dataDir(), id, gitManager);
        this.siteRegistry = new SiteRegistry();
        this.externalDsDataService = new ExternalDsDataService(externalDsCatalog, siteRegistry, hookRegistry);

        this.providerRegistry = new DataProviderRegistry(config.coreOnly());
        this.derivedDataService = new DerivedDataService(
                derivedCatalog, providerRegistry, hookRegistry, this.dataDir.resolve("derived"));
        this.derivedDataService.setIamService(iamService);

        providerRegistry.register(new DerivedGridDataProvider(derivedCatalog, derivedDataService));
        providerRegistry.register(new JdbcGridDataProvider(catalog, introspector, dataService));
        providerRegistry.register(new GitGridDataProvider(gitManager));
        providerRegistry.register(new RestGridDataProvider(restCatalog, restDataService));
        providerRegistry.register(new DsGridDataProvider(externalDsCatalog, externalDsDataService));

        this.exposedResourceService = new ExposedResourceService(providerRegistry);
        this.exposedResourceService.setDatasheetId(id);
        this.exposedResourceService.setIamService(iamService);

        this.codeWorkspaceManager = new CodeWorkspaceManager(this.runtimeMode, strictContainer);
        this.codeWorkspaceManager.setEventBus(eventBus);
        this.codeWorkspaceManager.setHookRegistry(hookRegistry);
        this.codeWorkspaceManager.setFormService(formService);
        this.codeWorkspaceManager.setReportService(reportService);
        this.formService.setCodeWorkspaceManager(codeWorkspaceManager);
        this.reportService.setCodeWorkspaceManager(codeWorkspaceManager);

        this.compositeExecutor = new CompositeLogicExecutor(this.runtimeMode, workerPool, gitArtifactService);
        if (localWorkerManager != null) {
            this.compositeExecutor.setWorkerSecret(localWorkerManager.getWorkerSecret());
            this.compositeExecutor.setLocalWorkerManager(localWorkerManager);
        }
        this.compositeExecutor.setCodeWorkspaceManager(this.codeWorkspaceManager);
        this.logicExecutor = this.compositeExecutor;

        this.typeService = new DatasheetTypeService(config.siteId(), logicExecutor, siteRegistry);
        this.typeService.setDatasheetId(id);
        this.dataService.setTypeService(typeService);
        this.migrationService.setTypeService(typeService);
        this.exposedResourceService.setTypeService(typeService);

        this.programmaticDataService = new ProgrammaticDataService(programmaticCatalog, logicExecutor, hookRegistry);
        providerRegistry.register(new ProgrammaticGridDataProvider(programmaticCatalog, programmaticDataService));
        this.fileDataService = new FileDataService(fileCatalog, hookRegistry);
        providerRegistry.register(new FileGridDataProvider(fileCatalog, fileDataService));
        this.reportService.setProviderRegistry(providerRegistry);
        if (!config.coreOnly()) {
            providerRegistry.register(new FormGridDataProvider(formService));
            providerRegistry.register(new ApplicationGridDataProvider(applicationService));
            providerRegistry.register(new ReportGridDataProvider(reportService));
        }

        this.reportExecutionEngine = new ReportExecutionEngine(providerRegistry, derivedDataService);
        this.reportExecutionEngine.setIamService(iamService);
        this.reportExportService = new ReportExportService(reportExecutionEngine);
        this.erdService = new ErdService(catalog, introspector);
        this.erdService.setTypeService(typeService);
        this.erdService.setIamService(iamService);
        this.erdExportService = new ErdExportService(erdService);

        this.databaseMigratorService = new DatabaseMigratorService(catalog, introspector);
        this.databaseMigratorService.setMigrationService(migrationService);
        this.databaseMigratorService.setSqlObjectService(sqlObjectService);
        this.databaseMigratorService.setProviderRegistry(providerRegistry);
        this.databaseMigratorService.setDerivedDataService(derivedDataService);
        this.databaseMigratorService.setFileCatalog(fileCatalog);
        this.databaseMigratorService.setFileDataService(fileDataService);
        this.databaseMigratorService.setTypeService(typeService);
        this.databaseMigratorService.setLookupRegistry(lookupRegistry);
        this.databaseMigratorService.setDerivedCatalog(derivedCatalog);
        this.databaseMigratorService.setFormService(formService);
        this.databaseMigratorService.setReportService(reportService);
        this.databaseMigratorService.setHookRegistry(hookRegistry);
        this.databaseMigratorService.setExposedResourceService(exposedResourceService);
        this.databaseMigratorService.setEventBus(eventBus);
        this.databaseMigratorService.setIamService(iamService);
        this.databaseMigratorService.setOnDefaultDatasourceRenamed(this::updateDefaultDatasourceIfMatches);
        this.databaseMigratorService.setOnPersist(this::persist);

        this.peerClient = new PeerSiteClient(siteRegistry, config.siteId(), datasheetManager::getOrLoadRuntime);
        this.mutationService = new GuardedMutationService(
                config.siteId(), providerRegistry, dataService, hookRegistry, logicExecutor, peerClient, externalDsDataService);
        this.mutationService.setActiveDatasheetIdSupplier(() -> this.id);
        this.codeDebugService = new CodeDebugService(
                this.codeWorkspaceManager,
                localWorkerManager,
                this.compositeExecutor,
                this.hookRegistry,
                this.mutationService,
                strictContainer,
                config.standaloneAppId());
        this.compositeExecutor.setLastLivePayloadListener(this.codeDebugService::recordLastLivePayload);
        this.mutationService.setEventBus(eventBus);
        this.mutationService.setTypeService(typeService);
        this.mutationService.setRowEditingRegistry(rowEditingRegistry);
        this.mutationService.setIamService(iamService);

        this.updateCatalog = new UpdateCatalog();
        this.updateService = new UpdateService(
                updateCatalog, derivedCatalog, providerRegistry,
                mutationService, dataService, catalog, txBranchManager);
        this.updateService.setIamService(iamService);
        this.updateService.setEventBus(eventBus);
        this.pendingChangeService = new PendingChangeService(
                id, this.dataDir, mutationService, updateService, iamService, eventBus, this::persist);
        this.databaseMigratorService.setUpdateCatalog(updateCatalog);
        this.typeService.setMutationService(mutationService);
        this.programmaticDataService.setMutationService(mutationService);

        this.lookupService = new LookupService(lookupRegistry, providerRegistry, logicExecutor, mutationService);
        this.lookupService.setIamService(iamService);
        this.formCodeBehindService = new FormCodeBehindService(
                formService, logicExecutor, mutationService, gitManager, gitArtifactService, iamService);
        this.formCodeBehindService.setCodeWorkspaceManager(codeWorkspaceManager);
        this.reportCodeBehindService = new ReportCodeBehindService(
                reportService, logicExecutor, mutationService, gitManager, gitArtifactService, iamService);
        this.reportCodeBehindService.setCodeWorkspaceManager(codeWorkspaceManager);
        this.reportExecutionEngine.setCodeBehindService(reportCodeBehindService);
        this.formViewWriteService = new FormViewWriteService(
                formService, formCodeBehindService, derivedCatalog, derivedDataService,
                providerRegistry, mutationService, lookupService, iamService);
        this.subformQueryService = new SubformQueryService(
                formService, formViewWriteService, derivedCatalog, derivedDataService,
                providerRegistry, lookupService, iamService);
        this.subformQueryService.setTypeService(typeService);

        this.endpointRegistry = new EndpointRegistry();
        this.databaseMigratorService.setEndpointRegistry(endpointRegistry);
        this.databaseMigratorService.setGitManager(gitManager);
        this.codeWorkspaceManager.setEndpointRegistry(endpointRegistry);
        SqlTemplateExecutor sqlTemplateExecutor = new SqlTemplateExecutor(dataService);
        this.endpointDispatcher = new EndpointDispatcher(
                endpointRegistry, logicExecutor, sqlTemplateExecutor, providerRegistry, mutationService);
        this.endpointDispatcher.setIamService(iamService);
        this.endpointDispatcher.setSqlObjectService(sqlObjectService);
        this.manifestLoader = new GitEndpointManifestLoader(gitManager, endpointRegistry, this.runtimeMode);
        this.databaseMigratorService.setManifestLoader(manifestLoader);
        this.manifestLoader.setCodeWorkspaceManager(codeWorkspaceManager);

        this.dataService.setTxBranchManager(txBranchManager);
        this.dataService.setTransactionCoordinator(txCoordinator);
        this.externalDsDataService.setTransactionCoordinator(txCoordinator);
        this.peerClient.setTransactionCoordinator(txCoordinator);

        this.formService.setOnFormRenamed((oldId, newId) -> {
            applicationService.renameFormReferences(oldId, newId);
            if (iamService != null) {
                iamService.renameResourcePermissions(this.id, IamResourceType.FORM, oldId, newId);
            }
        });
        this.reportService.setOnReportRenamed((oldId, newId) -> {
            applicationService.renameReportReferences(oldId, newId);
            if (iamService != null) {
                iamService.renameResourcePermissions(this.id, IamResourceType.REPORT, oldId, newId);
            }
        });
        this.codeWorkspaceManager.setOnWorkspaceChanged(this::persist);

        this.applicationPackageService = new ApplicationPackageService(
                config, datasheetManager, this, applicationCatalog, applicationService, formService);
        this.applicationPackageService.setReportService(reportService);
        this.applicationPackageService.setCodeWorkspaceManager(codeWorkspaceManager);

        SystemGridDataProvider sysProvider = new SystemGridDataProvider(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                restDataService, exposedResourceService, gitManager, hookRegistry,
                logicExecutor, endpointRegistry, siteRegistry, txCoordinator, datasheetManager);
        sysProvider.setProgrammaticCatalog(programmaticCatalog);
        sysProvider.setProgrammaticDataService(programmaticDataService);
        sysProvider.setFileCatalog(fileCatalog);
        sysProvider.setFileDataService(fileDataService);
        sysProvider.setFormCatalog(formCatalog);
        sysProvider.setApplicationCatalog(applicationCatalog);
        sysProvider.setReportCatalog(reportCatalog);
        sysProvider.setTypeService(typeService);
        sysProvider.setIamService(iamService);
        sysProvider.setPendingChangeService(pendingChangeService);
        sysProvider.setDatasheetId(this.id);
        this.providerRegistry.register(sysProvider);

        applyDatasheetPaths(this.dataDir);
    }

    public Path getCodeDir() {
        return datasheetManager.resolveCodeDir(dataDir, codeDir);
    }

    public void updateSelfUrl(String selfUrl) {
        if (selfUrl == null || selfUrl.isBlank()) {
            return;
        }
        siteRegistry.register(config.siteId(), selfUrl);
        restCatalog.setSelfBaseUrl(selfUrl);
        restDataService.setSelfBaseUrl(selfUrl);
        compositeExecutor.setSiteApiBaseUrl(selfUrl + "/datasheets/" + UrlPathSupport.encodePathSegment(id));
    }

    public synchronized void hydrate(DatasheetManifest manifest, boolean runDemoUpgrades) {
        this.name = manifest.name();
        this.description = manifest.description();
        this.defaultDatasourceId = manifest.defaultDatasourceId();
        this.codeDir = manifest.codeDir();
        this.mcpPolicy = (manifest.mcpPolicy() == null || manifest.mcpPolicy().isEmpty()) ? null : manifest.mcpPolicy();
        McpAccessPolicy.validateConfiguredToolNames(this.mcpPolicy, "datasheet '" + id + "' manifest");
        this.createdAt = manifest.createdAt();
        this.updatedAt = (manifest.updatedAt() != null && !manifest.updatedAt().isBlank())
                ? manifest.updatedAt()
                : manifest.createdAt();
        this.renames.clear();
        if (manifest.datasourceRenames() != null) {
            this.renames.addAll(manifest.datasourceRenames());
        }

        try {
            Files.createDirectories(dataDir);
        } catch (IOException e) {
            log.warn("Failed ensuring directory {} for datasheet '{}': {}", dataDir, id, e.getMessage());
        }
        applyDatasheetPaths(dataDir);

        for (SiteRegistry.PeerSite peer : manifest.peers()) {
            if (peer == null || config.siteId().equals(peer.siteId())) {
                continue;
            }
            try {
                siteRegistry.register(peer.siteId(), peer.baseUrl());
            } catch (Exception e) {
                log.warn("Failed restoring peer '{}' in datasheet '{}': {}", peer.siteId(), id, e.getMessage());
            }
        }

        Path siteBaseDir = config.dataDir().toAbsolutePath().normalize();
        for (DatasheetManifest.GitRepoSpec repo : manifest.gitRepos()) {
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo.name())) {
                continue;
            }
            try {
                Path repoPath = DatasheetManager.resolveSafeGitRepoPath(repo, dataDir, siteBaseDir);
                gitManager.registerOrInitRepo(repo.name(), repoPath);
            } catch (Exception e) {
                log.warn("Failed restoring Git repo '{}' in datasheet '{}': {}", repo.name(), id, e.getMessage());
            }
        }

        try {
            codeWorkspaceManager.activateWorkspace(id, getCodeDir(), codeDir);
            registerCanonicalCodeGitRepo();
        } catch (Exception e) {
            log.warn("Failed activating code workspace for datasheet '{}': {}", id, e.getMessage());
        }

        for (DatasourceConfig sql : manifest.sqlDatasources()) {
            try {
                catalog.register(sql);
                if (!sql.readOnly()) {
                    try {
                        if (migrationService.applySeedChangelogIfPresent(sql.id())) {
                            log.info("Applied seed-changelog.xml for SQL datasource '{}' in datasheet '{}'", sql.id(), id);
                        }
                    } catch (Exception e) {
                        log.warn("Failed applying seed-changelog.xml for SQL datasource '{}' in datasheet '{}': {}",
                                sql.id(), id, e.getMessage());
                    }
                }
            } catch (Exception e) {
                log.warn("Failed restoring SQL datasource '{}' in datasheet '{}': {}", sql.id(), id, e.getMessage());
            }
        }

        for (RestDatasourceConfig rest : manifest.restDatasources()) {
            try {
                restCatalog.register(rest);
            } catch (Exception e) {
                log.warn("Failed restoring REST datasource '{}' in datasheet '{}': {}", rest.id(), id, e.getMessage());
            }
        }

        for (ExternalDsConfig ds : manifest.dsDatasources()) {
            try {
                externalDsCatalog.register(ds);
            } catch (Exception e) {
                log.warn("Failed restoring ds:// datasource '{}' in datasheet '{}': {}", ds.id(), id, e.getMessage());
            }
        }

        for (ProgrammaticDatasourceConfig prog : manifest.programmaticDatasources()) {
            try {
                programmaticCatalog.register(prog);
            } catch (Exception e) {
                log.warn("Failed restoring programmatic datasource '{}' in datasheet '{}': {}",
                        prog.id(), id, e.getMessage());
            }
        }

        for (FileDatasourceConfig fileCfg : manifest.fileDatasources()) {
            try {
                fileCatalog.register(fileCfg);
            } catch (Exception e) {
                log.warn("Failed restoring file datasource '{}' in datasheet '{}': {}",
                        fileCfg.id(), id, e.getMessage());
            }
        }

        // Register all derived configs first so chained dependencies resolve cleanly
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            derivedCatalog.register(derived);
        }
        for (DerivedDatasourceConfig derived : manifest.derivedDatasources()) {
            try {
                derivedDataService.createOrUpdate(derived, false);
            } catch (Exception e) {
                log.warn("Failed hydrating view '{}' in datasheet '{}': {}",
                        derived.id(), id, e.getMessage());
                derivedCatalog.updateRefreshStatus(derived.id(), 0L, e.getMessage());
            }
        }

        for (UpdateConfig update : manifest.updates()) {
            updateCatalog.register(update);
        }

        for (PluginHook hook : manifest.hooks()) {
            hookRegistry.register(hook);
        }

        for (ColumnLookupConfig lookup : manifest.lookups()) {
            lookupRegistry.register(lookup);
        }

        try {
            manifestLoader.loadAllRepos();
        } catch (Exception e) {
            log.warn("Failed loading Git endpoint manifests for datasheet '{}': {}", id, e.getMessage());
        }

        for (EndpointDefinition ep : manifest.endpoints()) {
            endpointRegistry.register(ep);
        }

        for (ExposedDatasourceResource res : manifest.exposedResources()) {
            exposedResourceService.restore(res);
        }

        typeService.restoreWorkspaceState(
                manifest.customTypes(),
                manifest.columnTypes(),
                manifest.autoGeneratedColumns());

        if (!manifest.forms().isEmpty()) {
            try {
                formService.saveForms(manifest.forms());
            } catch (Exception e) {
                log.warn("Failed restoring forms in datasheet '{}': {}", id, e.getMessage());
            }
        }
        if (!manifest.reports().isEmpty()) {
            try {
                reportService.saveReports(manifest.reports());
            } catch (Exception e) {
                log.warn("Failed restoring reports in datasheet '{}': {}", id, e.getMessage());
            }
        }
        if (!manifest.applications().isEmpty()) {
            try {
                applicationService.saveApplications(manifest.applications());
            } catch (Exception e) {
                log.warn("Failed restoring applications in datasheet '{}': {}", id, e.getMessage());
            }
        }

        if (runDemoUpgrades) {
            maybeUpgradeDemoDatasheet(manifest);
        }

        refreshWorkspaceSchemaStubs();
    }

    public synchronized void bootstrapInitial(boolean bootstrapDemo) throws Exception {
        Files.createDirectories(dataDir);
        applyDatasheetPaths(dataDir);
        String now = Instant.now().toString();
        this.createdAt = now;
        this.updatedAt = now;
        this.codeDir = null;
        this.mcpPolicy = null;

        if (bootstrapDemo) {
            codeWorkspaceManager.activateWorkspace(id, getCodeDir(), null);
            registerCanonicalCodeGitRepo();
            DemoBootstrapper.seedDemoCodeWorkspace(codeWorkspaceManager);
            DemoBootstrapper.seedDemoTypes(typeService);
            DemoBootstrapper.seedDemoFulfillmentH2(
                    dataDir, catalog, dataService, migrationService, sqlObjectService, typeService, lookupRegistry);
            DemoBootstrapper.seedDemoFiles(dataDir, fileCatalog);
            DemoBootstrapper.bootstrap(new DemoBootstrapper.BootstrapContext(
                    id,
                    dataDir,
                    config.siteId(),
                    catalog,
                    dataService,
                    restCatalog,
                    externalDsCatalog,
                    derivedCatalog,
                    derivedDataService,
                    exposedResourceService,
                    programmaticCatalog,
                    gitManager,
                    hookRegistry,
                    manifestLoader,
                    runtimeMode));
            DemoBootstrapper.seedDemoForms(formService, runtimeMode);
            DemoBootstrapper.seedDemoReports(reportService);
            DemoBootstrapper.seedDemoApplications(applicationService);
            DemoBootstrapper.seedDemoUpdates(updateService);
            this.name = "Inventory & Finance Demo";
            this.description = "Multi-datasource demo workspace: SQLite FK schemas (inventory, finance), managed H2 (fulfillment with Liquibase history, self-ref FK, auto-UUID, SQL views, stored routines), CSV/TXT/XLSX file datasources, programmatic plugins, loopback REST APIs, linked ds:// feeds, SQL/Graph/QBE/parametric/file+SQL Views, Updates, grouped Forms/Reports/Apps (including banded grid report & report code-behind), and polyglot Git repos";
            this.defaultDatasourceId = DemoBootstrapper.DEMO_DATASOURCE_ID;
        } else {
            this.name = "Default Datasheet";
            this.description = "Blank workspace datasheet";
            this.defaultDatasourceId = null;
            codeWorkspaceManager.activateWorkspace(id, getCodeDir(), null);
            registerCanonicalCodeGitRepo();
            manifestLoader.loadAllRepos();
        }
        refreshWorkspaceSchemaStubs();
        persist();
    }

    private void maybeUpgradeDemoDatasheet(DatasheetManifest manifest) {
        if (!config.bootstrapDemo()
                || !DatasheetManager.DEFAULT_DATASHEET_ID.equals(manifest.id())
                || !"Inventory & Finance Demo".equals(manifest.name())) {
            return;
        }
        boolean changed = false;
        if (reportService.listReports().isEmpty()) {
            int seededReports = DemoBootstrapper.seedDemoReports(reportService);
            if (seededReports > 0) {
                changed = true;
                log.info("Seeded {} demo report(s) into existing demo datasheet '{}'", seededReports, id);
            }
        }
        if (applicationService.listApplications().isEmpty() && !formCatalog.listForms().isEmpty()) {
            int seeded = DemoBootstrapper.seedDemoApplications(applicationService);
            if (seeded > 0) {
                changed = true;
                log.info("Seeded {} demo application(s) into existing demo datasheet '{}'", seeded, id);
            }
        }
        if (updateCatalog.listConfigs().isEmpty()) {
            int seededUpdates = DemoBootstrapper.seedDemoUpdates(updateService);
            if (seededUpdates > 0) {
                changed = true;
                log.info("Seeded {} demo update(s) into existing demo datasheet '{}'", seededUpdates, id);
            }
        }
        if (DemoBootstrapper.upgradeLegacyDemoSyncUpdateIfUntouched(
                derivedCatalog, derivedDataService, updateCatalog, updateService)) {
            changed = true;
            log.info("Upgraded default demo 'sync-inventory-from-search' update to display MERGE diffs in '{}'", id);
        }
        Path activeCodeDir = codeWorkspaceManager.getActiveCodeDir();
        if (activeCodeDir != null) {
            Path quoteFile = activeCodeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/endpoints/InventoryQuotePlugin.java");
            Path fxFile = activeCodeDir.resolve("java/src/main/java/org/reldb/datasheet/workspace/datasources/FxRatesDatasourcePlugin.java");
            if (!Files.exists(quoteFile) && !Files.exists(fxFile)) {
                DemoBootstrapper.seedDemoCodeWorkspace(codeWorkspaceManager);
            }
        }
        try {
            if (!catalog.exists(DemoBootstrapper.DEMO_FULFILLMENT_DATASOURCE_ID)) {
                DemoBootstrapper.seedDemoTypes(typeService);
                DemoBootstrapper.seedDemoFulfillmentH2(
                        dataDir, catalog, dataService, migrationService, sqlObjectService, typeService, lookupRegistry);
                changed = true;
            }
            if (fileCatalog.listConfigs().isEmpty()) {
                DemoBootstrapper.seedDemoFiles(dataDir, fileCatalog);
                changed = true;
            }
            if (fileCatalog.contains("regional-sales") && !derivedCatalog.contains("regional-sales-performance")) {
                DemoBootstrapper.seedRegionalSalesPerformanceView(derivedCatalog, derivedDataService);
                changed = true;
            }
        } catch (Exception e) {
            log.warn("Skipped upgrading demo fulfillment/file resources in '{}': {}", id, e.getMessage());
        }
        if (changed) {
            persist();
        }
    }

    private void applyDatasheetPaths(Path dsDir) {
        catalog.setSqliteBaseDir(dsDir);
        derivedDataService.setStorageDir(dsDir.resolve("derived"));
        fileCatalog.setBaseDir(dsDir);
        migrationService.setMigrationsRoot(dsDir.resolve("migrations"));
        pendingChangeService.setDataDir(dsDir);
    }

    private void registerCanonicalCodeGitRepo() {
        if (codeWorkspaceManager.getActiveCodeDir() == null) {
            return;
        }
        try {
            gitManager.registerOrInitRepo(CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY, codeWorkspaceManager.getActiveCodeDir());
        } catch (Exception e) {
            log.warn("Failed registering canonical 'code' Git repository at {}: {}",
                    codeWorkspaceManager.getActiveCodeDir(), e.getMessage());
        }
    }

    public void refreshWorkspaceSchemaStubs() {
        try {
            Map<String, List<String>> dsTables = new LinkedHashMap<>();
            for (DatasourceConfig cfg : catalog.listConfigs()) {
                dsTables.put(cfg.id(), List.of());
            }
            Map<String, List<String>> formFields = new LinkedHashMap<>();
            for (FormDefinition fm : formCatalog.listForms()) {
                List<String> fields = new ArrayList<>();
                for (var cell : fm.cells()) {
                    if (cell.widget() != null && cell.widget().fieldName() != null && !cell.widget().fieldName().isBlank()) {
                        fields.add(cell.widget().fieldName().trim());
                    }
                }
                formFields.put(fm.id(), fields);
            }
            codeWorkspaceManager.refreshSchemaStubs(dsTables, formFields);
        } catch (Exception e) {
            log.debug("Failed refreshing workspace schema stubs for '{}': {}", id, e.getMessage());
        }
    }

    public synchronized DatasheetManifest captureManifest() {
        List<DatasheetManifest.GitRepoSpec> repos = gitManager.listRepoEntries().entrySet().stream()
                .filter(e -> !CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(e.getKey()))
                .sorted(Map.Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                .map(e -> {
                    Path abs = e.getValue().toAbsolutePath().normalize();
                    String rel = abs.startsWith(dataDir)
                            ? dataDir.relativize(abs).toString().replace('\\', '/')
                            : abs.toString();
                    return new DatasheetManifest.GitRepoSpec(e.getKey(), rel);
                })
                .toList();

        List<DatasourceConfig> sqlConfigs = catalog.listConfigs().stream()
                .map(cfg -> {
                    String portableUrl = DatasourceCatalog.relativizeSqliteJdbcUrl(cfg.jdbcUrl(), dataDir);
                    if (portableUrl.equals(cfg.jdbcUrl())) {
                        return cfg;
                    }
                    return new DatasourceConfig(
                            cfg.id(),
                            portableUrl,
                            cfg.username(),
                            cfg.password(),
                            cfg.driverClassName(),
                            cfg.readOnly(),
                            cfg.maxPoolSize(),
                            cfg.xaDataSourceClassName(),
                            cfg.xaProperties(),
                            cfg.autoIncludeTables(),
                            cfg.includedTables());
                })
                .toList();

        if (defaultDatasourceId != null && !catalog.exists(defaultDatasourceId)) {
            defaultDatasourceId = null;
        }

        List<FileDatasourceConfig> fileConfigs = fileCatalog.listConfigs().stream()
                .map(cfg -> {
                    String portablePath = FileDatasourceCatalog.relativizeFilePath(cfg.filePath(), dataDir);
                    if (portablePath.equals(cfg.filePath())) {
                        return cfg;
                    }
                    return cfg.withFilePath(portablePath);
                })
                .toList();

        return new DatasheetManifest(
                id,
                name,
                description,
                createdAt,
                updatedAt,
                sqlConfigs,
                restCatalog.listConfigs(),
                externalDsCatalog.listAll(),
                derivedCatalog.listConfigs(),
                repos,
                exposedResourceService.listAll(),
                hookRegistry.listAll(),
                endpointRegistry.listNonGitManaged(),
                siteRegistry.listPeersExcluding(config.siteId()),
                lookupRegistry.listAll(),
                List.copyOf(renames),
                programmaticCatalog.listConfigs(),
                defaultDatasourceId,
                typeService.listCustomTypeConfigs(),
                typeService.listColumnBindings(),
                typeService.listAutoGeneratedColumns(),
                fileConfigs,
                formCatalog.listForms(),
                applicationCatalog.listApplications(),
                reportCatalog.listReports(),
                codeDir,
                updateCatalog.listConfigs(),
                mcpPolicy);
    }

    public synchronized DatasheetManifest getManifest() {
        return captureManifest();
    }

    public synchronized DatasheetManifest persist() {
        this.updatedAt = Instant.now().toString();
        DatasheetManifest manifest = captureManifest();
        datasheetManager.writeManifestFile(manifest, dataDir);
        return manifest;
    }

    public synchronized void checkpointDatasources() {
        for (DatasourceConfig sql : catalog.listConfigs()) {
            try {
                catalog.checkpointSqliteIfOpen(sql.id());
                catalog.checkpointH2IfOpen(sql.id());
            } catch (Exception e) {
                log.debug("Failed checkpointing SQL datasource '{}' in '{}': {}", sql.id(), id, e.getMessage());
            }
        }
    }

    public synchronized Map<String, Object> getSummary(String subject, boolean isDefault) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("description", description);
        if (defaultDatasourceId != null) {
            m.put("defaultDatasourceId", defaultDatasourceId);
        }
        if (subject != null && !subject.isBlank()) {
            DatasheetUiState.LastViewEntry lastView = datasheetManager.getLastDisplayedView(id, subject);
            if (lastView != null) {
                m.put("lastDisplayedView", lastView);
            }
        }
        m.put("createdAt", createdAt);
        m.put("updatedAt", updatedAt);
        m.put("dataDir", dataDir.toString());
        m.put("codeDir", getCodeDir().toString());
        if (codeDir != null) {
            m.put("customCodeDir", codeDir);
        }
        m.put("uri", SiteUri.forDatasheet(config.siteId(), id).toString());
        m.put("loaded", true);
        m.put("isDefault", isDefault);
        return m;
    }

    public synchronized void updateMetadata(
            String newName,
            String newDescription,
            String newCodeDir,
            boolean updateCodeDir) {
        updateMetadata(newName, newDescription, newCodeDir, updateCodeDir, null, false);
    }

    public synchronized DatasheetManifest updateMetadata(
            String newName,
            String newDescription,
            String newCodeDir,
            boolean updateCodeDir,
            McpPolicyConfig newMcpPolicy,
            boolean updateMcpPolicy) {
        if (newName != null && !newName.isBlank()) {
            this.name = newName.trim();
        }
        if (newDescription != null) {
            this.description = newDescription.isBlank() ? null : newDescription.trim();
        }
        if (updateCodeDir) {
            String cleanCodeDir = (newCodeDir == null || newCodeDir.isBlank()) ? null : newCodeDir.trim();
            Path nextDir = datasheetManager.resolveCodeDir(dataDir, cleanCodeDir);
            this.codeDir = cleanCodeDir;
            codeWorkspaceManager.activateWorkspace(id, nextDir, cleanCodeDir);
            registerCanonicalCodeGitRepo();
            refreshWorkspaceSchemaStubs();
        }
        if (updateMcpPolicy) {
            McpPolicyConfig normalized = (newMcpPolicy == null || newMcpPolicy.isEmpty()) ? null : newMcpPolicy;
            McpAccessPolicy.validateConfiguredToolNames(normalized, "datasheet '" + id + "' manifest");
            this.mcpPolicy = normalized;
        }
        return persist();
    }

    public synchronized void updateDefaultDatasourceIfMatches(String oldDatasourceId, String newDatasourceId) {
        if (defaultDatasourceId != null && oldDatasourceId != null
                && defaultDatasourceId.equalsIgnoreCase(oldDatasourceId.trim())) {
            defaultDatasourceId = newDatasourceId;
        }
    }

    public synchronized List<DatasourceRenameRecord> listDatasourceRenames() {
        return List.copyOf(renames);
    }

    public synchronized void clearRenameRecord(String kind, String oldId) {
        if (oldId == null || oldId.isBlank()) {
            return;
        }
        String normKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        String needle = normalizeComparableId(normKind, oldId);
        boolean removed = renames.removeIf(r ->
                (normKind.isEmpty() || r.kind().equalsIgnoreCase(normKind))
                        && normalizeComparableId(r.kind(), r.oldId()).equalsIgnoreCase(needle));
        if (removed) {
            persist();
        }
    }

    public synchronized Optional<DatasourceRenameRecord> findDatasourceRename(String kind, String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return Optional.empty();
        }
        String normKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        String needle = normalizeComparableId(normKind, requestedId);
        if (isCurrentlyPresent(normKind, requestedId)) {
            return Optional.empty();
        }
        for (int i = renames.size() - 1; i >= 0; i--) {
            DatasourceRenameRecord rec = renames.get(i);
            if ((normKind.isEmpty() || rec.kind().equalsIgnoreCase(normKind))
                    && normalizeComparableId(rec.kind(), rec.oldId()).equalsIgnoreCase(needle)) {
                return Optional.of(rec);
            }
        }
        return Optional.empty();
    }

    public synchronized Optional<DatasourceRenameRecord> findDatasourceRenameAnyKind(String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return Optional.empty();
        }
        String trimmed = requestedId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("rest:")) return findDatasourceRename("REST", trimmed);
        if (lower.startsWith("ds:")) return findDatasourceRename("DS", trimmed);
        if (lower.startsWith("git:")) return findDatasourceRename("GIT", trimmed);
        if (lower.startsWith("views/") || lower.startsWith("views:")) return findDatasourceRename("VIEW", trimmed);
        if (lower.startsWith("updates/") || lower.startsWith("updates:")) return findDatasourceRename("UPDATE", trimmed);
        if (lower.startsWith("prog:")) return findDatasourceRename("PROGRAMMATIC", trimmed);
        if (lower.startsWith("file:")) return findDatasourceRename("FILE", trimmed);
        for (String candidateKind : List.of("SQL", "REST", "DS", "PROGRAMMATIC", "FILE", "VIEW", "UPDATE", "GIT")) {
            Optional<DatasourceRenameRecord> found = findDatasourceRename(candidateKind, trimmed);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    public synchronized DatasheetManifest mergeDatasheetDirectory(
            Path sourceDir,
            DatasheetManifest incoming,
            boolean overwrite,
            ApplicationDefinition appToEnsure) {
        if (appToEnsure != null && applicationCatalog.contains(appToEnsure.id()) && !overwrite) {
            throw new IllegalStateException("Application already exists: " + appToEnsure.id());
        }

        if (sourceDir != null && Files.isDirectory(sourceDir)) {
            for (String sub : List.of("db", "files", "repos", "derived", "migrations", "code")) {
                Path srcSub = sourceDir.resolve(sub);
                if (Files.isDirectory(srcSub)) {
                    try {
                        Path destSub = "code".equals(sub) ? getCodeDir() : dataDir.resolve(sub);
                        copyDirectoryMerging(srcSub, destSub, overwrite);
                        if ("code".equals(sub)) {
                            codeWorkspaceManager.build("all", false);
                            registerCanonicalCodeGitRepo();
                        }
                    } catch (IOException e) {
                        throw new IllegalStateException(
                                "Failed copying bundle '" + sub + "' assets into datasheet '" + id + "': " + e.getMessage(), e);
                    }
                }
            }
        }

        if (incoming != null) {
            mergeIncomingManifestEntries(incoming, overwrite);
        }

        if (appToEnsure != null) {
            applicationService.saveApplication(appToEnsure);
        }
        return persist();
    }

    private void mergeIncomingManifestEntries(DatasheetManifest incoming, boolean overwrite) {
        Path siteBaseDir = config.dataDir().toAbsolutePath().normalize();
        Set<String> existingPeerIds = new LinkedHashSet<>();
        for (SiteRegistry.PeerSite p : siteRegistry.listPeers()) {
            existingPeerIds.add(p.siteId().toLowerCase(Locale.ROOT));
        }
        for (SiteRegistry.PeerSite peer : incoming.peers()) {
            if (overwrite || !existingPeerIds.contains(peer.siteId().toLowerCase(Locale.ROOT))) {
                try {
                    siteRegistry.register(peer.siteId(), peer.baseUrl());
                } catch (Exception e) {
                    log.warn("Failed merging peer '{}' during app deployment: {}", peer.siteId(), e.getMessage());
                }
            }
        }

        Set<String> existingRepos = gitManager.listRepositories().stream()
                .map(r -> r.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        for (DatasheetManifest.GitRepoSpec repo : incoming.gitRepos()) {
            if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(repo.name())) {
                continue;
            }
            if (!overwrite && existingRepos.contains(repo.name().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                Path repoPath = DatasheetManager.resolveSafeGitRepoPath(repo, dataDir, siteBaseDir);
                gitManager.registerOrInitRepo(repo.name(), repoPath);
            } catch (Exception e) {
                log.warn("Failed merging Git repo '{}' during app deployment: {}", repo.name(), e.getMessage());
            }
        }

        for (DatasourceConfig sql : incoming.sqlDatasources()) {
            if (overwrite || !catalog.existsIgnoreCase(sql.id())) {
                try {
                    catalog.register(sql);
                } catch (Exception e) {
                    log.warn("Failed merging SQL datasource '{}' during app deployment: {}", sql.id(), e.getMessage());
                }
            }
        }

        for (RestDatasourceConfig rest : incoming.restDatasources()) {
            if (overwrite || !restCatalog.contains(rest.id())) {
                try {
                    restCatalog.register(rest);
                } catch (Exception e) {
                    log.warn("Failed merging REST datasource '{}' during app deployment: {}", rest.id(), e.getMessage());
                }
            }
        }

        for (ExternalDsConfig ds : incoming.dsDatasources()) {
            if (overwrite || !externalDsCatalog.contains(ds.id())) {
                try {
                    externalDsCatalog.register(ds);
                } catch (Exception e) {
                    log.warn("Failed merging ds:// datasource '{}' during app deployment: {}", ds.id(), e.getMessage());
                }
            }
        }

        for (ProgrammaticDatasourceConfig prog : incoming.programmaticDatasources()) {
            if (overwrite || !programmaticCatalog.contains(prog.id())) {
                try {
                    programmaticCatalog.register(prog);
                } catch (Exception e) {
                    log.warn("Failed merging programmatic datasource '{}' during app deployment: {}", prog.id(), e.getMessage());
                }
            }
        }

        for (FileDatasourceConfig fileCfg : incoming.fileDatasources()) {
            if (overwrite || !fileCatalog.contains(fileCfg.id())) {
                try {
                    fileCatalog.register(fileCfg);
                } catch (Exception e) {
                    log.warn("Failed merging file datasource '{}' during app deployment: {}", fileCfg.id(), e.getMessage());
                }
            }
        }

        List<DerivedDatasourceConfig> derivedToCreate = new ArrayList<>();
        for (DerivedDatasourceConfig derived : incoming.derivedDatasources()) {
            if (overwrite || !derivedCatalog.contains(derived.id())) {
                derivedCatalog.register(derived);
                derivedToCreate.add(derived);
            }
        }
        for (DerivedDatasourceConfig derived : derivedToCreate) {
            try {
                derivedDataService.createOrUpdate(derived, false);
            } catch (Exception e) {
                log.warn("Failed hydrating merged view '{}': {}", derived.id(), e.getMessage());
                derivedCatalog.updateRefreshStatus(derived.id(), 0L, e.getMessage());
            }
        }

        for (UpdateConfig update : incoming.updates()) {
            if (overwrite || !updateCatalog.contains(update.id())) {
                updateCatalog.register(update);
            }
        }
        if (incoming.mcpPolicy() != null && !incoming.mcpPolicy().isEmpty()
                && (this.mcpPolicy == null || overwrite)) {
            this.mcpPolicy = incoming.mcpPolicy();
        }

        Set<String> existingHookIds = hookRegistry.listAll().stream()
                .map(PluginHook::hookId)
                .collect(java.util.stream.Collectors.toSet());
        for (PluginHook hook : incoming.hooks()) {
            if (overwrite || !existingHookIds.contains(hook.hookId())) {
                hookRegistry.register(hook);
            }
        }

        for (ColumnLookupConfig lookup : incoming.lookups()) {
            if (overwrite || lookupRegistry.find(lookup.datasourceId(), lookup.tableName(), lookup.columnName()).isEmpty()) {
                lookupRegistry.register(lookup);
            }
        }

        try {
            manifestLoader.loadAllRepos();
        } catch (Exception e) {
            log.warn("Failed reloading Git endpoint manifests during app deployment: {}", e.getMessage());
        }

        for (EndpointDefinition ep : incoming.endpoints()) {
            if (overwrite || endpointRegistry.findById(ep.endpointId()).isEmpty()) {
                endpointRegistry.register(ep);
            }
        }

        Set<String> existingExposed = exposedResourceService.listAll().stream()
                .map(r -> r.resourceName().toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        for (ExposedDatasourceResource res : incoming.exposedResources()) {
            if (overwrite || !existingExposed.contains(res.resourceName().toLowerCase(Locale.ROOT))) {
                exposedResourceService.restore(res);
            }
        }

        typeService.mergeWorkspaceState(
                incoming.customTypes(),
                incoming.columnTypes(),
                incoming.autoGeneratedColumns(),
                overwrite);

        if (!incoming.forms().isEmpty()) {
            List<FormDefinition> formsToSave = new ArrayList<>();
            for (FormDefinition f : incoming.forms()) {
                if (overwrite || !formCatalog.contains(f.id())) {
                    formsToSave.add(f);
                }
            }
            if (!formsToSave.isEmpty()) {
                formService.saveForms(formsToSave);
            }
        }
        if (!incoming.reports().isEmpty()) {
            List<ReportDefinition> reportsToSave = new ArrayList<>();
            for (ReportDefinition r : incoming.reports()) {
                if (overwrite || !reportCatalog.contains(r.id())) {
                    reportsToSave.add(r);
                }
            }
            if (!reportsToSave.isEmpty()) {
                reportService.saveReports(reportsToSave);
            }
        }
    }

    public synchronized Map<String, Object> renameDatasource(String kindHint, String oldId, String newId) throws Exception {
        if (oldId == null || oldId.isBlank()) {
            throw new IllegalArgumentException("Source datasource id must not be blank");
        }
        if (newId == null || newId.isBlank()) {
            throw new IllegalArgumentException("New datasource id must not be blank");
        }
        String kind = resolveRenameKind(kindHint, oldId);
        String cleanNew = validateNewDatasourceName(kind, newId);

        String oldCanonicalDs;
        String newCanonicalDs;
        String oldRecordId;
        String newRecordId;
        String oldViewName = null;
        String newViewName = null;
        String oldUpdateName = null;
        String newUpdateName = null;
        String oldRepoName = null;
        String newRepoName = null;

        switch (kind) {
            case "SQL" -> {
                String actualOld = catalog.listConfigs().stream()
                        .map(DatasourceConfig::id)
                        .filter(dsId -> dsId.equalsIgnoreCase(oldId.trim()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown SQL datasource: " + oldId));
                if (actualOld.equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "SQL",
                            "oldId", actualOld,
                            "newId", cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                catalog.rename(actualOld, cleanNew);
                migrationService.renameDatasourceMigrations(actualOld, cleanNew);
                if (actualOld.equals(defaultDatasourceId)) {
                    defaultDatasourceId = cleanNew;
                }
                oldCanonicalDs = actualOld;
                newCanonicalDs = cleanNew;
                oldRecordId = actualOld;
                newRecordId = cleanNew;
            }
            case "REST" -> {
                var oldCfg = restCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "REST",
                            "oldId", "rest:" + oldCfg.id(),
                            "newId", "rest:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = restCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = "rest:" + oldCfg.id();
                newCanonicalDs = "rest:" + newCfg.id();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "DS" -> {
                var oldCfg = externalDsCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "DS",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "ds:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = externalDsCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "VIEW" -> {
                String bareOld = stripViewPrefix(oldId);
                var oldCfg = derivedCatalog.get(bareOld);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "VIEW",
                            "oldId", "views/" + oldCfg.id(),
                            "newId", "views/" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = derivedDataService.rename(oldCfg.id(), cleanNew);
                oldViewName = oldCfg.id();
                newViewName = newCfg.id();
                oldCanonicalDs = DerivedDatasourceConfig.DATASOURCE_ID;
                newCanonicalDs = DerivedDatasourceConfig.DATASOURCE_ID;
                oldRecordId = "views/" + oldCfg.id();
                newRecordId = "views/" + newCfg.id();
            }
            case "UPDATE" -> {
                String bareOld = stripUpdatePrefix(oldId);
                var oldCfg = updateCatalog.get(bareOld);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "UPDATE",
                            "oldId", "updates/" + oldCfg.id(),
                            "newId", "updates/" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = updateService.rename(oldCfg.id(), cleanNew);
                oldUpdateName = oldCfg.id();
                newUpdateName = newCfg.id();
                oldCanonicalDs = UpdateConfig.DATASOURCE_ID;
                newCanonicalDs = UpdateConfig.DATASOURCE_ID;
                oldRecordId = "updates/" + oldCfg.id();
                newRecordId = "updates/" + newCfg.id();
            }
            case "GIT" -> {
                String bareOld = GitRepositoryManager.normalizeRepoName(oldId);
                String actualOld = gitManager.listRepositories().stream()
                        .filter(r -> r.equalsIgnoreCase(bareOld))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown Git repository: " + oldId));
                if (CodeWorkspaceManager.CODE_ENDPOINT_SOURCE_KEY.equalsIgnoreCase(actualOld)) {
                    throw new IllegalArgumentException("Cannot rename the canonical 'code' repository");
                }
                if (actualOld.equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "GIT",
                            "oldId", "git:" + actualOld,
                            "newId", "git:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                gitManager.renameRepository(actualOld, cleanNew, dataDir.resolve("repos"));
                oldRepoName = actualOld;
                newRepoName = cleanNew;
                oldCanonicalDs = "git:" + actualOld;
                newCanonicalDs = "git:" + cleanNew;
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "PROGRAMMATIC" -> {
                var oldCfg = programmaticCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "PROGRAMMATIC",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "prog:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = programmaticCatalog.rename(oldCfg.id(), cleanNew);
                programmaticDataService.invalidateCache(oldCfg.id());
                programmaticDataService.invalidateCache(newCfg.id());
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            case "FILE" -> {
                var oldCfg = fileCatalog.get(oldId);
                if (oldCfg.id().equals(cleanNew)) {
                    return Map.of(
                            "status", "unchanged",
                            "kind", "FILE",
                            "oldId", oldCfg.fullDatasourceId(),
                            "newId", "file:" + cleanNew,
                            "updatedReferences", Map.of("total", 0));
                }
                var newCfg = fileCatalog.rename(oldCfg.id(), cleanNew);
                oldCanonicalDs = oldCfg.fullDatasourceId();
                newCanonicalDs = newCfg.fullDatasourceId();
                oldRecordId = oldCanonicalDs;
                newRecordId = newCanonicalDs;
            }
            default -> throw new IllegalArgumentException("Unsupported datasource kind for rename: " + kind);
        }

        boolean isView = "VIEW".equals(kind);
        boolean isUpdate = "UPDATE".equals(kind);
        boolean isGit = "GIT".equals(kind);

        int updatedViews = isUpdate ? 0 : DatasourceRenameSupport.updateDerivedReferences(
                derivedCatalog, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedUpdates = isUpdate ? 0 : DatasourceRenameSupport.updateUpdateReferences(
                updateCatalog, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedResources = isUpdate ? 0 : (isView
                ? exposedResourceService.renameViewReferences(oldViewName, newViewName)
                : exposedResourceService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs));
        int updatedHooks = isUpdate ? 0 : (isView
                ? hookRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? hookRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : hookRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedLookups = isUpdate ? 0 : (isView
                ? lookupRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? lookupRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : lookupRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedEndpoints = isUpdate ? 0 : (isView
                ? endpointRegistry.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? endpointRegistry.renameGitRepoReferences(oldRepoName, newRepoName)
                        : endpointRegistry.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedGitManifests = isUpdate ? 0 : DatasourceRenameSupport.updateGitEndpointManifests(
                gitManager, manifestLoader, kind, oldCanonicalDs, newCanonicalDs, oldViewName, newViewName);
        int updatedTypeBindings = isUpdate ? 0 : (isView
                ? typeService.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? typeService.renameGitRepoReferences(oldRepoName, newRepoName)
                        : typeService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedForms = isUpdate
                ? formService.renameUpdateReferences(oldUpdateName, newUpdateName)
                : (isView
                        ? formService.renameViewReferences(oldViewName, newViewName)
                        : (isGit
                                ? formService.renameGitRepoReferences(oldRepoName, newRepoName)
                                : formService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));
        int updatedReports = isUpdate ? 0 : (isView
                ? reportService.renameViewReferences(oldViewName, newViewName)
                : (isGit
                        ? reportService.renameGitRepoReferences(oldRepoName, newRepoName)
                        : reportService.renameDatasourceReferences(oldCanonicalDs, newCanonicalDs)));

        DatasourceRenameRecord record = recordDatasourceRename(kind, oldRecordId, newRecordId);
        persist();

        int totalUpdated = updatedViews + updatedUpdates + updatedResources + updatedHooks + updatedLookups
                + updatedEndpoints + updatedGitManifests + updatedTypeBindings + updatedForms + updatedReports;
        Map<String, Object> refBreakdown = new LinkedHashMap<>();
        refBreakdown.put("views", updatedViews);
        refBreakdown.put("updates", updatedUpdates);
        refBreakdown.put("exposedResources", updatedResources);
        refBreakdown.put("hooks", updatedHooks);
        refBreakdown.put("lookups", updatedLookups);
        refBreakdown.put("endpoints", updatedEndpoints);
        refBreakdown.put("gitEndpointManifests", updatedGitManifests);
        refBreakdown.put("typeBindings", updatedTypeBindings);
        refBreakdown.put("forms", updatedForms);
        refBreakdown.put("reports", updatedReports);
        refBreakdown.put("total", totalUpdated);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "renamed");
        out.put("kind", kind);
        out.put("oldId", oldRecordId);
        out.put("newId", newRecordId);
        out.put("bareOldId", isView ? oldViewName : (isUpdate ? oldUpdateName : (isGit ? oldRepoName : normalizeComparableId(kind, oldRecordId))));
        out.put("bareNewId", isUpdate ? newUpdateName : cleanNew);
        out.put("datasourceId", isView ? DerivedDatasourceConfig.DATASOURCE_ID : (isUpdate ? UpdateConfig.DATASOURCE_ID : newCanonicalDs));
        out.put("renamedAt", record.renamedAt());
        out.put("updatedReferences", refBreakdown);
        out.put("record", record);
        return out;
    }

    private DatasourceRenameRecord recordDatasourceRename(String kind, String oldId, String newId) {
        String now = Instant.now().toString();
        String normNew = normalizeComparableId(kind, newId);
        String normOld = normalizeComparableId(kind, oldId);
        renames.removeIf(r -> r.kind().equalsIgnoreCase(kind)
                && normalizeComparableId(kind, r.oldId()).equalsIgnoreCase(normNew));
        for (int i = 0; i < renames.size(); i++) {
            DatasourceRenameRecord existing = renames.get(i);
            if (existing.kind().equalsIgnoreCase(kind)
                    && normalizeComparableId(kind, existing.newId()).equalsIgnoreCase(normOld)) {
                renames.set(i, new DatasourceRenameRecord(kind, existing.oldId(), newId, now));
            }
        }
        renames.removeIf(r -> r.kind().equalsIgnoreCase(kind)
                && normalizeComparableId(kind, r.oldId()).equalsIgnoreCase(normOld));
        DatasourceRenameRecord created = new DatasourceRenameRecord(kind, oldId, newId, now);
        renames.add(created);
        return created;
    }

    private boolean isCurrentlyPresent(String kind, String requestedId) {
        if (requestedId == null) {
            return false;
        }
        return switch (kind) {
            case "SQL" -> catalog.existsIgnoreCase(requestedId);
            case "REST" -> restCatalog.contains(requestedId);
            case "DS" -> externalDsCatalog.contains(requestedId);
            case "VIEW" -> derivedCatalog.contains(stripViewPrefix(requestedId));
            case "UPDATE" -> updateCatalog.contains(stripUpdatePrefix(requestedId));
            case "PROGRAMMATIC" -> programmaticCatalog.contains(requestedId);
            case "FILE" -> fileCatalog.contains(requestedId);
            case "GIT" -> gitManager.listRepositories().stream()
                    .anyMatch(r -> r.equalsIgnoreCase(GitRepositoryManager.normalizeRepoName(requestedId)));
            default -> false;
        };
    }

    private String resolveRenameKind(String kindHint, String oldId) {
        if (kindHint != null && !kindHint.isBlank()) {
            String upper = kindHint.trim().toUpperCase(Locale.ROOT);
            return switch (upper) {
                case "SQL", "JDBC" -> "SQL";
                case "REST" -> "REST";
                case "DS", "EXTERNAL_DS" -> "DS";
                case "VIEW", "DERIVED", "VIEWS" -> "VIEW";
                case "UPDATE", "UPDATES" -> "UPDATE";
                case "PROGRAMMATIC", "PROG" -> "PROGRAMMATIC";
                case "FILE", "CSV", "TXT", "TEXT", "EXCEL", "XLS", "XLSX" -> "FILE";
                case "GIT" -> "GIT";
                default -> throw new IllegalArgumentException("Unknown datasource kind: " + kindHint);
            };
        }
        String trimmed = oldId.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("rest:")) return "REST";
        if (lower.startsWith("ds:")) return "DS";
        if (lower.startsWith("git:")) return "GIT";
        if (lower.startsWith("prog:")) return "PROGRAMMATIC";
        if (lower.startsWith("file:")) return "FILE";
        if (lower.startsWith("views/") || lower.startsWith("views:")) return "VIEW";
        if (lower.startsWith("updates/") || lower.startsWith("updates:")) return "UPDATE";
        if (catalog.existsIgnoreCase(trimmed)) return "SQL";
        if (restCatalog.contains(trimmed)) return "REST";
        if (externalDsCatalog.contains(trimmed)) return "DS";
        if (programmaticCatalog.contains(trimmed)) return "PROGRAMMATIC";
        if (fileCatalog.contains(trimmed)) return "FILE";
        if (derivedCatalog.contains(trimmed)) return "VIEW";
        if (updateCatalog.contains(trimmed)) return "UPDATE";
        if (gitManager.listRepositories().stream().anyMatch(r -> r.equalsIgnoreCase(trimmed))) return "GIT";
        throw new IllegalArgumentException("Datasource not found: " + oldId);
    }

    private static String validateNewDatasourceName(String kind, String rawNewId) {
        String clean = switch (kind) {
            case "REST" -> RestDatasourceCatalog.normalizeId(rawNewId);
            case "DS" -> ExternalDsCatalog.normalizeId(rawNewId);
            case "PROGRAMMATIC" -> ProgrammaticDatasourceCatalog.normalizeId(rawNewId);
            case "FILE" -> FileDatasourceCatalog.normalizeId(rawNewId);
            case "GIT" -> GitRepositoryManager.normalizeRepoName(rawNewId);
            case "VIEW" -> stripViewPrefix(rawNewId);
            case "UPDATE" -> stripUpdatePrefix(rawNewId);
            default -> rawNewId.trim();
        };
        if (clean.isBlank() || !SAFE_ID.matcher(clean).matches()) {
            throw new IllegalArgumentException("Invalid datasource name: " + rawNewId);
        }
        if ("SQL".equals(kind) && ("views".equalsIgnoreCase(clean) || "updates".equalsIgnoreCase(clean) || "site:system".equalsIgnoreCase(clean) || "cell:system".equalsIgnoreCase(clean))) {
            throw new IllegalArgumentException("Reserved datasource id: " + clean);
        }
        return clean;
    }

    private static String stripViewPrefix(String id) {
        if (id == null) return "";
        String trimmed = id.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("views/")) return trimmed.substring("views/".length()).trim();
        if (lower.startsWith("views:")) return trimmed.substring("views:".length()).trim();
        return trimmed;
    }

    private static String stripUpdatePrefix(String id) {
        if (id == null) return "";
        String trimmed = id.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("updates/")) return trimmed.substring("updates/".length()).trim();
        if (lower.startsWith("updates:")) return trimmed.substring("updates:".length()).trim();
        return trimmed;
    }

    private static String normalizeComparableId(String kind, String id) {
        if (id == null) return "";
        return switch (kind) {
            case "REST" -> RestDatasourceCatalog.normalizeId(id);
            case "DS" -> ExternalDsCatalog.normalizeId(id);
            case "PROGRAMMATIC" -> ProgrammaticDatasourceCatalog.normalizeId(id);
            case "FILE" -> FileDatasourceCatalog.normalizeId(id);
            case "GIT" -> GitRepositoryManager.normalizeRepoName(id);
            case "VIEW" -> stripViewPrefix(id);
            case "UPDATE" -> stripUpdatePrefix(id);
            default -> id.trim();
        };
    }

    private static void copyDirectoryMerging(Path source, Path target, boolean overwrite) throws IOException {
        Path srcAbs = source.toAbsolutePath().normalize();
        Path dstAbs = target.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(srcAbs)) {
            for (Path srcPath : walk.toList()) {
                Path fileName = srcPath.getFileName();
                if (fileName != null && ".DS_Store".equals(fileName.toString())) {
                    continue;
                }
                Path destPath = dstAbs.resolve(srcAbs.relativize(srcPath));
                if (Files.isDirectory(srcPath)) {
                    Files.createDirectories(destPath);
                } else if (overwrite || !Files.exists(destPath)) {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent());
                    }
                    Files.copy(srcPath, destPath, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeQuietly("peer client", peerClient);
        closeQuietly("type service", typeService);
        closeQuietly("REST data service", restDataService);
        closeQuietly("external ds data service", externalDsDataService);
        closeQuietly("code debug service", codeDebugService);
        closeQuietly("code workspace manager", codeWorkspaceManager);
        if (logicExecutor instanceof AutoCloseable closeable) {
            closeQuietly("logic executor", closeable);
        }
        closeQuietly("derived datasources", derivedDataService);
        closeQuietly("Git repositories", gitManager);
        closeQuietly("interactive SQL sessions", sqlSessionManager);
        closeQuietly("SQL datasources", catalog);
    }

    private void closeQuietly(String label, AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Throwable e) {
            log.warn("Error closing {} for datasheet '{}'", label, this.id, e);
        }
    }
}
