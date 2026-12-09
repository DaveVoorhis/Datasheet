package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.core.type.TypeReference;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LocalCellContext;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;
import org.reldb.datasheet.cell.sdk.TriggerEvent;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.CorsHandler;
import io.vertx.ext.web.handler.StaticHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Central REST Router for the Cell Engine ("Cell API").
 *
 * <p>Exposes unified endpoints for SQL datasources, Git-as-a-Database virtual tables,
 * Cell Logic plugin hooks, peer Cell communication, and optional 2PC transactions.</p>
 */
public class CellRouter {

    private static final Logger log = LoggerFactory.getLogger(CellRouter.class);

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final CellRegistry cellRegistry;
    private final PeerCellClient peerClient;
    private final TransactionCoordinator txCoordinator;

    public CellRouter(
            CellConfig config,
            DatasourceCatalog catalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            CellRegistry cellRegistry,
            PeerCellClient peerClient,
            TransactionCoordinator txCoordinator) {
        this.config = config;
        this.catalog = catalog;
        this.introspector = introspector;
        this.dataService = dataService;
        this.gitManager = gitManager;
        this.hookRegistry = hookRegistry;
        this.logicExecutor = logicExecutor;
        this.cellRegistry = cellRegistry;
        this.peerClient = peerClient;
        this.txCoordinator = txCoordinator;
    }

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(CorsHandler.create()
                .addOrigin("*")
                .allowedMethods(Set.of(
                        HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
                        HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.OPTIONS))
                .allowedHeaders(Set.of("Content-Type", "Authorization", "X-Datasheet-Tx")));
        router.route().handler(BodyHandler.create());

        // --- Cell Health & Identity ---
        router.get("/api/v1/health").handler(this::handleHealth);
        router.get("/api/v1/cell/info").blockingHandler(this::handleCellInfo);

