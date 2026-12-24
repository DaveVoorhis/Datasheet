package org.reldb.datasheet.api.routes;

import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import lombok.RequiredArgsConstructor;
import org.reldb.datasheet.catalog.AddColumnRequest;
import org.reldb.datasheet.catalog.CreateTableRequest;
import org.reldb.datasheet.catalog.DatasourceConfig;
import org.reldb.datasheet.catalog.ForeignKeySpec;
import org.reldb.datasheet.catalog.ProcedureExecutionResult;
import org.reldb.datasheet.catalog.SqlViewMetadata;
import org.reldb.datasheet.catalog.StoredProcedureMetadata;
import org.reldb.datasheet.catalog.SqlSessionManager;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.migration.MigrationAuditReport;
import org.reldb.datasheet.sdk.ColumnMetadata;
import org.reldb.datasheet.sdk.DatasheetType;
import org.reldb.datasheet.sdk.QueryResult;
import org.reldb.datasheet.sdk.TableMetadata;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.reldb.datasheet.api.HttpEtagSupport;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.api.RouterSupport;
import org.reldb.datasheet.store.DatasheetRuntime;

/**
 * Route module for SqlDatasource.
 */
@RequiredArgsConstructor
public class SqlDatasourceRoutes implements RouteModule {

    private final RouterSupport s;

