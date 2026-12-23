package org.reldb.datasheet.api.routes;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.migrator.MigrationPlan;
import org.reldb.datasheet.migrator.MigrationRequest;
import org.reldb.datasheet.migrator.MigrationResult;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Locale;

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
        if (rt.getDatabaseMigratorService() == null) {
            JsonSupport.sendError(ctx, 503, "DatabaseMigratorService unavailable");
            return;
        }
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
        if (rt.getDatabaseMigratorService() == null) {
            JsonSupport.sendError(ctx, 503, "DatabaseMigratorService unavailable");
            return;
        }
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

    private void sendBadReqOrMissing(RoutingContext ctx, DatasheetRuntime rt, String sourceDs, String message) {
        if (message != null && message.toLowerCase(Locale.ROOT).startsWith("unknown datasource")) {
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