        // --- Datasource & Grid Surface ---
        router.get("/api/v1/datasources").blockingHandler(this::handleListDatasources);
        router.post("/api/v1/datasources").blockingHandler(this::handleRegisterDatasource);
        router.delete("/api/v1/datasources/:id").blockingHandler(this::handleUnregisterDatasource);
        router.get("/api/v1/datasources/:id/tables").blockingHandler(this::handleListTables);
        router.get("/api/v1/datasources/:id/tables/:table/schema").blockingHandler(this::handleTableSchema);
        router.get("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(this::handleListRows);
        router.post("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(this::handleInsertRow);
        router.patch("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(this::handlePatchRow);
        router.delete("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(this::handleDeleteRow);
        router.post("/api/v1/datasources/:id/query").blockingHandler(this::handleQuery);

        // --- Logic & Git-as-a-Database Surface ---
        router.get("/api/v1/logic/plugins").blockingHandler(this::handleListPlugins);
        router.get("/api/v1/logic/hooks").blockingHandler(this::handleListHooks);
        router.post("/api/v1/logic/hooks").blockingHandler(this::handleRegisterHook);
        router.delete("/api/v1/logic/hooks/:hookId").blockingHandler(this::handleDeleteHook);
        router.post("/api/v1/logic/invoke/:plugin").blockingHandler(this::handleInvokePlugin);

        router.get("/api/v1/logic/repos").blockingHandler(this::handleListRepos);
        router.get("/api/v1/logic/repos/:repo/tables").blockingHandler(this::handleListGitTables);
        router.get("/api/v1/logic/repos/:repo/tables/:table/schema").blockingHandler(this::handleGitTableSchema);
        router.get("/api/v1/logic/repos/:repo/commits").blockingHandler(this::handleListCommits);
        router.get("/api/v1/logic/repos/:repo/branches").blockingHandler(this::handleListBranches);
        router.get("/api/v1/logic/repos/:repo/files").blockingHandler(this::handleListFiles);
        router.put("/api/v1/logic/repos/:repo/files/*").blockingHandler(this::handleUpsertGitFile);

        // --- Peer Cells ---
        router.get("/api/v1/peers").blockingHandler(this::handleListPeers);
        router.post("/api/v1/peers").blockingHandler(this::handleRegisterPeer);
        router.post("/api/v1/peers/call").blockingHandler(this::handleCallPeer);

        // --- Distributed Transactions (2PC) ---
        router.get("/api/v1/transactions").blockingHandler(this::handleListTransactions);
        router.post("/api/v1/transactions").blockingHandler(this::handleBeginTransaction);
        router.post("/api/v1/transactions/:txId/enlist").blockingHandler(this::handleEnlistTransaction);
        router.post("/api/v1/transactions/:txId/prepare").blockingHandler(this::handlePrepareTransaction);
        router.post("/api/v1/transactions/:txId/commit").blockingHandler(this::handleCommitTransaction);
        router.post("/api/v1/transactions/:txId/rollback").blockingHandler(this::handleRollbackTransaction);

        // --- Dynamic Grid UI (Single Pane of Glass) ---
        router.route("/*").handler(StaticHandler.create("webroot").setCachingEnabled(false));

        router.errorHandler(500, ctx -> {
            Throwable failure = ctx.failure();
            log.error("Unhandled error on {} {}", ctx.request().method(), ctx.request().path(), failure);
            JsonSupport.sendError(ctx, 500, failure != null ? failure.getMessage() : "Internal server error");
        });

        return router;
    }

    private void handleHealth(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("status", "UP", "cellId", config.cellId()));
    }

    private void handleCellInfo(RoutingContext ctx) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", config.cellId());
        info.put("baseUrl", config.selfBaseUrl());
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("datasources", catalog.listSummaries());
        info.put("gitRepos", gitManager.listRepositories());
        info.put("plugins", logicExecutor.listAvailablePlugins());
        info.put("hooks", hookRegistry.listAll());
        info.put("peers", cellRegistry.listPeers());
        JsonSupport.sendJson(ctx, 200, info);
    }

    // ==================== Datasources ====================

    private void handleListDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("datasources", catalog.listSummaries()));
    }

    private void handleRegisterDatasource(RoutingContext ctx) {
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            catalog.register(ds);
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "id", ds.id()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUnregisterDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        boolean removed = catalog.unregister(id);
        if (!removed) {
            JsonSupport.sendError(ctx, 404, "Datasource not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
    }

    private void handleListTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            List<String> tables = introspector.listTables(id);
            JsonSupport.sendJson(ctx, 200, Map.of("datasourceId", id, "tables", tables));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleTableSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            TableMetadata metadata = introspector.inspectTable(id, table);
            JsonSupport.sendJson(ctx, 200, metadata);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        int limit = parseIntParam(ctx, "limit", 100);
        int offset = parseIntParam(ctx, "offset", 0);
        String sortBy = ctx.queryParams().get("sortBy");
        String sortDir = ctx.queryParams().get("sortDir");
        try {
            QueryResult result = dataService.listRows(id, table, limit, offset, sortBy, sortDir);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInsertRow(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> values = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            Map<String, Object> effective = new LinkedHashMap<>(values);

            // Run registered hooks for each provided column on INSERT
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                ActionResponse verdict = runHooks(
                        TriggerEvent.EventType.INSERT, id, table, null,
                        entry.getKey(), null, entry.getValue(), effective, txId);
                if (verdict.isRejected()) {
                    JsonSupport.sendJson(ctx, 422, Map.of(
                            "status", "REJECTED",
                            "column", entry.getKey(),
                            "reason", verdict.getReason()));
                    return;
                }
                if (verdict.isModified()) {
                    effective.put(entry.getKey(), verdict.getModifiedValue());
                }
            }

            Map<String, Object> inserted = dataService.insertRow(id, table, effective);
            JsonSupport.sendJson(ctx, 201, Map.of("status", "APPROVED", "row", inserted));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    /**
     * Core Cell Router write path: intercepts a cell/row PATCH, executes bound CellPlugins,
     * and only commits to the underlying JDBC datasource upon approval.
     */
    private void handlePatchRow(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> updates = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            if (updates == null || updates.isEmpty()) {
                JsonSupport.sendError(ctx, 400, "PATCH body must include at least one column update");
                return;
            }

            Optional<Map<String, Object>> existingOpt = dataService.findByPrimaryKey(id, table, pk);
            if (existingOpt.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Row not found for primary key: " + pk);
                return;
            }
            Map<String, Object> existingRow = existingOpt.get();
            Map<String, Object> approvedUpdates = new LinkedHashMap<>();

            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                String col = entry.getKey();
                Object oldVal = findCaseInsensitive(existingRow, col);
                Object newVal = entry.getValue();

                ActionResponse verdict = runHooks(
                        TriggerEvent.EventType.UPDATE, id, table, pk,
                        col, oldVal, newVal, existingRow, txId);
                if (verdict.isRejected()) {
                    JsonSupport.sendJson(ctx, 422, Map.of(
                            "status", "REJECTED",
                            "column", col,
                            "reason", verdict.getReason()));
                    return;
                }
                approvedUpdates.put(col, verdict.isModified() ? verdict.getModifiedValue() : newVal);
            }

            int affected = dataService.updateRow(id, table, pk, approvedUpdates);
            Map<String, Object> updatedRow = dataService.findByPrimaryKey(id, table, pk).orElse(existingRow);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "APPROVED",
                    "updated", affected,
                    "row", updatedRow));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteRow(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Optional<Map<String, Object>> existingOpt = dataService.findByPrimaryKey(id, table, pk);
            if (existingOpt.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Row not found for primary key: " + pk);
                return;
            }
            ActionResponse verdict = runHooks(
                    TriggerEvent.EventType.DELETE, id, table, pk,
                    null, null, null, existingOpt.get(), txId);
            if (verdict.isRejected()) {
                JsonSupport.sendJson(ctx, 422, Map.of("status", "REJECTED", "reason", verdict.getReason()));
                return;
            }
            int deleted = dataService.deleteRow(id, table, pk);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "APPROVED", "deleted", deleted));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleQuery(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            Map<String, Object> body = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            @SuppressWarnings("unchecked")
            List<Object> params = (List<Object>) body.getOrDefault("params", List.of());
            QueryResult result = dataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    // ==================== Logic & Git-as-a-Database ====================

    private void handleListPlugins(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", logicExecutor.listAvailablePlugins()));
    }

    private void handleListHooks(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("hooks", hookRegistry.listAll()));
    }

    private void handleRegisterHook(RoutingContext ctx) {
        try {
            PluginHook hook = JsonSupport.readBody(ctx, PluginHook.class);
            PluginHook saved = hookRegistry.register(hook);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteHook(RoutingContext ctx) {
        String hookId = ctx.pathParam("hookId");
        if (!hookRegistry.remove(hookId)) {
            JsonSupport.sendError(ctx, 404, "Hook not found: " + hookId);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "hookId", hookId));
    }

    private void handleInvokePlugin(RoutingContext ctx) {
        String pluginName = ctx.pathParam("plugin");
        try {
            TriggerEvent event = JsonSupport.readBody(ctx, TriggerEvent.class);
            CellContext cellContext = new LocalCellContext(
                    config.cellId(), event.getDatasourceId(), dataService, introspector, peerClient);
            if (event.getTransactionId() != null) {
                cellContext.joinTransaction(event.getTransactionId());
            }
            ActionResponse response = logicExecutor.execute(pluginName, event, cellContext);
            JsonSupport.sendJson(ctx, 200, response);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListRepos(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repos", gitManager.listRepositories(),
                "virtualTables", GitGridSchemas.virtualTables()));
    }

    private void handleListGitTables(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repo", repo,
                "tables", GitGridSchemas.virtualTables()));
    }

    private void handleGitTableSchema(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String table = ctx.pathParam("table");
        try {
            JsonSupport.sendJson(ctx, 200, GitGridSchemas.schemaFor(repo, table));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListCommits(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        int limit = parseIntParam(ctx, "limit", 50);
        try {
            JsonSupport.sendJson(ctx, 200, gitManager.listCommits(repo, limit));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListBranches(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            JsonSupport.sendJson(ctx, 200, gitManager.listBranches(repo));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFiles(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String ref = ctx.queryParams().get("ref");
        try {
            JsonSupport.sendJson(ctx, 200, gitManager.listFiles(repo, ref));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertGitFile(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String rawWildcard = ctx.pathParam("*");
        String filePath = URLDecoder.decode(rawWildcard == null ? "" : rawWildcard, StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            String content = body.get("content") == null ? "" : String.valueOf(body.get("content"));
            String message = body.get("message") == null ? null : String.valueOf(body.get("message"));
            String author = body.get("author") == null ? null : String.valueOf(body.get("author"));
            String email = body.get("email") == null ? null : String.valueOf(body.get("email"));

            String commitHash = gitManager.upsertFileAndCommit(repo, filePath, content, message, author, email);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "COMMITTED",
                    "repo", repo,
                    "path", filePath,
                    "commitHash", commitHash));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    // ==================== Peers ====================

    private void handleListPeers(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("peers", cellRegistry.listPeers()));
    }

    private void handleRegisterPeer(RoutingContext ctx) {
        try {
            CellRegistry.PeerCell peer = JsonSupport.readBody(ctx, CellRegistry.PeerCell.class);
            cellRegistry.register(peer.cellId(), peer.baseUrl());
            JsonSupport.sendJson(ctx, 201, peer);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCallPeer(RoutingContext ctx) {
        try {
            Map<String, Object> body = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            String cellUri = (String) body.get("cellUri");
            String function = (String) body.get("function");
            Object payload = body.get("payload");
            CellResponse response = peerClient.invokeFunction(cellUri, function, payload);
            JsonSupport.sendJson(ctx, response.success() ? 200 : response.statusCode(), response);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Distributed Transactions (2PC) ====================

    private void handleListTransactions(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("transactions", txCoordinator.listAll()));
    }

    private void handleBeginTransaction(RoutingContext ctx) {
        DistributedTransaction tx = txCoordinator.begin();
        JsonSupport.sendJson(ctx, 201, tx);
    }

    private void handleEnlistTransaction(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            Map<String, Object> body = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            String participant = String.valueOf(body.get("participantUri"));
            JsonSupport.sendJson(ctx, 200, txCoordinator.enlist(txId, participant));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePrepareTransaction(RoutingContext ctx) {
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.prepare(ctx.pathParam("txId")));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleCommitTransaction(RoutingContext ctx) {
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.commit(ctx.pathParam("txId")));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleRollbackTransaction(RoutingContext ctx) {
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.rollback(ctx.pathParam("txId")));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    // ==================== Helpers ====================

    private ActionResponse runHooks(
            TriggerEvent.EventType type,
            String datasourceId,
            String tableName,
            String rowKey,
            String columnName,
            Object oldValue,
            Object newValue,
            Map<String, Object> row,
            String txId) {
        List<PluginHook> matching = hookRegistry.findMatching(datasourceId, tableName, columnName);
        if (matching.isEmpty()) {
            return ActionResponse.approve();
        }
        Object currentValue = newValue;
        boolean modified = false;
        CellContext cellContext = new LocalCellContext(
                config.cellId(), datasourceId, dataService, introspector, peerClient);
        if (txId != null && !txId.isBlank()) {
            cellContext.joinTransaction(txId);
        }

        for (PluginHook hook : matching) {
            TriggerEvent event = TriggerEvent.builder()
                    .eventType(type)
                    .datasourceId(datasourceId)
                    .tableName(tableName)
                    .rowKey(rowKey)
                    .columnName(columnName)
                    .oldValue(oldValue)
                    .newValue(currentValue)
                    .row(row)
                    .transactionId(txId)
                    .build();
            ActionResponse response = logicExecutor.execute(hook.pluginName(), event, cellContext);
            if (response.isRejected()) {
                return response;
            }
            if (response.isModified()) {
                currentValue = response.getModifiedValue();
                modified = true;
            }
        }
        return modified ? ActionResponse.modify(currentValue) : ActionResponse.approve();
    }

    private static Object findCaseInsensitive(Map<String, Object> map, String key) {
        if (map.containsKey(key)) {
            return map.get(key);
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static int parseIntParam(RoutingContext ctx, String name, int defaultValue) {
        String raw = ctx.queryParams().get(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
