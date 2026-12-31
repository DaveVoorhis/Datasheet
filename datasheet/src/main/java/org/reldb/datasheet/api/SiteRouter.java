package org.reldb.datasheet.api;

import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.StaticHandler;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.routes.ApplicationAndPwaRoutes;
import org.reldb.datasheet.api.routes.AuthRoutes;
import org.reldb.datasheet.api.routes.SiteInfoAndDatasheetRoutes;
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
import org.reldb.datasheet.api.routes.PendingChangeRoutes;
import org.reldb.datasheet.api.routes.ProgrammaticAndFileRoutes;
import org.reldb.datasheet.api.routes.ReportRoutes;
import org.reldb.datasheet.api.routes.RestDatasourceRoutes;
import org.reldb.datasheet.api.routes.SqlDatasourceRoutes;
import org.reldb.datasheet.api.routes.StreamingRoutes;
import org.reldb.datasheet.api.routes.SystemAndEndpointRoutes;
import org.reldb.datasheet.api.routes.UpdateRoutes;
import org.reldb.datasheet.api.routes.ViewRoutes;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.mcp.McpHttpTransport;
import org.reldb.datasheet.mcp.McpServerService;
import org.reldb.datasheet.server.FrontendSessionTracker;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.util.SqlReadOnlyGuard;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * Central REST Router facade for the Site Engine ("Site API").
 * Site-level routes live at root ({@code /api/v1/...}); all datasheet-scoped routes
 * live exclusively under {@code /datasheets/:dsId/...}.
 */
@Slf4j
public class SiteRouter implements AutoCloseable {

    private final RouterSupport support;

    public SiteRouter(
            SiteConfig config,
            DatasheetManager datasheetManager,
            DatasheetBackupService datasheetBackupService,
            McpServerService mcpService,
            GridEventBus eventBus,
            RowEditingRegistry rowEditingRegistry,
            IamService iamService,
            WorkerPoolRegistry workerPool,
            TransactionCoordinator txCoordinator,
            FrontendSessionTracker frontendTracker) {
        this.support = new RouterSupport(
                config,
                datasheetManager,
                datasheetBackupService,
                mcpService,
                eventBus,
                rowEditingRegistry,
                iamService,
                workerPool,
                txCoordinator,
                frontendTracker);
    }

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(support.buildCorsHandler());
        router.route().handler(RouterSupport::addSecurityHeaders);
        Handler<RoutingContext> bodyHandler = BodyHandler.create().setBodyLimit(64L * 1024L * 1024L);
        router.route().handler(ctx -> {
            if (DatasheetBackupRoutes.isStreamingBinaryBackupUpload(ctx)
                    || "websocket".equalsIgnoreCase(ctx.request().getHeader("Upgrade"))) {
                ctx.request().pause();
                ctx.next();
            } else {
                bodyHandler.handle(ctx);
            }
        });

        // 1. Public Health, Version, Heartbeat, Startup Status, Auth Flow & IAM Discovery
        new HealthAndSessionRoutes(support).register(router);
        new AuthRoutes(support).register(router);

        // 2. Offline IAM Authentication Middleware for Site API and datasheet-scoped APIs/endpoints
        Handler<RoutingContext> authPreHandler = support::authenticateRequest;
        router.route("/api/*").handler(authPreHandler);
        router.route(RouterSupport.DS_PREFIX + "/api/*").handler(authPreHandler);
        router.route(RouterSupport.DS_PREFIX + "/endpoints").handler(authPreHandler);
        router.route(RouterSupport.DS_PREFIX + "/endpoints/*").handler(authPreHandler);
        router.route(RouterSupport.DS_PREFIX + "/stream/*").handler(authPreHandler);
        router.route(RouterSupport.DS_PREFIX + "/ws/*").handler(authPreHandler);

        // 2b. Defense-in-depth guard for dry-run worker callbacks
        Handler<RoutingContext> dryRunGuard = SiteRouter::enforceDryRunCallbackGuard;
        router.route("/api/*").handler(dryRunGuard);
        router.route(RouterSupport.DS_PREFIX + "/api/*").handler(dryRunGuard);

        // 3. Standalone Bundled Application Guard
        ApplicationAndPwaRoutes appRoutes = new ApplicationAndPwaRoutes(support);
        if (support.config.standaloneAppId() != null) {
            router.route("/api/*").handler(appRoutes::enforceStandaloneMode);
            router.route(RouterSupport.DS_PREFIX).handler(appRoutes::enforceStandaloneMode);
            router.route(RouterSupport.DS_PREFIX + "/*").handler(appRoutes::enforceStandaloneMode);
            router.route("/mcp").handler(appRoutes::enforceStandaloneMode);
            router.route("/mcp/*").handler(appRoutes::enforceStandaloneMode);
        }