    @Override
    public void register(Router router) {
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources").blockingHandler(s.blockingDs(this::handleListDatasources), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/renames").blockingHandler(s.blockingDs(this::handleListDatasourceRenames), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/rename").blockingHandler(s.blockingDs(this::handleRenameDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/test").blockingHandler(s.blockingDs(this::handleTestDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources").blockingHandler(s.blockingDs(this::handleRegisterDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/config").blockingHandler(s.blockingDs(this::handleGetDatasourceConfig), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/rename").blockingHandler(s.blockingDs(this::handleRenameSqlDatasource), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id").blockingHandler(s.blockingDs(this::handleUpdateDatasourceConfig), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id").blockingHandler(s.blockingDs(this::handleUpdateDatasourceConfig), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id").blockingHandler(s.blockingDs(this::handleUnregisterDatasource), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables").blockingHandler(s.blockingDs(this::handleListTables), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/sync").blockingHandler(s.blockingDs(this::handleSyncSqlTables), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables").blockingHandler(s.blockingDs(this::handleCreateTable), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views").blockingHandler(s.blockingDs(this::handleListSqlViews), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/preview").blockingHandler(s.blockingDs(this::handlePreviewSqlView), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views").blockingHandler(s.blockingDs(this::handleCreateSqlView), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/:view").blockingHandler(s.blockingDs(this::handleGetSqlView), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/:view").blockingHandler(s.blockingDs(this::handleUpdateSqlView), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/:view").blockingHandler(s.blockingDs(this::handleUpdateSqlView), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/views/:view").blockingHandler(s.blockingDs(this::handleDropSqlView), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures").blockingHandler(s.blockingDs(this::handleListProcedures), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/template").blockingHandler(s.blockingDs(this::handleProcedureTemplate), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures").blockingHandler(s.blockingDs(this::handleCreateProcedure), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/:proc").blockingHandler(s.blockingDs(this::handleGetProcedure), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/:proc").blockingHandler(s.blockingDs(this::handleUpdateProcedure), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/:proc").blockingHandler(s.blockingDs(this::handleUpdateProcedure), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/:proc").blockingHandler(s.blockingDs(this::handleDropProcedure), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/procedures/:proc/execute").blockingHandler(s.blockingDs(this::handleExecuteProcedure), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table").blockingHandler(s.blockingDs(this::handleRenameTable), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table").blockingHandler(s.blockingDs(this::handleDropTable), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/schema").blockingHandler(s.blockingDs(this::handleTableSchema), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/columns").blockingHandler(s.blockingDs(this::handleAddColumn), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(s.blockingDs(this::handleRenameColumn), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/columns/:col/auto-generate")
                .blockingHandler(s.blockingDs(this::handleSetColumnAutoGenerated), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(s.blockingDs(this::handleDropColumn), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/foreign-keys").blockingHandler(s.blockingDs(this::handleAddForeignKey), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/foreign-keys/:fkName").blockingHandler(s.blockingDs(this::handleDropForeignKey), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations").blockingHandler(s.blockingDs(this::handleListMigrations), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations/audit").blockingHandler(s.blockingDs(this::handleAuditMigrations), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations/:changeSetId/revert").blockingHandler(s.blockingDs(this::handleRevertMigration), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations/prune-reversions").blockingHandler(s.blockingDs(this::handlePruneMigrationReversions), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations/export").blockingHandler(s.blockingDs(this::handleExportMigrations), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/migrations/deploy").blockingHandler(s.blockingDs(this::handleDeployMigrations), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleListRows), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleGetRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows").blockingHandler(s.blockingDs(this::handleInsertRow), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateRow), false);
        router.put(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleUpdateRow), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(s.blockingDs(this::handleDeleteRow), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/query").blockingHandler(s.blockingDs(this::handleQuery), false);
        router.get(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions").blockingHandler(s.blockingDs(this::handleListSqlSessions), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions").blockingHandler(s.blockingDs(this::handleCreateSqlSession), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions/:sessionId/execute").blockingHandler(s.blockingDs(this::handleExecuteSqlSession), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions/:sessionId/commit").blockingHandler(s.blockingDs(this::handleCommitSqlSession), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions/:sessionId/rollback").blockingHandler(s.blockingDs(this::handleRollbackSqlSession), false);
        router.delete(RouterSupport.DS_PREFIX + "/api/v1/datasources/:id/sql-sessions/:sessionId").blockingHandler(s.blockingDs(this::handleCloseSqlSession), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/rest/:id/rename").blockingHandler(s.blockingDs(this::handleRenameRestDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/views/:id/rename").blockingHandler(s.blockingDs(this::handleRenameDerivedDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/ds/:id/rename").blockingHandler(s.blockingDs(this::handleRenameExternalDs), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/programmatic/:id/rename").blockingHandler(s.blockingDs(this::handleRenameProgrammaticDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/files/:id/rename").blockingHandler(s.blockingDs(this::handleRenameFileDatasource), false);
        router.post(RouterSupport.DS_PREFIX + "/api/v1/logic/repos/:repo/rename").blockingHandler(s.blockingDs(this::handleRenameGitRepo), false);
        router.patch(RouterSupport.DS_PREFIX + "/api/v1/logic/repos/:repo").blockingHandler(s.blockingDs(this::handleRenameGitRepo), false);
    }


    private void handleListDatasources(RoutingContext ctx, DatasheetRuntime rt) {
        List<org.reldb.datasheet.catalog.DatasourceConfig.Summary> filtered = rt.getCatalog().listSummaries().stream()
                .filter(ds -> s.canReadDatasource(ds.id()))
                .toList();
        JsonSupport.sendJson(ctx, 200, Map.of("datasources", filtered));
    }

    private void handleTestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireAdmin();
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            Map<String, Object> result = rt.getCatalog().testConnection(ds);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListDatasourceRenames(RoutingContext ctx, DatasheetRuntime rt) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasheetId", rt.getId(),
                "renames", rt.listDatasourceRenames()));
    }

    private void handleRenameDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        try {
            s.iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String kind = RouterSupport.textOrNull(body, "kind");
            String oldId = RouterSupport.firstText(body, "oldId", "id", "datasourceId");
            String newId = RouterSupport.firstText(body, "newId", "newName");
            Map<String, Object> result = rt.renameDatasource(kind, oldId, newId);
            s.publishDatasourceRenamedEvent(rt, result);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("not found")) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRenameSqlDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "SQL", ctx.pathParam("id"));
    }

    private void handleRenameRestDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "REST", ctx.pathParam("id"));
    }

    private void handleRenameExternalDs(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "DS", ctx.pathParam("id"));
    }

