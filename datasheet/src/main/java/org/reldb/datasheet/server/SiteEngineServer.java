package org.reldb.datasheet.server;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.SiteRouter;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.peer.PeerSiteClient;
import org.reldb.datasheet.peer.SiteRegistry;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.sdk.SdkVersion;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.tx.TxBranchManager;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.util.UrlPathSupport;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lifecycle manager for a Datasheet Site Engine instance hosting multiple
 * simultaneously active {@link DatasheetRuntime} workspaces.
 */
@Slf4j
public class SiteEngineServer implements AutoCloseable {

    static {
        VertxRuntimeDefaults.configure();
    }

    @Getter
    private final SiteConfig config;
    private final Vertx vertx;
    @Getter
    private final WorkerPoolRegistry workerPool;
    @Getter
    private final LocalWorkerManager localWorkerManager;
    @Getter
    private final PeerSiteClient peerClient;
    @Getter
    private final TxBranchManager txBranchManager;
    @Getter
    private final TransactionCoordinator txCoordinator;
    @Getter
    private final DatasheetManager datasheetManager;
    @Getter
    private final DatasheetBackupService datasheetBackupService;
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
    private SiteRouter siteRouter;
    @Getter
    private int actualPort;
    @Getter
    private String selfUrl;

    public SiteEngineServer(SiteConfig config) {
        this(config, null, null);
    }