        // 4. Route Modules (Site-level at root; datasheet-scoped exclusively under /datasheets/:dsId/...)
        new IamRoutes(support).register(router);
        new StreamingRoutes(support).register(router);
        new DatasheetBackupRoutes(support).register(router);
        new SiteInfoAndDatasheetRoutes(support).register(router);
        new SqlDatasourceRoutes(support).register(router);
        new ErdRoutes(support).register(router);
        new DatabaseMigratorRoutes(support).register(router);
        new LookupAndTypeRoutes(support).register(router);
        new RestDatasourceRoutes(support).register(router);
        if (support.config.coreOnly()) {
            Handler<RoutingContext> blockCoreOnly = ctx -> {
                String p = ctx.normalizedPath();
                if (!"/app.html".equals(p) && support.isStaticWebrootAssetCached(p)) {
                    ctx.next();
                    return;
                }
                JsonSupport.sendJson(ctx, 403, java.util.Map.of(
                        "error", "Feature disabled in --core-only mode",
                        "code", "CORE_ONLY_MODE",
                        "status", 403));
            };
            for (String path : java.util.List.of(
                    RouterSupport.DS_PREFIX + "/api/v1/forms",
                    RouterSupport.DS_PREFIX + "/api/v1/forms/*",
                    RouterSupport.DS_PREFIX + "/api/v1/reports",
                    RouterSupport.DS_PREFIX + "/api/v1/reports/*",
                    RouterSupport.DS_PREFIX + "/api/v1/applications",
                    RouterSupport.DS_PREFIX + "/api/v1/applications/*",
                    "/api/v1/applications",
                    "/api/v1/applications/*",
                    RouterSupport.DS_PREFIX + "/apps/*",
                    "/app.html",
                    "/forms/:formId",
                    "/forms/*",
                    "/reports/:reportId",
                    "/reports/*",
                    RouterSupport.DS_PREFIX + "/api/v1/views/translate")) {
                router.route(path).handler(blockCoreOnly);
            }
        }
        new ViewRoutes(support).register(router);
        new UpdateRoutes(support).register(router);
        new PendingChangeRoutes(support).register(router);
        new ExposedAndExternalDsRoutes(support).register(router);
        new ProgrammaticAndFileRoutes(support).register(router);
        if (!support.config.coreOnly()) {
            new FormRoutes(support).register(router);
            appRoutes.register(router);
            new ReportRoutes(support).register(router);
        }
        new SystemAndEndpointRoutes(support).register(router);
        new LogicAndGitRoutes(support).register(router);
        new CodeWorkspaceRoutes(support).register(router);
        new CodeDebugRoutes(support).register(router);
        new PeerAndTransactionRoutes(support).register(router);

        // 5. Model Context Protocol (MCP) Server Surface (Site-level & fixed-datasheet)
        McpHttpTransport mcpHttp = new McpHttpTransport(support.mcpService);
        mcpHttp.setIamService(support.iamService);
        mcpHttp.setAllowedOrigins(support.config.corsOrigins());
        mcpHttp.setBaseUrlResolver(support::resolveRequestBaseUrl);
        support.mcpHttp = mcpHttp;
        router.post("/mcp").blockingHandler(mcpHttp::handlePost, false);
        router.get("/mcp").handler(mcpHttp::handleGetSse);
        router.delete("/mcp").handler(mcpHttp::handleDeleteSession);
        router.get("/mcp/sse").handler(mcpHttp::handleLegacySse);
        router.post("/mcp/messages").blockingHandler(mcpHttp::handleLegacyMessages, false);

