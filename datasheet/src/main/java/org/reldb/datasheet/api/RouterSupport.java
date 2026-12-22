package org.reldb.datasheet.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Handler;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.CorsHandler;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.FrontendSessionTracker;
import org.reldb.datasheet.app.ApplicationCatalog;
import org.reldb.datasheet.app.ApplicationDefinition;
import org.reldb.datasheet.app.ApplicationIconSupport;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationSchemas;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.app.ApplicationVersionSupport;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.debug.CodeDebugService;
import org.reldb.datasheet.store.DatasourceRenameRecord;
import org.reldb.datasheet.store.DatasourceRenamedException;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.MissingViewParametersException;
import org.reldb.datasheet.endpoint.EndpointDispatcher;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.erd.ErdExportService;
import org.reldb.datasheet.erd.ErdService;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.RowPrecondition;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.file.FileDatasourceConfig;
import org.reldb.datasheet.form.FormCatalog;
import org.reldb.datasheet.form.FormCodeBehindService;
import org.reldb.datasheet.form.FormDefinition;
import org.reldb.datasheet.form.FormSchemas;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormViewWriteService;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamContext;
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.iam.UnauthorizedException;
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
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.report.ReportCatalog;
import org.reldb.datasheet.report.ReportCodeBehindService;
import org.reldb.datasheet.report.ReportDefinition;
import org.reldb.datasheet.report.ReportExportService;
import org.reldb.datasheet.report.ReportSchemas;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.resource.RemoteRejectionException;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.stream.GridEventBus;
import org.reldb.datasheet.stream.RowEditingRegistry;
import org.reldb.datasheet.system.SystemSchemas;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.MissingUpdateParametersException;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;
import org.reldb.datasheet.sdk.CellResponse;
import org.reldb.datasheet.sdk.CellUri;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import com.fasterxml.jackson.core.JsonProcessingException;

/**
 * Shared service registry, security middleware, exception mapping, and grid CRUD helpers
 * used across all decomposed {@link org.reldb.datasheet.api.routes.RouteModule} classes.
 */
@Slf4j
@RequiredArgsConstructor
public class RouterSupport implements AutoCloseable {

    public static final String CTX_PRINCIPAL = "iamPrincipal";
    public static final String CTX_TOKEN = "iamToken";

    public final CellConfig config;
    public final DatasourceCatalog catalog;
    public final RestDatasourceCatalog restCatalog;
    public final ExternalDsCatalog externalDsCatalog;
    public final DerivedDatasourceCatalog derivedCatalog;
    public final SchemaIntrospector introspector;
    public final JdbcDataService dataService;
    public final RestDataService restDataService;
    public final ExternalDsDataService externalDsDataService;
    public final DerivedDataService derivedDataService;
    public final ExposedResourceService exposedResourceService;
    public final DataProviderRegistry providerRegistry;
    public final GitRepositoryManager gitManager;
    public final HookRegistry hookRegistry;
    public final LogicExecutor logicExecutor;
    public final GuardedMutationService mutationService;
    public final EndpointRegistry endpointRegistry;
    public final EndpointDispatcher endpointDispatcher;
    public final GitEndpointManifestLoader manifestLoader;
    public final CellRegistry cellRegistry;
    public final PeerCellClient peerClient;
    public final TransactionCoordinator txCoordinator;
    public final DatasheetManager datasheetManager;
    public final McpServerService mcpService;
    public final GridEventBus eventBus;
    public final IamService iamService;
    public final GitArtifactService artifactService;
    public final WorkerPoolRegistry workerPool;
    @Setter
    public volatile LiquibaseMigrationService migrationService;
    @Setter
    public volatile LookupRegistry lookupRegistry;
    @Setter
    public volatile LookupService lookupService;
    @Setter
    public volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    public volatile ProgrammaticDataService programmaticDataService;
    @Setter
    public volatile FileDatasourceCatalog fileCatalog;
    @Setter
    public volatile FileDataService fileDataService;
    @Setter
    public volatile FormCatalog formCatalog;
    @Setter
    public volatile FormService formService;
    @Setter
    public volatile ApplicationCatalog applicationCatalog;
    @Setter
    public volatile ApplicationService applicationService;
    @Setter
    public volatile ApplicationPackageService applicationPackageService;
    @Setter
    public volatile DatasheetBackupService datasheetBackupService;
    @Setter
    public volatile ReportCatalog reportCatalog;
    @Setter
    public volatile ReportService reportService;
    @Setter
    public volatile ReportExportService reportExportService;
    public volatile ReportCodeBehindService reportCodeBehindService;
    @Setter
    public volatile ErdService erdService;
    @Setter
    public volatile ErdExportService erdExportService;
    @Setter
    public volatile DatabaseMigratorService databaseMigratorService;
    public record StaticAssetEtagEntry(long mtimeMillis, String etag) {
    }

