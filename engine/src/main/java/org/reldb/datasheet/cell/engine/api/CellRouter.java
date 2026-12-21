package org.reldb.datasheet.cell.engine.api;

import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.StaticHandler;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.FrontendSessionTracker;
import org.reldb.datasheet.cell.engine.app.ApplicationCatalog;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.catalog.SqlSessionManager;
import org.reldb.datasheet.cell.engine.code.CodeWorkspaceManager;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.erd.ErdExportService;
import org.reldb.datasheet.cell.engine.erd.ErdService;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.form.FormCatalog;
import org.reldb.datasheet.cell.engine.form.FormCodeBehindService;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.form.FormViewWriteService;
import org.reldb.datasheet.cell.engine.form.SubformQueryService;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.lookup.LookupService;
import org.reldb.datasheet.cell.engine.mcp.McpHttpTransport;
import org.reldb.datasheet.cell.engine.mcp.McpServerService;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.migrator.DatabaseMigratorService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.report.ReportCatalog;
import org.reldb.datasheet.cell.engine.report.ReportExportService;
import org.reldb.datasheet.cell.engine.report.ReportService;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.stream.GridEventBus;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.engine.update.UpdateCatalog;
import org.reldb.datasheet.cell.engine.update.UpdateService;
import org.reldb.datasheet.cell.engine.api.routes.ApplicationAndPwaRoutes;
import org.reldb.datasheet.cell.engine.api.routes.CellInfoAndDatasheetRoutes;
import org.reldb.datasheet.cell.engine.api.routes.CodeWorkspaceRoutes;
import org.reldb.datasheet.cell.engine.api.routes.DatabaseMigratorRoutes;
import org.reldb.datasheet.cell.engine.api.routes.ErdRoutes;
import org.reldb.datasheet.cell.engine.api.routes.ExposedAndExternalDsRoutes;
import org.reldb.datasheet.cell.engine.api.routes.FormRoutes;
import org.reldb.datasheet.cell.engine.api.routes.HealthAndSessionRoutes;
import org.reldb.datasheet.cell.engine.api.routes.IamRoutes;
import org.reldb.datasheet.cell.engine.api.routes.LogicAndGitRoutes;
import org.reldb.datasheet.cell.engine.api.routes.LookupAndTypeRoutes;
import org.reldb.datasheet.cell.engine.api.routes.PeerAndTransactionRoutes;
import org.reldb.datasheet.cell.engine.api.routes.ProgrammaticAndFileRoutes;
import org.reldb.datasheet.cell.engine.api.routes.ReportRoutes;
import org.reldb.datasheet.cell.engine.api.routes.RestDatasourceRoutes;
import org.reldb.datasheet.cell.engine.api.routes.SqlDatasourceRoutes;
import org.reldb.datasheet.cell.engine.api.routes.StreamingRoutes;
import org.reldb.datasheet.cell.engine.api.routes.SystemAndEndpointRoutes;
import org.reldb.datasheet.cell.engine.api.routes.UpdateRoutes;
import org.reldb.datasheet.cell.engine.api.routes.ViewRoutes;

/**
 * Central REST Router facade for the Cell Engine ("Cell API").
 * Delegates route groups to cohesive modules under {@code api.routes} sharing {@link RouterSupport}.
 */
@Slf4j
public class CellRouter implements AutoCloseable {

    private final RouterSupport support;

    public CellRouter(
            CellConfig config,
            DatasourceCatalog catalog,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            DerivedDatasourceCatalog derivedCatalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            RestDataService restDataService,
            ExternalDsDataService externalDsDataService,
            DerivedDataService derivedDataService,
            ExposedResourceService exposedResourceService,
            DataProviderRegistry providerRegistry,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            GuardedMutationService mutationService,
            EndpointRegistry endpointRegistry,
            EndpointDispatcher endpointDispatcher,
            GitEndpointManifestLoader manifestLoader,
            CellRegistry cellRegistry,
            PeerCellClient peerClient,
            TransactionCoordinator txCoordinator,
            DatasheetManager datasheetManager,
            McpServerService mcpService,
            GridEventBus eventBus,
            IamService iamService,
            GitArtifactService artifactService,
            WorkerPoolRegistry workerPool) {
        this.support = new RouterSupport(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader,
                cellRegistry, peerClient, txCoordinator, datasheetManager, mcpService,
                eventBus, iamService, artifactService, workerPool);
    }

