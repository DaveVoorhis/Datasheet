package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.derived.DerivedDefinitionMode;
import org.reldb.datasheet.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.derived.DerivedGraphSpec;
import org.reldb.datasheet.derived.DerivedQbeSpec;
import org.reldb.datasheet.derived.MissingViewParametersException;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;

/**
 * Route module for View.
 */
@RequiredArgsConstructor
public class ViewRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get("/api/v1/views").blockingHandler(s.blocking(this::handleListDerivedDatasources), false);
        router.post("/api/v1/views/translate").blockingHandler(s.blocking(this::handleTranslateDerivedDatasource), false);
        router.post("/api/v1/views/preview").blockingHandler(s.blocking(this::handlePreviewDerivedDatasource), false);
        router.post("/api/v1/views/query").blockingHandler(s.blocking(this::handleQueryDerivedDatasource), false);
        router.post("/api/v1/views").blockingHandler(s.blocking(this::handleCreateDerivedDatasource), false);
        router.get("/api/v1/views/:id").blockingHandler(s.blocking(this::handleGetDerivedDatasource), false);
        router.patch("/api/v1/views/:id").blockingHandler(s.blocking(this::handleUpdateDerivedDatasource), false);
        router.put("/api/v1/views/:id").blockingHandler(s.blocking(this::handleUpdateDerivedDatasource), false);
        router.delete("/api/v1/views/:id").blockingHandler(s.blocking(this::handleDeleteDerivedDatasource), false);
        router.post("/api/v1/views/:id/refresh").blockingHandler(s.blocking(this::handleRefreshDerivedDatasource), false);
        router.post("/api/v1/views/:id/invoke").blockingHandler(s.blocking(this::handleInvokeDerivedDatasource), false);
        router.get("/api/v1/views/:id/schema").blockingHandler(s.blocking(this::handleDerivedTableSchema), false);
        router.get("/api/v1/views/:id/rows").blockingHandler(s.blocking(this::handleListDerivedRows), false);
        router.post("/api/v1/views/:id/rows").blockingHandler(s.blocking(this::handleInsertDerivedRow), false);
        router.patch("/api/v1/views/:id/rows/:pk").blockingHandler(s.blocking(this::handleUpdateDerivedRow), false);
        router.put("/api/v1/views/:id/rows/:pk").blockingHandler(s.blocking(this::handleUpdateDerivedRow), false);
        router.delete("/api/v1/views/:id/rows/:pk").blockingHandler(s.blocking(this::handleDeleteDerivedRow), false);
        router.post("/api/v1/views/:id/query").blockingHandler(s.blocking(this::handleQueryDerivedDatasource), false);
    }


    private void handleListDerivedDatasources(RoutingContext ctx) {
        List<Map<String, Object>> views = s.derivedCatalog.listSummaries().stream()
                .filter(v -> s.canReadResource(IamResourceType.VIEW, String.valueOf(v.get("id")))
                        || s.iamService.hasTablePermission(s.iamService.currentPrincipalOrDefault(),
                                DerivedDatasourceConfig.DATASOURCE_ID, String.valueOf(v.get("id")), "read"))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasourceId", DerivedDatasourceConfig.DATASOURCE_ID,
                "derivedDatasources", views));
    }

    private void handleTranslateDerivedDatasource(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DerivedDefinitionMode sourceMode = body.has("sourceMode") && !body.get("sourceMode").isNull() && !body.get("sourceMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("sourceMode").asText().trim().toUpperCase(java.util.Locale.ROOT))
                    : DerivedDefinitionMode.SQL;
            DerivedDefinitionMode targetMode = body.has("targetMode") && !body.get("targetMode").isNull() && !body.get("targetMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("targetMode").asText().trim().toUpperCase(java.util.Locale.ROOT))
                    : sourceMode;
            DerivedDatasourceConfig.DerivationKind kind = body.has("kind") && !body.get("kind").isNull() && !body.get("kind").asText().isBlank()
                    ? DerivedDatasourceConfig.DerivationKind.valueOf(body.get("kind").asText().trim().toUpperCase(java.util.Locale.ROOT))
                    : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL;
            String sourceDatasourceId = RouterSupport.textOrNull(body, "sourceDatasourceId");
            List<DerivedDatasourceConfig.DerivedInput> inputs = body.has("inputs") && body.get("inputs").isArray()
                    ? JsonSupport.MAPPER.convertValue(body.get("inputs"), new TypeReference<>() {})
                    : List.of();
            String sql = body.has("sql") && !body.get("sql").isNull() ? body.get("sql").asText() : "";
            DerivedGraphSpec graph = body.has("graph") && !body.get("graph").isNull()
                    ? JsonSupport.MAPPER.treeToValue(body.get("graph"), DerivedGraphSpec.class)
                    : null;
            DerivedQbeSpec qbe = body.has("qbe") && !body.get("qbe").isNull()
                    ? JsonSupport.MAPPER.treeToValue(body.get("qbe"), DerivedQbeSpec.class)
                    : null;

            DerivedDefinitionTranslator.TranslationResult res = s.derivedDataService.translateDefinition(
                    sourceMode, targetMode, kind, sourceDatasourceId, inputs, sql, graph, qbe);
            JsonSupport.sendJson(ctx, 200, res);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePreviewDerivedDatasource(RoutingContext ctx) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DerivedDatasourceConfig cfg = JsonSupport.MAPPER.treeToValue(body, DerivedDatasourceConfig.class);
            Map<String, Object> paramValues = RouterSupport.extractParamValuesFromJson(body);
            Map<String, Object> result = s.derivedDataService.preview(cfg, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCreateDerivedDatasource(RoutingContext ctx) {
        try {
            s.iamService.requireResourcePermission(IamResourceType.VIEW, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);
            DerivedDatasourceConfig cfg = JsonSupport.MAPPER.treeToValue(body, DerivedDatasourceConfig.class);
            if (s.derivedCatalog.contains(cfg.id()) && !body.path("overwrite").asBoolean(false)) {
                JsonSupport.sendError(ctx, 400, "View already exists: " + cfg.id());
                return;
            }
            Map<String, Object> paramValues = RouterSupport.extractParamValuesFromJson(body);
            DerivedDatasourceConfig saved = s.derivedDataService.createOrUpdate(cfg, refresh, paramValues);
            s.datasheetManager.clearRenameRecord("VIEW", saved.id());
            s.datasheetManager.persistActive();
            Map<String, Object> summary = DerivedDatasourceCatalog.summaryMap(s.derivedCatalog.findEntry(saved.id()).orElseThrow());
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            Map<String, Object> out = new LinkedHashMap<>(summary);
            out.put("status", "created");
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            if (!s.canReadResource(IamResourceType.VIEW, id)) {
                s.iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            }
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        s.derivedCatalog.findEntry(id)
                .ifPresentOrElse(
                        entry -> JsonSupport.sendJsonWithEtag(ctx, 200, DerivedDatasourceCatalog.summaryMap(entry), "no-cache"),
                        () -> s.sendMissingOrRenamedError(ctx, "VIEW", id, 404, "View not found: " + id));
    }

    private void handleUpdateDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.VIEW, id, IamAction.ALTER);
            java.util.Optional<DerivedDatasourceCatalog.Entry> existingEntryOpt = s.derivedCatalog.findEntry(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingEntryOpt
                        .map(e -> HttpEtagSupport.strongEtagForJson(DerivedDatasourceCatalog.summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "view '" + id + "'")) {
                    return;
                }
            }
            DerivedDatasourceConfig existing = existingEntryOpt
                    .map(DerivedDatasourceCatalog.Entry::config)
                    .orElseGet(() -> s.derivedCatalog.get(id));
            JsonNode body = JsonSupport.readBodyTree(ctx);

            DerivedDatasourceConfig.DerivationKind kind = body.has("kind") && !body.get("kind").isNull() && !body.get("kind").asText().isBlank()
                    ? DerivedDatasourceConfig.DerivationKind.valueOf(body.get("kind").asText().trim().toUpperCase(java.util.Locale.ROOT))
                    : existing.kind();
            String sourceDatasourceId = body.has("sourceDatasourceId")
                    ? (body.get("sourceDatasourceId").isNull() || body.get("sourceDatasourceId").asText().isBlank()
                            ? null : body.get("sourceDatasourceId").asText().trim())
                    : existing.sourceDatasourceId();
            List<DerivedDatasourceConfig.DerivedInput> inputs = body.has("inputs") && body.get("inputs").isArray()
                    ? JsonSupport.MAPPER.convertValue(body.get("inputs"), new TypeReference<>() {})
                    : existing.inputs();
            String sql = body.has("sql") && !body.get("sql").isNull() && !body.get("sql").asText().isBlank()
                    ? body.get("sql").asText()
                    : existing.sql();
            String primaryKeyColumn = body.has("primaryKeyColumn")
                    ? (body.get("primaryKeyColumn").isNull() || body.get("primaryKeyColumn").asText().isBlank()
                            ? null : body.get("primaryKeyColumn").asText().trim())
                    : existing.primaryKeyColumn();
            boolean materialized = body.has("materialized") ? body.get("materialized").asBoolean() : existing.materialized();
            boolean editable = body.has("editable") ? body.get("editable").asBoolean() : existing.editable();
            boolean readOnly = body.has("readOnly") ? body.get("readOnly").asBoolean() : existing.readOnly();
            String description = body.has("description")
                    ? (body.get("description").isNull() || body.get("description").asText().isBlank()
                            ? null : body.get("description").asText().trim())
                    : existing.description();
            DerivedDefinitionMode defMode = body.has("definitionMode") && !body.get("definitionMode").isNull() && !body.get("definitionMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("definitionMode").asText().trim().toUpperCase(java.util.Locale.ROOT))
                    : (body.has("graph") && !body.get("graph").isNull()
                            ? DerivedDefinitionMode.GRAPH
                            : (body.has("qbe") && !body.get("qbe").isNull()
                                    ? DerivedDefinitionMode.QBE
                                    : (body.has("sql") ? DerivedDefinitionMode.SQL : existing.definitionMode())));
            DerivedGraphSpec graph = body.has("graph")
                    ? (body.get("graph").isNull() ? null : JsonSupport.MAPPER.treeToValue(body.get("graph"), DerivedGraphSpec.class))
                    : (defMode == DerivedDefinitionMode.GRAPH ? existing.graph() : null);
            DerivedQbeSpec qbe = body.has("qbe")
                    ? (body.get("qbe").isNull() ? null : JsonSupport.MAPPER.treeToValue(body.get("qbe"), DerivedQbeSpec.class))
                    : (defMode == DerivedDefinitionMode.QBE ? existing.qbe() : null);
            List<DerivedDatasourceConfig.ViewParameter> parameters = body.has("parameters")
                    ? (body.get("parameters").isNull()
                            ? List.of()
                            : JsonSupport.MAPPER.convertValue(body.get("parameters"), new TypeReference<>() {}))
                    : existing.parameters();
            String group = body.has("group")
                    ? (body.get("group").isNull() || body.get("group").asText().isBlank()
                            ? null : body.get("group").asText().trim())
                    : existing.group();
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);
            Map<String, Object> paramValues = RouterSupport.extractParamValuesFromJson(body);

            DerivedDatasourceConfig updated = new DerivedDatasourceConfig(
                    existing.id(), kind, sourceDatasourceId, inputs,
                    sql, primaryKeyColumn, materialized, editable, readOnly, description,
                    defMode, graph, qbe, parameters, group);
            s.derivedDataService.createOrUpdate(updated, refresh, paramValues);
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !DerivedDatasourceConfig.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = s.datasheetManager.renameDatasource("VIEW", updated.id(), newId);
                s.publishDatasourceRenamedEvent(renameRes);
                String finalViewId = String.valueOf(renameRes.get("bareNewId"));
                Map<String, Object> out = new LinkedHashMap<>(
                        DerivedDatasourceCatalog.summaryMap(s.derivedCatalog.findEntry(finalViewId).orElseThrow()));
                out.put("status", "renamed");
                out.put("oldId", renameRes.get("oldId"));
                out.put("newId", renameRes.get("newId"));
                out.put("updatedReferences", renameRes.get("updatedReferences"));
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            s.datasheetManager.persistActive();

            Map<String, Object> summary = DerivedDatasourceCatalog.summaryMap(s.derivedCatalog.findEntry(updated.id()).orElseThrow());
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            Map<String, Object> out = new LinkedHashMap<>(summary);
            out.put("status", "updated");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.VIEW, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = s.derivedCatalog.findEntry(id)
                        .map(e -> HttpEtagSupport.strongEtagForJson(DerivedDatasourceCatalog.summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "view '" + id + "'")) {
                    return;
                }
            }
            if (!s.derivedDataService.delete(id)) {
                s.sendMissingOrRenamedError(ctx, "VIEW", id, 404, "View not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.VIEW, id);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", DerivedDatasourceConfig.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRefreshDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.VIEW, id, IamAction.ALTER);
            Map<String, Object> paramValues = new LinkedHashMap<>(RouterSupport.extractViewParamValues(ctx));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            if (body != null && body.isObject()) {
                paramValues.putAll(RouterSupport.extractParamValuesFromJson(body));
            }
            DerivedDatasourceCatalog.Entry entry = s.derivedDataService.refresh(id, paramValues);
            s.datasheetManager.persistActive();
            if (s.eventBus != null) {
                s.eventBus.publish(
                        "DERIVED_REFRESHED",
                        DerivedDatasourceConfig.DATASOURCE_ID,
                        entry.config().id());
            }
            Map<String, Object> out = new LinkedHashMap<>(DerivedDatasourceCatalog.summaryMap(entry));
            out.put("status", "refreshed");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInvokeDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            Map<String, Object> paramValues = new LinkedHashMap<>(RouterSupport.extractViewParamValues(ctx));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            int limit = q.limit();
            int offset = q.offset();
            String cursor = q.cursor();
            String sortBy = q.sortBy();
            String sortDir = q.sortDir();
            String filter = q.filter();
            String filterColumn = q.filterColumn();
            boolean includeTotal = q.includeTotal();
            if (body != null && body.isObject()) {
                paramValues.putAll(RouterSupport.extractParamValuesFromJson(body));
                if (body.has("limit") && body.get("limit").isNumber()) limit = body.get("limit").asInt(limit);
                if (body.has("offset") && body.get("offset").isNumber()) offset = body.get("offset").asInt(offset);
                if (body.has("cursor") && !body.get("cursor").isNull()) cursor = body.get("cursor").asText();
                if (body.has("sortBy") && !body.get("sortBy").isNull()) sortBy = body.get("sortBy").asText();
                if (body.has("sortDir") && !body.get("sortDir").isNull()) sortDir = body.get("sortDir").asText();
                if (body.has("filter") && !body.get("filter").isNull()) filter = body.get("filter").asText();
                if (body.has("filterColumn") && !body.get("filterColumn").isNull()) filterColumn = body.get("filterColumn").asText();
                if (body.has("includeTotal") && body.get("includeTotal").isBoolean()) includeTotal = body.get("includeTotal").asBoolean();
            }
            Map<String, Object> result = s.derivedDataService.invoke(
                    id, paramValues, limit, offset, cursor, sortBy, sortDir, filter, filterColumn, includeTotal);
            if (result.get("schema") instanceof org.reldb.datasheet.sdk.TableMetadata tm) {
                result.put("schema", s.enrichSchema(tm));
            }
            if (s.derivedCatalog.findEntry(id).map(e -> e.config().materialized()).orElse(false)) {
                s.datasheetManager.persistActive();
            }
            if (result.get("rows") instanceof List<?> rowsObj) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rowMaps = (List<Map<String, Object>>) rowsObj;
                result.put("rowEtags", HttpEtagSupport.strongRowEtags(rowMaps));
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDerivedTableSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            TableMetadata meta = s.enrichSchema(s.derivedDataService.inspectTable(id, RouterSupport.extractViewParamValues(ctx)));
            JsonSupport.sendJsonWithEtag(ctx, 200, meta, "no-cache");
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "VIEW", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListDerivedRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        RouterSupport.RowPageQuery q = RouterSupport.RowPageQuery.from(ctx);
        try {
            s.iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            QueryResult result = s.derivedDataService.listRows(
                    id, RouterSupport.extractViewParamValues(ctx), q.limit(), q.offset(), q.cursor(),
                    q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            RouterSupport.sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, "VIEW", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInsertDerivedRow(RoutingContext ctx) {
        s.executeGuardedInsert(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"));
    }

    private void handleUpdateDerivedRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        s.executeGuardedUpdate(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteDerivedRow(RoutingContext ctx) {
        s.executeGuardedDelete(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"), ctx.pathParam("pk"));
    }

    private void handleQueryDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(
                    DerivedDatasourceConfig.DATASOURCE_ID,
                    id != null && !id.isBlank() ? id : "*",
                    "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = s.derivedDataService.executeQuery(sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
