package org.reldb.datasheet.cell.engine.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.lookup.ColumnLookupConfig;
import org.reldb.datasheet.cell.engine.type.ColumnTypeBinding;
import org.reldb.datasheet.cell.engine.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.cell.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.RouterSupport;

/**
 * Route module for LookupAndType.
 */
@RequiredArgsConstructor
public class LookupAndTypeRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/lookups").blockingHandler(s.blocking(this::handleListLookups), false);
        router.put("/api/v1/lookups").blockingHandler(s.blocking(this::handleUpsertLookup), false);
        router.post("/api/v1/lookups").blockingHandler(s.blocking(this::handleUpsertLookup), false);
        router.delete("/api/v1/lookups").blockingHandler(s.blocking(this::handleDeleteLookup), false);
        router.get("/api/v1/lookups/options").blockingHandler(s.blocking(this::handleResolveLookupOptions), false);
        router.post("/api/v1/lookups/options").blockingHandler(s.blocking(this::handleResolveLookupOptions), false);
        router.get("/api/v1/types").blockingHandler(s.blocking(this::handleListTypes), false);
        router.get("/api/v1/types/shared").blockingHandler(s.blocking(this::handleListSharedTypes), false);
        router.post("/api/v1/types").blockingHandler(s.blocking(this::handleRegisterType), false);
        router.post("/api/v1/types/discover").blockingHandler(s.blocking(this::handleDiscoverPeerTypes), false);
        router.post("/api/v1/types/link").blockingHandler(s.blocking(this::handleLinkRemoteType), false);
        router.put("/api/v1/types/columns").blockingHandler(s.blocking(this::handleAssignColumnType), false);
        router.post("/api/v1/types/columns").blockingHandler(s.blocking(this::handleAssignColumnType), false);
        router.delete("/api/v1/types/columns").blockingHandler(s.blocking(this::handleClearColumnType), false);
        router.get("/api/v1/types/:name").blockingHandler(s.blocking(this::handleGetType), false);
        router.post("/api/v1/types/:name/share").blockingHandler(s.blocking(this::handleShareType), false);
        router.post("/api/v1/types/:name/validate").blockingHandler(s.blocking(this::handleValidateTypeValue), false);
        router.post("/api/v1/types/:name/format").blockingHandler(s.blocking(this::handleFormatTypeValue), false);
        router.delete("/api/v1/types/:name").blockingHandler(s.blocking(this::handleDeleteType), false);
    }


    private void handleListLookups(RoutingContext ctx) {
        String dsFilter = ctx.queryParams().get("datasourceId");
        String tableFilter = ctx.queryParams().get("tableName");
        try {
            List<ColumnLookupConfig> list;
            if (s.lookupRegistry == null) {
                list = List.of();
            } else if (dsFilter != null && !dsFilter.isBlank() && tableFilter != null && !tableFilter.isBlank()) {
                list = s.lookupRegistry.findForTable(dsFilter, tableFilter);
            } else if (dsFilter != null && !dsFilter.isBlank()) {
                String norm = dsFilter.trim();
                list = s.lookupRegistry.listAll().stream()
                        .filter(c -> c.datasourceId().equalsIgnoreCase(norm))
                        .toList();
            } else {
                list = s.lookupRegistry.listAll();
            }
            JsonSupport.sendJson(ctx, 200, Map.of("lookups", list));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertLookup(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            if (s.lookupRegistry == null) {
                JsonSupport.sendError(ctx, 500, "Lookup registry is not initialized");
                return;
            }
            ColumnLookupConfig cfg = JsonSupport.readBody(ctx, ColumnLookupConfig.class);
            ColumnLookupConfig saved = s.lookupRegistry.register(cfg);
            s.datasheetManager.persistActive();
            s.eventBus.publish("SCHEMA_ALTERED", saved.datasourceId(), saved.tableName());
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

    private void handleDeleteLookup(RoutingContext ctx) {
        s.iamService.requireAdmin();
        try {
            if (s.lookupRegistry == null) {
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
            boolean removed = s.lookupRegistry.remove(ds, tbl, col);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Lookup not found for " + ds + "." + tbl + "." + col);
                return;
            }
            s.datasheetManager.persistActive();
            s.eventBus.publish("SCHEMA_ALTERED", ds, tbl);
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

    private void handleResolveLookupOptions(RoutingContext ctx) {
        try {
            if (s.lookupService == null) {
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
                options = s.lookupService.resolveForMetadata(ds, tbl, adhocLookup, query, limit, rowContext);
            } else {
                if (ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank()) {
                    JsonSupport.sendError(ctx, 400, "datasourceId, tableName, and columnName are required");
                    return;
                }
                options = s.lookupService.resolveOptions(ds, tbl, col, query, limit, rowContext);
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

    private void handleListTypes(RoutingContext ctx) {
        List<DatasheetTypeDefinition> types = s.typeService != null ? s.typeService.listAllTypes() : List.of();
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("types", types), "no-cache");
    }

    private void handleListSharedTypes(RoutingContext ctx) {
        List<DatasheetTypeDefinition> types = s.typeService != null ? s.typeService.listSharedTypes() : List.of();
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("cellId", s.config.cellId(), "types", types), "no-cache");
    }

    private void handleGetType(RoutingContext ctx) {
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        Optional<DatasheetTypeDefinition> def = s.typeService.findType(name);
        if (def.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Unknown datasheet type: " + name);
            return;
        }
        JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("type", def.get()), "no-cache");
    }

    private void handleRegisterType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            CustomDatasheetTypeConfig cfg = JsonSupport.readBody(ctx, CustomDatasheetTypeConfig.class);
            CustomDatasheetTypeConfig saved = s.typeService.registerCustomType(cfg);
            s.datasheetManager.persistActive();
            DatasheetTypeDefinition def = saved.toDefinition(s.config.cellId());
            s.eventBus.publish("TYPE_REGISTERED", null, def.name());
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "type", def));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleShareType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean shareable = !body.has("shareable") || body.get("shareable").asBoolean(true);
            CustomDatasheetTypeConfig updated = s.typeService.setShareable(name, shareable);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "type", updated.toDefinition(s.config.cellId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            boolean removed = s.typeService.unregisterCustomType(name);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Custom datasheet type not found: " + name);
                return;
            }
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "name", name.trim().toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDiscoverPeerTypes(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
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
            List<DatasheetTypeDefinition> shared = s.typeService.discoverPeerSharedTypes(target);
            JsonSupport.sendJson(ctx, 200, Map.of("types", shared));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleLinkRemoteType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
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
            CustomDatasheetTypeConfig linked = s.typeService.linkRemoteType(uri, peerBaseUrl, localName);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "linked", "type", linked.toDefinition(s.config.cellId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleAssignColumnType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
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
            ColumnTypeBinding binding = s.typeService.assignColumnType(dsId, table, col, typeName);
            s.datasheetManager.persistActive();
            s.eventBus.publish("SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "binding", binding == null ? Map.of() : binding));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleClearColumnType(RoutingContext ctx) {
        s.iamService.requireAdmin();
        if (s.typeService == null) {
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
            boolean cleared = s.typeService.clearColumnType(dsId, table, col);
            s.datasheetManager.persistActive();
            s.eventBus.publish("SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of("status", cleared ? "cleared" : "unchanged"));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleValidateTypeValue(RoutingContext ctx) {
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
            Object val = Boolean.TRUE.equals(body.get("nullValue")) ? null : body.get("value");
            DatasheetTypeResponse resp = s.typeService.validateValue(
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

    private void handleFormatTypeValue(RoutingContext ctx) {
        if (s.typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = RouterSupport.readOptionalJsonMap(ctx);
            DatasheetTypeResponse resp = s.typeService.formatValue(name, body.get("value"));
            JsonSupport.sendJson(ctx, 200, resp);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }
}