    public void setMigrationService(LiquibaseMigrationService v) { support.migrationService = v; }
    public void setLookupRegistry(LookupRegistry v) { support.lookupRegistry = v; }
    public void setLookupService(LookupService v) { support.lookupService = v; }
    public void setProgrammaticCatalog(ProgrammaticDatasourceCatalog v) { support.programmaticCatalog = v; }
    public void setProgrammaticDataService(ProgrammaticDataService v) { support.programmaticDataService = v; }
    public void setFileCatalog(FileDatasourceCatalog v) { support.fileCatalog = v; }
    public void setFileDataService(FileDataService v) { support.fileDataService = v; }
    public void setFormCatalog(FormCatalog v) { support.formCatalog = v; }
    public void setFormService(FormService v) { support.formService = v; }
    public void setApplicationCatalog(ApplicationCatalog v) { support.applicationCatalog = v; }
    public void setApplicationService(ApplicationService v) { support.applicationService = v; }
    public void setApplicationPackageService(ApplicationPackageService v) { support.applicationPackageService = v; }
    public void setReportCatalog(ReportCatalog v) { support.reportCatalog = v; }
    public void setReportService(ReportService v) { support.reportService = v; }
    public void setReportExportService(ReportExportService v) { support.reportExportService = v; }
    public void setErdService(ErdService v) { support.erdService = v; }
    public void setErdExportService(ErdExportService v) { support.erdExportService = v; }
    public void setDatabaseMigratorService(DatabaseMigratorService v) { support.databaseMigratorService = v; }
    public void setFormCodeBehindService(FormCodeBehindService v) { support.formCodeBehindService = v; }
    public void setFormViewWriteService(FormViewWriteService v) { support.formViewWriteService = v; }
    public void setSubformQueryService(SubformQueryService v) { support.subformQueryService = v; }
    public void setTypeService(DatasheetTypeService v) { support.typeService = v; }
    public void setSqlSessionManager(SqlSessionManager v) { support.sqlSessionManager = v; }
    public void setFrontendTracker(FrontendSessionTracker v) { support.frontendTracker = v; }
    public void setCodeWorkspaceManager(CodeWorkspaceManager v) { support.codeWorkspaceManager = v; }
    public void setUpdateCatalog(UpdateCatalog v) { support.updateCatalog = v; }
    public void setUpdateService(UpdateService v) { support.updateService = v; }

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(support.buildCorsHandler());
        router.route().handler(RouterSupport::addSecurityHeaders);
        router.route().handler(BodyHandler.create().setBodyLimit(64L * 1024L * 1024L));

        // 1. Public Health, Version, Heartbeat, Startup Status & IAM Discovery
        new HealthAndSessionRoutes(support).register(router);

        // 2. Offline IAM Authentication Middleware for /api/* and /endpoints*
        Handler<RoutingContext> authPreHandler = support::authenticateRequest;
        router.route("/api/*").handler(authPreHandler);
        router.route("/endpoints").handler(authPreHandler);
        router.route("/endpoints/*").handler(authPreHandler);

        // 3. Standalone Bundled Application Guard
        ApplicationAndPwaRoutes appRoutes = new ApplicationAndPwaRoutes(support);
        if (support.config.standaloneAppId() != null) {
            router.route("/api/*").handler(appRoutes::enforceStandaloneMode);
            router.route("/endpoints").handler(appRoutes::enforceStandaloneMode);
            router.route("/endpoints/*").handler(appRoutes::enforceStandaloneMode);
            router.route("/mcp").handler(appRoutes::enforceStandaloneMode);
            router.route("/mcp/*").handler(appRoutes::enforceStandaloneMode);
        }

