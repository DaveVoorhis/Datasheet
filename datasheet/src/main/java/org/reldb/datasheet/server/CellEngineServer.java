package org.reldb.datasheet.server;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.CellRouter;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.debug.CodeDebugService;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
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
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormCodeBehindService;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormViewWriteService;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.lookup.LookupService;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DatabaseMigratorService;
import org.reldb.datasheet.peer.CellRegistry;
import org.reldb.datasheet.peer.PeerCellClient;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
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
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.util.UrlPathSupport;
import org.reldb.datasheet.sdk.SdkVersion;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lifecycle manager for a Datasheet Cell Engine instance.
 */
@Slf4j
public class CellEngineServer implements AutoCloseable {

    static {
        VertxRuntimeDefaults.configure();
    }

    @Getter
    private final CellConfig config;
    private final Vertx vertx;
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
    private final SchemaIntrospector introspector;
    @Getter
    private final JdbcDataService dataService;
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
    private final ProgrammaticDataService programmaticDataService;
    @Getter
    private final FileDataService fileDataService;
    @Getter
    private final FormService formService;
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
    private final FormCodeBehindService formCodeBehindService;
    @Getter
    private final FormViewWriteService formViewWriteService;
    @Getter
    private final SubformQueryService subformQueryService;
    @Getter
    private final ExposedResourceService exposedResourceService;
    @Getter
    private final DataProviderRegistry providerRegistry;
    @Getter
    private final GitRepositoryManager gitManager;
    @Getter
    private final GitArtifactService gitArtifactService;
    @Getter
    private final WorkerPoolRegistry workerPool;
    @Getter
    private final LocalWorkerManager localWorkerManager;
    @Getter
    private final CodeWorkspaceManager codeWorkspaceManager;
    @Getter
    private final CodeDebugService codeDebugService;
    @Getter
    private final LogicExecutor logicExecutor;
    @Getter
    private final CellRegistry cellRegistry;
    private final PeerCellClient peerClient;
    private final GuardedMutationService mutationService;
    @Getter
    private final LookupService lookupService;
    @Getter
    private final EndpointRegistry endpointRegistry;
    private final EndpointDispatcher endpointDispatcher;
    private final GitEndpointManifestLoader manifestLoader;
    @Getter
    private final TxBranchManager txBranchManager;
    @Getter
    private final TransactionCoordinator txCoordinator;
    @Getter
    private final DatasheetManager datasheetManager;
    @Getter
    private final DatasheetBackupService datasheetBackupService;
    @Getter
    private final DatasheetTypeService typeService;
    @Getter
    private final McpServerService mcpService;
    @Getter
    private final GridEventBus eventBus;
    @Getter
    private final RowEditingRegistry rowEditingRegistry;
    @Getter
    private final IamService iamService;
    @Getter
    private final FrontendSessionTracker frontendSessionTracker;
    @lombok.Setter
    private volatile Path startupDeployAppPath;

    private final EarlyStartupHttpHost earlyHost;
    private final StartupProgress startupProgress;
    private HttpServer httpServer;
    private CellRouter cellRouter;
    @Getter
    private int actualPort;
    @Getter
    private String selfUrl;

    public CellEngineServer(CellConfig config) {
        this(config, null, null);
    }