    public volatile byte[] cachedPlotlyJs;
    public volatile String cachedPlotlyEtag;
    @Setter
    public volatile FormCodeBehindService formCodeBehindService;
    @Setter
    public volatile FormViewWriteService formViewWriteService;
    @Setter
    public volatile SubformQueryService subformQueryService;
    @Setter
    public volatile DatasheetTypeService typeService;
    @Setter
    public volatile SqlSessionManager sqlSessionManager;
    @Setter
    public volatile FrontendSessionTracker frontendTracker;
    @Setter
    public volatile CodeWorkspaceManager codeWorkspaceManager;
    @Setter
    public volatile CodeDebugService codeDebugService;
    @Setter
    public volatile UpdateCatalog updateCatalog;
    @Setter
    public volatile UpdateService updateService;
    @Setter
    public volatile RowEditingRegistry rowEditingRegistry;

    public volatile McpHttpTransport mcpHttp;
    public volatile String cachedAppPlayerHtml;
    public final Set<String> staticAssetExistsCache = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public final Set<String> staticAssetMissingCache = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public final java.util.concurrent.ConcurrentHashMap<String, StaticAssetEtagEntry> staticAssetEtagCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final Set<String> RESERVED_VIEW_QUERY_PARAMS = Set.of(
            "limit", "offset", "cursor", "sortBy", "sortDir", "filter", "filterColumn", "includeTotal", "format", "token");

    public static String pathParam(RoutingContext ctx, String name) {
        return ctx.pathParam(name);
    }

    public static List<Object> safeParamsList(Map<String, Object> body) {
        if (body == null) {
            return List.of();
        }
        Object raw = body.get("params");
        if (raw instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return List.of();
    }

    public static void addSecurityHeaders(RoutingContext ctx) {
        HttpServerResponse resp = ctx.response();
        resp.putHeader("X-Content-Type-Options", "nosniff");
        resp.putHeader("Referrer-Policy", "no-referrer");
        resp.putHeader("X-Frame-Options", "SAMEORIGIN");
        ctx.next();
    }

    public CorsHandler buildCorsHandler() {
        CorsHandler cors = CorsHandler.create()
                .allowedMethods(Set.of(
                        HttpMethod.GET, HttpMethod.HEAD, HttpMethod.POST, HttpMethod.PUT,
                        HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.OPTIONS))
                .allowedHeaders(Set.of(
                        "Content-Type", "Authorization", "X-Datasheet-Tx", "X-API-Key", "X-Datasheet-Csrf",
                        "Accept", "If-None-Match", "If-Match",
                        "Mcp-Session-Id", "MCP-Protocol-Version", "Last-Event-ID",
                        "X-Plugin-Artifact", "X-Cell-Api-Url"))
                .exposedHeader("Mcp-Session-Id")
                .exposedHeader("ETag");
        boolean allowAll = false;
        String rawConfigured = config.corsOrigins();
        if (rawConfigured != null && !rawConfigured.isBlank()) {
            for (String origin : rawConfigured.split(",")) {
                if (origin.isBlank()) {
                    continue;
                }
                String trimmed = origin.trim();
                if ("*".equals(trimmed)) {
                    allowAll = true;
                } else {
                    cors.addOrigin(trimmed);
                }
            }
        }
        if (allowAll) {
            cors.addOrigin("*");
        } else {
            cors.addRelativeOrigin("^https?://(localhost|127\\.0\\.0\\.1|\\[::1\\])(:\\d+)?$");
        }
        return cors;
    }

    public String loadAppPlayerHtml() throws IOException {
        String cached = cachedAppPlayerHtml;
        if (cached != null) {
            return cached;
        }
        String resourcePath = "webroot/app.html";
        try (InputStream in = RouterSupport.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                return null;
            }
            String html = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            cachedAppPlayerHtml = html;
            return html;
        }
    }

    public static boolean isControlPlaneDatasource(String datasourceId) {
        if (datasourceId == null || datasourceId.isBlank()) {
            return false;
        }
        String lower = datasourceId.trim().toLowerCase(java.util.Locale.ROOT);
        return SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(lower)
                || FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(lower)
                || lower.startsWith(FormSchemas.FORM_PREFIX)
                || ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(lower)
                || lower.startsWith(ApplicationSchemas.APP_PREFIX)
                || ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(lower)
                || lower.startsWith(ReportSchemas.REPORT_PREFIX);
    }

