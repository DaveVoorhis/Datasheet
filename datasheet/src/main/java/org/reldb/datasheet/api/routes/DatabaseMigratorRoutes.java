package org.reldb.datasheet.api.routes;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.migrator.MigrationPlan;
import org.reldb.datasheet.migrator.MigrationRequest;
import org.reldb.datasheet.migrator.MigrationResult;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Route module for cross-DBMS database and table copy/migration planning and execution.
 */
@RequiredArgsConstructor
public class DatabaseMigratorRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.post(RouterSupport.DS_PREFIX + "/api/v1/migrator/plan").blockingHandler(s.blockingDs(this::handlePlan), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/migrator/execute").blockingHandler(s.blockingDs(this::handleExecute), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrate/plan").blockingHandler(s.blockingDs(this::handlePlanDatabase), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrate").blockingHandler(s.blockingDs(this::handleExecuteDatabase), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/migrate/plan").blockingHandler(s.blockingDs(this::handlePlanTable), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/migrate").blockingHandler(s.blockingDs(this::handleExecuteTable), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/views/:id/migrate-to-sql-view").blockingHandler(s.blockingDs(this::handleMigrateDerivedToSqlView), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/:view/migrate-to-datasheet-view").blockingHandler(s.blockingDs(this::handleMigrateSqlViewToDatasheetView), false);
    }

    private void handlePlan(RoutingContext ctx, DatasheetRuntime rt) {
        executePlan(ctx, rt, null, null, null);
    }

    private void handleExecute(RoutingContext ctx, DatasheetRuntime rt) {
        executeRun(ctx, rt, null, null, null);
    }

    private void handlePlanDatabase(RoutingContext ctx, DatasheetRuntime rt) {
        executePlan(ctx, rt, MigrationRequest.SCOPE_DATABASE, ctx.pathParam("id"), null);
    }

    private void handleExecuteDatabase(RoutingContext ctx, DatasheetRuntime rt) {
        executeRun(ctx, rt, MigrationRequest.SCOPE_DATABASE, ctx.pathParam("id"), null);
    }

    private void handlePlanTable(RoutingContext ctx, DatasheetRuntime rt) {
        String table = URLDecoder.decode(ctx.pathParam("table"), StandardCharsets.UTF_8);
        executePlan(ctx, rt, MigrationRequest.SCOPE_TABLE, ctx.pathParam("id"), table);
    }

    private void handleExecuteTable(RoutingContext ctx, DatasheetRuntime rt) {
        String table = URLDecoder.decode(ctx.pathParam("table"), StandardCharsets.UTF_8);
        executeRun(ctx, rt, MigrationRequest.SCOPE_TABLE, ctx.pathParam("id"), table);
    }

    private void executePlan(RoutingContext ctx, DatasheetRuntime rt, String forcedScope, String forcedSourceDs, String forcedSourceTable) {
        String srcDsForError = forcedSourceDs;
        try {
            MigrationRequest req = readRequest(ctx, forcedScope, forcedSourceDs, forcedSourceTable);
            srcDsForError = req.sourceDatasourceId();
            MigrationPlan plan = rt.getDatabaseMigratorService().plan(req);
            JsonSupport.sendJson(ctx, 200, plan);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendBadReqOrMissing(ctx, rt, srcDsForError, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void executeRun(RoutingContext ctx, DatasheetRuntime rt, String forcedScope, String forcedSourceDs, String forcedSourceTable) {
        String srcDsForError = forcedSourceDs;
        try {
            s.iamService.requireAdmin();
            MigrationRequest req = readRequest(ctx, forcedScope, forcedSourceDs, forcedSourceTable);
            srcDsForError = req.sourceDatasourceId();
            MigrationResult result = rt.getDatabaseMigratorService().execute(req);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendBadReqOrMissing(ctx, rt, srcDsForError, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private MigrationRequest readRequest(
            RoutingContext ctx,
            String forcedScope,
            String forcedSourceDs,
            String forcedSourceTable) throws Exception {
        MigrationRequest raw = JsonSupport.readBody(ctx, MigrationRequest.class);
        if (raw == null) {
            throw new IllegalArgumentException("Migration request body is required");
        }
        String scope = forcedScope != null ? forcedScope : raw.scope();
        String sourceDs = forcedSourceDs != null ? forcedSourceDs : raw.sourceDatasourceId();
        String sourceTable = forcedSourceTable != null ? forcedSourceTable : raw.sourceTable();
        return raw.withScopeAndSource(scope, sourceDs, sourceTable);
    }

    private void handleMigrateDerivedToSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String viewId = URLDecoder.decode(ctx.pathParam("id"), StandardCharsets.UTF_8);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean dryRun = body.path("dryRun").asBoolean(false);
            if (!dryRun) {
                s.iamService.requireAdmin();
            }
            String targetDs = RouterSupport.textOrNull(body, "targetDatasourceId");
            String targetView = RouterSupport.firstText(body, "targetViewName", "targetTable");
            String mode = RouterSupport.textOrNull(body, "mode");
            String ifExists = RouterSupport.textOrNull(body, "ifTableExists");
            boolean dropSource = body.path("dropSource").asBoolean(false);
            String sourceAction = dropSource ? MigrationRequest.SOURCE_DROP_TABLES : RouterSupport.textOrNull(body, "sourceAction");
            Boolean updateRefs = body.has("updateReferences") ? body.get("updateReferences").asBoolean() : null;
            Map<String, String> sourceParams = readStringMap(body.get("sourceParams"));

            MigrationRequest req = new MigrationRequest(
                    MigrationRequest.SCOPE_TABLE, mode,
                    DerivedDatasourceConfig.DATASOURCE_ID, targetDs,
                    viewId, targetView, null, ifExists,
                    false, false, false, false, updateRefs, sourceAction, 500,
                    MigrationRequest.TARGET_SQL_VIEW, false, sourceParams,
                    null, null, null, null, null);
            if (dryRun) {
                JsonSupport.sendJson(ctx, 200, rt.getDatabaseMigratorService().plan(req));
            } else {
                JsonSupport.sendJson(ctx, 200, rt.getDatabaseMigratorService().execute(req));
            }
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleMigrateSqlViewToDatasheetView(RoutingContext ctx, DatasheetRuntime rt) {
        String dsId = ctx.pathParam("id");
        String viewName = URLDecoder.decode(ctx.pathParam("view"), StandardCharsets.UTF_8);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean dryRun = body.path("dryRun").asBoolean(false);
            if (!dryRun) {
                s.iamService.requireAdmin();
            }
            String newId = RouterSupport.firstText(body, "id", "targetViewName", "targetTable");
            Boolean materialized = body.has("materialized") ? body.get("materialized").asBoolean() : Boolean.FALSE;
            Boolean editable = body.has("editable") ? body.get("editable").asBoolean() : Boolean.FALSE;
            String pkCol = RouterSupport.textOrNull(body, "primaryKeyColumn");
            String desc = RouterSupport.textOrNull(body, "description");
            String group = RouterSupport.textOrNull(body, "group");
            String mode = RouterSupport.textOrNull(body, "mode");
            String ifExists = RouterSupport.textOrNull(body, "ifTableExists");
            boolean dropSource = body.path("dropSource").asBoolean(false);
            String sourceAction = dropSource ? MigrationRequest.SOURCE_DROP_TABLES : RouterSupport.textOrNull(body, "sourceAction");
            Boolean updateRefs = body.has("updateReferences") ? body.get("updateReferences").asBoolean() : null;

            MigrationRequest.NewDatasheetViewSpec spec = new MigrationRequest.NewDatasheetViewSpec(
                    newId, materialized, editable, pkCol, desc, group);
            MigrationRequest req = new MigrationRequest(
                    MigrationRequest.SCOPE_TABLE, mode,
                    dsId, DerivedDatasourceConfig.DATASOURCE_ID,
                    viewName, newId, null, ifExists,
                    false, false, false, false, updateRefs, sourceAction, 500,
                    MigrationRequest.TARGET_DATASHEET_VIEW, false, null,
                    null, null, null, null, spec);
            if (dryRun) {
                JsonSupport.sendJson(ctx, 200, rt.getDatabaseMigratorService().plan(req));
            } else {
                JsonSupport.sendJson(ctx, 200, rt.getDatabaseMigratorService().execute(req));
            }
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            sendBadReqOrMissing(ctx, rt, dsId, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private static Map<String, String> readStringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : node.properties()) {
            if (e.getValue() != null && !e.getValue().isNull()) {
                out.put(e.getKey(), e.getValue().asText());
            }
        }
        return out;
    }

    private void sendBadReqOrMissing(RoutingContext ctx, DatasheetRuntime rt, String sourceDs, String message) {
        if (message != null && message.toLowerCase(Locale.ROOT).startsWith("unknown datasource")) {
            if (sourceDs != null) {
                boolean knownNonSql = false;
                try {
                    rt.getProviderRegistry().resolve(sourceDs);
                    knownNonSql = !rt.getCatalog().exists(sourceDs);
                } catch (Exception ignored) {
                }
                if (knownNonSql) {
                    JsonSupport.sendError(ctx, 404, message);
                    return;
                }
            }
            if (sourceDs != null && !rt.getCatalog().exists(sourceDs)) {
                s.sendMissingOrRenamedError(ctx, rt, "SQL", sourceDs, 404, message);
                return;
            }
            JsonSupport.sendError(ctx, 404, message);
            return;
        }
        JsonSupport.sendError(ctx, 400, message);
    }
}