    private void handleRenameProgrammaticDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "PROGRAMMATIC", ctx.pathParam("id"));
    }

    private void handleRenameFileDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "FILE", ctx.pathParam("id"));
    }

    private void handleRenameDerivedDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "VIEW", ctx.pathParam("id"));
    }

    private void handleRenameGitRepo(RoutingContext ctx, DatasheetRuntime rt) {
        executeScopedRename(ctx, rt, "GIT", ctx.pathParam("repo"));
    }

    private void executeScopedRename(RoutingContext ctx, DatasheetRuntime rt, String kind, String oldId) {
        try {
            if ("VIEW".equalsIgnoreCase(kind)) {
                s.iamService.requireResourcePermission(IamResourceType.VIEW, oldId, IamAction.ALTER);
            } else if ("UPDATE".equalsIgnoreCase(kind)) {
                s.iamService.requireResourcePermission(IamResourceType.UPDATE, oldId, IamAction.ALTER);
            } else if ("SQL".equalsIgnoreCase(kind)) {
                s.iamService.requireDatasourcePermission(oldId, IamAction.ALTER);
            } else if ("REST".equalsIgnoreCase(kind)) {
                s.iamService.requireDatasourcePermission("rest:" + oldId, IamAction.ALTER);
            } else if ("DS".equalsIgnoreCase(kind)) {
                s.iamService.requireDatasourcePermission("ds:" + oldId, IamAction.ALTER);
            } else if ("PROGRAMMATIC".equalsIgnoreCase(kind)) {
                s.iamService.requireDatasourcePermission("prog:" + oldId, IamAction.ALTER);
            } else if ("FILE".equalsIgnoreCase(kind)) {
                s.iamService.requireDatasourcePermission("file:" + oldId, IamAction.ALTER);
            } else {
                s.iamService.requireAdmin();
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = RouterSupport.firstText(body, "newId", "newName", "id", "name");
            Map<String, Object> result = rt.renameDatasource(kind, oldId, newId);
            s.publishDatasourceRenamedEvent(rt, result);
            s.iamService.renameResourcePermissions(
                    rt.getId(),
                    "VIEW".equalsIgnoreCase(kind) ? IamResourceType.VIEW
                            : ("UPDATE".equalsIgnoreCase(kind) ? IamResourceType.UPDATE : IamResourceType.DATASOURCE),
                    String.valueOf(result.get("oldId")),
                    String.valueOf(result.get("newId")));
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (s.rejectIfDatasourceRenamed(ctx, rt, kind, oldId)) {
                return;
            }
            int code = (e.getMessage() != null && e.getMessage().startsWith("Unknown")) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRegisterDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        s.iamService.requireDatasourcePermission("*", IamAction.ALTER);
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            rt.getCatalog().register(ds);
            rt.clearRenameRecord("SQL", ds.id());
            rt.persist();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "id", ds.id()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetDatasourceConfig(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            DatasourceConfig cfg = rt.getCatalog().getConfig(id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", cfg.id());
            out.put("jdbcUrl", cfg.jdbcUrl());
            out.put("username", cfg.username());
            out.put("hasPassword", cfg.password() != null && !cfg.password().isBlank());
            out.put("driverClassName", cfg.driverClassName());
            out.put("readOnly", cfg.readOnly());
            out.put("maxPoolSize", cfg.maxPoolSize());
            out.put("autoIncludeTables", cfg.effectiveAutoIncludeTables());
            out.put("includedTables", cfg.includedTables());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        }
    }

    private void handleUpdateDatasourceConfig(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            DatasourceConfig existing = rt.getCatalog().getConfig(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String jdbcUrl = body.has("jdbcUrl") && !body.get("jdbcUrl").isNull() && !body.get("jdbcUrl").asText().isBlank()
                    ? body.get("jdbcUrl").asText().trim()
                    : existing.jdbcUrl();
            String username = body.has("username")
                    ? (body.get("username").isNull() || body.get("username").asText().isBlank() ? null : body.get("username").asText().trim())
                    : existing.username();
            String password = existing.password();
            if (body.has("password")) {
                String rawPw = body.get("password").isNull() ? null : body.get("password").asText();
                if (rawPw == null || rawPw.isBlank()) {
                    if (body.path("clearPassword").asBoolean(false)) {
                        password = null;
                    }
                } else if (!"***".equals(rawPw)) {
                    password = rawPw;
                }
            }
            String driver = body.has("driverClassName")
                    ? (body.get("driverClassName").isNull() || body.get("driverClassName").asText().isBlank()
                            ? null : body.get("driverClassName").asText().trim())
                    : existing.driverClassName();
            boolean readOnly = body.has("readOnly") ? body.get("readOnly").asBoolean() : existing.readOnly();
            Integer maxPoolSize = body.has("maxPoolSize") && !body.get("maxPoolSize").isNull()
                    ? Integer.valueOf(body.get("maxPoolSize").asInt())
                    : existing.maxPoolSize();
            Boolean autoIncludeTables = body.has("autoIncludeTables") && !body.get("autoIncludeTables").isNull()
                    ? Boolean.valueOf(body.get("autoIncludeTables").asBoolean())
                    : existing.autoIncludeTables();
            List<String> includedTables = existing.includedTables();
            if (body.has("includedTables")) {
                List<String> parsed = new ArrayList<>();
                if (body.get("includedTables").isArray()) {
                    for (JsonNode n : body.get("includedTables")) {
                        if (n != null && !n.asText("").isBlank()) {
                            parsed.add(n.asText().trim());
                        }
                    }
                }
                includedTables = List.copyOf(parsed);
            }

            DatasourceConfig updated = new DatasourceConfig(
                    id, jdbcUrl, username, password, driver, readOnly, maxPoolSize,
                    existing.xaDataSourceClassName(), existing.xaProperties(),
                    autoIncludeTables, includedTables);
            rt.getCatalog().register(updated);
            String newId = RouterSupport.firstText(body, "newId", "newName");
            if (newId != null && !newId.equals(id)) {
                Map<String, Object> renameRes = rt.renameDatasource("SQL", id, newId);
                s.publishDatasourceRenamedEvent(rt, renameRes);
                s.iamService.renameResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, id, String.valueOf(renameRes.get("newId")));
                Map<String, Object> out = new LinkedHashMap<>(renameRes);
                out.put("readOnly", updated.readOnly());
                out.put("driverClassName", updated.driverClassName() == null ? "" : updated.driverClassName());
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            rt.persist();
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "readOnly", updated.readOnly(),
                    "driverClassName", updated.driverClassName() == null ? "" : updated.driverClassName()));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, rt.getCatalog().exists(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterDatasource(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.DELETE);
        boolean removed = rt.getCatalog().unregister(id);
        if (!removed) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, "Datasource not found: " + id);
            return;
        }
        s.iamService.cleanupDeletedResourcePermissions(rt.getId(), IamResourceType.DATASOURCE, id);
        rt.persist();
        s.eventBus.publishForDatasheet(rt.getId(), "DATASOURCE_REMOVED", id, null);
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
    }

    private void handleListTables(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        boolean discover = Boolean.parseBoolean(ctx.queryParams().get("discover"));
        try {
            Map<String, String> allTypes = rt.getIntrospector().discoverAllTablesWithTypes(id);
            List<String> tables = s.filterReadableTables(id, rt.getIntrospector().listTables(id));
            Map<String, String> tableTypes = new LinkedHashMap<>();
            List<String> viewNames = new ArrayList<>();
            for (String tbl : tables) {
                String t = allTypes.getOrDefault(tbl, "TABLE");
                tableTypes.put(tbl, t);
                if ("VIEW".equalsIgnoreCase(t)) {
                    viewNames.add(tbl);
                }
            }
            boolean supportsProcs = false;
            List<Map<String, Object>> procedureSummaries = List.of();
            try {
                supportsProcs = rt.getSqlObjectService().supportsStoredProcedures(id);
                if (supportsProcs) {
                    procedureSummaries = rt.getSqlObjectService().listProcedures(id).stream()
                            .map(p -> {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("name", p.name());
                                m.put("schema", p.schema());
                                m.put("routineType", p.routineType());
                                m.put("returnType", p.returnType());
                                m.put("parameterCount", p.parameters().size());
                                m.put("editable", p.editable());
                                return m;
                            })
                            .toList();
                }
            } catch (SQLException ignored) {
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("datasourceId", id);
            out.put("tables", tables);
            out.put("tableTypes", tableTypes);
            out.put("views", viewNames);
            out.put("procedures", procedureSummaries);
            out.put("supportsStoredProcedures", supportsProcs);
            if (discover) {
                DatasourceConfig cfg = rt.getCatalog().getConfig(id);
                List<String> allTables = s.filterReadableTables(id, new ArrayList<>(allTypes.keySet()));
                out.put("allTables", allTables);
                out.put("autoIncludeTables", cfg.effectiveAutoIncludeTables());
                out.put("includedTables", cfg.includedTables());
            }
            JsonSupport.sendJsonWithEtag(ctx, 200, out, "no-cache", "Authorization");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListSqlViews(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            List<SqlViewMetadata> views = rt.getSqlObjectService().listViews(id).stream()
                    .filter(v -> s.iamService.hasTablePermission(
                            s.iamService.currentPrincipalOrDefault(), id, v.viewName(), "read"))
                    .toList();
            JsonSupport.sendJson(ctx, 200, Map.of("datasourceId", id, "views", views));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String view = URLDecoder.decode(ctx.pathParam("view"), StandardCharsets.UTF_8);
        try {
            s.iamService.requireTablePermission(id, view, "read");
            SqlViewMetadata meta = rt.getSqlObjectService().getView(id, view);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String selectSql = RouterSupport.firstText(body, "selectSql", "sql");
            if (selectSql == null || selectSql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'selectSql' field");
                return;
            }
            int maxRows = body.has("maxRows") && body.get("maxRows").isNumber() ? body.get("maxRows").asInt(100) : 100;
            QueryResult res = rt.getSqlObjectService().previewView(id, selectSql, maxRows);
            JsonSupport.sendJson(ctx, 200, res);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCreateSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String viewName = RouterSupport.firstText(body, "viewName", "name");
            String selectSql = RouterSupport.firstText(body, "selectSql", "sql");
            boolean replaceIfExists = body.path("replaceIfExists").asBoolean(false);
            if (viewName == null || viewName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'viewName' field");
                return;
            }
            if (selectSql == null || selectSql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'selectSql' field");
                return;
            }
            SqlViewMetadata created = rt.getSqlObjectService().createView(id, viewName, selectSql, replaceIfExists);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_CREATED", id, created.viewName());
            JsonSupport.sendJson(ctx, 201, created);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpdateSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String view = URLDecoder.decode(ctx.pathParam("view"), StandardCharsets.UTF_8);
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String selectSql = RouterSupport.firstText(body, "selectSql", "sql");
            if (selectSql == null || selectSql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'selectSql' field");
                return;
            }
            SqlViewMetadata updated = rt.getSqlObjectService().updateView(id, view, selectSql);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, updated.viewName());
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropSqlView(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String view = URLDecoder.decode(ctx.pathParam("view"), StandardCharsets.UTF_8);
        s.iamService.requireDatasourcePermission(id, IamAction.DELETE);
        try {
            rt.getSqlObjectService().dropView(id, view);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_DROPPED", id, view);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "dropped", "datasourceId", id, "viewName", view));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListProcedures(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            boolean supported = rt.getSqlObjectService().supportsStoredProcedures(id);
            List<StoredProcedureMetadata> procs = supported ? rt.getSqlObjectService().listProcedures(id) : List.of();
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", id,
                    "supportsStoredProcedures", supported,
                    "procedures", procs));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleProcedureTemplate(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            String name = ctx.queryParams().get("name");
            String routineType = ctx.queryParams().get("routineType");
            String sql = rt.getSqlObjectService().starterTemplate(id, name, routineType);
            JsonSupport.sendJson(ctx, 200, Map.of("datasourceId", id, "templateSql", sql));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetProcedure(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String proc = URLDecoder.decode(ctx.pathParam("proc"), StandardCharsets.UTF_8);
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            StoredProcedureMetadata meta = rt.getSqlObjectService().getProcedure(id, proc);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCreateProcedure(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String name = RouterSupport.firstText(body, "name", "procedureName");
            String routineType = RouterSupport.textOrNull(body, "routineType");
            String definitionSql = RouterSupport.firstText(body, "definitionSql", "sql");
            boolean replaceIfExists = body.path("replaceIfExists").asBoolean(false);
            if (name == null || name.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'name' field");
                return;
            }
            if (definitionSql == null || definitionSql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'definitionSql' field");
                return;
            }
            StoredProcedureMetadata created = rt.getSqlObjectService().createProcedure(
                    id, name, routineType, definitionSql, replaceIfExists);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_CREATED", id, created.name());
            JsonSupport.sendJson(ctx, 201, created);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpdateProcedure(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String proc = URLDecoder.decode(ctx.pathParam("proc"), StandardCharsets.UTF_8);
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String routineType = RouterSupport.textOrNull(body, "routineType");
            String definitionSql = RouterSupport.firstText(body, "definitionSql", "sql");
            if (definitionSql == null || definitionSql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'definitionSql' field");
                return;
            }
            StoredProcedureMetadata updated = rt.getSqlObjectService().updateProcedure(
                    id, proc, routineType, definitionSql);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, updated.name());
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropProcedure(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String proc = URLDecoder.decode(ctx.pathParam("proc"), StandardCharsets.UTF_8);
        s.iamService.requireDatasourcePermission(id, IamAction.DELETE);
        try {
            rt.getSqlObjectService().dropProcedure(id, proc);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_DROPPED", id, proc);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "dropped", "datasourceId", id, "name", proc));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExecuteProcedure(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String proc = URLDecoder.decode(ctx.pathParam("proc"), StandardCharsets.UTF_8);
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            Map<String, Object> body = ctx.body() == null || ctx.body().isEmpty()
                    ? Map.of()
                    : JsonSupport.readBodyMap(ctx);
            Map<String, Object> namedParams = new LinkedHashMap<>();
            Object namedObj = body.get("namedParams");
            if (namedObj instanceof Map<?, ?> nm) {
                for (Map.Entry<?, ?> e : nm.entrySet()) {
                    if (e.getKey() != null) namedParams.put(String.valueOf(e.getKey()), e.getValue());
                }
            } else if (body.get("parameters") instanceof Map<?, ?> pm) {
                for (Map.Entry<?, ?> e : pm.entrySet()) {
                    if (e.getKey() != null) namedParams.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            List<Object> positionalParams = new ArrayList<>();
            if (body.get("positionalParams") instanceof List<?> pl) {
                positionalParams.addAll(pl);
            } else if (body.get("params") instanceof List<?> pl2) {
                positionalParams.addAll(pl2);
            }
            int maxRows = 500;
            if (body.get("maxRows") instanceof Number n) {
                maxRows = n.intValue();
            }
            ProcedureExecutionResult res = rt.getSqlObjectService().executeProcedure(
                    id, proc, namedParams, positionalParams, maxRows);
            JsonSupport.sendJson(ctx, 200, res);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (UnsupportedOperationException | IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSyncSqlTables(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            DatasourceConfig existing = rt.getCatalog().getConfig(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean autoInclude = !body.has("autoIncludeTables") || body.get("autoIncludeTables").asBoolean(true);
            List<String> included = new ArrayList<>();
            if (!autoInclude) {
                if (body.has("includedTables") && body.get("includedTables").isArray()) {
                    for (JsonNode n : body.get("includedTables")) {
                        if (n != null && !n.asText("").isBlank()) {
                            included.add(n.asText().trim());
                        }
                    }
                } else {
                    included.addAll(rt.getIntrospector().discoverAllTables(id));
                }
            }
            DatasourceConfig updated = existing.withTableSelection(autoInclude, included);
            rt.getCatalog().register(updated);
            rt.persist();
            List<String> tables = s.filterReadableTables(id, rt.getIntrospector().listTables(id));
            List<String> allTables = s.filterReadableTables(id, rt.getIntrospector().discoverAllTables(id));
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_SYNCED", id, null);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "synced",
                    "datasourceId", id,
                    "autoIncludeTables", updated.effectiveAutoIncludeTables(),
                    "includedTables", updated.includedTables(),
                    "tables", tables,
                    "allTables", allTables));
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, rt.getCatalog().exists(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCreateTable(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            CreateTableRequest req = JsonSupport.readBody(ctx, CreateTableRequest.class);
            TableMetadata created = s.enrichSchema(rt, rt.getDataService().createTable(id, req));
            DatasourceConfig cfg = rt.getCatalog().getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = new ArrayList<>(cfg.includedTables());
                if (nextIncluded.stream().noneMatch(t -> t.equalsIgnoreCase(created.tableName()))) {
                    nextIncluded.add(created.tableName());
                    rt.getCatalog().register(cfg.withTableSelection(false, nextIncluded));
                }
            }
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_CREATED", id, created.tableName());
            JsonSupport.sendJson(ctx, 201, created);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenameTable(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newName = RouterSupport.textOrNull(body, "newTableName");
            if (newName == null) {
                newName = RouterSupport.textOrNull(body, "tableName");
            }
            TableMetadata updated = rt.getDataService().renameTable(id, table, newName);
            rt.getLookupRegistry().renameTable(id, table, updated.tableName());
            DatasourceConfig cfg = rt.getCatalog().getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = new ArrayList<>();
                for (String inc : cfg.includedTables()) {
                    nextIncluded.add(inc.equalsIgnoreCase(table) ? updated.tableName() : inc);
                }
                rt.getCatalog().register(cfg.withTableSelection(false, nextIncluded));
            }
            rt.persist();
            TableMetadata enriched = s.enrichSchema(rt, updated);
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_RENAMED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropTable(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireDatasourcePermission(id, IamAction.DELETE);
        try {
            rt.getDataService().dropTable(id, table);
            rt.getLookupRegistry().dropTable(id, table);
            DatasourceConfig cfg = rt.getCatalog().getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = cfg.includedTables().stream()
                        .filter(inc -> !inc.equalsIgnoreCase(table))
                        .toList();
                rt.getCatalog().register(cfg.withTableSelection(false, nextIncluded));
            }
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_DROPPED", id, table);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "dropped", "datasourceId", id, "tableName", table));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleTableSchema(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireTablePermission(id, table, "read");
        try {
            TableMetadata metadata = s.enrichSchema(rt, rt.getIntrospector().inspectTable(id, table));
            JsonSupport.sendJsonWithEtag(ctx, 200, metadata, "no-cache");
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAddColumn(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            AddColumnRequest req = JsonSupport.readBody(ctx, AddColumnRequest.class);
            TableMetadata updated = s.enrichSchema(rt, rt.getDataService().addColumn(id, table, req));
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SQLException e) {
            String state = e.getSQLState() == null ? "" : e.getSQLState();
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
            int status = (state.startsWith("42501") || state.startsWith("28")
                    || msg.contains("permission") || msg.contains("privilege") || msg.contains("denied"))
                    ? 403 : 400;
            JsonSupport.sendError(ctx, status, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenameColumn(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newName = RouterSupport.textOrNull(body, "newName");
            if (newName == null) {
                newName = RouterSupport.textOrNull(body, "name");
            }
            TableMetadata updated = rt.getDataService().renameColumn(id, table, col, newName);
            if (newName != null) {
                rt.getLookupRegistry().renameColumn(id, table, col, newName.trim());
            }
            rt.persist();
            TableMetadata enriched = s.enrichSchema(rt, updated);
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSetColumnAutoGenerated(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            if (rt.getCatalog().getConfig(id).readOnly()) {
                throw new SecurityException("Datasource '" + id + "' is read-only");
            }
            TableMetadata schema = s.enrichSchema(rt, rt.getIntrospector().inspectTable(id, table));
            if (!schema.canAddColumns()) {
                throw new SecurityException("Table '" + schema.tableName() + "' does not allow schema modification");
            }
            ColumnMetadata existing = schema.findColumn(col)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown column: " + col));
            if (!existing.primaryKey() || existing.datasheetType() != DatasheetType.UUID) {
                throw new IllegalArgumentException(
                        "Auto-generation toggle is only supported on UUID primary key columns");
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean enabled = body.has("autoGenerated")
                    ? body.get("autoGenerated").asBoolean()
                    : !existing.autoGenerated();
            rt.getTypeService().setColumnAutoGenerated(id, schema.tableName(), existing.name(), enabled);
            rt.persist();
            TableMetadata enriched = s.enrichSchema(rt, rt.getIntrospector().inspectTable(id, schema.tableName()));
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropColumn(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            TableMetadata updated = rt.getDataService().dropColumn(id, table, col);
            rt.getLookupRegistry().remove(id, table, col);
            rt.persist();
            TableMetadata enriched = s.enrichSchema(rt, updated);
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAddForeignKey(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            ForeignKeySpec spec = JsonSupport.readBody(ctx, ForeignKeySpec.class);
            TableMetadata updated = s.enrichSchema(rt, rt.getDataService().addForeignKey(id, table, spec));
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropForeignKey(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        String fkName = URLDecoder.decode(ctx.pathParam("fkName"), StandardCharsets.UTF_8);
        try {
            TableMetadata updated = s.enrichSchema(rt, rt.getDataService().dropForeignKey(id, table, fkName));
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, updated.tableName());
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListMigrations(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            JsonSupport.sendJson(ctx, 200, rt.getMigrationService().listMigrations(id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAuditMigrations(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            MigrationAuditReport report = rt.getMigrationService().auditChangelog(id);
            JsonSupport.sendJson(ctx, 200, report);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRevertMigration(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        String changeSetId = URLDecoder.decode(ctx.pathParam("changeSetId"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> res = rt.getMigrationService().revertChangeSet(id, changeSetId);
            rt.persist();
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", id, null);
            JsonSupport.sendJson(ctx, 200, res);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePruneMigrationReversions(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonSupport.sendJson(ctx, 200, rt.getMigrationService().pruneReversions(id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExportMigrations(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            String targetDbms = ctx.queryParams().get("targetDbms");
            boolean pruneReversions = !"false".equalsIgnoreCase(ctx.queryParams().get("pruneReversions"));
            JsonSupport.sendJson(ctx, 200, rt.getMigrationService().exportDeploymentChangelog(id, targetDbms, pruneReversions));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployMigrations(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        s.iamService.requireDatasourcePermission(id, IamAction.ALTER);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetDatasourceId = RouterSupport.textOrNull(body, "targetDatasourceId");
            boolean pruneReversions = body.path("pruneReversions").asBoolean(false);
            boolean force = body.path("force").asBoolean(false);
            Map<String, Object> res = rt.getMigrationService().deployChangelogToDatasource(
                    id, targetDatasourceId, pruneReversions, force);
            s.eventBus.publishForDatasheet(rt.getId(), "SCHEMA_ALTERED", targetDatasourceId, null);
            JsonSupport.sendJson(ctx, 200, res);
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

    private void handleListRows(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        s.iamService.requireTablePermission(id, table, "read");
        int limit = RouterSupport.parseIntParam(ctx, "limit", 100);
        int offset = RouterSupport.parseIntParam(ctx, "offset", 0);
        String cursor = ctx.queryParams().get("cursor");
        String sortBy = ctx.queryParams().get("sortBy");
        String sortDir = ctx.queryParams().get("sortDir");
        String filter = ctx.queryParams().get("filter");
        String filterColumn = ctx.queryParams().get("filterColumn");
        boolean includeTotal = !"false".equalsIgnoreCase(ctx.queryParams().get("includeTotal"));
        try {
            QueryResult result = rt.getDataService().listRows(
                    id, table, limit, offset, cursor, sortBy, sortDir, filter, filterColumn, includeTotal);
            JsonSupport.sendJson(ctx, 200, RouterSupport.withRowEtags(result));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetRow(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        s.iamService.requireTablePermission(id, table, "read");
        try {
            Optional<Map<String, Object>> rowOpt = rt.getDataService().findByPrimaryKey(id, table, pk);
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
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInsertRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedInsert(ctx, rt, ctx.pathParam("id"), ctx.pathParam("table"));
    }

    private void handleUpdateRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedUpdate(ctx, rt, ctx.pathParam("id"), ctx.pathParam("table"), ctx.pathParam("pk"),
                ctx.request().method().name());
    }

    private void handleDeleteRow(RoutingContext ctx, DatasheetRuntime rt) {
        s.executeGuardedDelete(ctx, rt, ctx.pathParam("id"), ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQuery(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            List<Object> params = RouterSupport.safeParamsList(body);
            QueryResult result = rt.getDataService().executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListSqlSessions(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            if (!rt.getCatalog().exists(id)) {
                s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, "Unknown datasource: " + id);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", id,
                    "sessions", rt.getSqlSessionManager().listSessions(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCreateSqlSession(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            SqlSessionManager.SessionInfo session = rt.getSqlSessionManager().createSession(id);
            JsonSupport.sendJson(ctx, 201, session);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 404, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExecuteSqlSession(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String sql = RouterSupport.textOrNull(body, "sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            Integer maxRows = body.has("maxRows") && body.get("maxRows").isNumber()
                    ? body.get("maxRows").asInt()
                    : null;
            SqlSessionManager.ExecutionResponse result = rt.getSqlSessionManager().execute(id, sessionId, sql, maxRows);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCommitSqlSession(RoutingContext ctx, DatasheetRuntime rt) {
        handleSqlSessionTransaction(ctx, rt, true);
    }

    private void handleRollbackSqlSession(RoutingContext ctx, DatasheetRuntime rt) {
        handleSqlSessionTransaction(ctx, rt, false);
    }

    private void handleSqlSessionTransaction(RoutingContext ctx, DatasheetRuntime rt, boolean commit) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            SqlSessionManager.SessionInfo info = commit
                    ? rt.getSqlSessionManager().commitSession(id, sessionId)
                    : rt.getSqlSessionManager().rollbackSession(id, sessionId);
            JsonSupport.sendJson(ctx, 200, info);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            s.sendMissingOrRenamedError(ctx, rt, "SQL", id, 400, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCloseSqlSession(RoutingContext ctx, DatasheetRuntime rt) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        try {
            s.iamService.requireTablePermission(id, "*", "read");
            boolean closed = rt.getSqlSessionManager().closeSession(id, sessionId);
            if (!closed) {
                JsonSupport.sendError(ctx, 404, "SQL session not found: " + sessionId);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "closed", "sessionId", sessionId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }
}
