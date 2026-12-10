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
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManifest;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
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
    private final DerivedDatasourceCatalog derivedCatalog;
    private final SchemaIntrospector introspector;
    private final JdbcDataService dataService;
    private final RestDataService restDataService;
    private final ExternalDsDataService externalDsDataService;
    private final DerivedDataService derivedDataService;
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
    private final DatasheetManager datasheetManager;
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

        // --- Datasheet Workspace Management ---
        router.get("/api/v1/datasheets").blockingHandler(this::handleListDatasheets, false);
        router.get("/api/v1/datasheets/active").blockingHandler(this::handleGetActiveDatasheet, false);
        router.post("/api/v1/datasheets").blockingHandler(this::handleCreateDatasheet, false);
        router.post("/api/v1/datasheets/import").blockingHandler(this::handleImportDatasheet, false);
        router.post("/api/v1/datasheets/active/save").blockingHandler(this::handleSaveActiveDatasheet, false);
        router.post("/api/v1/datasheets/:id/activate").blockingHandler(this::handleActivateDatasheet, false);
        router.patch("/api/v1/datasheets/:id").blockingHandler(this::handleUpdateDatasheetMetadata, false);
        router.delete("/api/v1/datasheets/:id").blockingHandler(this::handleDeleteDatasheet, false);
        router.get("/api/v1/datasheets/:id/export").blockingHandler(this::handleExportDatasheet, false);

        // --- SQL Datasource & Grid Surface ---
        router.get("/api/v1/datasources").blockingHandler(this::handleListDatasources, false);
        router.post("/api/v1/datasources/test").blockingHandler(this::handleTestDatasource, false);
        router.post("/api/v1/datasources").blockingHandler(this::handleRegisterDatasource, false);
        router.get("/api/v1/datasources/:id/config").blockingHandler(this::handleGetDatasourceConfig, false);
        router.patch("/api/v1/datasources/:id").blockingHandler(this::handleUpdateDatasourceConfig, false);
        router.put("/api/v1/datasources/:id").blockingHandler(this::handleUpdateDatasourceConfig, false);
        router.delete("/api/v1/datasources/:id").blockingHandler(this::handleUnregisterDatasource, false);
        router.get("/api/v1/datasources/:id/tables").blockingHandler(this::handleListTables, false);
        router.post("/api/v1/datasources/:id/tables").blockingHandler(this::handleCreateTable, false);
        router.patch("/api/v1/datasources/:id/tables/:table").blockingHandler(this::handleRenameTable, false);
        router.delete("/api/v1/datasources/:id/tables/:table").blockingHandler(this::handleDropTable, false);
        router.get("/api/v1/datasources/:id/tables/:table/schema").blockingHandler(this::handleTableSchema, false);
        router.post("/api/v1/datasources/:id/tables/:table/columns").blockingHandler(this::handleAddColumn, false);
        router.patch("/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(this::handleRenameColumn, false);
        router.delete("/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(this::handleDropColumn, false);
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
        router.get("/api/v1/rest/:id/config").blockingHandler(this::handleGetRestDatasourceConfig, false);
        router.patch("/api/v1/rest/:id").blockingHandler(this::handleUpdateRestDatasource, false);
        router.put("/api/v1/rest/:id").blockingHandler(this::handleUpdateRestDatasource, false);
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

        // --- Derived Datasources (Datasource-to-Datasource) Surface ---
        router.get("/api/v1/derived").blockingHandler(this::handleListDerivedDatasources, false);
        router.post("/api/v1/derived/preview").blockingHandler(this::handlePreviewDerivedDatasource, false);
        router.post("/api/v1/derived").blockingHandler(this::handleCreateDerivedDatasource, false);
        router.get("/api/v1/derived/:id").blockingHandler(this::handleGetDerivedDatasource, false);
        router.patch("/api/v1/derived/:id").blockingHandler(this::handleUpdateDerivedDatasource, false);
        router.put("/api/v1/derived/:id").blockingHandler(this::handleUpdateDerivedDatasource, false);
        router.delete("/api/v1/derived/:id").blockingHandler(this::handleDeleteDerivedDatasource, false);
        router.post("/api/v1/derived/:id/refresh").blockingHandler(this::handleRefreshDerivedDatasource, false);
        router.get("/api/v1/derived/:id/tables").blockingHandler(this::handleListDerivedTables, false);
        router.get("/api/v1/derived/:id/tables/:table/schema").blockingHandler(this::handleDerivedTableSchema, false);
        router.get("/api/v1/derived/:id/tables/:table/rows").blockingHandler(this::handleListDerivedRows, false);
        router.post("/api/v1/derived/:id/tables/:table/rows").blockingHandler(this::handleInsertDerivedRow, false);
        router.patch("/api/v1/derived/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateDerivedRow, false);
        router.put("/api/v1/derived/:id/tables/:table/rows/:pk").blockingHandler(this::handleUpdateDerivedRow, false);
        router.delete("/api/v1/derived/:id/tables/:table/rows/:pk").blockingHandler(this::handleDeleteDerivedRow, false);
        router.post("/api/v1/derived/:id/query").blockingHandler(this::handleQueryDerivedDatasource, false);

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
        router.patch("/api/v1/ds/:id").blockingHandler(this::handleUpdateExternalDs, false);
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
        info.put("activeDatasheet", datasheetManager.getActiveSummary());
        info.put("datasheets", datasheetManager.listSummaries());
        info.put("datasources", catalog.listSummaries());
        info.put("restDatasources", restCatalog.listSummaries());
        info.put("derivedDatasources", derivedCatalog.listSummaries());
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

    // ==================== Datasheet Workspaces ====================

    private void handleListDatasheets(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "activeDatasheetId", datasheetManager.getActiveId(),
                "activeDatasheet", datasheetManager.getActiveSummary(),
                "datasheets", datasheetManager.listSummaries()));
    }

    private void handleGetActiveDatasheet(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, datasheetManager.getActiveManifest().redactedCopy());
    }

    private void handleCreateDatasheet(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String id = textOrNull(body, "id");
            if (id == null) {
                JsonSupport.sendError(ctx, 400, "Missing required 'id' field");
                return;
            }
            String name = textOrNull(body, "name");
            String description = textOrNull(body, "description");
            boolean cloneActive = body.path("cloneActive").asBoolean(false);
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            DatasheetManifest created = datasheetManager.createDatasheet(id, name, description, cloneActive, activate);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "created",
                    "activeDatasheetId", datasheetManager.getActiveId(),
                    "datasheet", created.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleActivateDatasheet(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DatasheetManifest active = datasheetManager.switchDatasheet(id);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "activated",
                    "activeDatasheetId", active.id(),
                    "datasheet", active.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpdateDatasheetMetadata(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String name = textOrNull(body, "name");
            String description = body.has("description") ? body.get("description").asText("") : null;
            DatasheetManifest updated = datasheetManager.updateMetadata(id, name, description);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "datasheet", updated.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteDatasheet(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            datasheetManager.deleteDatasheet(id);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSaveActiveDatasheet(RoutingContext ctx) {
        DatasheetManifest saved = datasheetManager.persistActive();
        JsonSupport.sendJson(ctx, 200, Map.of("status", "saved", "datasheet", saved.redactedCopy()));
    }

    private void handleExportDatasheet(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DatasheetManifest exported = datasheetManager.exportDatasheet(id, true);
            JsonSupport.sendJson(ctx, 200, exported);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleImportDatasheet(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            boolean overwrite = body.path("overwrite").asBoolean(false);
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            JsonNode manifestNode = body.has("datasheet") ? body.get("datasheet") : body;
            DatasheetManifest manifest = JsonSupport.MAPPER.treeToValue(manifestNode, DatasheetManifest.class);
            DatasheetManifest imported = datasheetManager.importDatasheet(manifest, overwrite, activate);
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "activeDatasheetId", datasheetManager.getActiveId(),
                    "datasheet", imported.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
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
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "id", ds.id()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetDatasourceConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DatasourceConfig cfg = catalog.getConfig(id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", cfg.id());
            out.put("jdbcUrl", cfg.jdbcUrl());
            out.put("username", cfg.username());
            out.put("hasPassword", cfg.password() != null && !cfg.password().isBlank());
            out.put("driverClassName", cfg.driverClassName());
            out.put("readOnly", cfg.readOnly());
            out.put("maxPoolSize", cfg.maxPoolSize());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleUpdateDatasourceConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DatasourceConfig existing = catalog.getConfig(id);
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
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

            DatasourceConfig updated = new DatasourceConfig(id, jdbcUrl, username, password, driver, readOnly, maxPoolSize);
            catalog.register(updated);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "readOnly", updated.readOnly(),
                    "driverClassName", updated.driverClassName() == null ? "" : updated.driverClassName()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        boolean removed = catalog.unregister(id);
        if (!removed) {
            JsonSupport.sendError(ctx, 404, "Datasource not found: " + id);
            return;
        }
        datasheetManager.persistActive();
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

    private void handleRenameTable(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String newName = textOrNull(body, "newTableName");
            if (newName == null) {
                newName = textOrNull(body, "tableName");
            }
            TableMetadata updated = dataService.renameTable(id, table, newName);
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropTable(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            dataService.dropTable(id, table);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "dropped", "datasourceId", id, "tableName", table));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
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

    private void handleRenameColumn(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String newName = textOrNull(body, "newName");
            if (newName == null) {
                newName = textOrNull(body, "name");
            }
            TableMetadata updated = dataService.renameColumn(id, table, col, newName);
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropColumn(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        try {
            TableMetadata updated = dataService.dropColumn(id, table, col);
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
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
            datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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

    private void handleGetRestDatasourceConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            RestDatasourceConfig cfg = restCatalog.get(id);
            Map<String, String> safeHeaders = new LinkedHashMap<>(cfg.defaultHeaders());
            safeHeaders.replaceAll((k, v) -> isSensitiveHeader(k) ? "***" : v);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", cfg.id());
            out.put("datasourceId", "rest:" + cfg.id());
            out.put("baseUrl", cfg.baseUrl());
            out.put("authType", cfg.authType());
            out.put("authToken", (cfg.authToken() != null && !cfg.authToken().isBlank()) ? "***" : null);
            out.put("hasAuthToken", cfg.authToken() != null && !cfg.authToken().isBlank());
            out.put("authHeader", cfg.authHeader());
            out.put("defaultHeaders", safeHeaders);
            out.put("resources", cfg.resources());
            out.put("operations", cfg.operations());
            out.put("readOnly", cfg.readOnly());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleUpdateRestDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            RestDatasourceConfig existing = restCatalog.get(id);
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());

            String baseUrl = body.has("baseUrl") && !body.get("baseUrl").isNull() && !body.get("baseUrl").asText().isBlank()
                    ? body.get("baseUrl").asText().trim()
                    : existing.baseUrl();
            String authType = body.has("authType") && !body.get("authType").isNull() && !body.get("authType").asText().isBlank()
                    ? body.get("authType").asText().trim()
                    : existing.authType();

            String authToken = existing.authToken();
            if (body.has("authToken")) {
                String rawTok = body.get("authToken").isNull() ? null : body.get("authToken").asText();
                if (rawTok == null || rawTok.isBlank()) {
                    if (body.path("clearAuthToken").asBoolean(false)) {
                        authToken = null;
                    }
                } else if (!"***".equals(rawTok)) {
                    authToken = rawTok;
                }
            }

            String authHeader = body.has("authHeader")
                    ? (body.get("authHeader").isNull() || body.get("authHeader").asText().isBlank()
                            ? null : body.get("authHeader").asText().trim())
                    : existing.authHeader();

            Map<String, String> defaultHeaders = existing.defaultHeaders();
            if (body.has("defaultHeaders") && body.get("defaultHeaders").isObject()) {
                Map<String, String> merged = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : body.get("defaultHeaders").properties()) {
                    String val = e.getValue().isNull() ? "" : e.getValue().asText();
                    if ("***".equals(val) && existing.defaultHeaders().containsKey(e.getKey())) {
                        merged.put(e.getKey(), existing.defaultHeaders().get(e.getKey()));
                    } else {
                        merged.put(e.getKey(), val);
                    }
                }
                defaultHeaders = merged;
            }

            List<RestResourceMapping> resources = existing.resources();
            if (body.has("resources") && body.get("resources").isArray()) {
                resources = JsonSupport.MAPPER.convertValue(body.get("resources"), new TypeReference<>() {});
            }

            List<RestActionMapping> operations = existing.operations();
            if (body.has("operations") && body.get("operations").isArray()) {
                operations = JsonSupport.MAPPER.convertValue(body.get("operations"), new TypeReference<>() {});
            }

            boolean readOnly = body.has("readOnly") ? body.get("readOnly").asBoolean() : existing.readOnly();

            RestDatasourceConfig updated = new RestDatasourceConfig(
                    existing.id(), baseUrl, authType, authToken, authHeader,
                    defaultHeaders, resources, operations, readOnly);
            restCatalog.register(updated);
            datasheetManager.persistActive();

            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "datasourceId", "rest:" + updated.id(),
                    "baseUrl", updated.baseUrl(),
                    "readOnly", updated.readOnly(),
                    "resources", updated.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", updated.operations().stream().map(RestActionMapping::name).toList()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private static boolean isSensitiveHeader(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase();
        return lower.contains("authorization") || lower.contains("api-key")
                || lower.contains("token") || lower.contains("secret");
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
        datasheetManager.persistActive();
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

    // ==================== Derived Datasources (derived:<id>) ====================

    private void handleListDerivedDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("derivedDatasources", derivedCatalog.listSummaries()));
    }

    private void handlePreviewDerivedDatasource(RoutingContext ctx) {
        try {
            DerivedDatasourceConfig cfg = JsonSupport.readBody(ctx, DerivedDatasourceConfig.class);
            Map<String, Object> result = derivedDataService.preview(cfg);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCreateDerivedDatasource(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);
            DerivedDatasourceConfig cfg = JsonSupport.MAPPER.treeToValue(body, DerivedDatasourceConfig.class);
            if (derivedCatalog.contains(cfg.id()) && !body.path("overwrite").asBoolean(false)) {
                JsonSupport.sendError(ctx, 400, "Derived datasource already exists: " + cfg.id());
                return;
            }
            DerivedDatasourceConfig saved = derivedDataService.createOrUpdate(cfg, refresh);
            datasheetManager.persistActive();
            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(saved.id()).orElseThrow()));
            out.put("status", "created");
            JsonSupport.sendJson(ctx, 201, out);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        derivedCatalog.findEntry(id)
                .ifPresentOrElse(
                        entry -> JsonSupport.sendJson(ctx, 200, DerivedDatasourceCatalog.summaryMap(entry)),
                        () -> JsonSupport.sendError(ctx, 404, "Derived datasource not found: " + id));
    }

    private void handleUpdateDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DerivedDatasourceConfig existing = derivedCatalog.get(id);
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());

            String tableName = body.has("tableName") && !body.get("tableName").isNull() && !body.get("tableName").asText().isBlank()
                    ? body.get("tableName").asText().trim()
                    : existing.tableName();
            DerivedDatasourceConfig.DerivationKind kind = body.has("kind") && !body.get("kind").isNull() && !body.get("kind").asText().isBlank()
                    ? DerivedDatasourceConfig.DerivationKind.valueOf(body.get("kind").asText().trim().toUpperCase())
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
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);

            DerivedDatasourceConfig updated = new DerivedDatasourceConfig(
                    existing.id(), tableName, kind, sourceDatasourceId, inputs,
                    sql, primaryKeyColumn, materialized, editable, readOnly, description);
            derivedDataService.createOrUpdate(updated, refresh);
            datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(updated.id()).orElseThrow()));
            out.put("status", "updated");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown derived") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        if (!derivedDataService.delete(id)) {
            JsonSupport.sendError(ctx, 404, "Derived datasource not found: " + id);
            return;
        }
        datasheetManager.persistActive();
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", DerivedDatasourceConfig.normalizeId(id)));
    }

    private void handleRefreshDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            DerivedDatasourceCatalog.Entry entry = derivedDataService.refresh(id);
            datasheetManager.persistActive();
            Map<String, Object> out = new LinkedHashMap<>(DerivedDatasourceCatalog.summaryMap(entry));
            out.put("status", "refreshed");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown derived") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListDerivedTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", "derived:" + DerivedDatasourceConfig.normalizeId(id),
                    "tables", derivedDataService.listTables(id)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleDerivedTableSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            TableMetadata meta = derivedDataService.inspectTable(id, table);
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListDerivedRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            QueryResult result = derivedDataService.listRows(
                    id, table, q.limit(), q.offset(), q.cursor(), q.sortBy(), q.sortDir(),
                    q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInsertDerivedRow(RoutingContext ctx) {
        String dsId = "derived:" + DerivedDatasourceConfig.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateDerivedRow(RoutingContext ctx) {
        String dsId = "derived:" + DerivedDatasourceConfig.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteDerivedRow(RoutingContext ctx) {
        String dsId = "derived:" + DerivedDatasourceConfig.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryDerivedDatasource(RoutingContext ctx) {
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
            QueryResult result = derivedDataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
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
            datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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
        datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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

    private void handleUpdateExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.MAPPER.readTree(ctx.body().asString());
            String peerBaseUrl = textOrNull(body, "peerBaseUrl");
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
            ExternalDsConfig updated = externalDsDataService.updateConfig(
                    id, peerBaseUrl, readOnly, description, defaultQueryParams);
            if (body.path("refresh").asBoolean(false)) {
                updated = externalDsDataService.refresh(id);
            }
            datasheetManager.persistActive();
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
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 400);
        }
    }

    private void handleRefreshExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            ExternalDsConfig cfg = externalDsDataService.refresh(id);
            datasheetManager.persistActive();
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
        datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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
        datasheetManager.persistActive();
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "endpointId", endpointId));
    }

    private void handleReloadEndpointsManifest(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            int loaded = manifestLoader.reloadRepo(repo);
            datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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
        datasheetManager.persistActive();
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
                datasheetManager.persistActive();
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
            datasheetManager.persistActive();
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
            if (SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(datasourceId)) {
                datasheetManager.persistActive();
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
            if (SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(datasourceId)) {
                datasheetManager.persistActive();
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
            if (SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(datasourceId)) {
                datasheetManager.persistActive();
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
