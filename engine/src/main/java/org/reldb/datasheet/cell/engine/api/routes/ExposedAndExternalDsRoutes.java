package org.reldb.datasheet.cell.engine.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenamedException;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.cell.engine.api.HttpEtagSupport;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.RouterSupport;

/**
 * Route module for ExposedAndExternalDs.
 */
@RequiredArgsConstructor
public class ExposedAndExternalDsRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/resources").blockingHandler(s.blocking(this::handleListExposedResources), false);
        router.post("/api/v1/resources").blockingHandler(s.blocking(this::handleExposeResource), false);
        router.patch("/api/v1/resources/:name").blockingHandler(s.blocking(this::handlePatchExposedResource), false);
        router.delete("/api/v1/resources/:name").blockingHandler(s.blocking(this::handleUnexposeResource), false);
        router.get("/api/v1/resources/:name").blockingHandler(s.blocking(this::handleGetExposedResource), false);
        router.get("/api/v1/resources/:name/tables").blockingHandler(s.blocking(this::handleListExposedResourceTables), false);
        router.get("/api/v1/resources/:name/tables/:table/schema").blockingHandler(s.blocking(this::handleExposedResourceSchema), false);
        router.get("/api/v1/resources/:name/tables/:table/rows").blockingHandler(s.blocking(this::handleListExposedResourceRows), false);
        router.get("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleGetExposedResourceRow), false);
        router.post("/api/v1/resources/:name/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertExposedResourceRow), false);
        router.patch("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateExposedResourceRow), false);
        router.put("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateExposedResourceRow), false);
        router.delete("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteExposedResourceRow), false);
        router.post("/api/v1/resources/:name/query").blockingHandler(s.blocking(this::handleQueryExposedResource), false);
        router.get("/api/v1/ds").blockingHandler(s.blocking(this::handleListExternalDs), false);
        router.post("/api/v1/ds/discover").blockingHandler(s.blocking(this::handleDiscoverPeerResources), false);
        router.post("/api/v1/ds/preview").blockingHandler(s.blocking(this::handlePreviewExternalDs), false);
        router.post("/api/v1/ds").blockingHandler(s.blocking(this::handleLinkExternalDs), false);
        router.patch("/api/v1/ds/:id").blockingHandler(s.blocking(this::handleUpdateExternalDs), false);
        router.post("/api/v1/ds/:id/refresh").blockingHandler(s.blocking(this::handleRefreshExternalDs), false);
        router.delete("/api/v1/ds/:id").blockingHandler(s.blocking(this::handleUnregisterExternalDs), false);
        router.get("/api/v1/ds/:id/tables").blockingHandler(s.blocking(this::handleListExternalDsTables), false);
        router.get("/api/v1/ds/:id/tables/:table/schema").blockingHandler(s.blocking(this::handleExternalDsSchema), false);
        router.get("/api/v1/ds/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleListExternalDsRows), false);
        router.post("/api/v1/ds/:id/tables/:table/rows").blockingHandler(s.blocking(this::handleInsertExternalDsRow), false);
        router.patch("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateExternalDsRow), false);
        router.put("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleUpdateExternalDsRow), false);
        router.delete("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blocking(this::handleDeleteExternalDsRow), false);
        router.post("/api/v1/ds/:id/query").blockingHandler(s.blocking(this::handleQueryExternalDs), false);
    }


    private void handleListExposedResources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "cellId", s.config.cellId(),
                "resources", s.exposedResourceService.listSummaries(s.config.cellId())));
    }

    private void handleExposeResource(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            ExposedResourceRequest req = JsonSupport.readBody(ctx, ExposedResourceRequest.class);
            ExposedDatasourceResource saved = s.exposedResourceService.expose(s.config.cellId(), req);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, s.exposedResourceService.toSummary(s.config.cellId(), saved, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePatchExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            s.iamService.requireAdmin();
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            ExposedDatasourceResource updated = s.exposedResourceService.patch(name, updates);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, s.exposedResourceService.toSummary(s.config.cellId(), updated, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnexposeResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            s.iamService.requireAdmin();
            if (!s.exposedResourceService.unexpose(name)) {
                JsonSupport.sendError(ctx, 404, "Exposed resource not found: " + name);
                return;
            }
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unexposed", "resourceName", name));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            JsonSupport.sendJsonWithEtag(ctx, 200, s.exposedResourceService.describeResource(s.config.cellId(), name), "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExposedResourceTables(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            List<String> tables = s.exposedResourceService.listTables(name);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "resourceName", name,
                    "resourceUri", CellUri.forResource(s.config.cellId(), name).toString(),
                    "tables", tables));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleExposedResourceSchema(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        try {
            TableMetadata meta = s.enrichSchema(s.exposedResourceService.inspectTable(name, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExposedResourceRows(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            QueryResult result = s.exposedResourceService.listRows(
                    name, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleGetExposedResourceRow(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        try {
            Optional<Map<String, Object>> row = s.exposedResourceService.findByPrimaryKey(name, table, pk);
            if (row.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Row not found for primary key: " + pk);
                return;
            }
            JsonSupport.sendJsonWithEtag(ctx, 200, Map.of("row", row.get()), "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private Optional<ExposedDatasourceResource> resolveWritableResource(RoutingContext ctx, String name, String table) {
        try {
            return Optional.of(s.exposedResourceService.requireWritable(name, table));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
            return Optional.empty();
        }
    }

    private void handleInsertExposedResourceRow(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        resolveWritableResource(ctx, ctx.pathParam("name"), table)
                .ifPresent(res -> s.executeGuardedInsert(ctx, res.datasourceId(), table));
    }

    private void handleUpdateExposedResourceRow(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        resolveWritableResource(ctx, name, table)
                .ifPresent(res -> {
                    if (HttpEtagSupport.hasIfMatch(ctx)) {
                        try {
                            String currentEtag = s.exposedResourceService.findByPrimaryKey(name, table, pk)
                                    .map(r -> HttpEtagSupport.strongEtagForJson(Map.of("row", r)))
                                    .orElse(null);
                            if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag,
                                    "resource '" + name + "/" + table + "/" + pk + "'")) {
                                return;
                            }
                        } catch (Exception e) {
                            RouterSupport.sendResourceException(ctx, e, 500);
                            return;
                        }
                    }
                    s.executeGuardedUpdate(ctx, res.datasourceId(), table, pk, override);
                });
    }

    private void handleDeleteExposedResourceRow(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        resolveWritableResource(ctx, name, table)
                .ifPresent(res -> {
                    if (HttpEtagSupport.hasIfMatch(ctx)) {
                        try {
                            String currentEtag = s.exposedResourceService.findByPrimaryKey(name, table, pk)
                                    .map(r -> HttpEtagSupport.strongEtagForJson(Map.of("row", r)))
                                    .orElse(null);
                            if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag,
                                    "resource '" + name + "/" + table + "/" + pk + "'")) {
                                return;
                            }
                        } catch (Exception e) {
                            RouterSupport.sendResourceException(ctx, e, 500);
                            return;
                        }
                    }
                    s.executeGuardedDelete(ctx, res.datasourceId(), table, pk);
                });
    }

    private void handleQueryExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = s.exposedResourceService.executeQuery(name, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExternalDs(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("dsDatasources", s.externalDsCatalog.listSummaries()));
    }

    private void handleDiscoverPeerResources(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String target = RouterSupport.firstText(body, "peerBaseUrl", "baseUrl", "cellId", "peer", "resourceUri", "uri");
            if (target == null || target.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'peerBaseUrl', 'cellId', or 'resourceUri' to discover peer resources");
                return;
            }
            ExternalDsDataService.PeerDiscoveryResult discovered = s.externalDsDataService.discoverPeer(target);
            JsonSupport.sendJson(ctx, 200, discovered);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handlePreviewExternalDs(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String rawUri = RouterSupport.firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String peerBaseUrl = RouterSupport.textOrNull(body, "peerBaseUrl");
            JsonSupport.sendJson(ctx, 200, s.externalDsDataService.preview(rawUri, peerBaseUrl));
        } catch (DatasourceRenamedException e) {
            RouterSupport.sendResourceException(ctx, e, 410);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleLinkExternalDs(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String rawUri = RouterSupport.firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String id = RouterSupport.textOrNull(body, "id");
            String peerBaseUrl = RouterSupport.textOrNull(body, "peerBaseUrl");
            boolean readOnly = body.path("readOnly").asBoolean(false);
            String description = RouterSupport.textOrNull(body, "description");

            ExternalDsConfig cfg = s.externalDsDataService.link(id, rawUri, peerBaseUrl, readOnly, description);
            s.datasheetManager.clearRenameRecord("DS", cfg.id());
            s.datasheetManager.persistActive();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "linked");
            out.put("id", cfg.id());
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("resourceUri", cfg.resourceUri());
            out.put("cellId", cfg.cellId());
            out.put("peerBaseUrl", cfg.peerBaseUrl());
            out.put("targetKind", cfg.targetKind());
            out.put("tables", cfg.tables());
            out.put("readOnly", cfg.effectiveReadOnly());
            out.put("allowQuery", cfg.allowQuery());
            out.put("description", cfg.description());
            JsonSupport.sendJson(ctx, 201, out);
        } catch (DatasourceRenamedException e) {
            RouterSupport.sendResourceException(ctx, e, 410);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleUpdateExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String peerBaseUrl = RouterSupport.textOrNull(body, "peerBaseUrl");
            Boolean readOnly = body.has("readOnly") && !body.get("readOnly").isNull()
                    ? body.get("readOnly").asBoolean()
                    : null;
            String description = body.has("description")
                    ? (body.get("description").isNull() ? "" : body.get("description").asText())
                    : null;
            Map<String, String> defaultQueryParams = null;
            if (body.has("defaultQueryParams") && body.get("defaultQueryParams").isObject()) {
                Map<String, String> qp = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : body.get("defaultQueryParams").properties()) {
                    qp.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText());
                }
                defaultQueryParams = qp;
            }
            ExternalDsConfig updated = s.externalDsDataService.updateConfig(
                    id, peerBaseUrl, readOnly, description, defaultQueryParams);
            if (body.path("refresh").asBoolean(false)) {
                updated = s.externalDsDataService.refresh(id);
            }
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !ExternalDsCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = s.datasheetManager.renameDatasource("DS", updated.id(), newId);
                s.publishDatasourceRenamedEvent(renameRes);
                updated = s.externalDsCatalog.get(String.valueOf(renameRes.get("bareNewId")));
            }
            s.datasheetManager.persistActive();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("resourceUri", updated.resourceUri());
            out.put("peerBaseUrl", updated.peerBaseUrl());
            out.put("tables", updated.tables());
            out.put("readOnly", updated.effectiveReadOnly());
            out.put("localReadOnly", updated.readOnly());
            out.put("remoteReadOnly", updated.remoteReadOnly());
            out.put("allowQuery", updated.allowQuery());
            out.put("description", updated.description());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "DS", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 400);
        }
    }

    private void handleRefreshExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireAdmin();
            ExternalDsConfig cfg = s.externalDsDataService.refresh(id);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "refreshed",
                    "id", cfg.id(),
                    "datasourceId", cfg.fullDatasourceId(),
                    "tables", cfg.tables(),
                    "readOnly", cfg.effectiveReadOnly(),
                    "allowQuery", cfg.allowQuery()));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleUnregisterExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireAdmin();
            if (!s.externalDsCatalog.unregister(id)) {
                s.sendMissingOrRenamedError(ctx, "DS", id, 404, "External ds:// datasource not found: " + id);
                return;
            }
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListExternalDsTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "ds:" + ExternalDsCatalog.normalizeId(id);
        try {
            List<String> tables = s.filterReadableTables(normDs, s.externalDsDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables));
        } catch (Exception e) {
            if (!s.externalDsCatalog.contains(id) && s.rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleExternalDsSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            s.iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            TableMetadata meta = s.enrichSchema(s.externalDsDataService.inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (Exception e) {
            if (!s.externalDsCatalog.contains(id) && s.rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListExternalDsRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            QueryResult result = s.externalDsDataService.listRows(
                    id, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            if (!s.externalDsCatalog.contains(id) && s.rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = s.externalDsDataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            if (!s.externalDsCatalog.contains(id) && s.rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }
}
