package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationIconSupport;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.app.ApplicationVersionSupport;
import org.reldb.datasheet.app.PwaSupport;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.endpoint.PathTemplateMatcher;
import org.reldb.datasheet.form.FormCell;
import org.reldb.datasheet.form.FormCellContentKind;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormWriteTarget;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.rest.RestActionMapping;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.util.UrlPathSupport;

/**
 * Route module for ApplicationAndPwa.
 */
@RequiredArgsConstructor
public class ApplicationAndPwaRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications").blockingHandler(s.blockingDs(this::handleListApplications), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/standalone").blockingHandler(s.blockingDs(this::handleGetStandaloneApplication), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications").blockingHandler(s.blockingDs(this::handleCreateApplication), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/icon/generate").blockingHandler(s.blockingDs(this::handleGenerateAppIconPreview), false);
        router.post("/api/v1/applications/deploy").blockingHandler(s.blocking(this::handleCellDeployApplication), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/deploy").blockingHandler(s.blockingDs(this::handleDeployApplication), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/tables").blockingHandler(s.blockingDs(this::handleListAppCatalogTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/schema").blockingHandler(s.blockingDs(this::handleAppCatalogSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListAppCatalogRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertAppCatalogRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateAppCatalogRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateAppCatalogRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/applications/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteAppCatalogRow), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id").blockingHandler(s.blockingDs(this::handleGetApplication), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/applications/:id").blockingHandler(s.blockingDs(this::handleUpdateApplication), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/applications/:id").blockingHandler(s.blockingDs(this::handleUpdateApplication), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/rename").blockingHandler(s.blockingDs(this::handleRenameApplication), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/duplicate").blockingHandler(s.blockingDs(this::handleDuplicateApplication), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/applications/:id").blockingHandler(s.blockingDs(this::handleDeleteApplication), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/icon").blockingHandler(s.blockingDs(this::handleGetAppIcon), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/icon").blockingHandler(s.blockingDs(this::handleUploadAppIcon), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/icon").blockingHandler(s.blockingDs(this::handleUploadAppIcon), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/icon/generate").blockingHandler(s.blockingDs(this::handleGenerateAppIcon), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/icon").blockingHandler(s.blockingDs(this::handleDeleteAppIcon), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/runtime").blockingHandler(s.blockingDs(this::handleGetApplicationRuntime), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/release").blockingHandler(s.blockingDs(this::handleReleaseApplication), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/releases").blockingHandler(s.blockingDs(this::handleListAppReleases), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/package/bundle").blockingHandler(s.blockingDs(this::handleExportAppBundle), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/package/bundle").blockingHandler(s.blockingDs(this::handleExportAppBundle), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/package/standalone").blockingHandler(s.blockingDs(this::handleExportAppStandalone), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/package/standalone").blockingHandler(s.blockingDs(this::handleExportAppStandalone), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/deploy-remote").blockingHandler(s.blockingDs(this::handleDeployApplicationRemote), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables").blockingHandler(s.blockingDs(this::handleListPerAppTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handlePerAppSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListPerAppRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertPerAppRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerAppRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdatePerAppRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeletePerAppRow), false);
        router.get("/manifest.webmanifest").blockingHandler(s.blocking(this::handleRootWebAppManifest), false);
        router.get("/sw.js").blockingHandler(s.blocking(this::handleRootServiceWorker), false);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/manifest.webmanifest").blockingHandler(s.blockingDs(this::handleAppWebAppManifest), false);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/sw.js").blockingHandler(s.blockingDs(this::handleAppServiceWorker), false);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/icon.svg").blockingHandler(s.blockingDs(this::handleGetPublicAppSvgIcon), false);
        router.get(RouterSupport.DS_PREFIX + "/apps/:appId/icons/:fileName").blockingHandler(s.blockingDs(this::handleGetPublicAppPwaIcon), false);
    }



    private String resolveStandaloneDatasheetId() {
        String configured = s.config.standaloneDatasheetId();
        return (configured != null && !configured.isBlank())
                ? configured.trim()
                : s.datasheetManager.getDefaultDatasheetId();
    }

    private void handleCellDeployApplication(RoutingContext ctx) {
        String targetDsId = ctx.queryParams().get("targetDatasheetId");
        if (targetDsId == null || targetDsId.isBlank()) {
            try {
                if (ctx.body() != null && !ctx.body().isEmpty()) {
                    String ct = Optional.ofNullable(ctx.request().getHeader("Content-Type")).orElse("").toLowerCase(java.util.Locale.ROOT);
                    if (!ct.contains("application/zip") && !ct.contains("application/octet-stream")) {
                        JsonNode body = JsonSupport.readBodyTree(ctx);
                        targetDsId = RouterSupport.textOrNull(body, "targetDatasheetId");
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String effectiveDs = (targetDsId != null && !targetDsId.isBlank() && s.datasheetManager.exists(targetDsId.trim()))
                ? targetDsId.trim()
                : s.datasheetManager.getDefaultDatasheetId();
        DatasheetRuntime rt = s.datasheetManager.getOrLoadRuntime(effectiveDs);
        org.reldb.datasheet.store.DatasheetContext.set(rt);
        try {
            handleDeployApplication(ctx, rt);
        } finally {
            org.reldb.datasheet.store.DatasheetContext.clear();
        }
    }

    public void serveAppPlayerHtml(RoutingContext ctx) {
        try {
            String html = s.loadAppPlayerHtml();
            if (html == null) {
                JsonSupport.sendError(ctx, 404, "Web resource not found: webroot/app.html");
                return;
            }
            boolean rootScope = s.config.standaloneAppId() != null;
            String targetDsId = rootScope
                    ? resolveStandaloneDatasheetId()
                    : (ctx.pathParam("dsId") != null ? RouterSupport.resolveDsIdParam(ctx) : ctx.queryParams().get("datasheet"));
            if (targetDsId == null || targetDsId.isBlank()) {
                targetDsId = s.datasheetManager.getDefaultDatasheetId();
            }
            String targetAppId = rootScope ? s.config.standaloneAppId() : ctx.pathParam("appId");
            if (!rootScope && (targetAppId == null || targetAppId.isBlank())) {
                targetAppId = ctx.queryParams().get("app");
            }
            if (targetAppId != null && !targetAppId.isBlank() && s.datasheetManager.exists(targetDsId)) {
                DatasheetRuntime rt = s.datasheetManager.getOrLoadRuntime(targetDsId);
                Optional<ApplicationDefinition> appOpt = rt.getApplicationService().findApplication(targetAppId);
                if (appOpt.isPresent()) {
                    html = PwaSupport.injectAppShellMetadata(html, rt.getId(), appOpt.get(), rootScope);
                }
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

    private void handleRootWebAppManifest(RoutingContext ctx) {
        try {
            if (s.config.standaloneAppId() != null) {
                DatasheetRuntime rt = s.datasheetManager.getOrLoadRuntime(resolveStandaloneDatasheetId());
                Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, s.config.standaloneAppId());
                if (appOpt.isEmpty()) {
                    return;
                }
                ApplicationDefinition app = appOpt.get();
                ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(app);
                boolean includeShortcuts = isOptionallyAuthenticatedForManifest(ctx);
                sendManifestJson(ctx, PwaSupport.buildApplicationManifest(rt.getId(), app, resolved, true, includeShortcuts),
                        s.iamService != null && s.iamService.isAuthEnabled());
                return;
            }
            sendManifestJson(ctx, PwaSupport.buildDatasheetManifest(), false);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating web app manifest: " + e.getMessage());
        }
    }

    private void handleRootServiceWorker(RoutingContext ctx) {
        try {
            String script;
            if (s.config.standaloneAppId() != null) {
                DatasheetRuntime rt = s.datasheetManager.getOrLoadRuntime(resolveStandaloneDatasheetId());
                Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, s.config.standaloneAppId());
                if (appOpt.isEmpty()) {
                    return;
                }
                script = PwaSupport.buildApplicationServiceWorker(rt.getId(), appOpt.get(), true, EngineVersion.versionString());
            } else {
                script = PwaSupport.buildWorkbenchServiceWorker(EngineVersion.versionString());
            }
            sendServiceWorkerJs(ctx, script, "/");
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating service worker: " + e.getMessage());
        }
    }

    private void handleAppWebAppManifest(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            String appId = ctx.pathParam("appId");
            Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, appId);
            if (appOpt.isEmpty()) {
                return;
            }
            ApplicationDefinition app = appOpt.get();
            boolean rootScope = s.config.standaloneAppId() != null;
            ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(app);
            boolean includeShortcuts = isOptionallyAuthenticatedForManifest(ctx);
            sendManifestJson(ctx, PwaSupport.buildApplicationManifest(rt.getId(), app, resolved, rootScope, includeShortcuts),
                    s.iamService != null && s.iamService.isAuthEnabled());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating application manifest: " + e.getMessage());
        }
    }

    private void handleAppServiceWorker(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            String appId = ctx.pathParam("appId");
            Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, appId);
            if (appOpt.isEmpty()) {
                return;
            }
            ApplicationDefinition app = appOpt.get();
            boolean rootScope = s.config.standaloneAppId() != null;
            String scope = rootScope
                    ? "/"
                    : "/datasheets/" + UrlPathSupport.encodePathSegment(rt.getId()) + "/apps/" + UrlPathSupport.encodePathSegment(app.id());
            String script = PwaSupport.buildApplicationServiceWorker(rt.getId(), app, rootScope, EngineVersion.versionString());
            sendServiceWorkerJs(ctx, script, scope);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating application service worker: " + e.getMessage());
        }
    }

    private void handleGetPublicAppSvgIcon(RoutingContext ctx, DatasheetRuntime rt) {
        String appId = ctx.pathParam("appId");
        Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, appId);
        if (appOpt.isEmpty()) {
            return;
        }
        ApplicationDefinition app = appOpt.get();
        String etag = "\"" + PwaSupport.iconVersionToken(app) + "-svg\"";
        if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
            return;
        }
        byte[] svgBytes = null;
        if (app.hasIcon()) {
            try {
                ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(app.icon());
                if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(parsed.mimeType())) {
                    svgBytes = parsed.bytes();
                }
            } catch (IllegalArgumentException ignored) {
                // Fall back to default Datasheet SVG logo
            }
        }
        if (svgBytes == null) {
            svgBytes = RouterSupport.loadWebResourceBytes("webroot/logo.svg");
        }
        if (svgBytes == null || svgBytes.length == 0) {
            JsonSupport.sendError(ctx, 404, "SVG logo resource not found");
            return;
        }
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", ApplicationIconSupport.MIME_SVG)
                .putHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'")
                .putHeader("X-Content-Type-Options", "nosniff")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("ETag", etag)
                .end(Buffer.buffer(svgBytes));
    }

    private void handleGetPublicAppPwaIcon(RoutingContext ctx, DatasheetRuntime rt) {
        String appId = ctx.pathParam("appId");
        String fileName = Optional.ofNullable(ctx.pathParam("fileName")).orElse("").trim();
        int size;
        boolean maskable;
        String fallbackResource;
        switch (fileName) {
            case "icon-180.png" -> {
                size = 180;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-180.png";
            }
            case "icon-192.png" -> {
                size = 192;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-192.png";
            }
            case "icon-512.png" -> {
                size = 512;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-512.png";
            }
            case "icon-maskable-192.png" -> {
                size = 192;
                maskable = true;
                fallbackResource = "webroot/icons/datasheet-icon-maskable-192.png";
            }
            case "icon-maskable-512.png" -> {
                size = 512;
                maskable = true;
                fallbackResource = "webroot/icons/datasheet-icon-maskable-512.png";
            }
            default -> {
                JsonSupport.sendError(ctx, 404, "Unknown PWA icon asset: " + fileName);
                return;
            }
        }
        Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, rt, appId);
        if (appOpt.isEmpty()) {
            return;
        }
        ApplicationDefinition app = appOpt.get();
        String etag = "\"" + PwaSupport.iconVersionToken(app) + "-" + fileName + "\"";
        if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
            return;
        }
        byte[] defaultBytes = RouterSupport.loadWebResourceBytes(fallbackResource);
        byte[] pngBytes = ApplicationIconSupport.rasterizeAppIconForPwa(app, size, maskable, defaultBytes);
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", ApplicationIconSupport.MIME_PNG)
                .putHeader("X-Content-Type-Options", "nosniff")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("ETag", etag)
                .end(Buffer.buffer(pngBytes));
    }

    private Optional<ApplicationDefinition> resolvePublicApp(RoutingContext ctx, DatasheetRuntime rt, String requestedAppId) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return Optional.empty();
        }
        String standaloneAppId = s.config.standaloneAppId();
        if (standaloneAppId != null) {
            if (requestedAppId == null
                    || !ApplicationDefinition.normalizeId(requestedAppId).equalsIgnoreCase(standaloneAppId)) {
                JsonSupport.sendError(ctx, 404, "Application not found in standalone mode: " + requestedAppId);
                return Optional.empty();
            }
            Optional<ApplicationDefinition> found = rt.getApplicationService().findApplication(standaloneAppId);
            if (found.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Standalone application not found: " + standaloneAppId);
            }
            return found;
        }
        Optional<ApplicationDefinition> found = rt.getApplicationService().findApplication(requestedAppId);
        if (found.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Application not found: " + requestedAppId);
        }
        return found;
    }

    private boolean isOptionallyAuthenticatedForManifest(RoutingContext ctx) {
        if (s.iamService == null || !s.iamService.isAuthEnabled()) {
            return true;
        }
        String token = RouterSupport.extractBearerToken(ctx);
        String sessionCookie = RouterSupport.extractSessionCookie(ctx);
        if ((token == null || token.isBlank()) && (sessionCookie == null || sessionCookie.isBlank())) {
            return false;
        }
        try {
            return s.iamService.authenticateRequest(token, sessionCookie).authenticated();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void sendManifestJson(RoutingContext ctx, Map<String, Object> manifest, boolean varyAuth) throws IOException {
        byte[] bytes = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
        String etag = HttpEtagSupport.strongEtagFromBytes(bytes);
        String[] varyHeaders = varyAuth ? new String[]{"Authorization"} : new String[0];
        if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache", varyHeaders)) {
            return;
        }
        var resp = ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/manifest+json; charset=utf-8")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("ETag", etag);
        if (varyAuth) {
            HttpEtagSupport.appendVary(ctx, "Authorization");
        }
        resp.end(Buffer.buffer(bytes));
    }

    private static void sendServiceWorkerJs(RoutingContext ctx, String script, String scope) {
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/javascript; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store, must-revalidate")
                .putHeader("Service-Worker-Allowed", scope)
                .end(script);
    }

    public void enforceStandaloneMode(RoutingContext ctx) {
        String standaloneAppId = s.config.standaloneAppId();
        if (standaloneAppId == null || standaloneAppId.isBlank()) {
            ctx.next();
            return;
        }
        String rawPath = ctx.normalizedPath();
        String path = rawPath == null ? "/" : rawPath;
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String standaloneDsId = resolveStandaloneDatasheetId();
        String pathDsId = ctx.pathParam("dsId");
        if (pathDsId != null && !UrlPathSupport.decodePathSegment(pathDsId).equalsIgnoreCase(standaloneDsId)) {
            JsonSupport.sendJson(ctx, 403, Map.of(
                    "error", "Datasheet not accessible in standalone application mode",
                    "code", "STANDALONE_APP_MODE",
                    "standaloneDatasheetId", standaloneDsId,
                    "standaloneAppId", standaloneAppId));
            return;
        }
        // Let matching-datasheet /apps/:appId routes reach their handlers, which serve the
        // standalone app or return 404 for non-matching app IDs.
        String dsPrefix = "/datasheets/" + pathDsId;
        if (pathDsId != null && path.startsWith(dsPrefix + "/apps/")) {
            ctx.next();
            return;
        }
        String effectivePath = (pathDsId != null && path.startsWith(dsPrefix))
                ? path.substring(dsPrefix.length())
                : path;
        if (effectivePath.isEmpty()) {
            effectivePath = "/";
        }
        DatasheetRuntime rt = s.datasheetManager.getOrLoadRuntime(standaloneDsId);
        if (isStandaloneApiAllowed(rt, effectivePath, ctx.request().method(), standaloneAppId)) {
            ctx.next();
            return;
        }
        JsonSupport.sendJson(ctx, 403, Map.of(
                "error", "Operation not permitted in standalone application mode",
                "code", "STANDALONE_APP_MODE",
                "standaloneDatasheetId", standaloneDsId,
                "standaloneAppId", standaloneAppId));
    }

    private boolean isStandaloneApiAllowed(DatasheetRuntime rt, String path, HttpMethod method, String standaloneAppId) {
        if ("/endpoints".equals(path) || path.startsWith("/endpoints/")) {
            return isHostedEndpointAllowedInStandalone(rt, path, method, standaloneAppId);
        }
        boolean isGet = HttpMethod.GET.equals(method);
        boolean isHead = HttpMethod.HEAD.equals(method);
        boolean isPost = HttpMethod.POST.equals(method);
        boolean ro = isStandaloneAppReadOnly(rt, standaloneAppId)
                || (s.iamService != null && s.iamService.isAuthEnabled()
                    && !s.iamService.hasResourcePermission(
                            s.iamService.currentPrincipalOrDefault(),
                            IamResourceType.APPLICATION, standaloneAppId, IamAction.WRITE));

        if ("/ws/grid".equalsIgnoreCase(path)) {
            return isGet;
        }
        if ("/stream/events".equalsIgnoreCase(path)) {
            return isGet;
        }
        if ("/stream/editing".equalsIgnoreCase(path)) {
            return isGet || (!ro && isPost);
        }

        String[] segs = java.util.Arrays.stream(path.split("/"))
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        if (segs.length < 3 || !"api".equalsIgnoreCase(segs[0]) || !"v1".equalsIgnoreCase(segs[1])) {
            return false;
        }

        String area = segs[2].toLowerCase(java.util.Locale.ROOT);
        return switch (area) {
            case "health", "heartbeat", "version" -> segs.length == 3 && (isGet || isHead);
            case "frontend" -> segs.length == 4 && isPost
                    && ("open".equalsIgnoreCase(segs[3]) || "close".equalsIgnoreCase(segs[3]));
            case "iam" -> segs.length == 4 && isGet
                    && ("status".equalsIgnoreCase(segs[3]) || "whoami".equalsIgnoreCase(segs[3])
                        || "capabilities".equalsIgnoreCase(segs[3]));
            case "auth" -> segs.length >= 4 && (
                    ("providers".equalsIgnoreCase(segs[3]) && isGet)
                    || ("login".equalsIgnoreCase(segs[3]) && isGet)
                    || ("callback".equalsIgnoreCase(segs[3]) && isGet)
                    || ("logout".equalsIgnoreCase(segs[3]) && isPost));
            case "applications" -> {
                if (segs.length == 4 && isGet && "standalone".equalsIgnoreCase(segs[3])) {
                    yield true;
                }
                if (segs.length == 5 && isGet && ("runtime".equalsIgnoreCase(segs[4]) || "icon".equalsIgnoreCase(segs[4]))) {
                    yield ApplicationDefinition.normalizeId(RouterSupport.urlDecode(segs[3])).equalsIgnoreCase(standaloneAppId);
                }
                if (isGet && segs.length >= 4 && "tables".equalsIgnoreCase(segs[3])) {
                    yield true;
                }
                yield isGet && segs.length >= 5 && "tables".equalsIgnoreCase(segs[4])
                        && ApplicationDefinition.normalizeId(RouterSupport.urlDecode(segs[3])).equalsIgnoreCase(standaloneAppId);
            }
            case "forms" -> {
                if (segs.length == 5 && isPost && "subforms".equalsIgnoreCase(segs[3]) && "query".equalsIgnoreCase(segs[4])) {
                    yield true;
                }
                if (segs.length < 4) {
                    yield false;
                }
                String formIdSeg = RouterSupport.urlDecode(segs[3]);
                if ("tables".equalsIgnoreCase(formIdSeg)
                        || "related-tables".equalsIgnoreCase(formIdSeg)
                        || "view-write-targets".equalsIgnoreCase(formIdSeg)
                        || "generate".equalsIgnoreCase(formIdSeg)
                        || "code-behind".equalsIgnoreCase(formIdSeg)
                        || "subforms".equalsIgnoreCase(formIdSeg)) {
                    yield false;
                }
                if (!isFormAllowedInStandalone(rt, standaloneAppId, formIdSeg)) {
                    yield false;
                }
                if (segs.length == 4) {
                    yield isGet;
                }
                if (segs.length == 5) {
                    if (isGet && "resolved-schema".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield isPost && "events".equalsIgnoreCase(segs[4]);
                }
                if (segs.length == 6 && isPost) {
                    if ("subforms".equalsIgnoreCase(segs[4]) && "query".equalsIgnoreCase(segs[5])) {
                        yield true;
                    }
                    if (!ro && "records".equalsIgnoreCase(segs[4])
                            && ("save".equalsIgnoreCase(segs[5]) || "delete".equalsIgnoreCase(segs[5]))) {
                        yield true;
                    }
                }
                yield false;
            }
            case "reports" -> {
                if (segs.length < 4) {
                    yield false;
                }
                String reportIdSeg = RouterSupport.urlDecode(segs[3]);
                if ("tables".equalsIgnoreCase(reportIdSeg)
                        || "generate".equalsIgnoreCase(reportIdSeg)
                        || "preview".equalsIgnoreCase(reportIdSeg)
                        || "render".equalsIgnoreCase(reportIdSeg)) {
                    yield false;
                }
                if (!isReportAllowedInStandalone(rt, standaloneAppId, reportIdSeg)) {
                    yield false;
                }
                if (segs.length == 4) {
                    yield isGet;
                }
                if (segs.length == 5) {
                    if (isPost && "preview".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield (isGet || isPost) && "render".equalsIgnoreCase(segs[4]);
                }
                yield segs.length == 6 && isGet && "charts".equalsIgnoreCase(segs[4]);
            }
            case "lookups" -> segs.length == 4 && "options".equalsIgnoreCase(segs[3]) && (isGet || isPost);
            case "types" -> segs.length == 5 && isPost
                    && ("validate".equalsIgnoreCase(segs[4]) || "format".equalsIgnoreCase(segs[4]));
            case "views" -> {
                if (segs.length >= 5) {
                    String viewId = UrlPathSupport.decodePathSegment(segs[3]);
                    if (!isViewAllowedInStandalone(rt, standaloneAppId, viewId)) {
                        yield false;
                    }
                }
                if (segs.length == 5) {
                    if (isGet && ("schema".equalsIgnoreCase(segs[4]) || "rows".equalsIgnoreCase(segs[4]))) {
                        yield true;
                    }
                    if (isPost && "invoke".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield !ro && isPost && "rows".equalsIgnoreCase(segs[4]);
                }
                yield segs.length == 6 && "rows".equalsIgnoreCase(segs[4]) && isBoundRowAccessAllowed(method, ro);
            }
            case "updates" -> {
                if (segs.length == 4 && isGet) {
                    String updateId = decodeUpdateId(segs[3]);
                    yield isUpdateAllowedInStandalone(rt, standaloneAppId, updateId);
                }
                if (segs.length == 5 && isPost) {
                    String updateId = decodeUpdateId(segs[3]);
                    if (!isUpdateAllowedInStandalone(rt, standaloneAppId, updateId)) {
                        yield false;
                    }
                    String leaf = segs[4].toLowerCase(java.util.Locale.ROOT);
                    if ("preview".equals(leaf)) {
                        yield true;
                    }
                    yield !ro && ("execute".equals(leaf) || "invoke".equals(leaf));
                }
                yield false;
            }
            case "datasources" -> isBoundTableRouteAllowed(rt, segs, "tables", "", method, ro, standaloneAppId);
            case "ds" -> isBoundTableRouteAllowed(rt, segs, "tables", "ds:", method, ro, standaloneAppId);
            case "programmatic" -> isBoundTableRouteAllowed(rt, segs, "tables", "prog:", method, ro, standaloneAppId);
            case "files" -> isBoundTableRouteAllowed(rt, segs, "tables", "file:", method, ro, standaloneAppId);
            case "rest" -> {
                if (segs.length == 7 && isPost
                        && "operations".equalsIgnoreCase(segs[4])
                        && "invoke".equalsIgnoreCase(segs[6])) {
                    String restId = RestDatasourceCatalog.normalizeId(UrlPathSupport.decodePathSegment(segs[3]));
                    String opName = UrlPathSupport.decodePathSegment(segs[5]);
                    yield isRestOperationAllowedInStandalone(rt, standaloneAppId, restId, opName, ro);
                }
                yield isBoundTableRouteAllowed(rt, segs, "resources", "rest:", method, ro, standaloneAppId);
            }
            default -> false;
        };
    }

    private boolean isHostedEndpointAllowedInStandalone(DatasheetRuntime rt, String fullPath, HttpMethod method, String standaloneAppId) {
        if (rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        boolean isRead = HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method);
        if (isStandaloneAppReadOnly(rt, standaloneAppId) && !isRead) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(standaloneAppId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String relativePath = fullPath.length() > "/endpoints".length()
                ? fullPath.substring("/endpoints".length())
                : "/";
        String reqMethod = method == null ? "GET" : method.name().toUpperCase(java.util.Locale.ROOT);
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        for (FormDefinition form : resolved.forms()) {
            if (form.cells() == null) {
                continue;
            }
            for (FormCell cell : form.cells()) {
                if (cell == null || cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) {
                    continue;
                }
                Map<String, Object> props = cell.widget().properties();
                if (props == null || !"CALL_ENDPOINT".equalsIgnoreCase(String.valueOf(props.getOrDefault("action", "")))) {
                    continue;
                }
                Object rawCall = props.get("endpointCall");
                if (rawCall instanceof Map<?, ?> callMap) {
                    Object rawScope = callMap.get("scope");
                    String scope = rawScope == null ? "HOSTED" : String.valueOf(rawScope);
                    if ("HOSTED".equalsIgnoreCase(scope)) {
                        Object rawTmpl = callMap.get("pathTemplate");
                        Object rawMethod = callMap.get("method");
                        String allowedMethod = rawMethod == null ? String.valueOf(props.getOrDefault("httpMethod", "*")) : String.valueOf(rawMethod);
                        if (methodMatchesStandalone(allowedMethod, reqMethod)
                                && rawTmpl != null
                                && PathTemplateMatcher.match(String.valueOf(rawTmpl), relativePath).isPresent()) {
                            return true;
                        }
                    }
                    continue;
                }
                Object rawPath = props.get("endpointPath");
                if (rawPath != null) {
                    String allowedMethod = String.valueOf(props.getOrDefault("httpMethod", "GET"));
                    String tmpl = normalizeLegacyEndpointPathToTemplate(String.valueOf(rawPath));
                    if (tmpl != null
                            && methodMatchesStandalone(allowedMethod, reqMethod)
                            && PathTemplateMatcher.match(tmpl, relativePath).isPresent()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isRestOperationAllowedInStandalone(DatasheetRuntime rt, String standaloneAppId, String restId, String opName, boolean ro) {
        if (restId == null || restId.isBlank() || opName == null || opName.isBlank()
                || rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(standaloneAppId);
        if (appOpt.isEmpty()) {
            return false;
        }
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        for (FormDefinition form : resolved.forms()) {
            if (form.cells() == null) {
                continue;
            }
            for (FormCell cell : form.cells()) {
                if (cell == null || cell.contentKind() != FormCellContentKind.WIDGET || cell.widget() == null) {
                    continue;
                }
                Map<String, Object> props = cell.widget().properties();
                if (props == null || !"CALL_ENDPOINT".equalsIgnoreCase(String.valueOf(props.getOrDefault("action", "")))) {
                    continue;
                }
                if (!(props.get("endpointCall") instanceof Map<?, ?> callMap)) {
                    continue;
                }
                Object rawScope = callMap.get("scope");
                String scope = rawScope == null ? "" : String.valueOf(rawScope);
                if (!"REST_OPERATION".equalsIgnoreCase(scope)) {
                    continue;
                }
                String callRestId = callMap.get("restId") == null ? "" : RestDatasourceCatalog.normalizeId(String.valueOf(callMap.get("restId")));
                String callOpName = callMap.get("operationName") == null ? "" : String.valueOf(callMap.get("operationName")).trim();
                if (callRestId.equalsIgnoreCase(restId) && callOpName.equalsIgnoreCase(opName)) {
                    if (!ro) {
                        return true;
                    }
                    String opMethod = null;
                    try {
                        Optional<RestActionMapping> op = rt.getRestDataService().findOperation(restId, opName);
                        if (op.isPresent()) {
                            opMethod = op.get().method();
                        }
                    } catch (Exception ignored) {
                        // Fall back to declared method in form definition
                    }
                    if (opMethod == null && callMap.get("method") != null) {
                        opMethod = String.valueOf(callMap.get("method"));
                    }
                    return "GET".equalsIgnoreCase(opMethod) || "HEAD".equalsIgnoreCase(opMethod);
                }
            }
        }
        return false;
    }

    private static boolean methodMatchesStandalone(String allowedMethod, String reqMethod) {
        if (allowedMethod == null || allowedMethod.isBlank() || "*".equals(allowedMethod.trim())) {
            return true;
        }
        return allowedMethod.trim().equalsIgnoreCase(reqMethod);
    }

    private static String normalizeLegacyEndpointPathToTemplate(String rawPath) {
        String trimmed = rawPath.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.matches("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")) {
            return null;
        }
        String withoutQuery = trimmed.split("\\?", 2)[0];
        String normalized = withoutQuery.startsWith("/") ? withoutQuery : "/endpoints/" + withoutQuery;
        if (!normalized.startsWith("/endpoints/")) {
            return null;
        }
        String relative = normalized.substring("/endpoints".length());
        return relative.replaceAll("\\{\\{([^}]+)}}", ":p");
    }

    private boolean isBoundTableRouteAllowed(DatasheetRuntime rt, 
            String[] segs, String containerSeg, String dsPrefix, HttpMethod method, boolean ro, String standaloneAppId) {
        if (segs.length < 7 || !containerSeg.equalsIgnoreCase(segs[4])) {
            return false;
        }
        String rawDsId = UrlPathSupport.decodePathSegment(segs[3]);
        String fullDsId = (!dsPrefix.isEmpty() && !rawDsId.toLowerCase(java.util.Locale.ROOT).startsWith(dsPrefix))
                ? dsPrefix + rawDsId
                : rawDsId;
        String tableName = UrlPathSupport.decodePathSegment(segs[5]);
        if (!isTableAllowedInStandalone(rt, standaloneAppId, fullDsId, tableName)) {
            return false;
        }
        String leaf = segs[6].toLowerCase(java.util.Locale.ROOT);
        if (segs.length == 7) {
            if (HttpMethod.GET.equals(method)) {
                return "schema".equals(leaf) || "rows".equals(leaf);
            }
            return !ro && HttpMethod.POST.equals(method) && "rows".equals(leaf);
        }
        return segs.length == 8 && "rows".equals(leaf) && isBoundRowAccessAllowed(method, ro);
    }

    private boolean isViewAllowedInStandalone(DatasheetRuntime rt, String appId, String viewId) {
        if (viewId == null || viewId.isBlank() || rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        String norm = viewId.trim();
        for (String v : resolved.referencedViewNames()) {
            if (v != null && v.equalsIgnoreCase(norm)) {
                return true;
            }
        }
        return isTableAllowedInStandalone(rt, appId, "views", norm);
    }

    private boolean isTableAllowedInStandalone(DatasheetRuntime rt, String appId, String datasourceId, String tableName) {
        if (datasourceId == null || tableName == null || rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        Set<String> allowed = collectStandaloneAllowedTables(rt, rt.getApplicationService().resolveApplicationForms(appOpt.get()));
        String target = canonicalTableKey(datasourceId, tableName);
        return allowed.contains(target);
    }

    private Set<String> collectStandaloneAllowedTables(DatasheetRuntime rt, ApplicationService.ResolvedApplicationForms resolved) {
        Set<String> allowed = new java.util.LinkedHashSet<>();
        for (FormDefinition form : resolved.forms()) {
            addTableKey(allowed, form.datasourceId(), form.tableName());
            if (form.writeTargets() != null) {
                for (FormWriteTarget wt : form.writeTargets()) {
                    if (wt != null) {
                        addTableKey(allowed, wt.datasourceId(), wt.tableName());
                    }
                }
            }
            if (form.cells() != null) {
                for (var cell : form.cells()) {
                    if (cell == null) {
                        continue;
                    }
                    if (cell.subform() != null) {
                        addTableKey(allowed, cell.subform().datasourceId(), cell.subform().tableName());
                    }
                    if (cell.widget() != null && cell.widget().lookup() != null) {
                        var lkp = cell.widget().lookup();
                        String tDs = (lkp.targetDatasourceId() == null || lkp.targetDatasourceId().isBlank())
                                ? form.datasourceId()
                                : lkp.targetDatasourceId();
                        addTableKey(allowed, tDs, lkp.targetTable());
                    }
                    if (cell.widget() != null && cell.widget().properties() != null) {
                        Object lkpTable = cell.widget().properties().get("lookupTableName");
                        if (lkpTable != null && !String.valueOf(lkpTable).isBlank()) {
                            Object lkpDs = cell.widget().properties().get("lookupDatasourceId");
                            String tDs = (lkpDs == null || String.valueOf(lkpDs).isBlank())
                                    ? form.datasourceId()
                                    : String.valueOf(lkpDs);
                            addTableKey(allowed, tDs, String.valueOf(lkpTable));
                        }
                    }
                }
            }
        }
        for (ReportDefinition report : resolved.reports()) {
            addTableKey(allowed, report.datasourceId(), report.tableName());
            if (report.sections() != null) {
                for (var sec : report.sections()) {
                    if (sec != null) {
                        addTableKey(allowed, sec.datasourceId(), sec.tableName());
                    }
                }
            }
            if (report.charts() != null) {
                for (var ch : report.charts()) {
                    if (ch != null) {
                        addTableKey(allowed, ch.datasourceId(), ch.tableName());
                    }
                }
            }
        }
        for (String viewName : resolved.referencedViewNames()) {
            addTableKey(allowed, "views", viewName);
        }
        // Include registered lookup targets referenced by any allowed table
        if (rt.getLookupRegistry() != null && !allowed.isEmpty()) {
            List<ColumnLookupConfig> allLookups = rt.getLookupRegistry().listAll();
            for (ColumnLookupConfig lkp : allLookups) {
                if (lkp != null && allowed.contains(canonicalTableKey(lkp.datasourceId(), lkp.tableName()))) {
                    String tDs = (lkp.targetDatasourceId() == null || lkp.targetDatasourceId().isBlank())
                            ? lkp.datasourceId()
                            : lkp.targetDatasourceId();
                    addTableKey(allowed, tDs, lkp.targetTable());
                }
            }
        }
        return allowed;
    }

    private static void addTableKey(Set<String> out, String ds, String tbl) {
        if (ds != null && !ds.isBlank() && tbl != null && !tbl.isBlank()) {
            out.add(canonicalTableKey(ds, tbl));
        }
    }

    private static String canonicalTableKey(String ds, String tbl) {
        return ds.trim().toLowerCase(java.util.Locale.ROOT) + "|" + tbl.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean isBoundRowAccessAllowed(HttpMethod method, boolean ro) {
        if (HttpMethod.GET.equals(method)) {
            return true;
        }
        return !ro && (HttpMethod.PATCH.equals(method) || HttpMethod.PUT.equals(method) || HttpMethod.DELETE.equals(method));
    }

    private boolean isStandaloneAppReadOnly(DatasheetRuntime rt, String appId) {
        if (rt.getApplicationCatalog() == null) {
            return false;
        }
        return rt.getApplicationCatalog().find(appId).map(ApplicationDefinition::isReadOnly).orElse(false);
    }

    private boolean isFormAllowedInStandalone(DatasheetRuntime rt, String appId, String requestedFormId) {
        if (rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String norm = FormDefinition.normalizeId(requestedFormId);
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        return resolved.allowedFormIds().stream().anyMatch(f -> f.equalsIgnoreCase(norm));
    }

    private boolean isReportAllowedInStandalone(DatasheetRuntime rt, String appId, String requestedReportId) {
        if (rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String norm = ReportDefinition.normalizeId(requestedReportId);
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        return resolved.allowedReportIds().stream().anyMatch(r -> r.equalsIgnoreCase(norm));
    }

    private boolean isUpdateAllowedInStandalone(DatasheetRuntime rt, String appId, String requestedUpdateId) {
        if (requestedUpdateId == null || requestedUpdateId.isBlank()
                || rt.getApplicationService() == null || rt.getApplicationCatalog() == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = rt.getApplicationCatalog().find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String norm = requestedUpdateId.trim();
        ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(appOpt.get());
        return resolved.referencedUpdateIds().stream().anyMatch(u -> u.equalsIgnoreCase(norm));
    }

    private static String decodeUpdateId(String rawSeg) {
        String decoded = UrlPathSupport.decodePathSegment(rawSeg).trim();
        if (decoded.length() >= 8 && decoded.regionMatches(true, 0, "updates/", 0, 8)) {
            decoded = decoded.substring(8).trim();
        }
        return decoded;
    }

    private void handleListApplications(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        List<Map<String, Object>> filtered = s.buildApplicationSummaries(rt).stream()
                .filter(a -> s.canReadResource(IamResourceType.APPLICATION, String.valueOf(a.get("id"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("applications", filtered));
    }

    private void handleGetStandaloneApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (s.config.standaloneAppId() == null) {
            JsonSupport.sendJson(ctx, 200, Map.of("standaloneMode", false));
            return;
        }
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        try {
            ApplicationDefinition app = rt.getApplicationService().getApplication(s.config.standaloneAppId());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("standaloneMode", true);
            out.put("standaloneAppId", app.id());
            out.put("application", s.toApplicationSummary(rt, app));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleGetApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.READ);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        rt.getApplicationService().findApplication(id).ifPresentOrElse(
                app -> JsonSupport.sendJsonWithEtag(ctx, 200, s.toApplicationSummary(rt, app), "no-cache"),
                () -> JsonSupport.sendError(ctx, 404, "Application not found: " + id));
    }

    private void handleCreateApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(body, ApplicationDefinition.class);
            if (rt.getApplicationService().findApplication(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Application already exists: " + incoming.id());
                return;
            }
            ApplicationDefinition saved = rt.getApplicationService().saveApplication(incoming);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toApplicationSummary(rt, saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "application", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            Optional<ApplicationDefinition> existingOpt = rt.getApplicationService().findApplication(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingOpt
                        .map(app -> HttpEtagSupport.strongEtagForJson(s.toApplicationSummary(rt, app)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "application '" + id + "'")) {
                    return;
                }
            }
            ApplicationDefinition existing = existingOpt.orElseGet(() -> rt.getApplicationService().getApplication(id));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode merged = JsonSupport.MAPPER.valueToTree(existing);
            if (body.isObject()) {
                for (Map.Entry<String, JsonNode> entry : body.properties()) {
                    if (!"newId".equals(entry.getKey()) && !"newName".equals(entry.getKey())) {
                        merged.set(entry.getKey(), entry.getValue());
                    }
                }
            }
            merged.put("id", existing.id());
            ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ApplicationDefinition.class);
            ApplicationDefinition saved = rt.getApplicationService().saveApplication(incoming);
            String newId = RouterSupport.firstText(body, "newId");
            if (newId != null && !ApplicationDefinition.normalizeId(newId).equals(saved.id())) {
                String oldAppId = saved.id();
                saved = rt.getApplicationService().renameApplication(oldAppId, newId);
                s.iamService.renameResourcePermissions(rt.getId(), IamResourceType.APPLICATION, oldAppId, saved.id());
            }
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> summary = s.toApplicationSummary(rt, saved);
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "application", summary));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRenameApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, oldId, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            ApplicationDefinition renamed = rt.getApplicationService().renameApplication(oldId, newId);
            s.iamService.renameResourcePermissions(rt.getId(), IamResourceType.APPLICATION, oldId, renamed.id());
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_RENAMED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", ApplicationDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "application", s.toApplicationSummary(rt, renamed)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, sourceId, IamAction.READ);
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String newName = RouterSupport.firstText(body, "name", "newName");
            ApplicationDefinition duplicated = rt.getApplicationService().duplicateApplication(sourceId, newId, newName);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, duplicated.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "application", s.toApplicationSummary(rt, duplicated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = rt.getApplicationService().findApplication(id)
                        .map(app -> HttpEtagSupport.strongEtagForJson(s.toApplicationSummary(rt, app)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "application '" + id + "'")) {
                    return;
                }
            }
            if (!rt.getApplicationService().deleteApplication(id)) {
                JsonSupport.sendError(ctx, 404, "Application not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.APPLICATION, ApplicationDefinition.normalizeId(id));
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_DELETED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ApplicationDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", ApplicationDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetAppIcon(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ApplicationDefinition app = rt.getApplicationService().getApplication(id);
            String effectiveUri = app.icon();
            if (effectiveUri == null && "auto".equalsIgnoreCase(ctx.queryParams().get("fallback"))) {
                effectiveUri = ApplicationIconSupport.generateIcon(
                        app.id(), app.name(), app.description(), null).dataUri();
            }
            if (effectiveUri == null || effectiveUri.isBlank()) {
                JsonSupport.sendError(ctx, 404, "Application '" + app.id() + "' has no icon");
                return;
            }
            ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(effectiveUri);
            String format = Optional.ofNullable(ctx.queryParams().get("format")).orElse("").trim().toLowerCase(java.util.Locale.ROOT);
            byte[] outBytes;
            String outMime;
            String etagSuffix;
            if ("png".equals(format)) {
                int size = ApplicationIconSupport.DEFAULT_PNG_SIZE;
                String rawSize = ctx.queryParams().get("size");
                if (rawSize != null && !rawSize.isBlank()) {
                    try {
                        size = Integer.parseInt(rawSize.trim());
                    } catch (NumberFormatException e) {
                        JsonSupport.sendError(ctx, 400, "Invalid icon PNG size: " + rawSize);
                        return;
                    }
                }
                int clamped = Math.clamp(size, 16, 1024);
                etagSuffix = "-png-" + clamped;
                String etag = "\"" + ApplicationIconSupport.shortHash(effectiveUri) + etagSuffix + "\"";
                if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                    return;
                }
                Optional<byte[]> pngOpt = ApplicationIconSupport.rasterizeToPng(effectiveUri, clamped);
                if (pngOpt.isEmpty()) {
                    JsonSupport.sendError(ctx, 400,
                            "Unable to convert stored icon format (" + parsed.mimeType() + ") to PNG");
                    return;
                }
                outBytes = pngOpt.get();
                outMime = ApplicationIconSupport.MIME_PNG;
            } else if ("ico".equals(format)) {
                etagSuffix = "-ico";
                String etag = "\"" + ApplicationIconSupport.shortHash(effectiveUri) + etagSuffix + "\"";
                if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                    return;
                }
                Optional<byte[]> icoOpt = ApplicationIconSupport.rasterizeToIco(effectiveUri);
                if (icoOpt.isEmpty()) {
                    JsonSupport.sendError(ctx, 400,
                            "Unable to convert stored icon format (" + parsed.mimeType() + ") to ICO");
                    return;
                }
                outBytes = icoOpt.get();
                outMime = ApplicationIconSupport.MIME_ICO;
            } else {
                etagSuffix = "";
                String etag = "\"" + ApplicationIconSupport.shortHash(effectiveUri) + etagSuffix + "\"";
                if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                    return;
                }
                outBytes = parsed.bytes();
                outMime = parsed.mimeType();
            }

            var resp = ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", outMime)
                    .putHeader("X-Content-Type-Options", "nosniff")
                    .putHeader("Cache-Control", "no-cache")
                    .putHeader("ETag", "\"" + ApplicationIconSupport.shortHash(effectiveUri) + etagSuffix + "\"");
            if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(outMime)) {
                resp.putHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
            }
            resp.end(Buffer.buffer(outBytes));
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        }
    }

    private void handleUploadAppIcon(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireAdmin();
            rt.getApplicationService().getApplication(id);
            String contentType = Optional.ofNullable(ctx.request().getHeader("Content-Type")).orElse("").trim();
            String lowerCt = contentType.toLowerCase(java.util.Locale.ROOT);
            String dataUri;
            if (lowerCt.startsWith("image/") || lowerCt.startsWith("application/octet-stream")) {
                Buffer buf = ctx.body().buffer();
                byte[] rawBytes = buf == null ? new byte[0] : buf.getBytes();
                dataUri = ApplicationIconSupport.fromRawBytes(rawBytes, contentType).dataUri();
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                String rawIcon = RouterSupport.textOrNull(body, "icon");
                String dataBase64 = RouterSupport.textOrNull(body, "dataBase64");
                if (rawIcon != null && !rawIcon.isBlank()) {
                    dataUri = ApplicationIconSupport.normalizeAndValidateIconDataUri(rawIcon);
                } else if (dataBase64 != null && !dataBase64.isBlank()) {
                    byte[] rawBytes = Base64.getMimeDecoder().decode(dataBase64.trim());
                    String mimeType = RouterSupport.firstText(body, "mimeType", "contentType");
                    dataUri = ApplicationIconSupport.fromRawBytes(rawBytes, mimeType).dataUri();
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected binary image/* body or JSON containing 'icon' or 'dataBase64'");
                    return;
                }
            }
            ApplicationDefinition updated = rt.getApplicationService().setApplicationIcon(id, dataUri);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "application", s.toApplicationSummary(rt, updated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateAppIcon(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ApplicationIconSupport.IconSpec spec = parseIconSpec(body);
            boolean apply = !body.has("apply") || body.path("apply").asBoolean(true);
            ApplicationIconSupport.GeneratedIcon generated = rt.getApplicationService().generateApplicationIcon(id, spec, apply);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", apply ? "generated" : "preview");
            out.put("icon", generated.dataUri());
            out.put("mimeType", generated.mimeType());
            out.put("sizeBytes", generated.bytes().length);
            out.put("spec", generated.resolvedSpec());
            if (apply) {
                ApplicationDefinition updated = rt.getApplicationService().getApplication(id);
                rt.persist();
                if (s.eventBus != null) {
                    s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
                }
                out.put("application", s.toApplicationSummary(rt, updated));
            }
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateAppIconPreview(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String appId = RouterSupport.firstText(body, "id", "appId");
            String name = RouterSupport.textOrNull(body, "name");
            String desc = RouterSupport.textOrNull(body, "description");
            ApplicationIconSupport.IconSpec spec = parseIconSpec(body);
            ApplicationIconSupport.GeneratedIcon generated = ApplicationIconSupport.generateIcon(appId, name, desc, spec);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "icon", generated.dataUri(),
                    "mimeType", generated.mimeType(),
                    "sizeBytes", generated.bytes().length,
                    "spec", generated.resolvedSpec()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteAppIcon(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            ApplicationDefinition updated = rt.getApplicationService().clearApplicationIcon(id);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "application", s.toApplicationSummary(rt, updated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        }
    }

    private ApplicationIconSupport.IconSpec parseIconSpec(JsonNode body) {
        if (body == null || body.isNull() || !body.isObject()) {
            return null;
        }
        return new ApplicationIconSupport.IconSpec(
                RouterSupport.textOrNull(body, "style"),
                RouterSupport.textOrNull(body, "shape"),
                RouterSupport.textOrNull(body, "symbol"),
                RouterSupport.textOrNull(body, "initials"),
                RouterSupport.textOrNull(body, "primaryColor"),
                RouterSupport.textOrNull(body, "secondaryColor"),
                RouterSupport.textOrNull(body, "seed"));
    }

    private void handleGetApplicationRuntime(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.READ);
            ApplicationDefinition app = rt.getApplicationService().getApplication(id);
            ApplicationService.ResolvedApplicationForms resolved = rt.getApplicationService().resolveApplicationForms(app);
            List<Map<String, Object>> views = new ArrayList<>();
            for (String viewName : resolved.referencedViewNames()) {
                if (s.canReadResource(IamResourceType.VIEW, viewName)
                        || s.iamService.hasTablePermission(s.iamService.currentPrincipalOrDefault(), "views", viewName, "read")) {
                    rt.getDerivedCatalog().findEntry(viewName)
                            .ifPresent(entry -> views.add(DerivedDatasourceCatalog.summaryMap(entry)));
                }
            }
            List<Map<String, Object>> updates = new ArrayList<>();
            if (rt.getUpdateCatalog() != null && rt.getUpdateService() != null) {
                for (String updateId : resolved.referencedUpdateIds()) {
                    if (s.canReadResource(IamResourceType.UPDATE, updateId)) {
                        rt.getUpdateCatalog().findEntry(updateId)
                                .ifPresent(entry -> updates.add(rt.getUpdateService().summaryMap(entry)));
                    }
                }
            }
            List<FormDefinition> visibleForms = resolved.forms().stream()
                    .filter(f -> s.canReadResource(IamResourceType.FORM, f.id()))
                    .toList();
            List<ReportDefinition> visibleReports = resolved.reports().stream()
                    .filter(r -> s.canReadResource(IamResourceType.REPORT, r.id()))
                    .toList();
            boolean effectiveReadOnly = app.isReadOnly()
                    || (s.iamService.isAuthEnabled() && !s.iamService.hasResourcePermission(
                            s.iamService.currentPrincipalOrDefault(), IamResourceType.APPLICATION, app.id(), IamAction.WRITE));
            List<DatasheetTypeDefinition> types = rt.getTypeService() != null ? rt.getTypeService().listAllTypes() : List.of();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("cellId", s.config.cellId());
            out.put("standaloneMode", s.config.standaloneAppId() != null);
            if (s.config.standaloneAppId() != null) {
                out.put("standaloneAppId", s.config.standaloneAppId());
            }
            out.put("application", s.toApplicationSummary(rt, app));
            out.put("effectiveReadOnly", effectiveReadOnly);
            out.put("homeFormId", app.homeFormId());
            out.put("navigableFormIds", resolved.navigableFormIds().stream().filter(fid -> s.canReadResource(IamResourceType.FORM, fid)).toList());
            out.put("allowedFormIds", resolved.allowedFormIds().stream().filter(fid -> s.canReadResource(IamResourceType.FORM, fid)).toList());
            out.put("forms", visibleForms);
            out.put("navigableReportIds", resolved.navigableReportIds().stream().filter(rid -> s.canReadResource(IamResourceType.REPORT, rid)).toList());
            out.put("allowedReportIds", resolved.allowedReportIds().stream().filter(rid -> s.canReadResource(IamResourceType.REPORT, rid)).toList());
            out.put("reports", visibleReports.stream().map(r -> s.toReportSummary(rt, r)).toList());
            out.put("allowedUpdateIds", updates.stream().map(u -> String.valueOf(u.get("id"))).toList());
            out.put("updates", updates);
            out.put("views", views);
            out.put("types", types);
            out.put("datasheetTypes", types);
            out.put("iam", s.iamService.statusSummary(s.iamService.currentPrincipalOrDefault()));
            JsonSupport.sendJsonWithEtag(ctx, 200, out, "no-cache", "Authorization");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleReleaseApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            String rawBody = ctx.body() != null ? ctx.body().asString() : null;
            JsonNode body = (rawBody != null && !rawBody.isBlank())
                    ? JsonSupport.MAPPER.readTree(rawBody)
                    : JsonSupport.MAPPER.createObjectNode();
            String bump = RouterSupport.firstText(body, "bump", "level");
            String explicitVersion = RouterSupport.textOrNull(body, "version");
            String notes = RouterSupport.textOrNull(body, "notes");
            String channel = RouterSupport.textOrNull(body, "channel");
            String target = RouterSupport.textOrNull(body, "target");
            boolean forceBump = body.path("forceBump").asBoolean(false);
            boolean pinCode = body.path("pinCode").asBoolean(false);

            ApplicationService.ReleaseResult res = rt.getApplicationService().releaseApplication(
                    id, bump, explicitVersion, notes, channel, target, forceBump);
            String codeCommitHash = null;
            if (pinCode && rt.getCodeWorkspaceManager() != null) {
                codeCommitHash = rt.getCodeWorkspaceManager()
                        .commitSnapshotIfDirty("Release " + res.version())
                        .orElse(null);
            }
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, res.application().id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "released");
            out.put("previousVersion", res.previousVersion());
            out.put("version", res.version());
            out.put("versionBumped", res.versionBumped());
            out.put("release", res.release());
            if (codeCommitHash != null && !codeCommitHash.isBlank()) {
                out.put("codeCommitHash", codeCommitHash);
            }
            out.put("application", s.toApplicationSummary(rt, res.application()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListAppReleases(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.READ);
            ApplicationDefinition app = rt.getApplicationService().getApplication(id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("applicationId", app.id());
            out.put("version", app.version());
            out.put("versionBumpMode", app.effectiveVersionBumpMode());
            out.put("lastReleasedVersion", app.lastReleasedVersion());
            out.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                    app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
            out.put("releases", app.releases());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private record ExportRequestParams(boolean redactSecrets, String bump, String notes, boolean forceBump) {
    }

    private static ExportRequestParams parseExportRequestParams(RoutingContext ctx) throws Exception {
        boolean redactSecrets = !"false".equalsIgnoreCase(ctx.queryParams().get("redactSecrets"));
        String bump = ctx.queryParams().get("bump");
        String notes = ctx.queryParams().get("notes");
        boolean forceBump = "true".equalsIgnoreCase(ctx.queryParams().get("forceBump"));
        String rawBody = ctx.body() != null ? ctx.body().asString() : null;
        if (rawBody != null && !rawBody.isBlank()) {
            JsonNode body = JsonSupport.MAPPER.readTree(rawBody);
            if (body.isObject()) {
                if (body.has("redactSecrets")) {
                    redactSecrets = body.path("redactSecrets").asBoolean(redactSecrets);
                }
                if (bump == null || bump.isBlank()) {
                    bump = RouterSupport.textOrNull(body, "bump");
                }
                if (notes == null || notes.isBlank()) {
                    notes = RouterSupport.textOrNull(body, "notes");
                }
                if (body.has("forceBump")) {
                    forceBump = body.path("forceBump").asBoolean(forceBump);
                }
            }
        }
        return new ExportRequestParams(redactSecrets, bump, notes, forceBump);
    }

    private void sendApplicationPackageResponse(
            RoutingContext ctx,
            DatasheetRuntime rt,
            String fileName,
            byte[] zipBytes,
            String version,
            ApplicationService.ReleaseResult release) {
        if (release != null && s.eventBus != null) {
            s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, release.application().id());
        }
        boolean bumped = release != null && release.versionBumped();
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/zip")
                .putHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .putHeader("X-Application-Version", version != null ? version : "")
                .putHeader("X-Application-Version-Bumped", Boolean.toString(bumped));
        HttpEtagSupport.appendExposeHeaders(ctx,
                "Content-Disposition", "X-Application-Version", "X-Application-Version-Bumped", "ETag", "Mcp-Session-Id");
        ctx.response().end(Buffer.buffer(zipBytes));
    }

    private void handleExportAppBundle(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationPackageService() == null || rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            ExportRequestParams params = parseExportRequestParams(ctx);
            ApplicationPackageService.BundlePackage pkg = rt.getApplicationPackageService().exportBundleZip(
                    id, params.redactSecrets(), params.bump(), params.notes(), params.forceBump());
            sendApplicationPackageResponse(
                    ctx, rt, pkg.fileName(), pkg.zipBytes(),
                    pkg.manifest().application().version(), pkg.release());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExportAppStandalone(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationPackageService() == null || rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            ExportRequestParams params = parseExportRequestParams(ctx);
            ApplicationPackageService.StandalonePackage pkg = rt.getApplicationPackageService().exportStandaloneZip(
                    id, params.redactSecrets(), params.bump(), params.notes(), params.forceBump());
            sendApplicationPackageResponse(
                    ctx, rt, pkg.fileName(), pkg.zipBytes(),
                    pkg.manifest().application().version(), pkg.release());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployApplication(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationPackageService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        try {
            s.iamService.requireAdmin();
            String contentType = Optional.ofNullable(ctx.request().getHeader("Content-Type")).orElse("").toLowerCase(java.util.Locale.ROOT);
            boolean isBinaryZip = contentType.contains("application/zip")
                    || contentType.contains("application/octet-stream");

            Map<String, Object> result;
            if (isBinaryZip) {
                Buffer buf = ctx.body().buffer();
                byte[] zipBytes = buf == null ? new byte[0] : buf.getBytes();
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        ctx.queryParams().get("mode"),
                        ctx.queryParams().get("appId"),
                        ctx.queryParams().get("targetDatasheetId"),
                        "true".equalsIgnoreCase(ctx.queryParams().get("overwrite")),
                        "true".equalsIgnoreCase(ctx.queryParams().get("activate")));
                result = rt.getApplicationPackageService().deployBundle(zipBytes, options);
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        RouterSupport.firstText(body, "mode"),
                        RouterSupport.firstText(body, "appId", "appIdOverride"),
                        RouterSupport.firstText(body, "targetDatasheetId"),
                        body.path("overwrite").asBoolean(false),
                        body.path("activate").asBoolean(false));
                String bundleBase64 = RouterSupport.textOrNull(body, "bundleBase64");
                String bundlePath = RouterSupport.textOrNull(body, "bundlePath");
                if (bundleBase64 != null && !bundleBase64.isBlank()) {
                    byte[] zipBytes = Base64.getDecoder().decode(bundleBase64.trim());
                    result = rt.getApplicationPackageService().deployBundle(zipBytes, options);
                } else if (bundlePath != null && !bundlePath.isBlank()) {
                    result = rt.getApplicationPackageService().deployBundleFile(Path.of(bundlePath.trim()), options);
                } else if (body.has("application") && body.get("application").isObject()) {
                    ApplicationDefinition app = JsonSupport.MAPPER.treeToValue(body.get("application"), ApplicationDefinition.class);
                    List<FormDefinition> forms = (body.has("forms") && body.get("forms").isArray())
                            ? JsonSupport.MAPPER.convertValue(body.get("forms"), new TypeReference<>() {})
                            : List.of();
                    List<ReportDefinition> reports = (body.has("reports") && body.get("reports").isArray())
                            ? JsonSupport.MAPPER.convertValue(body.get("reports"), new TypeReference<>() {})
                            : List.of();
                    result = rt.getApplicationPackageService().deployInline(app, forms, reports, options);
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected application/zip body or JSON containing bundleBase64, bundlePath, or application");
                    return;
                }
            }

            if (s.eventBus != null) {
                Object appObj = result.get("application");
                String deployedId = appObj instanceof ApplicationDefinition a ? a.id() : "";
                s.eventBus.publishForDatasheet(
                        String.valueOf(result.getOrDefault("datasheetId", rt.getId())),
                        "APP_DEPLOYED",
                        ApplicationSchemas.APPLICATIONS_DATASOURCE_ID,
                        deployedId);
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployApplicationRemote(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationPackageService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, id, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetCellUrl = RouterSupport.firstText(body, "targetCellUrl", "baseUrl");
            if (targetCellUrl == null || targetCellUrl.isBlank()) {
                String peerCellId = RouterSupport.firstText(body, "peerCellId", "cellId");
                if (peerCellId != null && !peerCellId.isBlank()) {
                    targetCellUrl = rt.getCellRegistry().resolveBaseUrl(peerCellId.trim())
                            .orElseThrow(() -> new IllegalArgumentException("Unknown peer Cell: " + peerCellId));
                }
            }
            if (targetCellUrl == null || targetCellUrl.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Either 'targetCellUrl' or 'peerCellId' is required");
                return;
            }
            String bearerToken = RouterSupport.firstText(body, "bearerToken", "token");
            boolean redactSecrets = !body.has("redactSecrets") || body.path("redactSecrets").asBoolean(true);
            String bump = RouterSupport.firstText(body, "bump", "level");
            String notes = RouterSupport.textOrNull(body, "notes");
            boolean forceBump = body.path("forceBump").asBoolean(false);
            ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                    RouterSupport.firstText(body, "mode"),
                    RouterSupport.firstText(body, "appId", "appIdOverride"),
                    RouterSupport.firstText(body, "targetDatasheetId"),
                    body.path("overwrite").asBoolean(false),
                    body.path("activate").asBoolean(true));
            Map<String, Object> result = rt.getApplicationPackageService().deployToRemoteCell(
                    id, targetCellUrl, bearerToken, options, redactSecrets, bump, notes, forceBump);
            if (result.containsKey("release")) {
                if (s.eventBus != null) {
                    s.eventBus.publishForDatasheet(rt.getId(), "APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID,
                            ApplicationDefinition.normalizeId(id));
                }
                result.put("sourceApplication", s.toApplicationSummary(rt, rt.getApplicationService().getApplication(id)));
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleListAppCatalogTables(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", ApplicationSchemas.catalogTables()));
    }

    private void handleAppCatalogSchema(RoutingContext ctx, DatasheetRuntime rt) {
        s.handleVirtualSchema(ctx, rt, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListAppCatalogRows(RoutingContext ctx, DatasheetRuntime rt) {
        s.handleVirtualRows(ctx, rt, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertAppCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedInsert(ctx, rt, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateAppCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteAppCatalogRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedDelete(ctx, rt, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerAppTables(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getApplicationService() == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        try {
            s.iamService.requireResourcePermission(IamResourceType.APPLICATION, ctx.pathParam("id"), IamAction.READ);
            JsonSupport.sendJson(ctx, 200, Map.of("tables", rt.getApplicationService().listTables(dsId)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerAppSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualSchema(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleListPerAppRows(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        s.handleVirtualRows(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerAppRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerAppRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerAppRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }
}
