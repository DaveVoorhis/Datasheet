package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.update.MissingUpdateParametersException;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateConfig;
import org.reldb.datasheet.update.UpdateExecutionResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Route module for declarative Updates ({@code updates/<id>}).
 */
@RequiredArgsConstructor
public class UpdateRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/updates").blockingHandler(s.blockingDs(this::handleListUpdates), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates/preview").blockingHandler(s.blockingDs(this::handlePreviewDraftUpdate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates").blockingHandler(s.blockingDs(this::handleCreateUpdate), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/updates/:id").blockingHandler(s.blockingDs(this::handleGetUpdate), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/updates/:id").blockingHandler(s.blockingDs(this::handleModifyUpdate), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/updates/:id").blockingHandler(s.blockingDs(this::handleModifyUpdate), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/updates/:id").blockingHandler(s.blockingDs(this::handleDeleteUpdate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates/:id/rename").blockingHandler(s.blockingDs(this::handleRenameUpdate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates/:id/preview").blockingHandler(s.blockingDs(this::handlePreviewSavedUpdate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates/:id/execute").blockingHandler(s.blockingDs(this::handleExecuteUpdate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/updates/:id/invoke").blockingHandler(s.blockingDs(this::handleExecuteUpdate), false);
    }

    private void handleListUpdates(RoutingContext ctx, DatasheetRuntime rt) {
        List<Map<String, Object>> updates = (rt.getUpdateService() != null
                ? rt.getUpdateService().listSummaries()
                : (rt.getUpdateCatalog() != null ? rt.getUpdateCatalog().listSummaries() : List.<Map<String, Object>>of())).stream()
                .filter(u -> s.canReadResource(IamResourceType.UPDATE, String.valueOf(u.get("id"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasourceId", UpdateConfig.DATASOURCE_ID,
                "updates", updates));
    }

    private void handlePreviewDraftUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireNotExplicitlyDenied(IamResourceType.UPDATE, "*", IamAction.READ);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            UpdateConfig cfg = JsonSupport.MAPPER.treeToValue(body, UpdateConfig.class);
            Map<String, Object> paramValues = RouterSupport.extractParamValuesFromJson(body);
            UpdateExecutionResult result = rt.getUpdateService().preview(cfg, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCreateUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            UpdateConfig cfg = JsonSupport.MAPPER.treeToValue(body, UpdateConfig.class);
            if (rt.getUpdateCatalog().contains(cfg.id()) && !body.path("overwrite").asBoolean(false)) {
                JsonSupport.sendError(ctx, 400, "Update already exists: " + cfg.id());
                return;
            }
            UpdateConfig saved = rt.getUpdateService().createOrUpdate(cfg);
            rt.clearRenameRecord("UPDATE", saved.id());
            rt.persist();
            Map<String, Object> summary = summaryFor(rt, saved.id());
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            Map<String, Object> out = new LinkedHashMap<>(summary);
            out.put("status", "created");
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.READ);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        rt.getUpdateCatalog().findEntry(id)
                .ifPresentOrElse(
                        entry -> JsonSupport.sendJsonWithEtag(ctx, 200, rt.getUpdateService().summaryMap(entry), "no-cache"),
                        () -> s.sendMissingOrRenamedError(ctx, rt, "UPDATE", id, 404, "Update not found: " + id));
    }

    private void handleModifyUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.ALTER);
            Optional<UpdateCatalog.Entry> existingEntryOpt = rt.getUpdateCatalog().findEntry(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingEntryOpt
                        .map(e -> HttpEtagSupport.strongEtagForJson(rt.getUpdateService().summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "update '" + id + "'")) {
                    return;
                }
            }
            UpdateConfig existing = existingEntryOpt
                    .map(UpdateCatalog.Entry::config)
                    .orElseGet(() -> rt.getUpdateCatalog().get(id));
            JsonNode body = JsonSupport.readBodyTree(ctx);

            UpdateConfig.UpdateOperation operation = body.has("operation") && !body.get("operation").isNull() && !body.get("operation").asText().isBlank()
                    ? UpdateConfig.UpdateOperation.valueOf(body.get("operation").asText().trim().toUpperCase(Locale.ROOT))
                    : existing.operation();
            String sourceDatasourceId = body.has("sourceDatasourceId") && !body.get("sourceDatasourceId").isNull() && !body.get("sourceDatasourceId").asText().isBlank()
                    ? body.get("sourceDatasourceId").asText().trim()
                    : existing.sourceDatasourceId();
            String sourceTableName = body.has("sourceTableName") && !body.get("sourceTableName").isNull() && !body.get("sourceTableName").asText().isBlank()
                    ? body.get("sourceTableName").asText().trim()
                    : existing.sourceTableName();
            Map<String, String> sourceParams = body.has("sourceParams")
                    ? (body.get("sourceParams").isNull()
                            ? Map.of()
                            : JsonSupport.MAPPER.convertValue(body.get("sourceParams"), new TypeReference<>() {}))
                    : existing.sourceParams();
            String targetDatasourceId = body.has("targetDatasourceId") && !body.get("targetDatasourceId").isNull() && !body.get("targetDatasourceId").asText().isBlank()
                    ? body.get("targetDatasourceId").asText().trim()
                    : existing.targetDatasourceId();
            String targetTableName = body.has("targetTableName") && !body.get("targetTableName").isNull() && !body.get("targetTableName").asText().isBlank()
                    ? body.get("targetTableName").asText().trim()
                    : existing.targetTableName();
            Map<String, String> columnMappings = body.has("columnMappings")
                    ? (body.get("columnMappings").isNull()
                            ? Map.of()
                            : JsonSupport.MAPPER.convertValue(body.get("columnMappings"), new TypeReference<>() {}))
                    : existing.columnMappings();
            List<String> keyColumns = body.has("keyColumns")
                    ? (body.get("keyColumns").isNull()
                            ? List.of()
                            : JsonSupport.MAPPER.convertValue(body.get("keyColumns"), new TypeReference<>() {}))
                    : existing.keyColumns();
            boolean continueOnError = body.has("continueOnError")
                    ? body.get("continueOnError").asBoolean()
                    : existing.continueOnError();
            String description = body.has("description")
                    ? (body.get("description").isNull() || body.get("description").asText().isBlank()
                            ? null : body.get("description").asText().trim())
                    : existing.description();
            String group = body.has("group")
                    ? (body.get("group").isNull() || body.get("group").asText().isBlank()
                            ? null : body.get("group").asText().trim())
                    : existing.group();

            UpdateConfig updated = new UpdateConfig(
                    existing.id(), operation, sourceDatasourceId, sourceTableName, sourceParams,
                    targetDatasourceId, targetTableName, columnMappings, keyColumns, continueOnError, description, group);
            rt.getUpdateService().createOrUpdate(updated);

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !UpdateConfig.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = rt.renameDatasource("UPDATE", updated.id(), newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                String finalId = String.valueOf(renameRes.get("bareNewId"));
                Map<String, Object> out = new LinkedHashMap<>(summaryFor(rt, finalId));
                out.put("status", "renamed");
                out.put("oldId", renameRes.get("oldId"));
                out.put("newId", renameRes.get("newId"));
                out.put("updatedReferences", renameRes.get("updatedReferences"));
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            rt.persist();

            Map<String, Object> summary = summaryFor(rt, updated.id());
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            Map<String, Object> out = new LinkedHashMap<>(summary);
            out.put("status", "updated");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = isUnknownUpdate(e) ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, rt, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = rt.getUpdateCatalog().findEntry(id)
                        .map(e -> HttpEtagSupport.strongEtagForJson(rt.getUpdateService().summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "update '" + id + "'")) {
                    return;
                }
            }
            if (!rt.getUpdateService().delete(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "UPDATE", id, 404, "Update not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.UPDATE, id);
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", UpdateConfig.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRenameUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String oldId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, oldId, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id", "name");
            Map<String, Object> result = rt.renameDatasource("UPDATE", oldId, newId);
            s.publishDatasourceRenamedEvent(rt, result);
            s.iamService.renameResourcePermissions(
                    rt.getId(), IamResourceType.UPDATE, oldId, String.valueOf(result.get("bareNewId")));
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (s.rejectIfDatasourceRenamed(ctx, rt, "UPDATE", oldId)) {
                return;
            }
            int code = isUnknownUpdate(e) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePreviewSavedUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireNotExplicitlyDenied(IamResourceType.UPDATE, id, IamAction.READ);
            Map<String, Object> paramValues = new LinkedHashMap<>(RouterSupport.extractViewParamValues(ctx));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            if (body != null && body.isObject()) {
                paramValues.putAll(RouterSupport.extractParamValuesFromJson(body));
            }
            UpdateExecutionResult result = rt.getUpdateService().previewSaved(id, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = isUnknownUpdate(e) ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, rt, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExecuteUpdate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            Map<String, Object> paramValues = new LinkedHashMap<>(RouterSupport.extractViewParamValues(ctx));
            boolean dryRun = "true".equalsIgnoreCase(ctx.queryParams().get("dryRun"));
            Boolean continueOnError = null;
            if (ctx.queryParams().contains("continueOnError")) {
                continueOnError = Boolean.parseBoolean(ctx.queryParams().get("continueOnError"));
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            if (body != null && body.isObject()) {
                paramValues.putAll(RouterSupport.extractParamValuesFromJson(body));
                if (body.has("dryRun") && body.get("dryRun").isBoolean()) {
                    dryRun = body.get("dryRun").asBoolean();
                }
                if (body.has("continueOnError") && body.get("continueOnError").isBoolean()) {
                    continueOnError = body.get("continueOnError").asBoolean();
                }
            }
            s.iamService.requireNotExplicitlyDenied(
                    IamResourceType.UPDATE, id, dryRun ? IamAction.READ : IamAction.WRITE);
            String txId = ctx.request().getHeader("X-Datasheet-Tx");
            if ((txId == null || txId.isBlank()) && body != null && body.isObject()) {
                txId = RouterSupport.textOrNull(body, "transactionId");
            }
            boolean effectiveContinueOnError = continueOnError != null
                    ? continueOnError
                    : rt.getUpdateCatalog().findEntry(id)
                            .map(e -> e.config().continueOnError())
                            .orElse(false);
            UpdateExecutionResult result = rt.getUpdateService().execute(id, paramValues, dryRun, continueOnError, txId);
            int status = (!dryRun && (result.rolledBack() || (!effectiveContinueOnError && result.hasFailures())))
                    ? 422
                    : 200;
            JsonSupport.sendJson(ctx, status, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = isUnknownUpdate(e) ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, rt, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private Map<String, Object> summaryFor(DatasheetRuntime rt, String id) {
        return rt.getUpdateService().summaryMap(rt.getUpdateCatalog().findEntry(id).orElseThrow());
    }

    private static boolean isUnknownUpdate(IllegalArgumentException e) {
        String msg = e.getMessage();
        return msg != null && msg.toLowerCase(Locale.ROOT).startsWith("unknown update");
    }
}
