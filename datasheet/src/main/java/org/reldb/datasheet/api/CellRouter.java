package org.reldb.datasheet.api;

import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.StaticHandler;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.FrontendSessionTracker;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.debug.CodeDebugService;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.endpoint.EndpointDispatcher;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.erd.ErdExportService;
import org.reldb.datasheet.erd.ErdService;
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
import org.reldb.datasheet.mcp.McpHttpTransport;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DatabaseMigratorService;
import org.reldb.datasheet.peer.CellRegistry;
import org.reldb.datasheet.peer.PeerCellClient;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportCodeBehindService;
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
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.api.routes.ApplicationAndPwaRoutes;
import org.reldb.datasheet.api.routes.AuthRoutes;
import org.reldb.datasheet.api.routes.CellInfoAndDatasheetRoutes;
import org.reldb.datasheet.api.routes.CodeDebugRoutes;
import org.reldb.datasheet.api.routes.CodeWorkspaceRoutes;
import org.reldb.datasheet.api.routes.DatabaseMigratorRoutes;
import org.reldb.datasheet.api.routes.DatasheetBackupRoutes;
import org.reldb.datasheet.api.routes.ErdRoutes;
import org.reldb.datasheet.api.routes.ExposedAndExternalDsRoutes;
import org.reldb.datasheet.api.routes.FormRoutes;
import org.reldb.datasheet.api.routes.HealthAndSessionRoutes;
import org.reldb.datasheet.api.routes.IamRoutes;
import org.reldb.datasheet.api.routes.LogicAndGitRoutes;
import org.reldb.datasheet.api.routes.LookupAndTypeRoutes;
import org.reldb.datasheet.api.routes.PeerAndTransactionRoutes;
import org.reldb.datasheet.api.routes.ProgrammaticAndFileRoutes;
import org.reldb.datasheet.api.routes.ReportRoutes;
import org.reldb.datasheet.api.routes.RestDatasourceRoutes;
import org.reldb.datasheet.api.routes.SqlDatasourceRoutes;
import org.reldb.datasheet.api.routes.StreamingRoutes;
import org.reldb.datasheet.api.routes.SystemAndEndpointRoutes;
import org.reldb.datasheet.api.routes.UpdateRoutes;
import org.reldb.datasheet.api.routes.ViewRoutes;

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
    public void setDatasheetBackupService(DatasheetBackupService v) { support.datasheetBackupService = v; }
    public void setReportCatalog(ReportCatalog v) { support.reportCatalog = v; }
    public void setReportService(ReportService v) { support.reportService = v; }
    public void setReportExportService(ReportExportService v) { support.reportExportService = v; }
    public void setReportCodeBehindService(ReportCodeBehindService v) { support.reportCodeBehindService = v; }
    public void setErdService(ErdService v) { support.erdService = v; }
    public void setErdExportService(ErdExportService v) { support.erdExportService = v; }
    public void setDatabaseMigratorService(DatabaseMigratorService v) { support.databaseMigratorService = v; }
    public void setFormCodeBehindService(FormCodeBehindService v) { support.formCodeBehindService = v; }
    public void setFormViewWriteService(FormViewWriteService v) { support.formViewWriteService = v; }
    public void setSubformQueryService(SubformQueryService v) { support.subformQueryService = v; }
    public void setTypeService(DatasheetTypeService v) { support.typeService = v; }
    public void setSqlSessionManager(SqlSessionManager v) { support.sqlSessionManager = v; }
    public void setFrontendTracker(FrontendSessionTracker v) { support.frontendTracker = v; }
    public void setRowEditingRegistry(RowEditingRegistry v) { support.rowEditingRegistry = v; }
    public void setCodeWorkspaceManager(CodeWorkspaceManager v) { support.codeWorkspaceManager = v; }
    public void setCodeDebugService(CodeDebugService v) { support.codeDebugService = v; }
    public void setUpdateCatalog(UpdateCatalog v) { support.updateCatalog = v; }
    public void setUpdateService(UpdateService v) { support.updateService = v; }

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(support.buildCorsHandler());
        router.route().handler(RouterSupport::addSecurityHeaders);
        Handler<RoutingContext> bodyHandler = BodyHandler.create().setBodyLimit(64L * 1024L * 1024L);
        router.route().handler(ctx -> {
            if (DatasheetBackupRoutes.isStreamingBinaryBackupUpload(ctx)) {
                ctx.request().pause();
                ctx.next();
            } else {
                bodyHandler.handle(ctx);
            }
        });

        // 1. Public Health, Version, Heartbeat, Startup Status, Auth Flow & IAM Discovery
        new HealthAndSessionRoutes(support).register(router);
        new AuthRoutes(support).register(router);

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
        new DatasheetBackupRoutes(support).register(router);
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
        new CodeDebugRoutes(support).register(router);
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
