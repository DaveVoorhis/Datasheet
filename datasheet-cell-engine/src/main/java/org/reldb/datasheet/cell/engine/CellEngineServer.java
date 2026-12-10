package org.reldb.datasheet.cell.engine;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.api.CellRouter;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.endpoint.SqlTemplateExecutor;
import org.reldb.datasheet.cell.engine.execution.ContainerLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.InProcessLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.mcp.McpServerService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.DerivedGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.DsGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.GitGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.JdbcGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.RestGridDataProvider;
import org.reldb.datasheet.cell.engine.provider.SystemGridDataProvider;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lifecycle manager for a Datasheet Cell Engine instance.
 */
@Slf4j
public class CellEngineServer implements AutoCloseable {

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
    private final HookRegistry hookRegistry;
    private final SchemaIntrospector introspector;
    @Getter
    private final JdbcDataService dataService;
    @Getter
    private final RestDataService restDataService;
    @Getter
    private final ExternalDsDataService externalDsDataService;
    @Getter
    private final DerivedDataService derivedDataService;
    @Getter
    private final ExposedResourceService exposedResourceService;
    @Getter
    private final DataProviderRegistry providerRegistry;
    @Getter
    private final GitRepositoryManager gitManager;
    private final LogicExecutor logicExecutor;
    @Getter
    private final CellRegistry cellRegistry;
    private final PeerCellClient peerClient;
    private final GuardedMutationService mutationService;
    @Getter
    private final EndpointRegistry endpointRegistry;
    private final EndpointDispatcher endpointDispatcher;
    private final GitEndpointManifestLoader manifestLoader;
    private final TransactionCoordinator txCoordinator;
    @Getter
    private final DatasheetManager datasheetManager;
    @Getter
    private final McpServerService mcpService;

    private HttpServer httpServer;
    @Getter
    private int actualPort;

    public CellEngineServer(CellConfig config) {
        this.config = config;
        String runtimeMode = (config.workerBaseUrl() == null || config.workerBaseUrl().isBlank())
                ? "jvm-inprocess"
                : "jvm-container";

        this.vertx = Vertx.vertx();
        this.catalog = new DatasourceCatalog();
        this.restCatalog = new RestDatasourceCatalog();
        this.externalDsCatalog = new ExternalDsCatalog();
        this.derivedCatalog = new DerivedDatasourceCatalog();
        this.hookRegistry = new HookRegistry();
        this.introspector = new SchemaIntrospector(catalog, hookRegistry);
        this.dataService = new JdbcDataService(catalog, introspector);
        this.restDataService = new RestDataService(restCatalog, hookRegistry);
        this.gitManager = new GitRepositoryManager();
        this.cellRegistry = new CellRegistry();
        this.externalDsDataService = new ExternalDsDataService(externalDsCatalog, cellRegistry, hookRegistry);

        this.providerRegistry = new DataProviderRegistry();
        this.derivedDataService = new DerivedDataService(
                derivedCatalog, providerRegistry, hookRegistry,
                config.dataDir().toAbsolutePath().normalize().resolve("datasheets").resolve("default").resolve("derived"));

        providerRegistry.register(new JdbcGridDataProvider(catalog, introspector, dataService));
        providerRegistry.register(new GitGridDataProvider(gitManager));
        providerRegistry.register(new RestGridDataProvider(restCatalog, restDataService));
        providerRegistry.register(new DsGridDataProvider(externalDsCatalog, externalDsDataService));
        providerRegistry.register(new DerivedGridDataProvider(derivedCatalog, derivedDataService));

        this.exposedResourceService = new ExposedResourceService(providerRegistry);

        this.logicExecutor = (config.workerBaseUrl() != null && !config.workerBaseUrl().isBlank())
                ? new ContainerLogicExecutor(config.workerBaseUrl())
                : new InProcessLogicExecutor();
        this.peerClient = new PeerCellClient(cellRegistry, config.cellId(), restDataService);
        this.mutationService = new GuardedMutationService(
                config.cellId(), providerRegistry, dataService, hookRegistry, logicExecutor, peerClient, externalDsDataService);

        this.endpointRegistry = new EndpointRegistry();
        SqlTemplateExecutor sqlTemplateExecutor = new SqlTemplateExecutor(dataService);
        this.endpointDispatcher = new EndpointDispatcher(
                endpointRegistry, logicExecutor, sqlTemplateExecutor, providerRegistry, mutationService);
        this.peerClient.setLocalEndpointDispatcher(this.endpointDispatcher);
        this.manifestLoader = new GitEndpointManifestLoader(gitManager, endpointRegistry, runtimeMode);
        this.txCoordinator = new TransactionCoordinator(config.cellId());
        this.datasheetManager = new DatasheetManager(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, derivedDataService,
                dataService, gitManager, hookRegistry, endpointRegistry, manifestLoader,
                exposedResourceService, cellRegistry);
        this.providerRegistry.register(new SystemGridDataProvider(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                restDataService, exposedResourceService, gitManager, hookRegistry,
                logicExecutor, endpointRegistry, cellRegistry, txCoordinator, datasheetManager));
        this.mcpService = new McpServerService(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader, cellRegistry, datasheetManager);
    }

    public void start() throws Exception {
        String runtimeMode = config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container";
        datasheetManager.initializeOnStartup(runtimeMode);

        CellRouter cellRouter = new CellRouter(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader,
                cellRegistry, peerClient, txCoordinator, datasheetManager, mcpService);

        CompletableFuture<HttpServer> started = new CompletableFuture<>();
        vertx.createHttpServer()
                .requestHandler(cellRouter.build(vertx))
                .listen(config.port(), config.host())
                .onSuccess(started::complete)
                .onFailure(started::completeExceptionally);

        this.httpServer = started.get(15, TimeUnit.SECONDS);
        this.actualPort = httpServer.actualPort();

        String displayHost = "0.0.0.0".equals(config.host()) ? "localhost" : config.host();
        cellRegistry.register(config.cellId(), "http://" + displayHost + ":" + actualPort);
        preloadShutdownClasses();

        log.info("Datasheet Cell Engine '{}' listening on http://{}:{} (runtime={}, datasheet='{}')",
                config.cellId(), displayHost, actualPort, runtimeMode, datasheetManager.getActiveId());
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
                "ch.qos.logback.classic.spi.ThrowableProxy",
                "ch.qos.logback.classic.spi.ThrowableProxyUtil",
                "ch.qos.logback.classic.spi.StackTraceElementProxy"
        }) {
            try {
                Class.forName(className, true, CellEngineServer.class.getClassLoader());
            } catch (Throwable ignored) {
            }
        }
        try {
            Vertx probe = Vertx.vertx();
            try {
                HttpServer s = probe.createHttpServer()
                        .requestHandler(req -> req.response().end())
                        .listen(0, "127.0.0.1")
                        .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
                s.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            } finally {
                probe.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void close() {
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
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Throwable e) {
            log.warn("Error closing Vert.x instance", e);
        }
        try {
            derivedDataService.close();
        } catch (Throwable e) {
            log.warn("Error closing derived datasources on shutdown", e);
        }
        try {
            gitManager.close();
        } catch (Throwable e) {
            log.warn("Error closing Git repositories on shutdown", e);
        }
        try {
            catalog.close();
        } catch (Throwable e) {
            log.warn("Error closing SQL datasources on shutdown", e);
        }
    }
}
