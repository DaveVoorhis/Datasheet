package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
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
        router.get("/api/v1/updates").blockingHandler(s.blocking(this::handleListUpdates), false);
        router.post("/api/v1/updates/preview").blockingHandler(s.blocking(this::handlePreviewDraftUpdate), false);
        router.post("/api/v1/updates").blockingHandler(s.blocking(this::handleCreateUpdate), false);
        router.get("/api/v1/updates/:id").blockingHandler(s.blocking(this::handleGetUpdate), false);
        router.patch("/api/v1/updates/:id").blockingHandler(s.blocking(this::handleModifyUpdate), false);
        router.put("/api/v1/updates/:id").blockingHandler(s.blocking(this::handleModifyUpdate), false);
        router.delete("/api/v1/updates/:id").blockingHandler(s.blocking(this::handleDeleteUpdate), false);
        router.post("/api/v1/updates/:id/rename").blockingHandler(s.blocking(this::handleRenameUpdate), false);
        router.post("/api/v1/updates/:id/preview").blockingHandler(s.blocking(this::handlePreviewSavedUpdate), false);
        router.post("/api/v1/updates/:id/execute").blockingHandler(s.blocking(this::handleExecuteUpdate), false);
        router.post("/api/v1/updates/:id/invoke").blockingHandler(s.blocking(this::handleExecuteUpdate), false);
    }

    private void handleListUpdates(RoutingContext ctx) {
        List<Map<String, Object>> updates = (s.updateService != null
                ? s.updateService.listSummaries()
                : (s.updateCatalog != null ? s.updateCatalog.listSummaries() : List.<Map<String, Object>>of())).stream()
                .filter(u -> s.canReadResource(IamResourceType.UPDATE, String.valueOf(u.get("id"))))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasourceId", UpdateConfig.DATASOURCE_ID,
                "updates", updates));
    }

    private void handlePreviewDraftUpdate(RoutingContext ctx) {
        try {
            s.iamService.requireNotExplicitlyDenied(IamResourceType.UPDATE, "*", IamAction.READ);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            UpdateConfig cfg = JsonSupport.MAPPER.treeToValue(body, UpdateConfig.class);
            Map<String, Object> paramValues = RouterSupport.extractParamValuesFromJson(body);
            UpdateExecutionResult result = s.updateService.preview(cfg, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCreateUpdate(RoutingContext ctx) {
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, "*", IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            UpdateConfig cfg = JsonSupport.MAPPER.treeToValue(body, UpdateConfig.class);
            if (s.updateCatalog.contains(cfg.id()) && !body.path("overwrite").asBoolean(false)) {
                JsonSupport.sendError(ctx, 400, "Update already exists: " + cfg.id());
                return;
            }
            UpdateConfig saved = s.updateService.createOrUpdate(cfg);
            s.datasheetManager.clearRenameRecord("UPDATE", saved.id());
            s.datasheetManager.persistActive();
            Map<String, Object> summary = summaryFor(saved.id());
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

    private void handleGetUpdate(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.READ);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        s.updateCatalog.findEntry(id)
                .ifPresentOrElse(
                        entry -> JsonSupport.sendJsonWithEtag(ctx, 200, s.updateService.summaryMap(entry), "no-cache"),
                        () -> s.sendMissingOrRenamedError(ctx, "UPDATE", id, 404, "Update not found: " + id));
    }

    private void handleModifyUpdate(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.ALTER);
            Optional<UpdateCatalog.Entry> existingEntryOpt = s.updateCatalog.findEntry(id);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = existingEntryOpt
                        .map(e -> HttpEtagSupport.strongEtagForJson(s.updateService.summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "update '" + id + "'")) {
                    return;
                }
            }
            UpdateConfig existing = existingEntryOpt
                    .map(UpdateCatalog.Entry::config)
                    .orElseGet(() -> s.updateCatalog.get(id));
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
            s.updateService.createOrUpdate(updated);

            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !UpdateConfig.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = s.datasheetManager.renameDatasource("UPDATE", updated.id(), newId);
                s.publishDatasourceRenamedEvent(renameRes);
                String finalId = String.valueOf(renameRes.get("bareNewId"));
                Map<String, Object> out = new LinkedHashMap<>(summaryFor(finalId));
                out.put("status", "renamed");
                out.put("oldId", renameRes.get("oldId"));
                out.put("newId", renameRes.get("newId"));
                out.put("updatedReferences", renameRes.get("updatedReferences"));
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            s.datasheetManager.persistActive();

            Map<String, Object> summary = summaryFor(updated.id());
            ctx.response().putHeader("ETag", HttpEtagSupport.strongEtagForJson(summary));
            Map<String, Object> out = new LinkedHashMap<>(summary);
            out.put("status", "updated");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = isUnknownUpdate(e) ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteUpdate(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, id, IamAction.DELETE);
            if (HttpEtagSupport.hasIfMatch(ctx)) {
                String currentEtag = s.updateCatalog.findEntry(id)
                        .map(e -> HttpEtagSupport.strongEtagForJson(s.updateService.summaryMap(e)))
                        .orElse(null);
                if (HttpEtagSupport.sendPreconditionFailedIfMismatch(ctx, currentEtag, "update '" + id + "'")) {
                    return;
                }
            }
            if (!s.updateService.delete(id)) {
                s.sendMissingOrRenamedError(ctx, "UPDATE", id, 404, "Update not found: " + id);
                return;
            }
            s.iamService.cleanupDeletedResourcePermissions(s.datasheetManager.getActiveId(), IamResourceType.UPDATE, id);
            s.datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", UpdateConfig.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRenameUpdate(RoutingContext ctx) {
        String oldId = ctx.pathParam("id");
        try {
            s.iamService.requireResourcePermission(IamResourceType.UPDATE, oldId, IamAction.ALTER);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id", "name");
            Map<String, Object> result = s.datasheetManager.renameDatasource("UPDATE", oldId, newId);
            s.publishDatasourceRenamedEvent(result);
            s.iamService.renameResourcePermissions(
                    s.datasheetManager.getActiveId(), IamResourceType.UPDATE, oldId, String.valueOf(result.get("bareNewId")));
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (s.rejectIfDatasourceRenamed(ctx, "UPDATE", oldId)) {
                return;
            }
            int code = isUnknownUpdate(e) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePreviewSavedUpdate(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireNotExplicitlyDenied(IamResourceType.UPDATE, id, IamAction.READ);
            Map<String, Object> paramValues = new LinkedHashMap<>(RouterSupport.extractViewParamValues(ctx));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            if (body != null && body.isObject()) {
                paramValues.putAll(RouterSupport.extractParamValuesFromJson(body));
            }
            UpdateExecutionResult result = s.updateService.previewSaved(id, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingUpdateParametersException e) {
            RouterSupport.sendMissingUpdateParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = isUnknownUpdate(e) ? 404 : 400;
            s.sendMissingOrRenamedError(ctx, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExecuteUpdate(RoutingContext ctx) {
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
                    : s.updateCatalog.findEntry(id)
                            .map(e -> e.config().continueOnError())
                            .orElse(false);
            UpdateExecutionResult result = s.updateService.execute(id, paramValues, dryRun, continueOnError, txId);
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
            s.sendMissingOrRenamedError(ctx, "UPDATE", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private Map<String, Object> summaryFor(String id) {
        return s.updateService.summaryMap(s.updateCatalog.findEntry(id).orElseThrow());
    }

    private static boolean isUnknownUpdate(IllegalArgumentException e) {
        String msg = e.getMessage();
        return msg != null && msg.toLowerCase(Locale.ROOT).startsWith("unknown update");
    }
}