    public CellEngineServer(CellConfig config, EarlyStartupHttpHost earlyHost, StartupProgress startupProgress) {
        this.config = config;
        this.earlyHost = earlyHost;
        this.startupProgress = startupProgress;
        String runtimeMode = (config.workerBaseUrl() == null || config.workerBaseUrl().isBlank())
                ? "jvm-inprocess"
                : "jvm-container";

        if (earlyHost != null) {
            this.vertx = earlyHost.getVertx();
            this.httpServer = earlyHost.getHttpServer();
            this.actualPort = earlyHost.getActualPort();
            this.selfUrl = earlyHost.getSelfUrl();
            earlyHost.markOwnershipTransferred();
        } else {
            this.vertx = Vertx.vertx();
        }
        try {
            this.frontendSessionTracker = new FrontendSessionTracker(vertx);
            this.eventBus = new GridEventBus(config.cellId());
            this.rowEditingRegistry = new RowEditingRegistry(vertx, eventBus);
            this.iamService = new IamService(config);
            this.catalog = new DatasourceCatalog();
            this.restCatalog = new RestDatasourceCatalog();
            this.externalDsCatalog = new ExternalDsCatalog();
            this.derivedCatalog = new DerivedDatasourceCatalog();
            this.programmaticCatalog = new ProgrammaticDatasourceCatalog();
            this.fileCatalog = new FileDatasourceCatalog();
            this.formCatalog = new FormCatalog();
            this.formService = new FormService(formCatalog);
            this.applicationCatalog = new ApplicationCatalog();
            this.applicationService = new ApplicationService(config.cellId(), applicationCatalog, formCatalog);
            this.reportCatalog = new ReportCatalog();
            this.reportService = new ReportService(config.cellId(), reportCatalog);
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
                    catalog,
                    introspector,
                    config.dataDir().toAbsolutePath().normalize().resolve("datasheets").resolve("default").resolve("migrations"));
            this.dataService.setMigrationService(migrationService);
            this.txBranchManager = new TxBranchManager(catalog);
            this.restDataService = new RestDataService(restCatalog, hookRegistry);
            this.gitManager = new GitRepositoryManager();
            this.gitArtifactService = new GitArtifactService(config.dataDir(), gitManager);
            this.workerPool = new WorkerPoolRegistry(
                    config.workerBaseUrl(), config.pythonWorkerBaseUrl(), config.jsWorkerBaseUrl());
            this.cellRegistry = new CellRegistry();
            this.externalDsDataService = new ExternalDsDataService(externalDsCatalog, cellRegistry, hookRegistry);

            this.providerRegistry = new DataProviderRegistry();
            this.derivedDataService = new DerivedDataService(
                    derivedCatalog, providerRegistry, hookRegistry,
                    config.dataDir().toAbsolutePath().normalize().resolve("datasheets").resolve("default").resolve("derived"));
            this.derivedDataService.setIamService(iamService);

            providerRegistry.register(new DerivedGridDataProvider(derivedCatalog, derivedDataService));
            providerRegistry.register(new JdbcGridDataProvider(catalog, introspector, dataService));
            providerRegistry.register(new GitGridDataProvider(gitManager));
            providerRegistry.register(new RestGridDataProvider(restCatalog, restDataService));
            providerRegistry.register(new DsGridDataProvider(externalDsCatalog, externalDsDataService));

            this.exposedResourceService = new ExposedResourceService(providerRegistry);
            this.exposedResourceService.setIamService(iamService);

            boolean strictContainer = "jvm-container".equals(runtimeMode);
            this.localWorkerManager = new LocalWorkerManager(
                    config.dataDir(), config.cellId(), workerPool, config.workerSecret(), strictContainer);
            this.codeWorkspaceManager = new CodeWorkspaceManager(runtimeMode, strictContainer);
            this.codeWorkspaceManager.setEventBus(eventBus);
            this.codeWorkspaceManager.setHookRegistry(hookRegistry);
            this.codeWorkspaceManager.setFormService(formService);
            this.codeWorkspaceManager.setReportService(reportService);
            this.formService.setCodeWorkspaceManager(codeWorkspaceManager);
            this.reportService.setCodeWorkspaceManager(codeWorkspaceManager);

            CompositeLogicExecutor compositeExecutor = new CompositeLogicExecutor(runtimeMode, workerPool, gitArtifactService);
            compositeExecutor.setWorkerSecret(this.localWorkerManager.getWorkerSecret());
            compositeExecutor.setCodeWorkspaceManager(this.codeWorkspaceManager);
            compositeExecutor.setLocalWorkerManager(this.localWorkerManager);
            this.logicExecutor = compositeExecutor;
            this.typeService = new DatasheetTypeService(config.cellId(), logicExecutor, cellRegistry);
            this.dataService.setTypeService(typeService);
            this.migrationService.setTypeService(typeService);
            this.exposedResourceService.setTypeService(typeService);
            this.programmaticDataService = new ProgrammaticDataService(programmaticCatalog, logicExecutor, hookRegistry);
            providerRegistry.register(new ProgrammaticGridDataProvider(programmaticCatalog, programmaticDataService));
            this.fileDataService = new FileDataService(fileCatalog, hookRegistry);
            providerRegistry.register(new FileGridDataProvider(fileCatalog, fileDataService));
            providerRegistry.register(new FormGridDataProvider(formService));
            providerRegistry.register(new ApplicationGridDataProvider(applicationService));
            this.reportService.setProviderRegistry(providerRegistry);
            providerRegistry.register(new ReportGridDataProvider(reportService));
            this.reportExecutionEngine = new ReportExecutionEngine(providerRegistry, derivedDataService);
            this.reportExecutionEngine.setIamService(iamService);
            this.reportExportService = new ReportExportService(reportExecutionEngine);
            this.erdService = new ErdService(catalog, introspector);
            this.erdService.setTypeService(typeService);
            this.erdService.setIamService(iamService);
            this.erdExportService = new ErdExportService(erdService);
            this.databaseMigratorService = new DatabaseMigratorService(catalog, introspector);
            this.databaseMigratorService.setTypeService(typeService);
            this.databaseMigratorService.setLookupRegistry(lookupRegistry);
            this.databaseMigratorService.setDerivedCatalog(derivedCatalog);
            this.databaseMigratorService.setFormService(formService);
            this.databaseMigratorService.setReportService(reportService);
            this.databaseMigratorService.setHookRegistry(hookRegistry);
            this.databaseMigratorService.setExposedResourceService(exposedResourceService);
            this.databaseMigratorService.setEventBus(eventBus);
            this.databaseMigratorService.setIamService(iamService);
            this.peerClient = new PeerCellClient(cellRegistry, config.cellId(), restDataService);
            this.mutationService = new GuardedMutationService(
                    config.cellId(), providerRegistry, dataService, hookRegistry, logicExecutor, peerClient, externalDsDataService);
            this.codeDebugService = new CodeDebugService(
                    this.codeWorkspaceManager,
                    this.localWorkerManager,
                    compositeExecutor,
                    this.hookRegistry,
                    this.mutationService,
                    strictContainer,
                    config.standaloneAppId());
            compositeExecutor.setLastLivePayloadListener(this.codeDebugService::recordLastLivePayload);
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
            this.peerClient.setLocalEndpointDispatcher(this.endpointDispatcher);
            this.manifestLoader = new GitEndpointManifestLoader(gitManager, endpointRegistry, runtimeMode);
            this.databaseMigratorService.setManifestLoader(manifestLoader);
            this.manifestLoader.setCodeWorkspaceManager(codeWorkspaceManager);
            Path txWalDir = config.dataDir().toAbsolutePath().normalize().resolve("tx-wal");
            this.txCoordinator = new TransactionCoordinator(config.cellId(), txWalDir);
            this.txCoordinator.setPeerClient(peerClient);
            this.txCoordinator.setBranchManager(txBranchManager);
            this.txCoordinator.setEventBus(eventBus);

            this.dataService.setTxBranchManager(txBranchManager);
            this.dataService.setTransactionCoordinator(txCoordinator);
            this.externalDsDataService.setTransactionCoordinator(txCoordinator);
            this.peerClient.setTransactionCoordinator(txCoordinator);

            this.datasheetManager = new DatasheetManager(
                    config, catalog, restCatalog, externalDsCatalog, derivedCatalog, derivedDataService,
                    dataService, gitManager, hookRegistry, endpointRegistry, manifestLoader,
                    exposedResourceService, cellRegistry);
            this.datasheetManager.setLookupRegistry(lookupRegistry);
            this.datasheetManager.setMigrationService(migrationService);
            this.datasheetManager.setProgrammaticCatalog(programmaticCatalog);
            this.datasheetManager.setProgrammaticDataService(programmaticDataService);
            this.datasheetManager.setFileCatalog(fileCatalog);
            this.datasheetManager.setFileDataService(fileDataService);
            this.datasheetManager.setFormCatalog(formCatalog);
            this.datasheetManager.setFormService(formService);
            this.datasheetManager.setApplicationCatalog(applicationCatalog);
            this.datasheetManager.setApplicationService(applicationService);
            this.datasheetManager.setReportCatalog(reportCatalog);
            this.datasheetManager.setReportService(reportService);
            this.datasheetManager.setUpdateCatalog(updateCatalog);
            this.datasheetManager.setUpdateService(updateService);
            this.datasheetManager.setTypeService(typeService);
            this.datasheetManager.setCodeWorkspaceManager(codeWorkspaceManager);
            this.datasheetManager.setSqlSessionManager(sqlSessionManager);
            this.datasheetBackupService = new DatasheetBackupService(config, datasheetManager, catalog, introspector);
            this.datasheetBackupService.setTypeService(typeService);
            this.datasheetBackupService.setCodeWorkspaceManager(codeWorkspaceManager);
            this.datasheetBackupService.setCellRegistry(cellRegistry);
            this.datasheetBackupService.setEventBus(eventBus);
            this.databaseMigratorService.setDatasheetManager(datasheetManager);
            this.mutationService.setActiveDatasheetIdSupplier(datasheetManager::getActiveId);
            this.iamService.setActiveDatasheetIdSupplier(datasheetManager::getActiveId);
            this.formService.setOnFormRenamed((oldId, newId) -> {
                applicationService.renameFormReferences(oldId, newId);
                iamService.renameResourcePermissions(datasheetManager.getActiveId(), org.reldb.datasheet.iam.IamResourceType.FORM, oldId, newId);
            });
            this.reportService.setOnReportRenamed((oldId, newId) -> {
                applicationService.renameReportReferences(oldId, newId);
                iamService.renameResourcePermissions(datasheetManager.getActiveId(), org.reldb.datasheet.iam.IamResourceType.REPORT, oldId, newId);
            });
            this.codeWorkspaceManager.setOnWorkspaceChanged(datasheetManager::persistActive);
            this.applicationPackageService = new ApplicationPackageService(
                    config, datasheetManager, applicationCatalog, applicationService, formService);
            this.applicationPackageService.setReportService(reportService);
            this.applicationPackageService.setCodeWorkspaceManager(codeWorkspaceManager);
            SystemGridDataProvider sysProvider = new SystemGridDataProvider(
                    config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                    restDataService, exposedResourceService, gitManager, hookRegistry,
                    logicExecutor, endpointRegistry, cellRegistry, txCoordinator, datasheetManager);
            sysProvider.setProgrammaticCatalog(programmaticCatalog);
            sysProvider.setProgrammaticDataService(programmaticDataService);
            sysProvider.setFileCatalog(fileCatalog);
            sysProvider.setFileDataService(fileDataService);
            sysProvider.setFormCatalog(formCatalog);
            sysProvider.setApplicationCatalog(applicationCatalog);
            sysProvider.setReportCatalog(reportCatalog);
            sysProvider.setTypeService(typeService);
            this.providerRegistry.register(sysProvider);
            this.mcpService = new McpServerService(
                    config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                    dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                    providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                    endpointRegistry, endpointDispatcher, manifestLoader, cellRegistry, datasheetManager);
            this.mcpService.setIamService(iamService);
            this.mcpService.setArtifactService(gitArtifactService);
            this.mcpService.setWorkerPool(workerPool);
            this.mcpService.setTxCoordinator(txCoordinator);
            this.mcpService.setMigrationService(migrationService);
            this.mcpService.setDatabaseMigratorService(databaseMigratorService);
            this.mcpService.setLookupRegistry(lookupRegistry);
            this.mcpService.setLookupService(lookupService);
            this.mcpService.setProgrammaticServices(programmaticCatalog, programmaticDataService);
            this.mcpService.setFileServices(fileCatalog, fileDataService);
            this.mcpService.setTypeService(typeService);
            this.mcpService.setFormService(formService);
            this.mcpService.setApplicationService(applicationService);
            this.mcpService.setApplicationPackageService(applicationPackageService);
            this.mcpService.setDatasheetBackupService(datasheetBackupService);
            this.mcpService.setReportServices(reportService, reportExportService);
            this.mcpService.setReportCodeBehindService(reportCodeBehindService);
            this.mcpService.setUpdateServices(updateCatalog, updateService);
            this.mcpService.setFormCodeBehindService(formCodeBehindService);
            this.mcpService.setFormViewWriteService(formViewWriteService);
            this.mcpService.setSubformQueryService(subformQueryService);
            this.mcpService.setCodeWorkspaceManager(codeWorkspaceManager);
        } catch (Throwable t) {
            try {
                if (this.httpServer != null) {
                    this.httpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
                }
            } catch (Throwable suppressed) {
                t.addSuppressed(suppressed);
            }
            try {
                this.vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            } catch (Throwable suppressed) {
                t.addSuppressed(suppressed);
            }
            throw t;
        }
    }

    public void setOnAllFrontendsClosed(Runnable onAllFrontendsClosed) {
        frontendSessionTracker.setOnAllFrontendsClosed(onAllFrontendsClosed);
    }

    public void start() throws Exception {
        String runtimeMode = (config.workerBaseUrl() == null || config.workerBaseUrl().isBlank())
                ? "jvm-inprocess"
                : "jvm-container";
        if (startupProgress != null) {
            startupProgress.update(StartupProgress.Phase.LOADING_WORKSPACE, "Loading datasheet workspace…");
        }
        datasheetManager.initializeOnStartup(
                runtimeMode,
                startupProgress != null
                        ? msg -> startupProgress.update(StartupProgress.Phase.LOADING_WORKSPACE, msg)
                        : null);
        txCoordinator.loadWal();
        if (startupDeployAppPath != null) {
            if (startupProgress != null) {
                startupProgress.update(StartupProgress.Phase.DEPLOYING_APP, "Deploying application bundle…");
            }
            applicationPackageService.deployBundleFile(
                    startupDeployAppPath,
                    new ApplicationPackageService.DeployOptions(
                            ApplicationPackageService.MODE_MERGE_ACTIVE, null, null, true, true));
        }
        if (config.standaloneAppId() != null && applicationCatalog.find(config.standaloneAppId()).isEmpty()) {
            throw new IllegalStateException(
                    "Standalone application '" + config.standaloneAppId()
                            + "' was not found in active datasheet '" + datasheetManager.getActiveId() + "'");
        }
        if (startupProgress != null) {
            startupProgress.update(StartupProgress.Phase.STARTING_HTTP, "Starting API and web interface…");
        }

        this.cellRouter = new CellRouter(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader,
                cellRegistry, peerClient, txCoordinator, datasheetManager, mcpService,
                eventBus, iamService, gitArtifactService, workerPool);
        cellRouter.setMigrationService(migrationService);
        cellRouter.setLookupRegistry(lookupRegistry);
        cellRouter.setLookupService(lookupService);
        cellRouter.setProgrammaticCatalog(programmaticCatalog);
        cellRouter.setProgrammaticDataService(programmaticDataService);
        cellRouter.setFileCatalog(fileCatalog);
        cellRouter.setFileDataService(fileDataService);
        cellRouter.setFormCatalog(formCatalog);
        cellRouter.setFormService(formService);
        cellRouter.setApplicationCatalog(applicationCatalog);
        cellRouter.setApplicationService(applicationService);
        cellRouter.setApplicationPackageService(applicationPackageService);
        cellRouter.setDatasheetBackupService(datasheetBackupService);
        cellRouter.setReportCatalog(reportCatalog);
        cellRouter.setReportService(reportService);
        cellRouter.setReportExportService(reportExportService);
        cellRouter.setReportCodeBehindService(reportCodeBehindService);
        cellRouter.setErdService(erdService);
        cellRouter.setErdExportService(erdExportService);
        cellRouter.setDatabaseMigratorService(databaseMigratorService);
        cellRouter.setFormCodeBehindService(formCodeBehindService);
        cellRouter.setFormViewWriteService(formViewWriteService);
        cellRouter.setSubformQueryService(subformQueryService);
        cellRouter.setTypeService(typeService);
        cellRouter.setSqlSessionManager(sqlSessionManager);
        cellRouter.setFrontendTracker(frontendSessionTracker);
        cellRouter.setRowEditingRegistry(rowEditingRegistry);
        cellRouter.setCodeWorkspaceManager(codeWorkspaceManager);
        cellRouter.setCodeDebugService(codeDebugService);
        cellRouter.setUpdateCatalog(updateCatalog);
        cellRouter.setUpdateService(updateService);

        io.vertx.ext.web.Router fullRouter = cellRouter.build(vertx);
        if (earlyHost != null) {
            cellRegistry.register(config.cellId(), selfUrl);
            restCatalog.setSelfBaseUrl(selfUrl);
            restDataService.setSelfBaseUrl(selfUrl);
            this.localWorkerManager.setCellApiBaseUrl(selfUrl);
            if (logicExecutor instanceof CompositeLogicExecutor composite) {
                composite.setCellApiBaseUrl(selfUrl);
            }
            // Start session tracking only after handoff so startup-page reloads cannot trigger shutdown.
            frontendSessionTracker.start();
            rowEditingRegistry.start();
            earlyHost.handoffTo(fullRouter);
        } else {
            frontendSessionTracker.start();
            rowEditingRegistry.start();
            CompletableFuture<HttpServer> started = new CompletableFuture<>();
            vertx.createHttpServer()
                    .requestHandler(fullRouter)
                    .listen(config.port(), config.host())
                    .onSuccess(started::complete)
                    .onFailure(started::completeExceptionally);

            this.httpServer = started.get(15, TimeUnit.SECONDS);
            this.actualPort = httpServer.actualPort();

            String displayHost = "0.0.0.0".equals(config.host()) ? "localhost" : config.host();
            this.selfUrl = UrlPathSupport.formatHttpUrl(displayHost, actualPort);
            cellRegistry.register(config.cellId(), selfUrl);
            restCatalog.setSelfBaseUrl(selfUrl);
            restDataService.setSelfBaseUrl(selfUrl);
            this.localWorkerManager.setCellApiBaseUrl(selfUrl);
            if (logicExecutor instanceof CompositeLogicExecutor composite) {
                composite.setCellApiBaseUrl(selfUrl);
            }
        }
        txCoordinator.recoverInDoubt();
        Thread.ofPlatform()
                .daemon(true)
                .name("cell-shutdown-preload")
                .start(CellEngineServer::preloadShutdownClasses);

        if (config.standaloneAppId() != null) {
            log.info("Datasheet Cell Engine v{} (sdk={}) '{}' listening on {} in STANDALONE APP mode (app='{}', runtime={}, datasheet='{}', auth={})",
                    EngineVersion.versionString(), SdkVersion.versionString(),
                    config.cellId(), selfUrl, config.standaloneAppId(), runtimeMode, datasheetManager.getActiveId(), iamService.isAuthEnabled());
        } else {
            log.info("Datasheet Cell Engine v{} (sdk={}) '{}' listening on {} (runtime={}, datasheet='{}', auth={})",
                    EngineVersion.versionString(), SdkVersion.versionString(),
                    config.cellId(), selfUrl, runtimeMode, datasheetManager.getActiveId(), iamService.isAuthEnabled());
        }
    }

    private static final AtomicBoolean SHUTDOWN_CLASSES_PRELOADED = new AtomicBoolean(false);

    /**
     * Eagerly loads classes that Vert.x and Netty otherwise only resolve during shutdown hooks
     * (e.g. {@code FileSystemImpl$11} in {@code FileCache.deleteCacheDir()} or {@code ChannelMatchers}
     * in {@code HttpServerImpl.close()}), preventing {@link NoClassDefFoundError} on Ctrl-C if the
     * JAR on disk is modified while the server is running.
     */
    private static void preloadShutdownClasses() {
        if (!SHUTDOWN_CLASSES_PRELOADED.compareAndSet(false, true)) {
            return;
        }
        try {
            java.nio.file.Path probeDir = java.nio.file.Files.createTempDirectory("datasheet-shutdown-probe-");
            java.nio.file.Files.createFile(probeDir.resolve("probe"));
            io.vertx.core.file.impl.FileSystemImpl.delete(probeDir, true);
        } catch (Throwable ignored) {
        }
        for (String className : new String[] {
                "io.netty.channel.group.ChannelMatchers",
                "io.netty.channel.group.DefaultChannelGroupFuture",
                "io.vertx.core.http.impl.HttpServerImpl",
                "io.vertx.core.net.impl.NetServerImpl",
                "io.vertx.core.impl.CloseFuture",
                "ch.qos.logback.classic.spi.ThrowableProxy",
                "ch.qos.logback.classic.spi.ThrowableProxyUtil",
                "ch.qos.logback.classic.spi.StackTraceElementProxy"
        }) {
            try {
                Class.forName(className, true, CellEngineServer.class.getClassLoader());
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void close() {
        try {
            rowEditingRegistry.close();
        } catch (Throwable e) {
            log.warn("Error closing row editing registry", e);
        }
        try {
            frontendSessionTracker.close();
        } catch (Throwable e) {
            log.warn("Error closing frontend session tracker", e);
        }
        try {
            datasheetManager.persistActive();
        } catch (Throwable e) {
            log.warn("Error persisting active datasheet on shutdown", e);
        }
        try {
            if (httpServer != null) {
                httpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } catch (Throwable e) {
            log.warn("Error closing HTTP server", e);
        }
        closeQuietly("cell router", cellRouter);
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Throwable e) {
            log.warn("Error closing Vert.x instance", e);
        }
        closeQuietly("transaction coordinator", txCoordinator);
        closeQuietly("peer client", peerClient);
        closeQuietly("type service", typeService);
        if (restDataService instanceof AutoCloseable c) {
            closeQuietly("REST data service", c);
        }
        if (externalDsDataService instanceof AutoCloseable c) {
            closeQuietly("external ds data service", c);
        }
        closeQuietly("code debug service", codeDebugService);
        closeQuietly("code workspace manager", codeWorkspaceManager);
        closeQuietly("local worker manager", localWorkerManager);
        if (logicExecutor instanceof AutoCloseable closeable) {
            closeQuietly("logic executor", closeable);
        }
        closeQuietly("transaction branches", txBranchManager);
        closeQuietly("derived datasources", derivedDataService);
        closeQuietly("Git repositories", gitManager);
        closeQuietly("interactive SQL sessions", sqlSessionManager);
        closeQuietly("SQL datasources", catalog);
        closeQuietly("IAM service", iamService);
    }

    private static void closeQuietly(String label, AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Throwable e) {
            log.warn("Error closing {} on shutdown", label, e);
        }
    }
}