        router.post(RouterSupport.DS_PREFIX + "/mcp").blockingHandler(mcpHttp::handlePost, false);
        router.get(RouterSupport.DS_PREFIX + "/mcp").handler(mcpHttp::handleGetSse);
        router.delete(RouterSupport.DS_PREFIX + "/mcp").handler(mcpHttp::handleDeleteSession);
        router.get(RouterSupport.DS_PREFIX + "/mcp/sse").handler(mcpHttp::handleLegacySse);
        router.post(RouterSupport.DS_PREFIX + "/mcp/messages").blockingHandler(mcpHttp::handleLegacyMessages, false);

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
        router.get(RouterSupport.DS_PREFIX).handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/").handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/index.html").handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId").handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/").handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/forms/:formId").handler(pageLoadNotifier);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/reports/:reportId").handler(pageLoadNotifier);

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
            router.get("/").blockingHandler(serveStandaloneShell, false);
            router.get("/index.html").blockingHandler(serveStandaloneShell, false);
            router.get("/app.html").blockingHandler(serveStandaloneShell, false);
            router.get("/forms/:formId").blockingHandler(serveStandaloneSpaSubroute, false);
            router.get("/reports/:reportId").blockingHandler(serveStandaloneSpaSubroute, false);
            router.get(RouterSupport.DS_PREFIX + "/apps/:appId").blockingHandler(serveMatchingStandaloneApp, false);
            router.get(RouterSupport.DS_PREFIX + "/apps/:appId/").blockingHandler(serveMatchingStandaloneApp, false);
            router.get(RouterSupport.DS_PREFIX + "/apps/:appId/forms/:formId").blockingHandler(serveMatchingStandaloneApp, false);
            router.get(RouterSupport.DS_PREFIX + "/apps/:appId/reports/:reportId").blockingHandler(serveMatchingStandaloneApp, false);
        } else {
            Handler<RoutingContext> serveWorkbenchShell = this::serveIndexHtml;
            router.get(RouterSupport.DS_PREFIX).blockingHandler(serveWorkbenchShell, false);
            router.get(RouterSupport.DS_PREFIX + "/").blockingHandler(serveWorkbenchShell, false);
            router.get(RouterSupport.DS_PREFIX + "/index.html").blockingHandler(serveWorkbenchShell, false);

            if (!support.config.coreOnly()) {
                Handler<RoutingContext> serveAppShell = appRoutes::serveAppPlayerHtml;
                router.get("/app.html").blockingHandler(serveAppShell, false);
                router.get(RouterSupport.DS_PREFIX + "/apps/:appId").blockingHandler(serveAppShell, false);
                router.get(RouterSupport.DS_PREFIX + "/apps/:appId/").blockingHandler(serveAppShell, false);
                router.get(RouterSupport.DS_PREFIX + "/apps/:appId/forms/:formId").blockingHandler(serveAppShell, false);
                router.get(RouterSupport.DS_PREFIX + "/apps/:appId/reports/:reportId").blockingHandler(serveAppShell, false);
            }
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

    private void serveIndexHtml(RoutingContext ctx) {
        try {
            String html = support.loadIndexHtml();
            if (html == null) {
                JsonSupport.sendError(ctx, 404, "Web resource not found: webroot/index.html");
                return;
            }
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "text/html; charset=utf-8")
                    .putHeader("Cache-Control", "no-cache, no-store, must-revalidate")
                    .end(Buffer.buffer(html.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed serving web resource: " + e.getMessage());
        }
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

    private static void enforceDryRunCallbackGuard(RoutingContext ctx) {
        if (!"true".equalsIgnoreCase(ctx.request().getHeader("X-Datasheet-Dry-Run"))) {
            ctx.next();
            return;
        }
        HttpMethod method = ctx.request().method();
        if (HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method)) {
            ctx.next();
            return;
        }
        String normPath = ctx.normalizedPath() == null ? "" : ctx.normalizedPath().toLowerCase(Locale.ROOT);
        if (HttpMethod.POST.equals(method) && normPath.endsWith("/query")) {
            try {
                Map<String, Object> body = JsonSupport.readBodyMap(ctx);
                Object sqlObj = body == null ? null : body.get("sql");
                String sql = sqlObj == null ? "" : String.valueOf(sqlObj);
                if (!SqlReadOnlyGuard.isReadOnly(sql)) {
                    String msg = "Dry-run hooks only permit read-only SQL queries";
                    JsonSupport.sendJson(ctx, 403, Map.of("status", "REJECTED", "error", msg, "reason", msg));
                    return;
                }
                ctx.next();
                return;
            } catch (Exception e) {
                String msg = "Dry-run hooks only permit read-only SQL queries";
                JsonSupport.sendJson(ctx, 403, Map.of("status", "REJECTED", "error", msg, "reason", msg));
                return;
            }
        }
        if (HttpMethod.POST.equals(method) && normPath.endsWith("/api/v1/peers/request")) {
            try {
                Map<String, Object> body = JsonSupport.readBodyMap(ctx);
                String targetMethod = body == null || body.get("method") == null
                        ? ""
                        : String.valueOf(body.get("method")).trim().toUpperCase(Locale.ROOT);
                if ("GET".equals(targetMethod) || "HEAD".equals(targetMethod)) {
                    ctx.next();
                    return;
                }
            } catch (Exception ignored) {
            }
            String msg = "Dry-run mode prohibits non-GET remote endpoint calls";
            JsonSupport.sendJson(ctx, 403, Map.of("status", "REJECTED", "error", msg, "reason", msg));
            return;
        }
        String msg = "Dry-run mode prohibits side-effect mutations inside hooks";
        JsonSupport.sendJson(ctx, 403, Map.of("status", "REJECTED", "error", msg, "reason", msg));
    }

    @Override
    public void close() {
        support.close();
    }
}