        // 4. Authenticated API Route Modules
        new IamRoutes(support).register(router);
        new StreamingRoutes(support).register(router);
        new CellInfoAndDatasheetRoutes(support).register(router);
        new SqlDatasourceRoutes(support).register(router);
        new ErdRoutes(support).register(router);
        new DatabaseMigratorRoutes(support).register(router);
        new LookupAndTypeRoutes(support).register(router);
        new RestDatasourceRoutes(support).register(router);
        new ViewRoutes(support).register(router);
        new UpdateRoutes(support).register(router);
        new ExposedAndExternalDsRoutes(support).register(router);
        new ProgrammaticAndFileRoutes(support).register(router);
        new FormRoutes(support).register(router);
        appRoutes.register(router);
        new ReportRoutes(support).register(router);
        new SystemAndEndpointRoutes(support).register(router);
        new LogicAndGitRoutes(support).register(router);
        new CodeWorkspaceRoutes(support).register(router);
        new PeerAndTransactionRoutes(support).register(router);

        // 5. Model Context Protocol (MCP) Server Surface
        McpHttpTransport mcpHttp = new McpHttpTransport(support.mcpService);
        mcpHttp.setIamService(support.iamService);
        mcpHttp.setAllowedOrigins(support.config.corsOrigins());
        support.mcpHttp = mcpHttp;
        router.post("/mcp").blockingHandler(mcpHttp::handlePost, false);
        router.get("/mcp").handler(mcpHttp::handleGetSse);
        router.delete("/mcp").handler(mcpHttp::handleDeleteSession);
        router.get("/mcp/sse").handler(mcpHttp::handleLegacySse);
        router.post("/mcp/messages").blockingHandler(mcpHttp::handleLegacyMessages, false);

        // 6. Dynamic Grid UI & Form-Only Application Player
        Handler<RoutingContext> pageLoadNotifier = ctx -> {
            if (support.frontendTracker != null
                    && !"1".equals(ctx.request().getHeader("X-Datasheet-SW-Precache"))
                    && !support.isStaticWebrootAssetCached(ctx.normalizedPath())) {
                support.frontendTracker.notePageLoad();
            }
            ctx.next();
        };
        router.get("/").handler(pageLoadNotifier);
        router.get("/index.html").handler(pageLoadNotifier);
        router.get("/app.html").handler(pageLoadNotifier);
        router.get("/forms/:formId").handler(pageLoadNotifier);
        router.get("/reports/:reportId").handler(pageLoadNotifier);
        router.get("/apps/:appId").handler(pageLoadNotifier);
        router.get("/apps/:appId/").handler(pageLoadNotifier);
        router.get("/apps/:appId/forms/:formId").handler(pageLoadNotifier);
        router.get("/apps/:appId/reports/:reportId").handler(pageLoadNotifier);

