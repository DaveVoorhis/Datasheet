package org.reldb.datasheet.api.routes;

import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.PayloadCodec;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.endpoint.EndpointDefinition;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.OpenApiGenerator;
import org.reldb.datasheet.form.EndpointFormGenerator;
import org.reldb.datasheet.provider.GridDataProvider;
import org.reldb.datasheet.sdk.EndpointResponse;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.system.SystemSchemas;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Route module for datasheet-scoped {@code site:system} tables and hosted REST endpoints.
 */
@RequiredArgsConstructor
public class SystemAndEndpointRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        String p = RouterSupport.DS_PREFIX;
        router.get(p + "/api/v1/system/tables").blockingHandler(s.blockingDs(this::handleListSystemTables), false);
        router.get(p + "/api/v1/system/tables/:table/schema").blockingHandler(s.blockingDs(this::handleSystemTableSchema), false);
        router.get(p + "/api/v1/system/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListSystemRows), false);
        router.post(p + "/api/v1/system/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertSystemRow), false);
        router.patch(p + "/api/v1/system/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateSystemRow), false);
        router.put(p + "/api/v1/system/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateSystemRow), false);
        router.delete(p + "/api/v1/system/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteSystemRow), false);
        router.get(p + "/api/v1/endpoints").blockingHandler(s.blockingDs(this::handleListEndpoints), false);
        router.get(p + "/api/v1/endpoints/schema").blockingHandler(s.blockingDs(this::handleEndpointsSchema), false);
        router.get(p + "/api/v1/endpoints/rows").blockingHandler(s.blockingDs(this::handleEndpointsRows), false);
        router.get(p + "/api/v1/endpoints/openapi.json").blockingHandler(s.blockingDs(this::handleOpenApi), false);
        router.post(p + "/api/v1/endpoints/reload/:repo").blockingHandler(s.blockingDs(this::handleReloadEndpointsManifest), false);
        router.post(p + "/api/v1/endpoints").blockingHandler(s.blockingDs(this::handleRegisterEndpoint), false);
        router.get(p + "/api/v1/endpoints/:endpointId/form-spec").blockingHandler(s.blockingDs(this::handleEndpointFormSpec), false);
        router.patch(p + "/api/v1/endpoints/:endpointId").blockingHandler(s.blockingDs(this::handlePatchEndpoint), false);
        router.delete(p + "/api/v1/endpoints/:endpointId").blockingHandler(s.blockingDs(this::handleDeleteEndpoint), false);
        router.route(p + "/endpoints").blockingHandler(s.blockingDs(this::handleHostedEndpoint), false);
        router.route(p + "/endpoints/*").blockingHandler(s.blockingDs(this::handleHostedEndpoint), false);
    }

    private void handleListSystemTables(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            GridDataProvider provider = rt.getProviderRegistry().resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            List<String> tables = s.filterReadableTables(
                    SystemSchemas.SYSTEM_DATASOURCE_ID,
                    provider.listTables(SystemSchemas.SYSTEM_DATASOURCE_ID));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", SystemSchemas.SYSTEM_DATASOURCE_ID,
                    "sourceKind", provider.sourceKind(),
                    "tables", tables));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleSystemTableSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String table = ctx.pathParam("table");
        try {
            s.iamService.requireTablePermission(SystemSchemas.SYSTEM_DATASOURCE_ID, table, "read");
            GridDataProvider provider = rt.getProviderRegistry().resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            TableMetadata meta = s.enrichSchema(rt, provider.inspectTable(SystemSchemas.SYSTEM_DATASOURCE_ID, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListSystemRows(RoutingContext ctx, DatasheetRuntime rt) {
        String table = ctx.pathParam("table");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(SystemSchemas.SYSTEM_DATASOURCE_ID, table, "read");
            GridDataProvider provider = rt.getProviderRegistry().resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            QueryResult result = provider.listRows(
                    SystemSchemas.SYSTEM_DATASOURCE_ID, table, RouterSupport.collectQueryParams(ctx),
                    q.limit(), q.offset(), q.cursor(), q.sortBy(), q.sortDir(),
                    q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleInsertSystemRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedInsert(ctx, rt, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateSystemRow(RoutingContext ctx, DatasheetRuntime rt) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteSystemRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedDelete(ctx, rt, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListEndpoints(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of("endpoints", rt.getEndpointRegistry().listAll()));
    }

    private void handleEndpointsSchema(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJsonWithEtag(ctx, 200, s.enrichSchema(rt, EndpointRegistry.gridSchema()), "no-cache");
    }

    private void handleEndpointsRows(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, rt.getEndpointRegistry().toGridRows());
    }

    private void handleRegisterEndpoint(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            EndpointDefinition def = JsonSupport.readBody(ctx, EndpointDefinition.class);
            EndpointDefinition saved = rt.getEndpointRegistry().register(def);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "ENDPOINTS_UPDATED", null, saved.endpointId());
            }
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePatchEndpoint(RoutingContext ctx, DatasheetRuntime rt) {
        String endpointId = ctx.pathParam("endpointId");
        try {
            s.iamService.requireAdmin();
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            EndpointDefinition updated = rt.getEndpointRegistry().patch(endpointId, updates);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "ENDPOINTS_UPDATED", null, updated.endpointId());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "UPDATED", "endpoint", updated));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteEndpoint(RoutingContext ctx, DatasheetRuntime rt) {
        String endpointId = ctx.pathParam("endpointId");
        try {
            s.iamService.requireAdmin();
            if (!rt.getEndpointRegistry().remove(endpointId)) {
                JsonSupport.sendError(ctx, 404, "Endpoint not found: " + endpointId);
                return;
            }
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "ENDPOINTS_UPDATED", null, endpointId);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "endpointId", endpointId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleReloadEndpointsManifest(RoutingContext ctx, DatasheetRuntime rt) {
        String repo = ctx.pathParam("repo");
        try {
            s.iamService.requireAdmin();
            int loaded = rt.getManifestLoader().reloadRepo(repo);
            rt.persist();
            if (s.eventBus != null) {
                s.eventBus.publishForDatasheet(rt.getId(), "ENDPOINTS_UPDATED", "git:" + repo, null);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "RELOADED", "repo", repo, "endpointsLoaded", loaded));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleEndpointFormSpec(RoutingContext ctx, DatasheetRuntime rt) {
        String endpointId = ctx.pathParam("endpointId");
        var opt = rt.getEndpointRegistry().findById(endpointId);
        if (opt.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Endpoint not found: " + endpointId);
            return;
        }
        EndpointDefinition ep = opt.get();
        TableMetadata tableMeta = null;
        if (ep.handlerKind() == EndpointDefinition.HandlerKind.TABLE_RESOURCE
                && ep.datasourceId() != null && !ep.datasourceId().isBlank()
                && ep.tableName() != null && !ep.tableName().isBlank()) {
            try {
                s.iamService.requireTablePermission(ep.datasourceId(), ep.tableName(), "read");
                GridDataProvider provider = rt.getProviderRegistry().resolve(ep.datasourceId());
                String canonicalDs = provider.canonicalizeDatasourceId(ep.datasourceId());
                tableMeta = s.enrichSchema(rt, provider.inspectTable(canonicalDs, ep.tableName()));
            } catch (Exception ignored) {
                // Return descriptor without table column enrichment if table is inaccessible
            }
        }
        JsonSupport.sendJsonWithEtag(ctx, 200, EndpointFormGenerator.describeHostedEndpoint(ep, tableMeta), "no-cache");
    }

    private void handleOpenApi(RoutingContext ctx, DatasheetRuntime rt) {
        Map<String, Object> spec = OpenApiGenerator.generate(
                s.config.siteId(), rt.getId(), s.resolveRequestBaseUrl(ctx), rt.getEndpointRegistry().listAll());
        JsonSupport.sendJsonWithEtag(ctx, 200, spec, "no-cache");
    }

    private void handleHostedEndpoint(RoutingContext ctx, DatasheetRuntime rt) {
        String relativePath = stripDatasheetEndpointsPrefix(ctx.request().path());
        String method = ctx.request().method().name();
        String txId = ctx.request().getHeader("X-Datasheet-Tx");

        byte[] rawBytes = PayloadCodec.readRawBytes(ctx);
        PayloadCodec.Format reqFormat = PayloadCodec.detectRequestFormat(ctx);
        PayloadCodec.Format respFormat = PayloadCodec.detectResponseFormat(ctx);
        String rawBody = null;
        Object parsedBody = null;
        if (rawBytes.length > 0) {
            if (reqFormat == PayloadCodec.Format.JSON) {
                rawBody = new String(rawBytes, StandardCharsets.UTF_8);
            }
            try {
                parsedBody = PayloadCodec.decode(reqFormat, rawBytes, Object.class);
                if (rawBody == null) {
                    rawBody = JsonSupport.MAPPER.writeValueAsString(parsedBody);
                }
            } catch (Exception e) {
                if (rawBody == null) {
                    rawBody = new String(rawBytes, StandardCharsets.UTF_8);
                }
                parsedBody = rawBody;
            }
        }

        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, String> canonicalKeys = new LinkedHashMap<>();
        ctx.request().headers().forEach(entry -> {
            String key = entry.getKey();
            String val = entry.getValue();
            if (key == null || val == null) {
                return;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            String firstKey = canonicalKeys.get(lower);
            if (firstKey == null) {
                canonicalKeys.put(lower, key);
                headers.put(key, val);
            } else {
                headers.put(firstKey, headers.get(firstKey) + ", " + val);
            }
        });

        Map<String, String> dispatchHeaders = respFormat == PayloadCodec.Format.JSON
                ? headers
                : HttpEtagSupport.copyWithoutHeader(headers, "If-None-Match");

        EndpointResponse response = rt.getEndpointDispatcher().dispatch(
                method, relativePath, RouterSupport.collectQueryParams(ctx), dispatchHeaders, parsedBody, rawBody, txId);

        boolean isGetOrHead = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        String respEtag = response.getEtag();
        if (response.getStatusCode() == 200 && isGetOrHead && respEtag != null && !respEtag.isBlank()) {
            String effectiveEtag = respFormat == PayloadCodec.Format.JSON
                    ? respEtag
                    : HttpEtagSupport.suffixStrongEtag(respEtag, "-" + respFormat.formatName());
            HttpEtagSupport.appendVary(ctx, "Accept");
            if (HttpEtagSupport.matchesIfNoneMatch(ctx, effectiveEtag)) {
                response.getHeaders().forEach((k, v) -> {
                    if (!"ETag".equalsIgnoreCase(k) && !"Content-Length".equalsIgnoreCase(k)) {
                        ctx.response().putHeader(k, v);
                    }
                });
                ctx.response().putHeader("ETag", effectiveEtag).setStatusCode(304).end();
                return;
            }
            response.getHeaders().forEach((k, v) -> {
                if (!"ETag".equalsIgnoreCase(k)) {
                    ctx.response().putHeader(k, v);
                }
            });
            ctx.response().putHeader("ETag", effectiveEtag);
        } else {
            response.getHeaders().forEach((k, v) -> ctx.response().putHeader(k, v));
        }

        int status = response.getStatusCode();
        if (status == 204 || status == 304 || (status >= 100 && status < 200)
                || "HEAD".equalsIgnoreCase(method) || response.getBody() == null) {
            ctx.response().setStatusCode(status).end();
        } else {
            JsonSupport.sendJson(ctx, status, response.getBody());
        }
    }

    public static String stripDatasheetEndpointsPrefix(String fullPath) {
        if (fullPath == null || fullPath.isBlank()) {
            return "/";
        }
        String marker = "/endpoints";
        int idx = fullPath.indexOf(marker);
        if (idx >= 0) {
            String tail = fullPath.substring(idx + marker.length());
            return tail.isEmpty() ? "/" : tail;
        }
        return fullPath;
    }
}