    public SiteEngineServer(SiteConfig config, EarlyStartupHttpHost earlyHost, StartupProgress startupProgress) {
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
            this.eventBus = new GridEventBus(config.siteId());
            this.rowEditingRegistry = new RowEditingRegistry(vertx, eventBus);
            this.iamService = new IamService(config);
            this.workerPool = new WorkerPoolRegistry(
                    config.workerBaseUrl(), config.pythonWorkerBaseUrl(), config.jsWorkerBaseUrl());
            boolean strictContainer = "jvm-container".equals(runtimeMode);
            this.localWorkerManager = new LocalWorkerManager(
                    config.dataDir(), config.siteId(), workerPool, config.workerSecret(), strictContainer);

            DatasheetManager[] managerRef = new DatasheetManager[1];
            this.txBranchManager = new TxBranchManager(
                    dsId -> managerRef[0].getOrLoadRuntime(dsId).getCatalog(),
                    () -> managerRef[0].getLoadedDatasheetIds());
            Path txWalDir = config.dataDir().toAbsolutePath().normalize().resolve("tx-wal");
            this.txCoordinator = new TransactionCoordinator(config.siteId(), txWalDir);
            this.peerClient = new PeerSiteClient(
                    peerId -> managerRef[0].resolvePeerBaseUrl(peerId, DatasheetContext.currentId()),
                    config.siteId(),
                    dsId -> managerRef[0].getOrLoadRuntime(dsId));
            this.peerClient.setTransactionCoordinator(txCoordinator);
            this.txCoordinator.setPeerClient(peerClient);
            this.txCoordinator.setBranchManager(txBranchManager);
            this.txCoordinator.setEventBus(eventBus);

            this.datasheetManager = new DatasheetManager(
                    config,
                    runtimeMode,
                    eventBus,
                    rowEditingRegistry,
                    iamService,
                    workerPool,
                    localWorkerManager,
                    txBranchManager,
                    txCoordinator);
            managerRef[0] = this.datasheetManager;

            this.iamService.setActiveDatasheetIdSupplier(datasheetManager::getDefaultDatasheetId);
            this.datasheetBackupService = new DatasheetBackupService(config, datasheetManager, eventBus);
            this.mcpService = new McpServerService(
                    config, datasheetManager, datasheetBackupService, iamService, workerPool, txCoordinator);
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

    public DatasheetRuntime getRuntime(String id) {
        return datasheetManager.getOrLoadRuntime(id);
    }

    public DatasheetRuntime getDefaultRuntime() {
        return datasheetManager.getOrLoadRuntime(datasheetManager.getDefaultDatasheetId());
    }

    // Delegating getters to the default datasheet runtime for Java-level callers and tests
    public DatasourceCatalog getCatalog() { return getDefaultRuntime().getCatalog(); }
    public RestDatasourceCatalog getRestCatalog() { return getDefaultRuntime().getRestCatalog(); }
    public ExternalDsCatalog getExternalDsCatalog() { return getDefaultRuntime().getExternalDsCatalog(); }
    public DerivedDatasourceCatalog getDerivedCatalog() { return getDefaultRuntime().getDerivedCatalog(); }
    public FormCatalog getFormCatalog() { return getDefaultRuntime().getFormCatalog(); }
    public ReportCatalog getReportCatalog() { return getDefaultRuntime().getReportCatalog(); }
    public HookRegistry getHookRegistry() { return getDefaultRuntime().getHookRegistry(); }
    public LookupRegistry getLookupRegistry() { return getDefaultRuntime().getLookupRegistry(); }
    public JdbcDataService getDataService() { return getDefaultRuntime().getDataService(); }
    public SqlSessionManager getSqlSessionManager() { return getDefaultRuntime().getSqlSessionManager(); }
    public RestDataService getRestDataService() { return getDefaultRuntime().getRestDataService(); }
    public ExternalDsDataService getExternalDsDataService() { return getDefaultRuntime().getExternalDsDataService(); }
    public FormService getFormService() { return getDefaultRuntime().getFormService(); }
    public ApplicationService getApplicationService() { return getDefaultRuntime().getApplicationService(); }
    public ApplicationPackageService getApplicationPackageService() { return getDefaultRuntime().getApplicationPackageService(); }
    public ReportService getReportService() { return getDefaultRuntime().getReportService(); }
    public ExposedResourceService getExposedResourceService() { return getDefaultRuntime().getExposedResourceService(); }
    public DataProviderRegistry getProviderRegistry() { return getDefaultRuntime().getProviderRegistry(); }
    public GitRepositoryManager getGitManager() { return getDefaultRuntime().getGitManager(); }
    public CodeWorkspaceManager getCodeWorkspaceManager() { return getDefaultRuntime().getCodeWorkspaceManager(); }
    public SiteRegistry getSiteRegistry() { return getDefaultRuntime().getSiteRegistry(); }
    public EndpointRegistry getEndpointRegistry() { return getDefaultRuntime().getEndpointRegistry(); }
    public DatasheetTypeService getTypeService() { return getDefaultRuntime().getTypeService(); }

    public void setOnAllFrontendsClosed(Runnable onAllFrontendsClosed) {
        frontendSessionTracker.setOnAllFrontendsClosed(onAllFrontendsClosed);
    }

    public void start() throws Exception {
        String runtimeMode = (config.workerBaseUrl() == null || config.workerBaseUrl().isBlank())
                ? "jvm-inprocess"
                : "jvm-container";
        if (startupProgress != null) {
            startupProgress.update(StartupProgress.Phase.LOADING_WORKSPACE, "Discovering datasheets…");
        }
        datasheetManager.initializeOnStartup(
                runtimeMode,
                startupProgress != null
                        ? msg -> startupProgress.update(StartupProgress.Phase.LOADING_WORKSPACE, msg)
                        : null);
        txCoordinator.loadWal();

        String targetDsId = (config.standaloneDatasheetId() != null && !config.standaloneDatasheetId().isBlank())
                ? config.standaloneDatasheetId().trim()
                : datasheetManager.getDefaultDatasheetId();
        if (startupDeployAppPath != null) {
            if (startupProgress != null) {
                startupProgress.update(StartupProgress.Phase.DEPLOYING_APP, "Deploying application bundle…");
            }
            DatasheetRuntime deployRt = datasheetManager.getOrLoadRuntime(targetDsId);
            DatasheetContext.runWithRuntime(deployRt, () ->
                    deployRt.getApplicationPackageService().deployBundleFile(
                            startupDeployAppPath,
                            new ApplicationPackageService.DeployOptions(
                                    ApplicationPackageService.MODE_MERGE_ACTIVE, null, targetDsId, true, true)));
        }
        if (config.standaloneAppId() != null) {
            DatasheetRuntime appRt = datasheetManager.getOrLoadRuntime(targetDsId);
            if (appRt.getApplicationCatalog().find(config.standaloneAppId()).isEmpty()) {
                throw new IllegalStateException(
                        "Standalone application '" + config.standaloneAppId()
                                + "' was not found in datasheet '" + targetDsId + "'");
            }
        }
        if (startupProgress != null) {
            startupProgress.update(StartupProgress.Phase.STARTING_HTTP, "Starting API and web interface…");
        }

        this.siteRouter = new SiteRouter(
                config,
                datasheetManager,
                datasheetBackupService,
                mcpService,
                eventBus,
                rowEditingRegistry,
                iamService,
                workerPool,
                txCoordinator,
                frontendSessionTracker);

        io.vertx.ext.web.Router fullRouter = siteRouter.build(vertx);
        if (earlyHost != null) {
            this.localWorkerManager.setSiteApiBaseUrl(selfUrl);
            datasheetManager.updateSelfUrl(selfUrl);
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
            this.localWorkerManager.setSiteApiBaseUrl(selfUrl);
            datasheetManager.updateSelfUrl(selfUrl);
        }
        txCoordinator.recoverInDoubt();
        Thread.ofPlatform()
                .daemon(true)
                .name("site-shutdown-preload")
                .start(SiteEngineServer::preloadShutdownClasses);

        if (config.standaloneAppId() != null) {
            log.info("Datasheet Site Engine v{} (sdk={}) '{}' listening on {} in STANDALONE APP mode (app='{}', runtime={}, datasheet='{}', auth={})",
                    EngineVersion.versionString(), SdkVersion.versionString(),
                    config.siteId(), selfUrl, config.standaloneAppId(), runtimeMode, targetDsId, iamService.isAuthEnabled());
        } else {
            log.info("Datasheet Site Engine v{} (sdk={}) '{}' listening on {} (runtime={}, defaultDatasheet='{}', loaded={}, auth={})",
                    EngineVersion.versionString(), SdkVersion.versionString(),
                    config.siteId(), selfUrl, runtimeMode, datasheetManager.getDefaultDatasheetId(),
                    datasheetManager.getLoadedDatasheetIds(), iamService.isAuthEnabled());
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
                Class.forName(className, true, SiteEngineServer.class.getClassLoader());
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
            datasheetManager.persistAllLoaded();
        } catch (Throwable e) {
            log.warn("Error persisting loaded datasheets on shutdown", e);
        }
        try {
            if (httpServer != null) {
                httpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } catch (Throwable e) {
            log.warn("Error closing HTTP server", e);
        }
        closeQuietly("site router", siteRouter);
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Throwable e) {
            log.warn("Error closing Vert.x instance", e);
        }
        closeQuietly("transaction coordinator", txCoordinator);
        closeQuietly("peer client", peerClient);
        try {
            datasheetManager.closeAll();
        } catch (Throwable e) {
            log.warn("Error closing datasheet runtimes", e);
        }
        closeQuietly("local worker manager", localWorkerManager);
        closeQuietly("transaction branches", txBranchManager);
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