        if (support.config.standaloneAppId() != null) {
            Handler<RoutingContext> serveStandaloneShell = appRoutes::serveAppPlayerHtml;
            Handler<RoutingContext> serveStandaloneSpaSubroute = ctx -> {
                if (support.isStaticWebrootAssetCached(ctx.normalizedPath())) {
                    ctx.next();
                    return;
                }
                appRoutes.serveAppPlayerHtml(ctx);
            };
            Handler<RoutingContext> serveMatchingStandaloneApp = ctx -> {
                String requested = ctx.pathParam("appId");
                if (requested != null && ApplicationDefinition.normalizeId(requested).equalsIgnoreCase(support.config.standaloneAppId())) {
                    appRoutes.serveAppPlayerHtml(ctx);
                } else {
                    JsonSupport.sendError(ctx, 404, "Application not found in standalone mode: " + requested);
                }
            };
            router.get("/").handler(serveStandaloneShell);
            router.get("/index.html").handler(serveStandaloneShell);
            router.get("/app.html").handler(serveStandaloneShell);
            router.get("/forms/:formId").handler(serveStandaloneSpaSubroute);
            router.get("/reports/:reportId").handler(serveStandaloneSpaSubroute);
            router.get("/apps/:appId").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/forms/:formId").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/reports/:reportId").handler(serveMatchingStandaloneApp);
        } else {
            Handler<RoutingContext> serveAppShell = appRoutes::serveAppPlayerHtml;
            router.get("/app.html").handler(serveAppShell);
            router.get("/apps/:appId").handler(serveAppShell);
            router.get("/apps/:appId/").handler(serveAppShell);
            router.get("/apps/:appId/forms/:formId").handler(serveAppShell);
            router.get("/apps/:appId/reports/:reportId").handler(serveAppShell);
        }
        router.route("/*").handler(this::handleStaticAssetEtag);
        router.route("/*").handler(StaticHandler.create("webroot").setCachingEnabled(false));

        router.errorHandler(500, ctx -> {
            Throwable failure = ctx.failure();
            log.error("Unhandled error on {} {}", ctx.request().method(), ctx.request().path(), failure);
            JsonSupport.sendError(ctx, 500, "Internal server error");
        });

        return router;
    }

    private void handleStaticAssetEtag(RoutingContext ctx) {
        HttpMethod method = ctx.request().method();
        if (!HttpMethod.GET.equals(method) && !HttpMethod.HEAD.equals(method)) {
            ctx.next();
            return;
        }
        String normPath = ctx.normalizedPath();
        if (normPath == null || normPath.isBlank() || normPath.contains("..") || normPath.contains("\\")) {
            ctx.next();
            return;
        }
        if ("/".equals(normPath)) {
            normPath = "/index.html";
        } else if (normPath.endsWith("/")) {
            ctx.next();
            return;
        }
        String etag = resolveStaticAssetEtag(normPath);
        if (etag == null) {
            ctx.next();
            return;
        }
        if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
            return;
        }
        ctx.response()
                .putHeader("ETag", etag)
                .putHeader("Cache-Control", "no-cache");
        ctx.next();
    }

    private String resolveStaticAssetEtag(String normPath) {
        String resourcePath = "webroot" + (normPath.startsWith("/") ? normPath : "/" + normPath);
        java.net.URL resource = RouterSupport.class.getClassLoader().getResource(resourcePath);
        if (resource == null) {
            return null;
        }
        try {
            String protocol = resource.getProtocol();
            if ("file".equalsIgnoreCase(protocol)) {
                java.nio.file.Path filePath = java.nio.file.Paths.get(resource.toURI());
                if (!java.nio.file.Files.isRegularFile(filePath)) {
                    return null;
                }
                long mtime = java.nio.file.Files.getLastModifiedTime(filePath).toMillis();
                RouterSupport.StaticAssetEtagEntry cached = support.staticAssetEtagCache.get(normPath);
                if (cached != null && cached.mtimeMillis() == mtime) {
                    return cached.etag();
                }
                String computed = HttpEtagSupport.strongEtagFromBytes(java.nio.file.Files.readAllBytes(filePath));
                if (support.staticAssetEtagCache.size() < 4096) {
                    support.staticAssetEtagCache.put(normPath, new RouterSupport.StaticAssetEtagEntry(mtime, computed));
                }
                return computed;
            }
            if (resource.toString().endsWith("/")) {
                return null;
            }
            RouterSupport.StaticAssetEtagEntry cached = support.staticAssetEtagCache.get(normPath);
            if (cached != null) {
                return cached.etag();
            }
            try (java.io.InputStream in = resource.openStream()) {
                if (in == null) {
                    return null;
                }
                byte[] bytes = in.readAllBytes();
                String computed = HttpEtagSupport.strongEtagFromBytes(bytes);
                if (support.staticAssetEtagCache.size() < 4096) {
                    support.staticAssetEtagCache.put(normPath, new RouterSupport.StaticAssetEtagEntry(0L, computed));
                }
                return computed;
            }
        } catch (Exception e) {
            log.debug("Skipping ETag computation for static asset {}: {}", normPath, e.getMessage());
            return null;
        }
    }

    @Override
    public void close() {
        support.close();
    }
}
