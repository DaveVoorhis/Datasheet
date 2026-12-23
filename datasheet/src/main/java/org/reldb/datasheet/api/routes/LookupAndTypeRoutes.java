package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.lookup.ColumnLookupConfig;
import org.reldb.datasheet.type.ColumnTypeBinding;
import org.reldb.datasheet.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.sdk.LookupOption;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for LookupAndType.
 */
@RequiredArgsConstructor
public class LookupAndTypeRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/lookups").blockingHandler(s.blockingDs(this::handleListLookups), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/lookups").blockingHandler(s.blockingDs(this::handleUpsertLookup), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/lookups").blockingHandler(s.blockingDs(this::handleUpsertLookup), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/lookups").blockingHandler(s.blockingDs(this::handleDeleteLookup), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/lookups/options").blockingHandler(s.blockingDs(this::handleResolveLookupOptions), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/lookups/options").blockingHandler(s.blockingDs(this::handleResolveLookupOptions), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/types").blockingHandler(s.blockingDs(this::handleListTypes), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/types/shared").blockingHandler(s.blockingDs(this::handleListSharedTypes), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types").blockingHandler(s.blockingDs(this::handleRegisterType), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/discover").blockingHandler(s.blockingDs(this::handleDiscoverPeerTypes), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/link").blockingHandler(s.blockingDs(this::handleLinkRemoteType), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/types/columns").blockingHandler(s.blockingDs(this::handleAssignColumnType), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/columns").blockingHandler(s.blockingDs(this::handleAssignColumnType), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/types/columns").blockingHandler(s.blockingDs(this::handleClearColumnType), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/types/:name").blockingHandler(s.blockingDs(this::handleGetType), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/:name/share").blockingHandler(s.blockingDs(this::handleShareType), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/:name/validate").blockingHandler(s.blockingDs(this::handleValidateTypeValue), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/types/:name/format").blockingHandler(s.blockingDs(this::handleFormatTypeValue), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/types/:name").blockingHandler(s.blockingDs(this::handleDeleteType), false);
    }


    private void handleListLookups(RoutingContext ctx, DatasheetRuntime rt) {
        String dsFilter = ctx.queryParams().get("datasourceId");
        String tableFilter = ctx.queryParams().get("tableName");
        try {
            List<ColumnLookupConfig> list;
            if (rt.getLookupRegistry() == null) {
                list = List.of();
            } else if (dsFilter != null && !dsFilter.isBlank() && tableFilter != null && !tableFilter.isBlank()) {
                list = rt.getLookupRegistry().findForTable(dsFilter, tableFilter);
            } else if (dsFilter != null && !dsFilter.isBlank()) {
                String norm = dsFilter.trim();
                list = rt.getLookupRegistry().listAll().stream()
                        .filter(c -> c.datasourceId().equalsIgnoreCase(norm))
                        .toList();
            } else {
                list = rt.getLookupRegistry().listAll();
            }
            JsonSupport.sendJson(ctx, 200, Map.of("lookups", list));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertLookup(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        try {
            if (rt.getLookupRegistry() == null) {
                JsonSupport.sendError(ctx, 500, "Lookup registry is not initialized");
                return;
            }
            ColumnLookupConfig cfg = JsonSupport.readBody(ctx, ColumnLookupConfig.class);
            ColumnLookupConfig saved = rt.getLookupRegistry().register(cfg);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", saved.datasourceId(), saved.tableName());
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "saved",
                    "lookup", saved,
                    "metadata", saved.toMetadata()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteLookup(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        try {
            if (rt.getLookupRegistry() == null) {
                JsonSupport.sendError(ctx, 500, "Lookup registry is not initialized");
                return;
            }
            String ds = ctx.queryParams().get("datasourceId");
            String tbl = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            if ((ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank())
                    && ctx.body() != null && !ctx.body().isEmpty()) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (ds == null || ds.isBlank()) ds = RouterSupport.textOrNull(body, "datasourceId");
                if (tbl == null || tbl.isBlank()) tbl = RouterSupport.textOrNull(body, "tableName");
                if (col == null || col.isBlank()) col = RouterSupport.textOrNull(body, "columnName");
            }
            if (ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank()) {
                JsonSupport.sendError(ctx, 400, "datasourceId, tableName, and columnName are required");
                return;
            }
            boolean removed = rt.getLookupRegistry().remove(ds, tbl, col);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Lookup not found for " + ds + "." + tbl + "." + col);
                return;
            }
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", ds, tbl);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "deleted",
                    "datasourceId", ds,
                    "tableName", tbl,
                    "columnName", col));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleResolveLookupOptions(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            if (rt.getLookupService() == null) {
                JsonSupport.sendError(ctx, 500, "Lookup service is not initialized");
                return;
            }
            String ds = ctx.queryParams().get("datasourceId");
            String tbl = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            String query = ctx.queryParams().get("query");
            int limit = RouterSupport.parseIntParam(ctx, "limit", 100);
            Map<String, Object> rowContext = null;
            ColumnLookupMetadata adhocLookup = null;

            if (HttpMethod.POST.equals(ctx.request().method()) && ctx.body() != null && !ctx.body().isEmpty()) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (ds == null || ds.isBlank()) ds = RouterSupport.textOrNull(body, "datasourceId");
                if (tbl == null || tbl.isBlank()) tbl = RouterSupport.textOrNull(body, "tableName");
                if (col == null || col.isBlank()) col = RouterSupport.textOrNull(body, "columnName");
                if (query == null) query = RouterSupport.textOrNull(body, "query");
                if (body.has("limit") && body.get("limit").isNumber()) {
                    limit = body.get("limit").asInt();
                }
                if (body.has("rowContext") && body.get("rowContext").isObject()) {
                    rowContext = JsonSupport.MAPPER.convertValue(body.get("rowContext"), new TypeReference<>() {});
                }
                if (body.has("lookup") && body.get("lookup").isObject()) {
                    adhocLookup = JsonSupport.MAPPER.treeToValue(body.get("lookup"), ColumnLookupMetadata.class);
                }
            }

            if (adhocLookup != null) {
                s.iamService.requireAdmin();
            }
            if (ds != null && !ds.isBlank() && tbl != null && !tbl.isBlank()) {
                s.iamService.requireTablePermission(ds, tbl, "read");
            }
            if (adhocLookup != null && adhocLookup.targetTable() != null && !adhocLookup.targetTable().isBlank()) {
                String targetDs = (adhocLookup.targetDatasourceId() == null || adhocLookup.targetDatasourceId().isBlank())
                        ? ds
                        : adhocLookup.targetDatasourceId();
                if (targetDs != null && !targetDs.isBlank()) {
                    s.iamService.requireTablePermission(targetDs, adhocLookup.targetTable(), "read");
                }
            }

            List<LookupOption> options;
            if (adhocLookup != null) {
                options = rt.getLookupService().resolveForMetadata(ds, tbl, adhocLookup, query, limit, rowContext);
            } else {
                if (ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank()) {
                    JsonSupport.sendError(ctx, 400, "datasourceId, tableName, and columnName are required");
                    return;
                }
                options = rt.getLookupService().resolveOptions(ds, tbl, col, query, limit, rowContext);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("options", options));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListTypes(RoutingContext ctx, DatasheetRuntime rt) {
        List<DatasheetTypeDefinition> types = rt.getTypeService() != null ? rt.getTypeService().listAllTypes() : List.of();
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("types", types), "no-cache");
    }

    private void handleListSharedTypes(RoutingContext ctx, DatasheetRuntime rt) {
        List<DatasheetTypeDefinition> types = rt.getTypeService() != null ? rt.getTypeService().listSharedTypes() : List.of();
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("cellId", s.config.cellId(), "types", types), "no-cache");
    }

    private void handleGetType(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        Optional<DatasheetTypeDefinition> def = rt.getTypeService().findType(name);
        if (def.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Unknown datasheet type: " + name);
            return;
        }
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("type", def.get()), "no-cache");
    }

    private void handleRegisterType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            CustomDatasheetTypeConfig cfg = JsonSupport.readBody(ctx, CustomDatasheetTypeConfig.class);
            CustomDatasheetTypeConfig saved = rt.getTypeService().registerCustomType(cfg);
            rt.persist();
            DatasheetTypeDefinition def = saved.toDefinition(s.config.cellId(), rt.getId());
            s.eventBus.publishForDatasheet(rt.getId(), "TYPE_REGISTERED", null, def.name());
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "type", def));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleShareType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean shareable = !body.has("shareable") || body.get("shareable").asBoolean(true);
            CustomDatasheetTypeConfig updated = rt.getTypeService().setShareable(name, shareable);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "type", updated.toDefinition(s.config.cellId(), rt.getId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            boolean removed = rt.getTypeService().unregisterCustomType(name);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Custom datasheet type not found: " + name);
                return;
            }
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "name", name.trim().toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDiscoverPeerTypes(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String target = RouterSupport.firstText(body, "peerBaseUrl", "baseUrl", "cellId", "peer", "typeUri", "uri");
            if (target == null || target.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'peerBaseUrl', 'cellId', or 'typeUri'");
                return;
            }
            List<DatasheetTypeDefinition> shared = rt.getTypeService().discoverPeerSharedTypes(target);
            JsonSupport.sendJson(ctx, 200, Map.of("types", shared));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleLinkRemoteType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String uri = RouterSupport.firstText(body, "typeUri", "uri", "sourceUri");
            if (uri == null || uri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'typeUri' field");
                return;
            }
            String peerBaseUrl = RouterSupport.firstText(body, "peerBaseUrl", "baseUrl");
            String localName = RouterSupport.firstText(body, "localName", "name");
            CustomDatasheetTypeConfig linked = rt.getTypeService().linkRemoteType(uri, peerBaseUrl, localName);
            rt.persist();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "linked", "type", linked.toDefinition(s.config.cellId(), rt.getId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleAssignColumnType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dsId = RouterSupport.textOrNull(body, "datasourceId");
            String table = RouterSupport.textOrNull(body, "tableName");
            String col = RouterSupport.textOrNull(body, "columnName");
            if (dsId == null || table == null || col == null) {
                JsonSupport.sendError(ctx, 400, "Provide datasourceId, tableName, and columnName");
                return;
            }
            String typeName = RouterSupport.firstText(body, "typeName", "customType", "name");
            ColumnTypeBinding binding = rt.getTypeService().assignColumnType(dsId, table, col, typeName);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "binding", binding == null ? Map.of() : binding));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleClearColumnType(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            String dsId = ctx.queryParams().get("datasourceId");
            String table = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            if (dsId == null || table == null || col == null) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (dsId == null) dsId = RouterSupport.textOrNull(body, "datasourceId");
                if (table == null) table = RouterSupport.textOrNull(body, "tableName");
                if (col == null) col = RouterSupport.textOrNull(body, "columnName");
            }
            if (dsId == null || table == null || col == null) {
                JsonSupport.sendError(ctx, 400, "Provide datasourceId, tableName, and columnName");
                return;
            }
            boolean cleared = rt.getTypeService().clearColumnType(dsId, table, col);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of("status", cleared ? "cleared" : "unchanged"));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleValidateTypeValue(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
            Object val = Boolean.TRUE.equals(body.get("nullValue")) ? null : body.get("value");
            DatasheetTypeResponse resp = rt.getTypeService().validateValue(
                    name,
                    val,
                    body.get("datasourceId") == null ? null : String.valueOf(body.get("datasourceId")),
                    body.get("tableName") == null ? null : String.valueOf(body.get("tableName")),
                    body.get("columnName") == null ? null : String.valueOf(body.get("columnName")),
                    Map.of());
            JsonSupport.sendJson(ctx, resp.isValid() ? 200 : 422, resp);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleFormatTypeValue(RoutingContext ctx, DatasheetRuntime rt) {
        if (rt.getTypeService() == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
            DatasheetTypeResponse resp = rt.getTypeService().formatValue(name, body.get("value"));
            JsonSupport.sendJson(ctx, 200, resp);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }
}
