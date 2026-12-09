package org.reldb.datasheet.cell.engine;

import org.reldb.datasheet.cell.engine.api.CellRouter;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.execution.ContainerLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.InProcessLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lifecycle manager for a Datasheet Cell Engine instance.
 */
public class CellEngineServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CellEngineServer.class);

    private final CellConfig config;
    private final Vertx vertx;
    private final DatasourceCatalog catalog;
    private final HookRegistry hookRegistry;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final GitRepositoryManager gitManager;
    private final LogicExecutor logicExecutor;
    private final CellRegistry cellRegistry;
    private final PeerCellClient peerClient;
    private final TransactionCoordinator txCoordinator;

    private HttpServer httpServer;
    private int actualPort;

    public CellEngineServer(CellConfig config) {
        this.config = config;
        this.vertx = Vertx.vertx();
        this.catalog = new DatasourceCatalog();
        this.hookRegistry = new HookRegistry();
        this.introspector = new SchemaIntrospector(catalog, hookRegistry);
        this.dataService = new JdbcDataService(catalog, introspector);
        this.gitManager = new GitRepositoryManager();
        this.logicExecutor = (config.workerBaseUrl() != null && !config.workerBaseUrl().isBlank())
                ? new ContainerLogicExecutor(config.workerBaseUrl())
                : new InProcessLogicExecutor();
        this.cellRegistry = new CellRegistry();
        this.peerClient = new PeerCellClient(cellRegistry);
        this.txCoordinator = new TransactionCoordinator(config.cellId());
    }

    public void start() throws Exception {
        String runtimeMode = config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container";
        if (config.bootstrapDemo()) {
            DemoBootstrapper.bootstrap(
                    config.dataDir(), catalog, dataService, gitManager, hookRegistry, runtimeMode);
        }

        CellRouter cellRouter = new CellRouter(
                config, catalog, introspector, dataService, gitManager,
                hookRegistry, logicExecutor, cellRegistry, peerClient, txCoordinator);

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

        log.info("Datasheet Cell Engine '{}' listening on http://{}:{} (runtime={})",
                config.cellId(), displayHost, actualPort, runtimeMode);
    }

    public int getActualPort() {
        return actualPort;
    }

    public DatasourceCatalog getCatalog() {
        return catalog;
    }

    public GitRepositoryManager getGitManager() {
        return gitManager;
    }

    public HookRegistry getHookRegistry() {
        return hookRegistry;
    }

    public JdbcDataService getDataService() {
        return dataService;
    }

    @Override
    public void close() {
        try {
            if (httpServer != null) {
                httpServer.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            log.warn("Error closing HTTP server", e);
        }
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("Error closing Vert.x instance", e);
        }
        gitManager.close();
        catalog.close();
    }
}
