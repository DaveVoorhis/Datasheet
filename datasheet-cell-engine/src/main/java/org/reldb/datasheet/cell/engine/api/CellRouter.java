package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.CorsHandler;
import io.vertx.ext.web.handler.StaticHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.catalog.AddColumnRequest;
import org.reldb.datasheet.cell.engine.catalog.CreateTableRequest;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.mcp.McpHttpTransport;
import org.reldb.datasheet.cell.engine.mcp.McpServerService;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.resource.ExposedDatasourceResource;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceRequest;
import org.reldb.datasheet.cell.engine.resource.ExposedResourceService;
import org.reldb.datasheet.cell.engine.resource.ExternalDsCatalog;
import org.reldb.datasheet.cell.engine.resource.ExternalDsConfig;
import org.reldb.datasheet.cell.engine.resource.ExternalDsDataService;
import org.reldb.datasheet.cell.engine.resource.RemoteRejectionException;
import org.reldb.datasheet.cell.engine.rest.OpenApiImporter;
import org.reldb.datasheet.cell.engine.rest.RestActionMapping;
import org.reldb.datasheet.cell.engine.rest.RestDataService;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceCatalog;
import org.reldb.datasheet.cell.engine.rest.RestDatasourceConfig;
import org.reldb.datasheet.cell.engine.rest.RestResourceMapping;
import org.reldb.datasheet.cell.engine.system.SystemSchemas;
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.TableMetadata;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Central REST Router for the Cell Engine ("Cell API").
 *
 * <p>Exposes unified endpoints for SQL datasources, external REST-as-a-Datasheet connectors,
 * exposed {@code ds://} datasource resources, linked external {@code ds://} datasources,
 * hosted custom REST endpoints ({@code /endpoints/*}), Git-as-a-Database virtual tables,
 * {@code cell:system} system datasources, Cell Logic plugin hooks, peer Cell communication,
 * OpenAPI 3.1 export, and 2PC transactions.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class CellRouter {

    private final CellConfig config;
    private final DatasourceCatalog catalog;
    private final RestDatasourceCatalog restCatalog;
    private final ExternalDsCatalog externalDsCatalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final ExposedResourceService exposedResourceService;
    private final DataProviderRegistry providerRegistry;
    private final GitRepositoryManager gitManager;
    private final HookRegistry hookRegistry;
    private final LogicExecutor logicExecutor;
    private final GuardedMutationService mutationService;
    private final EndpointRegistry endpointRegistry;
    private final EndpointDispatcher endpointDispatcher;
    private final GitEndpointManifestLoader manifestLoader;
    private final CellRegistry cellRegistry;
    private final PeerCellClient peerClient;
    private final TransactionCoordinator txCoordinator;
    private final McpServerService mcpService;

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(CorsHandler.create()
                .addOrigin("*")
                .allowedMethods(Set.of(
                        HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
                        HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.OPTIONS))
                .allowedHeaders(Set.of(
                        "Content-Type", "Authorization", "X-Datasheet-Tx", "X-API-Key",
                        "Accept", "Mcp-Session-Id", "MCP-Protocol-Version", "Last-Event-ID"))
                .exposedHeader("Mcp-Session-Id"));
        router.route().handler(BodyHandler.create());

        // --- Cell Health & Identity ---
        router.get("/api/v1/health").handler(this::handleHealth);
        router.get("/api/v1/cell/info").blockingHandler(this::handleCellInfo, false);

        // --- SQL Datasource & Grid Surface ---
        router.get("/api/v1/datasources").blockingHandler(this::handleListDatasources, false);
        router.post("/api/v1/datasources/test").blockingHandler(this::handleTestDatasource, false);
        router.post("/api/v1/datasources").blockingHandler(this::handleRegisterDatasource, false);
        router.delete("/api/v1/datasources/:id").blockingHandler(this::handleUnregisterDatasource, false);
        router.get("/api/v1/datasources/:id/tables").blockingHandler(this::handleListTables, false);
        router.post("/api/v1/datasources/:id/tables").blockingHandler(this::handleCreateTable, false);
        router.get("/api/v1/datasources/:id/tables/:table/schema").blockingHandler(this::handleTableSchema, false);
        router.post("/api/v1/datasources/:id/tables/:table/columns").blockingHandler(this::handleAddColumn, false);
        router.get("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(this::handleListRows, false);
        router.post("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(this::handleInsertRow, false);
        router.patch("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateRow, false);
        router.put("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateRow, false);
        router.delete("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(this::handleDeleteRow, false);
        router.post("/api/v1/datasources/:id/query").blockingHandler(this::handleQuery, false);

        // --- External REST-as-a-Datasheet Surface ---
        router.get("/api/v1/rest").blockingHandler(this::handleListRestDatasources, false);
        router.post("/api/v1/rest").blockingHandler(this::handleRegisterRestDatasource, false);
        router.post("/api/v1/rest/preview-openapi").blockingHandler(this::handlePreviewOpenApi, false);
        router.post("/api/v1/rest/import-openapi").blockingHandler(this::handleImportOpenApiRestDatasource, false);
        router.delete("/api/v1/rest/:id").blockingHandler(this::handleUnregisterRestDatasource, false);
        router.get("/api/v1/rest/:id/resources").blockingHandler(this::handleListRestResources, false);
        router.get("/api/v1/rest/:id/resources/:resource/schema").blockingHandler(this::handleRestResourceSchema, false);
        router.get("/api/v1/rest/:id/resources/:resource/rows").blockingHandler(this::handleListRestRows, false);
        router.post("/api/v1/rest/:id/resources/:resource/rows").blockingHandler(this::handleInsertRestRow, false);
        router.patch("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(this::handleUpdateRestRow, false);
        router.put("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(this::handleUpdateRestRow, false);
        router.delete("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(this::handleDeleteRestRow, false);
        router.post("/api/v1/rest/:id/resources/:resource/actions/:action").blockingHandler(this::handleInvokeRestAction, false);
        router.post("/api/v1/rest/:id/proxy").blockingHandler(this::handleProxyRestRequest, false);

        // --- Exposed ds:// Resources Surface ---
        router.get("/api/v1/resources").blockingHandler(this::handleListExposedResources, false);
        router.post("/api/v1/resources").blockingHandler(this::handleExposeResource, false);
        router.patch("/api/v1/resources/:name").blockingHandler(this::handlePatchExposedResource, false);
        router.delete("/api/v1/resources/:name").blockingHandler(this::handleUnexposeResource, false);
        router.get("/api/v1/resources/:name").blockingHandler(this::handleGetExposedResource, false);
        router.get("/api/v1/resources/:name/tables").blockingHandler(this::handleListExposedResourceTables, false);
        router.get("/api/v1/resources/:name/tables/:table/schema").blockingHandler(this::handleExposedResourceSchema, false);
        router.get("/api/v1/resources/:name/tables/:table/rows").blockingHandler(this::handleListExposedResourceRows, false);
        router.get("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(this::handleGetExposedResourceRow, false);
        router.post("/api/v1/resources/:name/tables/:table/rows").blockingHandler(this::handleInsertExposedResourceRow, false);
        router.patch("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(this::handleUpdateExposedResourceRow, false);
        router.put("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(this::handleUpdateExposedResourceRow, false);
        router.delete("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(this::handleDeleteExposedResourceRow, false);
        router.post("/api/v1/resources/:name/query").blockingHandler(this::handleQueryExposedResource, false);

        // --- External ds:// Linked Resources Surface ---
        router.get("/api/v1/ds").blockingHandler(this::handleListExternalDs, false);
        router.post("/api/v1/ds/discover").blockingHandler(this::handleDiscoverPeerResources, false);
        router.post("/api/v1/ds/preview").blockingHandler(this::handlePreviewExternalDs, false);
        router.post("/api/v1/ds").blockingHandler(this::handleLinkExternalDs, false);
        router.post("/api/v1/ds/:id/refresh").blockingHandler(this::handleRefreshExternalDs, false);
        router.delete("/api/v1/ds/:id").blockingHandler(this::handleUnregisterExternalDs, false);
        router.get("/api/v1/ds/:id/tables").blockingHandler(this::handleListExternalDsTables, false);
        router.get("/api/v1/ds/:id/tables/:table/schema").blockingHandler(this::handleExternalDsSchema, false);
        router.get("/api/v1/ds/:id/tables/:table/rows").blockingHandler(this::handleListExternalDsRows, false);
        router.post("/api/v1/ds/:id/tables/:table/rows").blockingHandler(this::handleInsertExternalDsRow, false);
        router.patch("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateExternalDsRow, false);
        router.put("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateExternalDsRow, false);
        router.delete("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(this::handleDeleteExternalDsRow, false);
        router.post("/api/v1/ds/:id/query").blockingHandler(this::handleQueryExternalDs, false);

        // --- System Datasource (cell:system) Surface ---
        router.get("/api/v1/system/tables").blockingHandler(this::handleListSystemTables, false);
        router.get("/api/v1/system/tables/:table/schema").blockingHandler(this::handleSystemTableSchema, false);
        router.get("/api/v1/system/tables/:table/rows").blockingHandler(this::handleListSystemRows, false);
        router.post("/api/v1/system/tables/:table/rows").blockingHandler(this::handleInsertSystemRow, false);
        router.patch("/api/v1/system/tables/:table/rows/:pk").blockingHandler(this::handleUpdateSystemRow, false);
        router.put("/api/v1/system/tables/:table/rows/:pk").blockingHandler(this::handleUpdateSystemRow, false);
        router.delete("/api/v1/system/tables/:table/rows/:pk").blockingHandler(this::handleDeleteSystemRow, false);

        // --- Hosted REST Endpoints Control Plane ---
        router.get("/api/v1/endpoints").blockingHandler(this::handleListEndpoints, false);
        router.get("/api/v1/endpoints/schema").blockingHandler(this::handleEndpointsSchema, false);
        router.get("/api/v1/endpoints/rows").blockingHandler(this::handleEndpointsRows, false);
        router.get("/api/v1/endpoints/openapi.json").blockingHandler(this::handleOpenApi, false);
        router.post("/api/v1/endpoints/reload/:repo").blockingHandler(this::handleReloadEndpointsManifest, false);
        router.post("/api/v1/endpoints").blockingHandler(this::handleRegisterEndpoint, false);
        router.patch("/api/v1/endpoints/:endpointId").blockingHandler(this::handlePatchEndpoint, false);
        router.delete("/api/v1/endpoints/:endpointId").blockingHandler(this::handleDeleteEndpoint, false);

        // --- Logic & Git-as-a-Database Surface ---
        router.get("/api/v1/logic/plugins").blockingHandler(this::handleListPlugins, false);
        router.get("/api/v1/logic/hooks").blockingHandler(this::handleListHooks, false);
        router.post("/api/v1/logic/hooks").blockingHandler(this::handleRegisterHook, false);
        router.delete("/api/v1/logic/hooks/:hookId").blockingHandler(this::handleDeleteHook, false);
        router.post("/api/v1/logic/invoke/:plugin").blockingHandler(this::handleInvokePlugin, false);

        router.get("/api/v1/logic/repos").blockingHandler(this::handleListRepos, false);
        router.get("/api/v1/logic/repos/:repo/tables").blockingHandler(this::handleListGitTables, false);
        router.get("/api/v1/logic/repos/:repo/tables/:table/schema").blockingHandler(this::handleGitTableSchema, false);
        router.get("/api/v1/logic/repos/:repo/commits").blockingHandler(this::handleListCommits, false);
        router.get("/api/v1/logic/repos/:repo/branches").blockingHandler(this::handleListBranches, false);
        router.get("/api/v1/logic/repos/:repo/files").blockingHandler(this::handleListFiles, false);
        router.put("/api/v1/logic/repos/:repo/files/*").blockingHandler(this::handleUpsertGitFile, false);

        // --- Peer Cells ---
        router.get("/api/v1/peers").blockingHandler(this::handleListPeers, false);
        router.post("/api/v1/peers").blockingHandler(this::handleRegisterPeer, false);
        router.post("/api/v1/peers/call").blockingHandler(this::handleCallPeer, false);
        router.post("/api/v1/peers/request").blockingHandler(this::handlePeerRequest, false);

        // --- Distributed Transactions (2PC) ---
        router.get("/api/v1/transactions").blockingHandler(this::handleListTransactions, false);
        router.post("/api/v1/transactions").blockingHandler(this::handleBeginTransaction, false);
        router.post("/api/v1/transactions/:txId/enlist").blockingHandler(this::handleEnlistTransaction, false);
        router.post("/api/v1/transactions/:txId/prepare").blockingHandler(this::handlePrepareTransaction, false);
        router.post("/api/v1/transactions/:txId/commit").blockingHandler(this::handleCommitTransaction, false);
        router.post("/api/v1/transactions/:txId/rollback").blockingHandler(this::handleRollbackTransaction, false);

        // --- Hosted Custom REST Endpoints Data Plane ---
        router.route("/endpoints").blockingHandler(this::handleHostedEndpoint, false);
        router.route("/endpoints/*").blockingHandler(this::handleHostedEndpoint, false);

        // --- Model Context Protocol (MCP) Server Surface ---
        McpHttpTransport mcpHttp = new McpHttpTransport(mcpService);
        router.post("/mcp").blockingHandler(mcpHttp::handlePost, false);
        router.get("/mcp").handler(mcpHttp::handleGetSse);
        router.delete("/mcp").handler(mcpHttp::handleDeleteSession);
        router.get("/mcp/sse").handler(mcpHttp::handleLegacySse);
        router.post("/mcp/messages").blockingHandler(mcpHttp::handleLegacyMessages, false);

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
        info.put("baseUrl", resolveRequestBaseUrl(ctx));
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        info.put("datasources", catalog.listSummaries());
        info.put("restDatasources", restCatalog.listSummaries());
        info.put("exposedResources", exposedResourceService.listSummaries(config.cellId()));
        info.put("dsDatasources", externalDsCatalog.listSummaries());
        info.put("endpoints", endpointRegistry.listAll());
        info.put("openapiUrl", "/api/v1/endpoints/openapi.json");
        info.put("mcp", Map.of(
                "streamableHttp", "/mcp",
                "sse", "/mcp/sse",
                "protocolVersion", McpServerService.PROTOCOL_VERSION));
        info.put("gitRepos", gitManager.listRepositories());
        info.put("plugins", logicExecutor.listAvailablePlugins());
        info.put("hooks", hookRegistry.listAll());
        info.put("peers", cellRegistry.listPeers());
        info.put("systemDatasource", buildSystemDatasourceSummary());
        JsonSupport.sendJson(ctx, 200, info);
    }

    private Map<String, Object> buildSystemDatasourceSummary() {
        List<Map<String, Object>> tableMeta = SystemSchemas.virtualTables().stream()
                .map(t -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("name", t);
                    entry.put("readOnly", SystemSchemas.isReadOnlyTable(t));
                    return entry;
                })
                .toList();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", SystemSchemas.SYSTEM_DATASOURCE_ID);
        sys.put("kind", "SYSTEM");
        sys.put("system", true);
        sys.put("tables", tableMeta);
        return sys;
    }

    // ==================== SQL Datasources ====================

    private void handleListDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("datasources", catalog.listSummaries()));
    }

    private void handleTestDatasource(RoutingContext ctx) {
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            Map<String, Object> result = catalog.testConnection(ds);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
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

    private void handleCreateTable(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            CreateTableRequest req = JsonSupport.readBody(ctx, CreateTableRequest.class);
            TableMetadata created = dataService.createTable(id, req);
            JsonSupport.sendJson(ctx, 201, created);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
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

    private void handleAddColumn(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            AddColumnRequest req = JsonSupport.readBody(ctx, AddColumnRequest.class);
            TableMetadata updated = dataService.addColumn(id, table, req);
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (SQLException e) {
            String state = e.getSQLState() == null ? "" : e.getSQLState();
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            int status = (state.startsWith("42501") || state.startsWith("28")
                    || msg.contains("permission") || msg.contains("privilege") || msg.contains("denied"))
                    ? 403 : 400;
            JsonSupport.sendError(ctx, status, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        int limit = parseIntParam(ctx, "limit", 100);
        int offset = parseIntParam(ctx, "offset", 0);
        String cursor = ctx.queryParams().get("cursor");
        String sortBy = ctx.queryParams().get("sortBy");
        String sortDir = ctx.queryParams().get("sortDir");
        String filter = ctx.queryParams().get("filter");
        String filterColumn = ctx.queryParams().get("filterColumn");
        boolean includeTotal = !"false".equalsIgnoreCase(ctx.queryParams().get("includeTotal"));
        try {
            QueryResult result = dataService.listRows(
                    id, table, limit, offset, cursor, sortBy, sortDir, filter, filterColumn, includeTotal);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInsertRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, ctx.pathParam("id"), ctx.pathParam("table"));
    }

    private void handleUpdateRow(RoutingContext ctx) {
        executeGuardedUpdate(ctx, ctx.pathParam("id"), ctx.pathParam("table"), ctx.pathParam("pk"),
                ctx.request().method().name());
    }

    private void handleDeleteRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, ctx.pathParam("id"), ctx.pathParam("table"), ctx.pathParam("pk"));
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

    // ==================== External REST-as-a-Datasheet ====================

    private void handleListRestDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("restDatasources", restCatalog.listSummaries()));
    }

    private void handleRegisterRestDatasource(RoutingContext ctx) {
        try {
            RestDatasourceConfig cfg = JsonSupport.readBody(ctx, RestDatasourceConfig.class);
            restCatalog.register(cfg);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "registered",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewOpenApi(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String baseUrl = textOrNull(body, "baseUrl");
            JsonNode spec = resolveOpenApiSpec(body);
            OpenApiImporter.ImportOptions options = parseImportOptions(body);
            JsonSupport.sendJson(ctx, 200, OpenApiImporter.preview(spec, baseUrl, options));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleImportOpenApiRestDatasource(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String id = body.path("id").asText();
            String baseUrl = textOrNull(body, "baseUrl");
            String authType = textOrNull(body, "authType");
            String authToken = textOrNull(body, "authToken");
            String authHeader = textOrNull(body, "authHeader");
            JsonNode spec = resolveOpenApiSpec(body);
            OpenApiImporter.ImportOptions options = parseImportOptions(body);
            RestDatasourceConfig cfg = OpenApiImporter.fromOpenApi(
                    id, baseUrl, authType, authToken, authHeader, spec, options);
            restCatalog.register(cfg);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "baseUrl", cfg.baseUrl(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private static JsonNode resolveOpenApiSpec(JsonNode body) {
        if (body.has("spec") && !body.get("spec").isNull()) {
            JsonNode specNode = body.get("spec");
            return specNode.isTextual() ? OpenApiImporter.parseSpec(specNode.asText()) : specNode;
        }
        if (body.has("openapi") && !body.get("openapi").isNull()) {
            JsonNode specNode = body.get("openapi");
            return specNode.isTextual() ? OpenApiImporter.parseSpec(specNode.asText()) : specNode;
        }
        String specText = textOrNull(body, "specText");
        if (specText != null && !specText.isBlank()) {
            return OpenApiImporter.parseSpec(specText);
        }
        String specUrl = textOrNull(body, "specUrl");
        if (specUrl != null && !specUrl.isBlank()) {
            return OpenApiImporter.fetchSpec(
                    specUrl,
                    textOrNull(body, "specAuthType"),
                    textOrNull(body, "specAuthToken"),
                    textOrNull(body, "specAuthHeader"));
        }
        throw new IllegalArgumentException("Provide 'spec', 'specText' (JSON/YAML), or 'specUrl'");
    }

    private static OpenApiImporter.ImportOptions parseImportOptions(JsonNode body) {
        return new OpenApiImporter.ImportOptions(
                readStringList(body, "includePaths"),
                readStringList(body, "includeTags"));
    }

    private static List<String> readStringList(JsonNode body, String field) {
        if (!body.has(field) || !body.get(field).isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (JsonNode n : body.get(field)) {
            String s = n.asText("");
            if (!s.isBlank()) {
                list.add(s.trim());
            }
        }
        return list;
    }

    private static String textOrNull(JsonNode body, String field) {
        if (!body.has(field) || body.get(field).isNull()) {
            return null;
        }
        String text = body.get(field).asText();
        return text.isBlank() ? null : text;
    }

    private void handleUnregisterRestDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        if (!restCatalog.unregister(id)) {
            JsonSupport.sendError(ctx, 404, "REST datasource not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
    }

    private void handleListRestResources(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", "rest:" + RestDatasourceCatalog.normalizeId(id),
                    "resources", restDataService.listResources(id)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleRestResourceSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        try {
            TableMetadata meta = restDataService.inspectResource(id, resource);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleListRestRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        int limit = parseIntParam(ctx, "limit", 100);
        int offset = parseIntParam(ctx, "offset", 0);
        String cursor = ctx.queryParams().get("cursor");
        String sortBy = ctx.queryParams().get("sortBy");
        String sortDir = ctx.queryParams().get("sortDir");
        String filter = ctx.queryParams().get("filter");
        String filterColumn = ctx.queryParams().get("filterColumn");
        try {
            QueryResult result = restDataService.listRows(
                    id, resource, collectQueryParams(ctx), limit, offset, cursor, sortBy, sortDir, filter, filterColumn);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleInsertRestRow(RoutingContext ctx) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("resource"));
    }

    private void handleUpdateRestRow(RoutingContext ctx) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        // Only pass explicit methodOverride when PUT is explicitly requested; PATCH defers to resource mapping default
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("resource"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteRestRow(RoutingContext ctx) {
        String dsId = "rest:" + RestDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("resource"), ctx.pathParam("pk"));
    }

    private void handleInvokeRestAction(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        String action = ctx.pathParam("action");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> reqBody = readOptionalJsonMap(ctx);
            @SuppressWarnings("unchecked")
            Map<String, String> pathParams = toStringMap((Map<String, Object>) reqBody.get("pathParams"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = restDataService.invokeAction(id, resource, action, pathParams, queryParams, payload, txId);
            JsonSupport.sendJson(ctx, response.statusCode(), response);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleProxyRestRequest(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> reqBody = readOptionalJsonMap(ctx);
            String method = String.valueOf(reqBody.getOrDefault("method", "GET"));
            String path = String.valueOf(reqBody.getOrDefault("path", "/"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = restDataService.rawRequest(id, method, path, queryParams, payload, txId);
            JsonSupport.sendJson(ctx, response.statusCode(), response);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    // ==================== Exposed ds:// Resources ====================

    private void handleListExposedResources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "cellId", config.cellId(),
                "resources", exposedResourceService.listSummaries(config.cellId())));
    }

    private void handleExposeResource(RoutingContext ctx) {
        try {
            ExposedResourceRequest req = JsonSupport.readBody(ctx, ExposedResourceRequest.class);
            ExposedDatasourceResource saved = exposedResourceService.expose(config.cellId(), req);
            JsonSupport.sendJson(ctx, 201, exposedResourceService.toSummary(config.cellId(), saved, false));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePatchExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            Map<String, Object> updates = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            ExposedDatasourceResource updated = exposedResourceService.patch(name, updates);
            JsonSupport.sendJson(ctx, 200, exposedResourceService.toSummary(config.cellId(), updated, false));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnexposeResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        if (!exposedResourceService.unexpose(name)) {
            JsonSupport.sendError(ctx, 404, "Exposed resource not found: " + name);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unexposed", "resourceName", name));
    }

    private void handleGetExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            JsonSupport.sendJson(ctx, 200, exposedResourceService.describeResource(config.cellId(), name));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleListExposedResourceTables(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            List<String> tables = exposedResourceService.listTables(name);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "resourceName", name,
                    "resourceUri", CellUri.forResource(config.cellId(), name).toString(),
                    "tables", tables));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleExposedResourceSchema(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        try {
            TableMetadata meta = exposedResourceService.inspectTable(name, table);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private record RowPageQuery(
            int limit,
            int offset,
            String cursor,
            String sortBy,
            String sortDir,
            String filter,
            String filterColumn,
            boolean includeTotal) {

        static RowPageQuery from(RoutingContext ctx) {
            return new RowPageQuery(
                    parseIntParam(ctx, "limit", 100),
                    parseIntParam(ctx, "offset", 0),
                    ctx.queryParams().get("cursor"),
                    ctx.queryParams().get("sortBy"),
                    ctx.queryParams().get("sortDir"),
                    ctx.queryParams().get("filter"),
                    ctx.queryParams().get("filterColumn"),
                    !"false".equalsIgnoreCase(ctx.queryParams().get("includeTotal")));
        }
    }

    private void handleListExposedResourceRows(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            QueryResult result = exposedResourceService.listRows(
                    name, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleGetExposedResourceRow(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        try {
            Optional<Map<String, Object>> row = exposedResourceService.findByPrimaryKey(name, table, pk);
            if (row.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Row not found for primary key: " + pk);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("row", row.get()));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private Optional<ExposedDatasourceResource> resolveWritableResource(RoutingContext ctx, String name, String table) {
        try {
            return Optional.of(exposedResourceService.requireWritable(name, table));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
            return Optional.empty();
        }
    }

    private void handleInsertExposedResourceRow(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        resolveWritableResource(ctx, ctx.pathParam("name"), table)
                .ifPresent(res -> executeGuardedInsert(ctx, res.datasourceId(), table));
    }

    private void handleUpdateExposedResourceRow(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        resolveWritableResource(ctx, ctx.pathParam("name"), table)
                .ifPresent(res -> executeGuardedUpdate(ctx, res.datasourceId(), table, pk, override));
    }

    private void handleDeleteExposedResourceRow(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        String pk = ctx.pathParam("pk");
        resolveWritableResource(ctx, ctx.pathParam("name"), table)
                .ifPresent(res -> executeGuardedDelete(ctx, res.datasourceId(), table, pk));
    }

    private void handleQueryExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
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
            QueryResult result = exposedResourceService.executeQuery(name, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    // ==================== External ds:// Linked Resources ====================

    private void handleListExternalDs(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("dsDatasources", externalDsCatalog.listSummaries()));
    }

    private void handleDiscoverPeerResources(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String target = firstText(body, "peerBaseUrl", "baseUrl", "cellId", "peer", "resourceUri", "uri");
            if (target == null || target.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'peerBaseUrl', 'cellId', or 'resourceUri' to discover peer resources");
                return;
            }
            ExternalDsDataService.PeerDiscoveryResult discovered = externalDsDataService.discoverPeer(target);
            JsonSupport.sendJson(ctx, 200, discovered);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handlePreviewExternalDs(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String rawUri = firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String peerBaseUrl = textOrNull(body, "peerBaseUrl");
            JsonSupport.sendJson(ctx, 200, externalDsDataService.preview(rawUri, peerBaseUrl));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleLinkExternalDs(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String rawUri = firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String id = textOrNull(body, "id");
            String peerBaseUrl = textOrNull(body, "peerBaseUrl");
            boolean readOnly = body.path("readOnly").asBoolean(false);
            String description = textOrNull(body, "description");

            ExternalDsConfig cfg = externalDsDataService.link(id, rawUri, peerBaseUrl, readOnly, description);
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
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleRefreshExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            ExternalDsConfig cfg = externalDsDataService.refresh(id);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "refreshed",
                    "id", cfg.id(),
                    "datasourceId", cfg.fullDatasourceId(),
                    "tables", cfg.tables(),
                    "readOnly", cfg.effectiveReadOnly(),
                    "allowQuery", cfg.allowQuery()));
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleUnregisterExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        if (!externalDsCatalog.unregister(id)) {
            JsonSupport.sendError(ctx, 404, "External ds:// datasource not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
    }

    private void handleListExternalDsTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            List<String> tables = externalDsDataService.listTables(id);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", "ds:" + ExternalDsCatalog.normalizeId(id),
                    "tables", tables));
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleExternalDsSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            TableMetadata meta = externalDsDataService.inspectTable(id, table);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleListExternalDsRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            QueryResult result = externalDsDataService.listRows(
                    id, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteExternalDsRow(RoutingContext ctx) {
        String dsId = "ds:" + ExternalDsCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryExternalDs(RoutingContext ctx) {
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
            QueryResult result = externalDsDataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String f : fields) {
            String val = textOrNull(node, f);
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    private static void sendResourceException(RoutingContext ctx, Exception e, int defaultStatus) {
        if (e instanceof RemoteRejectionException rej) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("status", "REJECTED");
            if (rej.getRejectedColumn() != null) err.put("column", rej.getRejectedColumn());
            err.put("reason", rej.getReason());
            JsonSupport.sendJson(ctx, 422, err);
            return;
        }
        if (e instanceof SecurityException) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
            return;
        }
        if (e instanceof UnsupportedOperationException) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
            return;
        }
        if (e instanceof IllegalStateException) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled"))
                    ? 409 : defaultStatus;
            JsonSupport.sendError(ctx, code, e.getMessage());
            return;
        }
        if (e instanceof IllegalArgumentException) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
            return;
        }
        JsonSupport.sendError(ctx, defaultStatus, e.getMessage());
    }

    // ==================== System Datasource (cell:system) ====================

    private void handleListSystemTables(RoutingContext ctx) {
        try {
            GridDataProvider provider = providerRegistry.resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", SystemSchemas.SYSTEM_DATASOURCE_ID,
                    "sourceKind", provider.sourceKind(),
                    "tables", provider.listTables(SystemSchemas.SYSTEM_DATASOURCE_ID)));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleSystemTableSchema(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        try {
            GridDataProvider provider = providerRegistry.resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            TableMetadata meta = provider.inspectTable(SystemSchemas.SYSTEM_DATASOURCE_ID, table);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleListSystemRows(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            GridDataProvider provider = providerRegistry.resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            QueryResult result = provider.listRows(
                    SystemSchemas.SYSTEM_DATASOURCE_ID, table, collectQueryParams(ctx),
                    q.limit(), q.offset(), q.cursor(), q.sortBy(), q.sortDir(),
                    q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleInsertSystemRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateSystemRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteSystemRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, SystemSchemas.SYSTEM_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    // ==================== Hosted REST Endpoints ====================

    private void handleListEndpoints(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("endpoints", endpointRegistry.listAll()));
    }

    private void handleEndpointsSchema(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, EndpointRegistry.gridSchema());
    }

    private void handleEndpointsRows(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, endpointRegistry.toGridRows());
    }

    private void handleRegisterEndpoint(RoutingContext ctx) {
        try {
            EndpointDefinition def = JsonSupport.readBody(ctx, EndpointDefinition.class);
            EndpointDefinition saved = endpointRegistry.register(def);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePatchEndpoint(RoutingContext ctx) {
        String endpointId = ctx.pathParam("endpointId");
        try {
            Map<String, Object> updates = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            EndpointDefinition updated = endpointRegistry.patch(endpointId, updates);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "UPDATED", "endpoint", updated));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteEndpoint(RoutingContext ctx) {
        String endpointId = ctx.pathParam("endpointId");
        if (!endpointRegistry.remove(endpointId)) {
            JsonSupport.sendError(ctx, 404, "Endpoint not found: " + endpointId);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "endpointId", endpointId));
    }

    private void handleReloadEndpointsManifest(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            int loaded = manifestLoader.reloadRepo(repo);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "RELOADED", "repo", repo, "endpointsLoaded", loaded));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleOpenApi(RoutingContext ctx) {
        Map<String, Object> spec = OpenApiGenerator.generate(
                config.cellId(), resolveRequestBaseUrl(ctx), endpointRegistry.listAll());
        JsonSupport.sendJson(ctx, 200, spec);
    }

    private void handleHostedEndpoint(RoutingContext ctx) {
        String fullPath = ctx.request().path();
        String relativePath = fullPath.length() > "/endpoints".length()
                ? fullPath.substring("/endpoints".length())
                : "/";
        String method = ctx.request().method().name();
        String txId = ctx.request().getHeader("X-Datasheet-Tx");

        String rawBody = ctx.body() == null ? null : ctx.body().asString();
        Object parsedBody = null;
        if (rawBody != null && !rawBody.isBlank()) {
            try {
                parsedBody = JsonSupport.MAPPER.readValue(rawBody, Object.class);
            } catch (Exception e) {
                parsedBody = rawBody;
            }
        }

        Map<String, String> headers = new LinkedHashMap<>();
        ctx.request().headers().forEach(entry -> headers.put(entry.getKey(), entry.getValue()));

        EndpointResponse response = endpointDispatcher.dispatch(
                method, relativePath, collectQueryParams(ctx), headers, parsedBody, rawBody, txId);

        response.getHeaders().forEach((k, v) -> ctx.response().putHeader(k, v));
        if (response.getStatusCode() == 204 || response.getBody() == null) {
            ctx.response().setStatusCode(response.getStatusCode()).end();
        } else {
            JsonSupport.sendJson(ctx, response.getStatusCode(), response.getBody());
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
            CellContext cellContext = mutationService.createContext(event.getDatasourceId(), event.getTransactionId());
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
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "COMMITTED");
            response.put("repo", repo);
            response.put("path", filePath);
            response.put("commitHash", commitHash);

            // Phase 4: hot-reload hosted REST endpoints when endpoints.json is committed
            if (GitEndpointManifestLoader.isManifestPath(filePath)) {
                int reloaded = manifestLoader.reloadRepo(repo);
                response.put("endpointsReloaded", reloaded);
            }
            JsonSupport.sendJson(ctx, 200, response);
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

    private void handlePeerRequest(RoutingContext ctx) {
        try {
            Map<String, Object> body = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            String method = String.valueOf(body.getOrDefault("method", "GET"));
            String cellUri = (String) body.get("cellUri");
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = toStringMap((Map<String, Object>) body.get("queryParams"));
            Object payload = body.get("payload");
            String txId = body.get("transactionId") != null
                    ? String.valueOf(body.get("transactionId"))
                    : ctx.request().getHeader("X-Datasheet-Tx");
            CellResponse response = peerClient.callEndpoint(method, cellUri, queryParams, payload, txId);
            JsonSupport.sendJson(ctx, response.statusCode(), response);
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

    // ==================== Shared Guarded Mutation Helpers ====================

    private void executeGuardedInsert(RoutingContext ctx, String datasourceId, String table) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> values = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            GuardedMutationService.MutationResult res = mutationService.insertRow(datasourceId, table, values, txId);
            if (!res.approved()) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("status", "REJECTED");
                if (res.rejectedColumn() != null) err.put("column", res.rejectedColumn());
                err.put("reason", res.rejectionReason());
                JsonSupport.sendJson(ctx, 422, err);
                return;
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "APPROVED", "row", res.row()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void executeGuardedUpdate(
            RoutingContext ctx,
            String datasourceId,
            String table,
            String pk,
            String methodOverride) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            Map<String, Object> updates = JsonSupport.MAPPER.readValue(
                    ctx.body().asString(), new TypeReference<>() {});
            GuardedMutationService.MutationResult res =
                    mutationService.updateRow(datasourceId, table, pk, updates, methodOverride, txId);
            if (res.notFound()) {
                JsonSupport.sendError(ctx, 404, res.rejectionReason());
                return;
            }
            if (!res.approved()) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("status", "REJECTED");
                if (res.rejectedColumn() != null) err.put("column", res.rejectedColumn());
                err.put("reason", res.rejectionReason());
                JsonSupport.sendJson(ctx, 422, err);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "APPROVED",
                    "updated", res.affected(),
                    "row", res.row()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void executeGuardedDelete(RoutingContext ctx, String datasourceId, String table, String pk) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            GuardedMutationService.MutationResult res = mutationService.deleteRow(datasourceId, table, pk, txId);
            if (res.notFound()) {
                JsonSupport.sendError(ctx, 404, res.rejectionReason());
                return;
            }
            if (!res.approved()) {
                JsonSupport.sendJson(ctx, 422, Map.of("status", "REJECTED", "reason", res.rejectionReason()));
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "APPROVED", "deleted", res.affected()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private String resolveRequestBaseUrl(RoutingContext ctx) {
        String scheme = ctx.request().scheme() != null ? ctx.request().scheme() : "http";
        String host = ctx.request().authority() != null ? ctx.request().authority().toString() : null;
        if (host != null && !host.isBlank()) {
            return scheme + "://" + host;
        }
        return config.selfBaseUrl();
    }

    private static Map<String, String> collectQueryParams(RoutingContext ctx) {
        Map<String, String> params = new LinkedHashMap<>();
        ctx.queryParams().forEach(entry -> params.put(entry.getKey(), entry.getValue()));
        return params;
    }

    private static Map<String, Object> readOptionalJsonMap(RoutingContext ctx) throws Exception {
        String raw = ctx.body() == null ? null : ctx.body().asString();
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        return JsonSupport.MAPPER.readValue(raw, new TypeReference<>() {});
    }

    private static Map<String, String> toStringMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        source.forEach((k, v) -> out.put(k, v == null ? "" : String.valueOf(v)));
        return out;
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
