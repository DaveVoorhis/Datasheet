package org.reldb.datasheet.cell.engine.api.routes;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.cell.engine.api.JsonSupport;
import org.reldb.datasheet.cell.engine.api.RouterSupport;
import org.reldb.datasheet.cell.engine.migrator.MigrationPlan;
import org.reldb.datasheet.cell.engine.migrator.MigrationRequest;
import org.reldb.datasheet.cell.engine.migrator.MigrationResult;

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
        router.post("/api/v1/migrator/plan").blockingHandler(s.blocking(this::handlePlan), false);
        router.post("/api/v1/migrator/execute").blockingHandler(s.blocking(this::handleExecute), false);
        router.post("/api/v1/datasources/:id/migrate/plan").blockingHandler(s.blocking(this::handlePlanDatabase), false);
        router.post("/api/v1/datasources/:id/migrate").blockingHandler(s.blocking(this::handleExecuteDatabase), false);
        router.post("/api/v1/datasources/:id/tables/:table/migrate/plan").blockingHandler(s.blocking(this::handlePlanTable), false);
        router.post("/api/v1/datasources/:id/tables/:table/migrate").blockingHandler(s.blocking(this::handleExecuteTable), false);
    }

    private void handlePlan(RoutingContext ctx) {
        executePlan(ctx, null, null, null);
    }

    private void handleExecute(RoutingContext ctx) {
        executeRun(ctx, null, null, null);
    }

    private void handlePlanDatabase(RoutingContext ctx) {
        executePlan(ctx, MigrationRequest.SCOPE_DATABASE, ctx.pathParam("id"), null);
    }

    private void handleExecuteDatabase(RoutingContext ctx) {
        executeRun(ctx, MigrationRequest.SCOPE_DATABASE, ctx.pathParam("id"), null);
    }

    private void handlePlanTable(RoutingContext ctx) {
        String table = URLDecoder.decode(ctx.pathParam("table"), StandardCharsets.UTF_8);
        executePlan(ctx, MigrationRequest.SCOPE_TABLE, ctx.pathParam("id"), table);
    }

    private void handleExecuteTable(RoutingContext ctx) {
        String table = URLDecoder.decode(ctx.pathParam("table"), StandardCharsets.UTF_8);
        executeRun(ctx, MigrationRequest.SCOPE_TABLE, ctx.pathParam("id"), table);
    }

    private void executePlan(RoutingContext ctx, String forcedScope, String forcedSourceDs, String forcedSourceTable) {
        if (s.databaseMigratorService == null) {
            JsonSupport.sendError(ctx, 503, "DatabaseMigratorService unavailable");
            return;
        }
        String srcDsForError = forcedSourceDs;
        try {
            MigrationRequest req = readRequest(ctx, forcedScope, forcedSourceDs, forcedSourceTable);
            srcDsForError = req.sourceDatasourceId();
            MigrationPlan plan = s.databaseMigratorService.plan(req);
            JsonSupport.sendJson(ctx, 200, plan);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendBadReqOrMissing(ctx, srcDsForError, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void executeRun(RoutingContext ctx, String forcedScope, String forcedSourceDs, String forcedSourceTable) {
        if (s.databaseMigratorService == null) {
            JsonSupport.sendError(ctx, 503, "DatabaseMigratorService unavailable");
            return;
        }
        String srcDsForError = forcedSourceDs;
        try {
            s.iamService.requireAdmin();
            MigrationRequest req = readRequest(ctx, forcedScope, forcedSourceDs, forcedSourceTable);
            srcDsForError = req.sourceDatasourceId();
            MigrationResult result = s.databaseMigratorService.execute(req);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendBadReqOrMissing(ctx, srcDsForError, e.getMessage());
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

    private void sendBadReqOrMissing(RoutingContext ctx, String sourceDs, String message) {
        if (message != null && message.toLowerCase(Locale.ROOT).startsWith("unknown datasource")) {
            if (sourceDs != null && !s.catalog.exists(sourceDs)) {
                s.sendMissingOrRenamedError(ctx, "SQL", sourceDs, 404, message);
                return;
            }
            JsonSupport.sendError(ctx, 404, message);
            return;
        }
        JsonSupport.sendError(ctx, 400, message);
    }
}
