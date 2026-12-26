package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.store.DatasourceRenamedException;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.resource.ExposedDatasourceResource;
import org.reldb.datasheet.resource.ExposedResourceRequest;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsConfig;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for ExposedAndExternalDs.
 */
@RequiredArgsConstructor
public class ExposedAndExternalDsRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources").blockingHandler(s.blockingDs(this::handleListExposedResources), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/resources").blockingHandler(s.blockingDs(this::handleExposeResource), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/resources/:name").blockingHandler(s.blockingDs(this::handlePatchExposedResource), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/resources/:name").blockingHandler(s.blockingDs(this::handleUnexposeResource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources/:name").blockingHandler(s.blockingDs(this::handleGetExposedResource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables").blockingHandler(s.blockingDs(this::handleListExposedResourceTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/schema").blockingHandler(s.blockingDs(this::handleExposedResourceSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListExposedResourceRows), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleGetExposedResourceRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertExposedResourceRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateExposedResourceRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateExposedResourceRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteExposedResourceRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/resources/:name/query").blockingHandler(s.blockingDs(this::handleQueryExposedResource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/ds").blockingHandler(s.blockingDs(this::handleListExternalDs), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/discover").blockingHandler(s.blockingDs(this::handleDiscoverPeerResources), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/preview").blockingHandler(s.blockingDs(this::handlePreviewExternalDs), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds").blockingHandler(s.blockingDs(this::handleLinkExternalDs), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/ds/:id").blockingHandler(s.blockingDs(this::handleUpdateExternalDs), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/refresh").blockingHandler(s.blockingDs(this::handleRefreshExternalDs), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/ds/:id").blockingHandler(s.blockingDs(this::handleUnregisterExternalDs), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables").blockingHandler(s.blockingDs(this::handleListExternalDsTables), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handleExternalDsSchema), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListExternalDsRows), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertExternalDsRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateExternalDsRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateExternalDsRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteExternalDsRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/query").blockingHandler(s.blockingDs(this::handleQueryExternalDs), false);
    }


    private void handleListExposedResources(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> filtered = rt.getExposedResourceService().listSummaries(s.config.siteId()).stream()
                .filter(r -> s.canReadDatasource(String.valueOf(r.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "siteId", s.config.siteId(),
                "resources", filtered));
    }

    private void handleExposeResource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            ExposedResourceRequest req = JsonSupport.readBody(ctx, ExposedResourceRequest.class);
            ExposedDatasourceResource saved = rt.getExposedResourceService().expose(s.config.siteId(), req);
            rt.persist();
            JsonSupport.sendJson(ctx, 201, rt.getExposedResourceService().toSummary(s.config.siteId(), saved, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePatchExposedResource(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        try {
            s.iamService.requireAdmin();
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            ExposedDatasourceResource updated = rt.getExposedResourceService().patch(name, updates);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, rt.getExposedResourceService().toSummary(s.config.siteId(), updated, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnexposeResource(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        try {
            s.iamService.requireAdmin();
            if (!rt.getExposedResourceService().unexpose(name)) {
                JsonSupport.sendError(ctx, 404, "Exposed resource not found: " + name);
                return;
            }
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unexposed", "resourceName", name));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetExposedResource(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        try {
            JsonSupport.sendJsonWithEtag(ctx, 200, rt.getExposedResourceService().describeResource(s.config.siteId(), name), "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExposedResourceTables(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        try {
            List<String> tables = rt.getExposedResourceService().listTables(name);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "resourceName", name,
                    "resourceUri", SiteUri.forResource(s.config.siteId(), rt.getId(), name).toString(),
                    "tables", tables));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleExposedResourceSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        try {
            TableMetadata meta = s.enrichSchema(rt, rt.getExposedResourceService().inspectTable(name, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExposedResourceRows(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            QueryResult result = rt.getExposedResourceService().listRows(
                    name, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleGetExposedResourceRow(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        try {
            Optional<Map<String, Object>> rowOpt = rt.getExposedResourceService().findByPrimaryKey(name, table, pk);
            if (rowOpt.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Row not found for primary key: " + pk);
                return;
            }
            Map<String, Object> row = rowOpt.get();
            String etag = HttpEtagSupport.strongEtagForRow(row);
            if (HttpEtagSupport.sendNotModifiedIfMatches(ctx, etag, "no-cache")) {
                return;
            }
            ctx.response()
                    .putHeader("ETag", etag)
                    .putHeader("Cache-Control", "no-cache");
            JsonSupport.sendJson(ctx, 200, Map.of("row", row, "etag", etag));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private Optional<ExposedDatasourceResource> resolveWritableResource(RoutingContext ctx, DatasheetRuntime rt, String name, String table) {
        try {
            return Optional.of(rt.getExposedResourceService().requireWritable(name, table));
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
            return Optional.empty();
        }
    }

    private void handleInsertExposedResourceRow(RoutingContext ctx, DatasheetRuntime rt) {
        String table = ctx.pathParam("table");
        resolveWritableResource(ctx, rt, ctx.pathParam("name"), table)
                .ifPresent(res -> s.executeGuardedInsert(ctx, rt, res.datasourceId(), table));
    }

    private void handleUpdateExposedResourceRow(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        resolveWritableResource(ctx, rt, name, table)
                .ifPresent(res -> s.executeGuardedUpdate(ctx, rt, res.datasourceId(), table, pk, override));
    }

    private void handleDeleteExposedResourceRow(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        resolveWritableResource(ctx, rt, name, table)
                .ifPresent(res -> s.executeGuardedDelete(ctx, rt, res.datasourceId(), table, pk));
    }

    private void handleQueryExposedResource(RoutingContext ctx, DatasheetRuntime rt) {
        String name = ctx.pathParam("name");
        try {
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = rt.getExposedResourceService().executeQuery(name, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> filtered = rt.getExternalDsCatalog().listSummaries().stream()
                .filter(ds -> s.canReadDatasource(String.valueOf(ds.get("datasourceId"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("dsDatasources", filtered));
    }

    private void handleDiscoverPeerResources(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String target = RouterSupport.firstText(body, "peerBaseUrl", "baseUrl", "siteId", "cellId", "peer", "resourceUri", "uri");
            if (target == null || target.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'peerBaseUrl', 'siteId', or 'resourceUri' to discover peer resources");
                return;
            }
            ExternalDsDataService.PeerDiscoveryResult discovered = rt.getExternalDsDataService().discoverPeer(target);
            JsonSupport.sendJson(ctx, 200, discovered);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handlePreviewExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String rawUri = RouterSupport.firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String peerBaseUrl = RouterSupport.textOrNull(body, "peerBaseUrl");
            JsonSupport.sendJson(ctx, 200, rt.getExternalDsDataService().preview(rawUri, peerBaseUrl));
        } catch (DatasourceRenamedException e) {
            RouterSupport.sendResourceException(ctx, e, 410);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleLinkExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireDatasourcePermission("ds:*", IamAction.ALTER);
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

            ExternalDsConfig cfg = rt.getExternalDsDataService().link(id, rawUri, peerBaseUrl, readOnly, description);
            rt.clearRenameRecord("DS", cfg.id());
            rt.persist();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "linked");
            out.put("id", cfg.id());
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("resourceUri", cfg.resourceUri());
            out.put("siteId", cfg.siteId());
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

    private void handleUpdateExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("ds:" + ExternalDsCatalog.normalizeId(id), IamAction.ALTER);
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
            ExternalDsConfig updated = rt.getExternalDsDataService().updateConfig(
                    id, peerBaseUrl, readOnly, description, defaultQueryParams);
            if (body.path("refresh").asBoolean(false)) {
                updated = rt.getExternalDsDataService().refresh(id);
            }
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !ExternalDsCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = rt.renameDatasource("DS", updated.id(), newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                updated = rt.getExternalDsCatalog().get(String.valueOf(renameRes.get("bareNewId")));
            }
            rt.persist();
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
            s.sendMissingOrRenamedError(ctx, rt, "DS", id, 404, e.getMessage());
        } catch (Exception e) {
            RouterSupport.sendResourceException(ctx, e, 400);
        }
    }

    private void handleRefreshExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireDatasourcePermission("ds:" + ExternalDsCatalog.normalizeId(id), IamAction.ALTER);
            ExternalDsConfig cfg = rt.getExternalDsDataService().refresh(id);
            rt.persist();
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

    private void handleUnregisterExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String fullId = "ds:" + ExternalDsCatalog.normalizeId(id);
        try {
            s.iamService.requireDatasourcePermission(fullId, IamAction.DELETE);
            if (!rt.getExternalDsCatalog().unregister(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "DS", id, 404, "External ds:// datasource not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, fullId);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListExternalDsTables(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String normDs = "ds:" + ExternalDsCatalog.normalizeId(id);
        try {
            List<String> tables = s.filterReadableTables(normDs, rt.getExternalDsDataService().listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables));
        } catch (Exception e) {
            if (!rt.getExternalDsCatalog().contains(id) && s.rejectIfDatasourceRenamed(ctx, rt, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleExternalDsSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            s.iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            TableMetadata meta = s.enrichSchema(rt, rt.getExternalDsDataService().inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (Exception e) {
            if (!rt.getExternalDsCatalog().contains(id) && s.rejectIfDatasourceRenamed(ctx, rt, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleListExternalDsRows(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            QueryResult result = rt.getExternalDsDataService().listRows(
                    id, table, RouterSupport.collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (Exception e) {
            if (!rt.getExternalDsCatalog().contains(id) && s.rejectIfDatasourceRenamed(ctx, rt, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertExternalDsRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedInsert(ctx, rt, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateExternalDsRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteExternalDsRow(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        s.executeGuardedDelete(ctx, rt, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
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
            QueryResult result = rt.getExternalDsDataService().executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            if (!rt.getExternalDsCatalog().contains(id) && s.rejectIfDatasourceRenamed(ctx, rt, "DS", id)) {
                return;
            }
            RouterSupport.sendResourceException(ctx, e, 502);
        }
    }
}