    public boolean isStaticWebrootAssetCached(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.isBlank() || normalizedPath.contains("..")) {
            return false;
        }
        if (staticAssetExistsCache.contains(normalizedPath)) {
            return true;
        }
        if (staticAssetMissingCache.contains(normalizedPath)) {
            return false;
        }
        boolean exists = isStaticWebrootAsset(normalizedPath);
        if (exists) {
            if (staticAssetExistsCache.size() < 4096) {
                staticAssetExistsCache.add(normalizedPath);
            }
        } else {
            if (staticAssetMissingCache.size() < 4096) {
                staticAssetMissingCache.add(normalizedPath);
            }
        }
        return exists;
    }

    @Override
    public void close() {
        McpHttpTransport transport = this.mcpHttp;
        if (transport instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("Error closing MCP HTTP transport", e);
            }
        }
    }


    public void authenticateRequest(RoutingContext ctx) {
        if (iamService == null) {
            ctx.next();
            return;
        }
        String token = extractBearerToken(ctx);
        String sessionCookie = extractSessionCookie(ctx);
        try {
            IamPrincipal principal = iamService.authenticateRequest(token, sessionCookie);
            if ("session".equals(principal.authMethod()) && isMutatingMethod(ctx.request().method())
                    && isCsrfBlocked(ctx)) {
                JsonSupport.sendError(ctx, 403, "Forbidden: CSRF validation failed for cookie-authenticated request");
                return;
            }
            String forwardingToken = (token != null && !token.isBlank() && !token.startsWith(IamService.API_TOKEN_PREFIX))
                    ? token
                    : iamService.mintInternalForwardingToken(principal);
            ctx.put(CTX_PRINCIPAL, principal);
            ctx.put(CTX_TOKEN, forwardingToken);
            ctx.next();
        } catch (UnauthorizedException e) {
            ctx.response().putHeader("WWW-Authenticate", "Bearer");
            JsonSupport.sendError(ctx, 401, e.getMessage());
        }
    }

    public static String extractSessionCookie(RoutingContext ctx) {
        var cookie = ctx.request().getCookie(IamService.SESSION_COOKIE_NAME);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank()) {
            return null;
        }
        return cookie.getValue().trim();
    }

    private static boolean isMutatingMethod(HttpMethod method) {
        return HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method)
                || HttpMethod.PATCH.equals(method) || HttpMethod.DELETE.equals(method);
    }

    public static boolean isCsrfBlocked(RoutingContext ctx) {
        if ("1".equals(ctx.request().getHeader("X-Datasheet-Csrf"))) {
            return false;
        }
        String origin = ctx.request().getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            if ("null".equalsIgnoreCase(origin.trim())) {
                return true;
            }
            return isCrossOriginHeader(ctx, origin.trim());
        }
        String referer = ctx.request().getHeader("Referer");
        if (referer != null && !referer.isBlank()) {
            return isCrossOriginHeader(ctx, referer.trim());
        }
        return true;
    }

    private static boolean isCrossOriginHeader(RoutingContext ctx, String headerUrl) {
        try {
            java.net.URI uri = java.net.URI.create(headerUrl);
            String host = uri.getHost();
            String reqHost = ctx.request().authority() != null ? ctx.request().authority().host() : null;
            return host == null || !host.equalsIgnoreCase(reqHost);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean canReadDatasource(String datasourceId) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return true;
        }
        IamPrincipal p = iamService.currentPrincipalOrDefault();
        return iamService.hasAnyDatasourceReadAccess(p, datasourceId, List.of());
    }

    public boolean canReadResource(IamResourceType type, String resourceId) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return true;
        }
        return iamService.hasResourcePermission(iamService.currentPrincipalOrDefault(), type, resourceId, IamAction.READ);
    }

    public Handler<RoutingContext> blocking(Handler<RoutingContext> delegate) {
        return ctx -> {
            IamPrincipal principal = ctx.get(CTX_PRINCIPAL);
            String token = ctx.get(CTX_TOKEN);
            if (principal != null) {
                IamContext.set(principal, token);
            }
            try {
                delegate.handle(ctx);
            } catch (UnauthorizedException ue) {
                if (!ctx.response().ended()) {
                    ctx.response().putHeader("WWW-Authenticate", "Bearer");
                    JsonSupport.sendError(ctx, 401, ue.getMessage());
                }
            } catch (SecurityException se) {
                if (!ctx.response().ended()) {
                    JsonSupport.sendError(ctx, 403, se.getMessage());
                }
            } catch (PreconditionFailedException pfe) {
                if (!ctx.response().ended()) {
                    HttpEtagSupport.sendPreconditionFailed(
                            ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
                }
            } catch (DatasourceRenamedException dre) {
                if (!ctx.response().ended()) {
                    sendDatasourceRenamedAdvice(ctx, dre.getRenameRecord());
                }
            } catch (RemoteRejectionException rre) {
                if (!ctx.response().ended()) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("status", "REJECTED");
                    if (rre.getRejectedColumn() != null) err.put("column", rre.getRejectedColumn());
                    err.put("reason", rre.getMessage());
                    JsonSupport.sendJson(ctx, 422, err);
                }
            } catch (MissingViewParametersException mvpe) {
                if (!ctx.response().ended()) {
                    sendMissingViewParametersError(ctx, mvpe);
                }
            } catch (MissingUpdateParametersException mupe) {
                if (!ctx.response().ended()) {
                    sendMissingUpdateParametersError(ctx, mupe);
                }
            } catch (IllegalArgumentException | UnsupportedOperationException badReq) {
                if (!ctx.response().ended()) {
                    JsonSupport.sendError(ctx, 400, badReq.getMessage());
                }
            } catch (Throwable t) {
                JsonProcessingException jpe = findJsonProcessingCause(t);
                if (jpe != null) {
                    if (!ctx.response().ended()) {
                        JsonSupport.sendError(ctx, 400, "Invalid JSON payload: " + jpe.getOriginalMessage());
                    }
                    return;
                }
                log.error("Unhandled error on {} {}", ctx.request().method(), ctx.request().path(), t);
                if (!ctx.response().ended()) {
                    JsonSupport.sendError(ctx, 500, "Internal server error");
                }
            } finally {
                IamContext.clear();
            }
        };
    }

    private static JsonProcessingException findJsonProcessingCause(Throwable t) {
        Throwable cur = t;
        for (int depth = 0; cur != null && depth < 16; depth++) {
            if (cur instanceof JsonProcessingException jpe) {
                return jpe;
            }
            cur = cur.getCause();
        }
        return null;
    }

    public static String extractBearerToken(RoutingContext ctx) {
        String auth = ctx.request().getHeader("Authorization");
        if (auth != null && auth.length() > 7 && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        String queryToken = ctx.queryParams().get("token");
        if (queryToken != null && !queryToken.isBlank()) {
            return queryToken.trim();
        }
        return null;
    }

    public List<String> filterReadableTables(String datasourceId, List<String> tables) {
        if (iamService == null || !iamService.isAuthEnabled() || tables == null) {
            return tables;
        }
        IamPrincipal principal = iamService.currentPrincipalOrDefault();
        return tables.stream()
                .filter(t -> iamService.hasTablePermission(principal, datasourceId, t, "read"))
                .toList();
    }

    public static Map<String, Object> systemTableEntry(String tableName, boolean readOnly) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", tableName);
        entry.put("readOnly", readOnly);
        return entry;
    }

    public Map<String, Object> buildSystemDatasourceSummary() {
        List<Map<String, Object>> tableMeta = SystemSchemas.virtualTables().stream()
                .map(t -> systemTableEntry(t, SystemSchemas.isReadOnlyTable(t)))
                .toList();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", SystemSchemas.SYSTEM_DATASOURCE_ID);
        sys.put("kind", "SYSTEM");
        sys.put("badge", "SYS");
        sys.put("system", true);
        sys.put("description", "Internal Cell system structures");
        sys.put("tables", tableMeta);
        return sys;
    }

    public List<Map<String, Object>> buildSystemDatasourcesSummary() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(buildSystemDatasourceSummary());

        if (formCatalog != null) {
            Map<String, Object> formsSys = new LinkedHashMap<>();
            formsSys.put("id", FormSchemas.FORMS_DATASOURCE_ID);
            formsSys.put("kind", "FORM");
            formsSys.put("badge", "FORM");
            formsSys.put("system", true);
            formsSys.put("description", "Form definitions virtual datasource");
            formsSys.put("tables", FormSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList());
            List<Map<String, Object>> formChildren = new ArrayList<>();
            List<Map<String, Object>> perFormTables = FormSchemas.perFormTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList();
            for (FormDefinition form : formCatalog.listForms()) {
                if (!canReadResource(IamResourceType.FORM, form.id())) {
                    continue;
                }
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", form.fullDatasourceId());
                child.put("shortId", form.id());
                child.put("name", form.title());
                child.put("kind", "FORM");
                child.put("badge", "FORM");
                child.put("system", true);
                child.put("description", "Form '" + form.title() + "' (" + form.rowCount() + "x" + form.columnCount() + ")");
                child.put("tables", perFormTables);
                formChildren.add(child);
            }
            formsSys.put("children", formChildren);
            list.add(formsSys);
        }

        if (applicationCatalog != null) {
            Map<String, Object> appsSys = new LinkedHashMap<>();
            appsSys.put("id", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID);
            appsSys.put("kind", "APPLICATION");
            appsSys.put("badge", "APP");
            appsSys.put("system", true);
            appsSys.put("description", "Application definitions virtual datasource");
            appsSys.put("tables", ApplicationSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, ApplicationSchemas.TABLE_APPLICATION_RELEASES.equalsIgnoreCase(t)))
                    .toList());
            List<Map<String, Object>> appChildren = new ArrayList<>();
            List<Map<String, Object>> perAppTables = ApplicationSchemas.perAppTables().stream()
                    .map(t -> systemTableEntry(t, ApplicationSchemas.TABLE_RELEASES.equalsIgnoreCase(t)))
                    .toList();
            for (ApplicationDefinition app : applicationCatalog.listApplications()) {
                if (!canReadResource(IamResourceType.APPLICATION, app.id())) {
                    continue;
                }
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", app.fullDatasourceId());
                child.put("shortId", app.id());
                child.put("name", app.name());
                child.put("kind", "APPLICATION");
                child.put("badge", "APP");
                child.put("system", true);
                child.put("description", "Application '" + app.name() + "' (home: " + app.homeFormId() + ")");
                child.put("tables", perAppTables);
                appChildren.add(child);
            }
            appsSys.put("children", appChildren);
            list.add(appsSys);
        }

        if (reportCatalog != null) {
            Map<String, Object> reportsSys = new LinkedHashMap<>();
            reportsSys.put("id", ReportSchemas.REPORTS_DATASOURCE_ID);
            reportsSys.put("kind", "REPORT");
            reportsSys.put("badge", "RPT");
            reportsSys.put("system", true);
            reportsSys.put("uri", CellUri.forReports(config.cellId()).toString());
            reportsSys.put("description", "Summary report definitions virtual datasource");
            reportsSys.put("tables", ReportSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList());
            List<Map<String, Object>> reportChildren = new ArrayList<>();
            List<Map<String, Object>> perReportTables = ReportSchemas.perReportTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList();
            for (ReportDefinition r : reportCatalog.listReports()) {
                if (!canReadResource(IamResourceType.REPORT, r.id())) {
                    continue;
                }
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", r.fullDatasourceId());
                child.put("shortId", r.id());
                child.put("name", r.title());
                child.put("kind", "REPORT");
                child.put("badge", "RPT");
                child.put("system", true);
                child.put("uri", CellUri.forReport(config.cellId(), r.id()).toString());
                String srcLabel = r.datasourceId() != null ? r.datasourceId() + "." + r.tableName() : "unbound";
                child.put("description", "Report '" + r.title() + "' (" + srcLabel + ")");
                child.put("tables", perReportTables);
                reportChildren.add(child);
            }
            reportsSys.put("children", reportChildren);
            list.add(reportsSys);
        }

        return list;
    }

    public void publishDatasourceRenamedEvent(Map<String, Object> result) {
        if (eventBus != null && "renamed".equals(result.get("status"))) {
            String dsId = String.valueOf(result.getOrDefault("datasourceId", result.get("newId")));
            eventBus.publish("DATASOURCE_RENAMED", dsId, String.valueOf(result.get("oldId")));
        }
    }

    public boolean rejectIfDatasourceRenamed(RoutingContext ctx, String kind, String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return false;
        }
        Optional<DatasourceRenameRecord> recOpt = (kind == null || kind.isBlank())
                ? datasheetManager.findDatasourceRenameAnyKind(requestedId)
                : datasheetManager.findDatasourceRename(kind, requestedId);
        if (recOpt.isEmpty()) {
            return false;
        }
        sendDatasourceRenamedAdvice(ctx, recOpt.get());
        return true;
    }

    public void sendDatasourceRenamedAdvice(RoutingContext ctx, DatasourceRenameRecord rec) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", rec.adviceMessage());
        payload.put("code", "DATASOURCE_RENAMED");
        payload.put("kind", rec.kind());
        payload.put("oldId", rec.oldId());
        payload.put("newId", rec.newId());
        payload.put("renamedAt", rec.renamedAt());
        payload.put("advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'.");
        JsonSupport.sendJson(ctx, 410, payload);
    }

    public void sendMissingOrRenamedError(
            RoutingContext ctx,
            String kind,
            String requestedId,
            int fallbackStatus,
            String message) {
        if (rejectIfDatasourceRenamed(ctx, kind, requestedId)) {
            return;
        }
        JsonSupport.sendError(ctx, fallbackStatus, message);
    }

    public boolean rejectIfDatasourceIdRenamed(RoutingContext ctx, String fullDatasourceId, String table) {
        if (fullDatasourceId == null || fullDatasourceId.isBlank()) {
            return false;
        }
        String lower = fullDatasourceId.toLowerCase(java.util.Locale.ROOT);
        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(fullDatasourceId) && table != null && !table.isBlank()) {
            return rejectIfDatasourceRenamed(ctx, "VIEW", table);
        }
        if (lower.startsWith("rest:")) {
            return rejectIfDatasourceRenamed(ctx, "REST", fullDatasourceId);
        }
        if (lower.startsWith("ds:")) {
            return rejectIfDatasourceRenamed(ctx, "DS", fullDatasourceId);
        }
        if (lower.startsWith("prog:")) {
            return rejectIfDatasourceRenamed(ctx, "PROGRAMMATIC", fullDatasourceId);
        }
        if (lower.startsWith("file:")) {
            return rejectIfDatasourceRenamed(ctx, "FILE", fullDatasourceId);
        }
        if (lower.startsWith("git:")) {
            return rejectIfDatasourceRenamed(ctx, "GIT", fullDatasourceId);
        }
        return rejectIfDatasourceRenamed(ctx, "SQL", fullDatasourceId);
    }

    public TableMetadata enrichSchema(TableMetadata meta) {
        TableMetadata enriched = lookupService != null ? lookupService.enrichSchema(meta) : meta;
        return typeService != null ? typeService.enrichSchema(enriched) : enriched;
    }

    public static List<String> readStringList(JsonNode body, String field) {
        if (!body.has(field) || !body.get(field).isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (JsonNode n : body.get(field)) {
            String s = n.asText("");
            if (!s.isBlank()) {
                list.add(s.trim());
            }
        }
        return list;
    }

    public static String textOrNull(JsonNode body, String field) {
        if (!body.has(field) || body.get(field).isNull()) {
            return null;
        }
        String text = body.get(field).asText();
        return text.isBlank() ? null : text;
    }

    public static Map<String, Object> extractParamValuesFromJson(JsonNode body) {
        if (body == null || !body.isObject()) {
            return Map.of();
        }
        JsonNode node = null;
        if (body.has("paramValues") && body.get("paramValues").isObject()) {
            node = body.get("paramValues");
        } else if (body.has("params") && body.get("params").isObject()) {
            node = body.get("params");
        } else if (body.has("parameters") && body.get("parameters").isObject()) {
            node = body.get("parameters");
        }
        if (node == null) {
            return Map.of();
        }
        return JsonSupport.MAPPER.convertValue(node, new TypeReference<>() {});
    }

    public static Map<String, String> extractViewParamValues(RoutingContext ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        ctx.queryParams().forEach(entry -> {
            String k = entry.getKey();
            if (k == null || k.isBlank()) {
                return;
            }
            if (k.startsWith("param.") && k.length() > "param.".length()) {
                out.put(k.substring("param.".length()), entry.getValue());
                return;
            }
            if (!RESERVED_VIEW_QUERY_PARAMS.contains(k)) {
                out.put(k, entry.getValue());
            }
        });
        return out;
    }

    public static void sendMissingViewParametersError(RoutingContext ctx, MissingViewParametersException e) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", e.getMessage());
        err.put("code", "MISSING_VIEW_PARAMETERS");
        err.put("viewId", e.getViewId());
        err.put("missingParameters", e.getMissingParameters());
        err.put("parameters", e.getParameters());
        JsonSupport.sendJson(ctx, 400, err);
    }

    public static void sendMissingUpdateParametersError(RoutingContext ctx, MissingUpdateParametersException e) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", e.getMessage());
        err.put("code", "MISSING_UPDATE_PARAMETERS");
        err.put("updateId", e.getUpdateId());
        err.put("missingParameters", e.getMissingParameters());
        err.put("parameters", e.getParameters());
        JsonSupport.sendJson(ctx, 400, err);
    }

    public record RowPageQuery(
            int limit,
            int offset,
            String cursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {

        public static RowPageQuery from(RoutingContext ctx) {
            return new RowPageQuery(
                    parseIntParam(ctx, "limit", 100),
                    parseIntParam(ctx, "offset", 0),
                    ctx.queryParams().get("cursor"),
                    ctx.queryParams().get("sortBy"),
                    ctx.queryParams().get("sortDir"),
                    ctx.queryParams().get("filter"),
                    ctx.queryParams().get("filterColumn"),
                    !"false".equalsIgnoreCase(ctx.queryParams().get("includeTotal")));
        }
    }

    public List<Map<String, Object>> buildProgrammaticSummaries() {
        if (programmaticCatalog == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProgrammaticDatasourceConfig cfg : programmaticCatalog.listConfigs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", cfg.id());
            item.put("datasourceId", cfg.fullDatasourceId());
            item.put("pluginName", cfg.pluginName());
            item.put("runtime", cfg.runtime());
            item.put("gitRepo", cfg.gitRepo());
            item.put("gitCommitHash", cfg.gitCommitHash());
            item.put("configuredReadOnly", cfg.readOnly());
            item.put("description", cfg.description());
            item.put("config", cfg.config());
            boolean ro = cfg.readOnly();
            boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
            if (programmaticDataService != null) {
                try {
                    ro = programmaticDataService.isReadOnly(cfg.id());
                    sq = programmaticDataService.supportsQuery(cfg.id());
                } catch (Exception ignored) {
                }
            }
            item.put("readOnly", ro);
            item.put("supportsQuery", sq);
            out.add(item);
        }
        return out;
    }

    public List<Map<String, Object>> buildFileSummaries() {
        if (fileCatalog == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (FileDatasourceConfig cfg : fileCatalog.listConfigs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", cfg.id());
            item.put("datasourceId", cfg.fullDatasourceId());
            item.put("filePath", cfg.filePath());
            item.put("resolvedPath", fileCatalog.resolveFilePath(cfg).toString());
            String fmtName = cfg.effectiveFormat().name();
            try {
                fmtName = fileCatalog.resolveFormat(cfg).name();
            } catch (Exception ignored) {
            }
            item.put("format", fmtName);
            item.put("configuredFormat", cfg.effectiveFormat().name());
            item.put("configuredReadOnly", cfg.readOnly());
            item.put("hasHeader", cfg.effectiveHasHeader());
            item.put("delimiter", cfg.delimiter() == null ? "," : cfg.delimiter());
            item.put("charset", cfg.effectiveCharset().name());
            item.put("primaryKeyColumn", cfg.primaryKeyColumn());
            item.put("tableName", cfg.tableName());
            item.put("sheetName", cfg.sheetName());
            item.put("startRow", cfg.startRow());
            item.put("startColumn", cfg.startColumn());
            item.put("sheetOffsets", cfg.sheetOffsets());
            item.put("txtMode", cfg.effectiveTxtMode());
            item.put("description", cfg.description());
            boolean ro = cfg.readOnly();
            if (fileDataService != null) {
                try {
                    ro = fileDataService.isReadOnly(cfg.id());
                    item.put("tables", fileDataService.listTables(cfg.id()));
                } catch (Exception e) {
                    item.put("tables", List.of());
                    item.put("probeError", e.getMessage());
                }
            }
            item.put("readOnly", ro);
            item.put("supportsQuery", false);
            out.add(item);
        }
        return out;
    }

    public static String firstText(JsonNode node, String... fields) {
        for (String f : fields) {
            String val = textOrNull(node, f);
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    public static void sendResourceException(RoutingContext ctx, Exception e, int defaultStatus) {
        if (e instanceof PreconditionFailedException pfe) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
            return;
        }
        if (e instanceof DatasourceRenamedException ren) {
            DatasourceRenameRecord rec = ren.getRenameRecord();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("error", rec.adviceMessage());
            payload.put("code", "DATASOURCE_RENAMED");
            payload.put("kind", rec.kind());
            payload.put("oldId", rec.oldId());
            payload.put("newId", rec.newId());
            payload.put("renamedAt", rec.renamedAt());
            payload.put("advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'.");
            JsonSupport.sendJson(ctx, 410, payload);
            return;
        }
        if (e instanceof RemoteRejectionException rej) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("status", "REJECTED");
            if (rej.getRejectedColumn() != null) err.put("column", rej.getRejectedColumn());
            err.put("reason", rej.getReason());
            JsonSupport.sendJson(ctx, 422, err);
            return;
        }
        if (e instanceof SecurityException) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        if (e instanceof UnsupportedOperationException) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
            return;
        }
        if (e instanceof IllegalStateException) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("disabled"))
                    ? 409 : defaultStatus;
            JsonSupport.sendError(ctx, code, e.getMessage());
            return;
        }
        if (e instanceof IllegalArgumentException) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
            return;
        }
        JsonSupport.sendError(ctx, defaultStatus, e.getMessage());
    }

    public static Map<String, Object> withRowEtags(QueryResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("columns", result.getColumns());
        payload.put("rows", result.getRows());
        if (result.getPageInfo() != null) {
            payload.put("pageInfo", result.getPageInfo());
        }
        payload.put("rowEtags", HttpEtagSupport.strongRowEtags(result.getRows()));
        return payload;
    }

    public void executeGuardedInsert(RoutingContext ctx, String datasourceId, String table) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            if (isControlPlaneDatasource(datasourceId)) {
                iamService.requireControlPlanePermission(datasourceId, table, "insert");
            } else {
                iamService.requireTablePermission(datasourceId, table, "insert");
            }
            Map<String, Object> values = JsonSupport.readBodyMap(ctx);
            GuardedMutationService.MutationResult res = mutationService.insertRow(datasourceId, table, values, txId);
            if (!res.approved()) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("status", "REJECTED");
                if (res.rejectedColumn() != null) err.put("column", res.rejectedColumn());
                err.put("reason", res.rejectionReason());
                JsonSupport.sendJson(ctx, 422, err);
                return;
            }
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
                datasheetManager.persistActive();
            }
            String etag = HttpEtagSupport.strongEtagForRow(res.row());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "APPROVED");
            body.put("row", res.row());
            if (etag != null) {
                ctx.response().putHeader("ETag", etag);
                body.put("etag", etag);
            }
            JsonSupport.sendJson(ctx, 201, body);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    public void executeGuardedUpdate(
            RoutingContext ctx,
            String datasourceId,
            String table,
            String pk,
            String methodOverride) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        String ifMatch = ctx.request().getHeader("If-Match");
        try {
            if (isControlPlaneDatasource(datasourceId)) {
                iamService.requireControlPlanePermission(datasourceId, table, "update");
            } else {
                iamService.requireTablePermission(datasourceId, table, "update");
            }
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            GuardedMutationService.MutationResult res = mutationService.updateRow(
                    datasourceId, table, pk, updates, methodOverride, txId, RowPrecondition.ofIfMatch(ifMatch));
            if (res.notFound()) {
                JsonSupport.sendError(ctx, 404, res.rejectionReason());
                return;
            }
            if (!res.approved()) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("status", "REJECTED");
                if (res.rejectedColumn() != null) err.put("column", res.rejectedColumn());
                err.put("reason", res.rejectionReason());
                JsonSupport.sendJson(ctx, 422, err);
                return;
            }
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
                datasheetManager.persistActive();
            }
            String etag = HttpEtagSupport.strongEtagForRow(res.row());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "APPROVED");
            body.put("updated", res.affected());
            body.put("row", res.row());
            if (etag != null) {
                ctx.response().putHeader("ETag", etag);
                body.put("etag", etag);
            }
            JsonSupport.sendJson(ctx, 200, body);
        } catch (PreconditionFailedException pfe) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    public void executeGuardedDelete(RoutingContext ctx, String datasourceId, String table, String pk) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        String ifMatch = ctx.request().getHeader("If-Match");
        try {
            if (isControlPlaneDatasource(datasourceId)) {
                iamService.requireControlPlanePermission(datasourceId, table, "delete");
            } else {
                iamService.requireTablePermission(datasourceId, table, "delete");
            }
            GuardedMutationService.MutationResult res = mutationService.deleteRow(
                    datasourceId, table, pk, txId, RowPrecondition.ofIfMatch(ifMatch));
            if (res.notFound()) {
                JsonSupport.sendError(ctx, 404, res.rejectionReason());
                return;
            }
            if (!res.approved()) {
                JsonSupport.sendJson(ctx, 422, Map.of("status", "REJECTED", "reason", res.rejectionReason()));
                return;
            }
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "APPROVED", "deleted", res.affected()));
        } catch (PreconditionFailedException pfe) {
            HttpEtagSupport.sendPreconditionFailed(
                    ctx, pfe.getStatusCode(), pfe.getCurrentEtag(), pfe.getMessage(), pfe.getDetails());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    public String resolveRequestBaseUrl(RoutingContext ctx) {
        String scheme = ctx.request().scheme() != null ? ctx.request().scheme() : "http";
        String host = ctx.request().authority() != null ? ctx.request().authority().toString() : null;
        if (host != null && !host.isBlank()) {
            return scheme + "://" + host;
        }
        return config.selfBaseUrl();
    }

    public static Map<String, String> collectQueryParams(RoutingContext ctx) {
        Map<String, String> params = new LinkedHashMap<>();
        ctx.queryParams().forEach(entry -> params.put(entry.getKey(), entry.getValue()));
        return params;
    }

    public static Map<String, Object> readOptionalJsonMap(RoutingContext ctx) throws Exception {
        return JsonSupport.readBodyMap(ctx);
    }

    public static Map<String, String> toStringMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        source.forEach((k, v) -> out.put(k, v == null ? "" : String.valueOf(v)));
        return out;
    }

    public static int parseIntParam(RoutingContext ctx, String name, int defaultValue) {
        String raw = ctx.queryParams().get(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static boolean shouldPersistAfterCatalogMutation(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String trimmed = datasourceId.trim();
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        return SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(FormSchemas.FORM_PREFIX)
                || ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ApplicationSchemas.APP_PREFIX)
                || ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ReportSchemas.REPORT_PREFIX);
    }

    public static boolean isStaticWebrootAsset(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.isBlank() || normalizedPath.contains("..")) {
            return false;
        }
        String path = normalizedPath.startsWith("/") ? normalizedPath : "/" + normalizedPath;
        if ("/".equals(path) || "/index.html".equalsIgnoreCase(path) || "/app.html".equalsIgnoreCase(path)) {
            return false;
        }
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        for (String ext : List.of(
                ".js", ".mjs", ".css", ".map", ".svg", ".png", ".ico",
                ".jpg", ".jpeg", ".webp", ".gif", ".woff", ".woff2")) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        int lastSlash = path.lastIndexOf('/');
        int lastDot = path.lastIndexOf('.');
        return lastDot > lastSlash && RouterSupport.class.getClassLoader().getResource("webroot" + path) != null;
    }

    public static byte[] loadWebResourceBytes(String resourcePath) {
        try (InputStream in = RouterSupport.class.getClassLoader().getResourceAsStream(resourcePath)) {
            return in != null ? in.readAllBytes() : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    public static String urlDecode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    public List<Map<String, Object>> buildApplicationSummaries() {
        if (applicationService == null) {
            return List.of();
        }
        return applicationService.listApplications().stream()
                .map(this::toApplicationSummary)
                .toList();
    }

    public Map<String, Object> toApplicationSummary(ApplicationDefinition app) {
        Map<String, Object> item = JsonSupport.MAPPER.convertValue(app, new TypeReference<>() {});
        item.put("launchPath", "/apps/" + app.id());
        item.put("manifestPath", "/apps/" + app.id() + "/manifest.webmanifest");
        item.put("serviceWorkerPath", "/apps/" + app.id() + "/sw.js");
        item.put("uri", CellUri.forApp(config.cellId(), app.id()).toString());
        item.put("hasIcon", app.hasIcon());
        item.put("iconUrl", app.hasIcon()
                ? "/api/v1/applications/" + app.id() + "/icon?v=" + ApplicationIconSupport.shortHash(app.icon())
                : null);
        item.put("versionBumpMode", app.effectiveVersionBumpMode());
        item.put("lastReleasedVersion", app.lastReleasedVersion());
        item.put("releaseCount", app.releases().size());
        item.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
        return item;
    }

    public static void sendCellResponseEnvelope(RoutingContext ctx, CellResponse response) {
        if (response == null) {
            JsonSupport.sendError(ctx, 502, "Empty response");
            return;
        }
        String etag = response.etag();
        if (etag != null && !etag.isBlank()) {
            ctx.response().putHeader("ETag", etag);
        }
        int upstream = response.statusCode();
        int outerStatus = (upstream == 204 || upstream == 304 || (upstream >= 100 && upstream < 200))
                ? 200
                : upstream;
        JsonSupport.sendJson(ctx, outerStatus, response);
    }

    public void handleVirtualSchema(RoutingContext ctx, String dsId, String table) {
        try {
            iamService.requireTablePermission(dsId, table, "read");
            GridDataProvider provider = providerRegistry.resolve(dsId);
            TableMetadata meta = enrichSchema(provider.inspectTable(dsId, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    public void handleVirtualRows(RoutingContext ctx, String dsId, String table) {
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(dsId, table, "read");
            GridDataProvider provider = providerRegistry.resolve(dsId);
            QueryResult result = provider.listRows(
                    dsId, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, withRowEtags(result));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    public List<Map<String, Object>> buildReportSummaries() {
        if (reportService == null) {
            return List.of();
        }
        return reportService.listReports().stream()
                .map(this::toReportSummary)
                .toList();
    }

    public Map<String, Object> toReportSummary(ReportDefinition report) {
        Map<String, Object> item = JsonSupport.MAPPER.convertValue(report, new TypeReference<>() {});
        item.put("uri", CellUri.forReport(config.cellId(), report.id()).toString());
        item.put("reportDatasourceId", report.fullDatasourceId());
        item.put("columnCount", report.columns().size());
        item.put("breakpointCount", report.breakpoints().size());
        item.put("sectionCount", report.sections().size());
        item.put("chartCount", report.charts().size());
        return item;
    }
}
