package org.reldb.datasheet.cell.engine.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.CorsHandler;
import io.vertx.ext.web.handler.StaticHandler;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.EngineVersion;
import org.reldb.datasheet.cell.engine.FrontendSessionTracker;
import org.reldb.datasheet.cell.engine.app.ApplicationCatalog;
import org.reldb.datasheet.cell.engine.app.ApplicationDefinition;
import org.reldb.datasheet.cell.engine.app.ApplicationIconSupport;
import org.reldb.datasheet.cell.engine.app.ApplicationPackageService;
import org.reldb.datasheet.cell.engine.app.ApplicationSchemas;
import org.reldb.datasheet.cell.engine.app.ApplicationService;
import org.reldb.datasheet.cell.engine.app.ApplicationVersionSupport;
import org.reldb.datasheet.cell.engine.app.PwaSupport;
import org.reldb.datasheet.cell.engine.catalog.AddColumnRequest;
import org.reldb.datasheet.cell.engine.catalog.CreateTableRequest;
import org.reldb.datasheet.cell.engine.catalog.DatasourceCatalog;
import org.reldb.datasheet.cell.engine.catalog.DatasourceConfig;
import org.reldb.datasheet.cell.engine.catalog.ForeignKeySpec;
import org.reldb.datasheet.cell.engine.catalog.JdbcDataService;
import org.reldb.datasheet.cell.engine.catalog.SchemaIntrospector;
import org.reldb.datasheet.cell.engine.catalog.SqlSessionManager;
import org.reldb.datasheet.cell.engine.config.CellConfig;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenameRecord;
import org.reldb.datasheet.cell.engine.datasheet.DatasourceRenamedException;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManager;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetManifest;
import org.reldb.datasheet.cell.engine.datasheet.DatasheetUiState;
import org.reldb.datasheet.cell.engine.derived.DerivedDataService;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.cell.engine.derived.DerivedDatasourceConfig;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionMode;
import org.reldb.datasheet.cell.engine.derived.DerivedDefinitionTranslator;
import org.reldb.datasheet.cell.engine.derived.DerivedGraphSpec;
import org.reldb.datasheet.cell.engine.derived.DerivedQbeSpec;
import org.reldb.datasheet.cell.engine.derived.MissingViewParametersException;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDefinition;
import org.reldb.datasheet.cell.engine.endpoint.EndpointDispatcher;
import org.reldb.datasheet.cell.engine.endpoint.EndpointRegistry;
import org.reldb.datasheet.cell.engine.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.cell.engine.endpoint.OpenApiGenerator;
import org.reldb.datasheet.cell.engine.execution.CompositeLogicExecutor;
import org.reldb.datasheet.cell.engine.execution.GitArtifactService;
import org.reldb.datasheet.cell.engine.execution.GuardedMutationService;
import org.reldb.datasheet.cell.engine.execution.HookRegistry;
import org.reldb.datasheet.cell.engine.execution.LogicExecutor;
import org.reldb.datasheet.cell.engine.execution.PluginHook;
import org.reldb.datasheet.cell.engine.execution.WorkerPoolRegistry;
import org.reldb.datasheet.cell.engine.file.FileDataService;
import org.reldb.datasheet.cell.engine.file.FileDatasourceCatalog;
import org.reldb.datasheet.cell.engine.file.FileDatasourceConfig;
import org.reldb.datasheet.cell.engine.file.FileDatasourceFormat;
import org.reldb.datasheet.cell.engine.form.FormCatalog;
import org.reldb.datasheet.cell.engine.form.FormCodeBehindService;
import org.reldb.datasheet.cell.engine.form.FormDefinition;
import org.reldb.datasheet.cell.engine.form.FormSchemas;
import org.reldb.datasheet.cell.engine.form.FormService;
import org.reldb.datasheet.cell.engine.form.FormViewWriteService;
import org.reldb.datasheet.cell.engine.form.FormWriteTarget;
import org.reldb.datasheet.cell.engine.form.SubformQueryService;
import org.reldb.datasheet.cell.engine.form.SubformRef;
import org.reldb.datasheet.cell.engine.git.GitGridSchemas;
import org.reldb.datasheet.cell.engine.git.GitRepositoryManager;
import org.reldb.datasheet.cell.engine.iam.IamContext;
import org.reldb.datasheet.cell.engine.iam.IamPolicyRule;
import org.reldb.datasheet.cell.engine.iam.IamPrincipal;
import org.reldb.datasheet.cell.engine.iam.IamService;
import org.reldb.datasheet.cell.engine.iam.UnauthorizedException;
import org.reldb.datasheet.cell.engine.lookup.ColumnLookupConfig;
import org.reldb.datasheet.cell.engine.lookup.LookupRegistry;
import org.reldb.datasheet.cell.engine.lookup.LookupService;
import org.reldb.datasheet.cell.engine.mcp.McpHttpTransport;
import org.reldb.datasheet.cell.engine.mcp.McpServerService;
import org.reldb.datasheet.cell.engine.migration.LiquibaseMigrationService;
import org.reldb.datasheet.cell.engine.migration.MigrationAuditReport;
import org.reldb.datasheet.cell.engine.peer.CellRegistry;
import org.reldb.datasheet.cell.engine.peer.PeerCellClient;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.cell.engine.programmatic.ProgrammaticDatasourceConfig;
import org.reldb.datasheet.cell.engine.provider.DataProviderRegistry;
import org.reldb.datasheet.cell.engine.provider.GridDataProvider;
import org.reldb.datasheet.cell.engine.report.EvaluatedReport;
import org.reldb.datasheet.cell.engine.report.ReportCatalog;
import org.reldb.datasheet.cell.engine.report.ReportDefinition;
import org.reldb.datasheet.cell.engine.report.ReportExportService;
import org.reldb.datasheet.cell.engine.report.ReportHtmlExporter;
import org.reldb.datasheet.cell.engine.report.ReportOutputFormat;
import org.reldb.datasheet.cell.engine.report.ReportSchemas;
import org.reldb.datasheet.cell.engine.report.ReportService;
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
import org.reldb.datasheet.cell.engine.stream.GridEventBus;
import org.reldb.datasheet.cell.engine.system.SystemSchemas;
import org.reldb.datasheet.cell.engine.tx.DistributedTransaction;
import org.reldb.datasheet.cell.engine.tx.TransactionCoordinator;
import org.reldb.datasheet.cell.engine.type.ColumnTypeBinding;
import org.reldb.datasheet.cell.engine.type.CustomDatasheetTypeConfig;
import org.reldb.datasheet.cell.engine.type.DatasheetTypeService;
import org.reldb.datasheet.cell.sdk.ActionResponse;
import org.reldb.datasheet.cell.sdk.CellContext;
import org.reldb.datasheet.cell.sdk.CellResponse;
import org.reldb.datasheet.cell.sdk.CellUri;
import org.reldb.datasheet.cell.sdk.ColumnLookupMetadata;
import org.reldb.datasheet.cell.sdk.ColumnMetadata;
import org.reldb.datasheet.cell.sdk.DatasheetType;
import org.reldb.datasheet.cell.sdk.DatasheetTypeDefinition;
import org.reldb.datasheet.cell.sdk.DatasheetTypeResponse;
import org.reldb.datasheet.cell.sdk.EndpointResponse;
import org.reldb.datasheet.cell.sdk.FormEventRequest;
import org.reldb.datasheet.cell.sdk.FormEventResponse;
import org.reldb.datasheet.cell.sdk.LookupOption;
import org.reldb.datasheet.cell.sdk.QueryResult;
import org.reldb.datasheet.cell.sdk.SdkVersion;
import org.reldb.datasheet.cell.sdk.TableMetadata;
import org.reldb.datasheet.cell.sdk.TriggerEvent;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Central REST Router for the Cell Engine ("Cell API").
 *
 * <p>Exposes unified endpoints for SQL datasources, external REST-as-a-Datasheet connectors,
 * exposed {@code ds://} datasource resources, linked external {@code ds://} datasources,
 * hosted custom REST endpoints ({@code /endpoints/*}), Git-as-a-Database virtual tables,
 * {@code cell:system} system datasources, Cell Logic plugin hooks, column lookups,
 * Liquibase schema migrations & audits, polyglot runtime workers,
 * offline IAM RBAC, streaming SSE/WebSockets, CBOR/MessagePack payloads, peer Cell communication,
 * OpenAPI 3.1 export, and 2PC transactions.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class CellRouter {

    private static final String CTX_PRINCIPAL = "iamPrincipal";
    private static final String CTX_TOKEN = "iamToken";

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
    private final GridEventBus eventBus;
    private final IamService iamService;
    private final GitArtifactService artifactService;
    private final WorkerPoolRegistry workerPool;
    @Setter
    private volatile LiquibaseMigrationService migrationService;
    @Setter
    private volatile LookupRegistry lookupRegistry;
    @Setter
    private volatile LookupService lookupService;
    @Setter
    private volatile ProgrammaticDatasourceCatalog programmaticCatalog;
    @Setter
    private volatile ProgrammaticDataService programmaticDataService;
    @Setter
    private volatile FileDatasourceCatalog fileCatalog;
    @Setter
    private volatile FileDataService fileDataService;
    @Setter
    private volatile FormCatalog formCatalog;
    @Setter
    private volatile FormService formService;
    @Setter
    private volatile ApplicationCatalog applicationCatalog;
    @Setter
    private volatile ApplicationService applicationService;
    @Setter
    private volatile ApplicationPackageService applicationPackageService;
    @Setter
    private volatile ReportCatalog reportCatalog;
    @Setter
    private volatile ReportService reportService;
    @Setter
    private volatile ReportExportService reportExportService;
    private volatile byte[] cachedPlotlyJs;
    @Setter
    private volatile FormCodeBehindService formCodeBehindService;
    @Setter
    private volatile FormViewWriteService formViewWriteService;
    @Setter
    private volatile SubformQueryService subformQueryService;
    @Setter
    private volatile DatasheetTypeService typeService;
    @Setter
    private volatile SqlSessionManager sqlSessionManager;
    @Setter
    private volatile FrontendSessionTracker frontendTracker;

    public Router build(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(CorsHandler.create()
                .addOrigin("*")
                .allowedMethods(Set.of(
                        HttpMethod.GET, HttpMethod.HEAD, HttpMethod.POST, HttpMethod.PUT,
                        HttpMethod.PATCH, HttpMethod.DELETE, HttpMethod.OPTIONS))
                .allowedHeaders(Set.of(
                        "Content-Type", "Authorization", "X-Datasheet-Tx", "X-API-Key",
                        "Accept", "Mcp-Session-Id", "MCP-Protocol-Version", "Last-Event-ID",
                        "X-Plugin-Artifact", "X-Cell-Api-Url"))
                .exposedHeader("Mcp-Session-Id"));
        router.route().handler(BodyHandler.create());

        // --- Public Health, Version, Heartbeat, Startup Status & IAM Discovery (optional Bearer parsing on /iam/status) ---
        router.get("/api/v1/health").handler(this::handleHealth);
        router.head("/api/v1/health").handler(this::handleHeartbeat);
        router.get("/api/v1/startup-status").handler(this::handleStartupStatus);
        router.get("/api/v1/startup-events").handler(this::handleStartupEventsReady);
        router.get("/api/v1/version").handler(this::handleVersion);
        router.head("/api/v1/version").handler(this::handleHeartbeat);
        router.get("/api/v1/heartbeat").handler(this::handleHeartbeat);
        router.head("/api/v1/heartbeat").handler(this::handleHeartbeat);
        router.post("/api/v1/frontend/open").handler(this::handleFrontendOpen);
        router.post("/api/v1/frontend/close").handler(this::handleFrontendClose);
        router.get("/api/v1/iam/status").handler(this::handleIamStatus);

        // --- Offline IAM Authentication Middleware for /api/* and /endpoints* ---
        Handler<RoutingContext> authPreHandler = this::authenticateRequest;
        router.route("/api/*").handler(authPreHandler);
        router.route("/endpoints").handler(authPreHandler);
        router.route("/endpoints/*").handler(authPreHandler);

        // --- Standalone Bundled Application Guard (blocks workbench/design/MCP routes) ---
        if (config.standaloneAppId() != null) {
            router.route("/api/*").handler(this::enforceStandaloneMode);
            router.route("/mcp").handler(this::enforceStandaloneMode);
            router.route("/mcp/*").handler(this::enforceStandaloneMode);
        }

        // --- IAM Identity & Policy Administration ---
        router.get("/api/v1/iam/whoami").blockingHandler(blocking(this::handleIamWhoAmI), false);
        router.get("/api/v1/iam/policies").blockingHandler(blocking(this::handleListIamPolicies), false);
        router.post("/api/v1/iam/policies").blockingHandler(blocking(this::handleCreateIamPolicy), false);
        router.delete("/api/v1/iam/policies/:id").blockingHandler(blocking(this::handleDeleteIamPolicy), false);
        router.post("/api/v1/iam/tokens").blockingHandler(blocking(this::handleMintIamToken), false);

        // --- Streaming Events (SSE) & Real-Time Grid WebSocket ---
        router.get("/api/v1/stream/events").handler(this::handleSseEvents);
        router.get("/api/v1/ws/grid").handler(this::handleWebSocketGrid);

        // --- Cell Identity ---
        router.get("/api/v1/cell/info").blockingHandler(blocking(this::handleCellInfo), false);

        // --- Datasheet Workspace Management ---
        router.get("/api/v1/datasheets").blockingHandler(blocking(this::handleListDatasheets), false);
        router.get("/api/v1/datasheets/active").blockingHandler(blocking(this::handleGetActiveDatasheet), false);
        router.post("/api/v1/datasheets").blockingHandler(blocking(this::handleCreateDatasheet), false);
        router.post("/api/v1/datasheets/mount").blockingHandler(blocking(this::handleMountDatasheet), false);
        router.post("/api/v1/datasheets/import").blockingHandler(blocking(this::handleImportDatasheet), false);
        router.post("/api/v1/datasheets/active/save").blockingHandler(blocking(this::handleSaveActiveDatasheet), false);
        router.put("/api/v1/datasheets/active/last-view").blockingHandler(blocking(this::handleSetLastDisplayedView), false);
        router.put("/api/v1/datasheets/:id/last-view").blockingHandler(blocking(this::handleSetLastDisplayedView), false);
        router.post("/api/v1/datasheets/:id/activate").blockingHandler(blocking(this::handleActivateDatasheet), false);
        router.patch("/api/v1/datasheets/:id").blockingHandler(blocking(this::handleUpdateDatasheetMetadata), false);
        router.delete("/api/v1/datasheets/:id").blockingHandler(blocking(this::handleDeleteDatasheet), false);
        router.get("/api/v1/datasheets/:id/export").blockingHandler(blocking(this::handleExportDatasheet), false);

        // --- SQL Datasource & Grid Surface ---
        router.get("/api/v1/datasources").blockingHandler(blocking(this::handleListDatasources), false);
        router.get("/api/v1/datasources/renames").blockingHandler(blocking(this::handleListDatasourceRenames), false);
        router.post("/api/v1/datasources/rename").blockingHandler(blocking(this::handleRenameDatasource), false);
        router.post("/api/v1/datasources/test").blockingHandler(blocking(this::handleTestDatasource), false);
        router.post("/api/v1/datasources").blockingHandler(blocking(this::handleRegisterDatasource), false);
        router.get("/api/v1/datasources/:id/config").blockingHandler(blocking(this::handleGetDatasourceConfig), false);
        router.post("/api/v1/datasources/:id/rename").blockingHandler(blocking(this::handleRenameSqlDatasource), false);
        router.patch("/api/v1/datasources/:id").blockingHandler(blocking(this::handleUpdateDatasourceConfig), false);
        router.put("/api/v1/datasources/:id").blockingHandler(blocking(this::handleUpdateDatasourceConfig), false);
        router.delete("/api/v1/datasources/:id").blockingHandler(blocking(this::handleUnregisterDatasource), false);
        router.get("/api/v1/datasources/:id/tables").blockingHandler(blocking(this::handleListTables), false);
        router.post("/api/v1/datasources/:id/tables/sync").blockingHandler(blocking(this::handleSyncSqlTables), false);
        router.post("/api/v1/datasources/:id/tables").blockingHandler(blocking(this::handleCreateTable), false);
        router.patch("/api/v1/datasources/:id/tables/:table").blockingHandler(blocking(this::handleRenameTable), false);
        router.delete("/api/v1/datasources/:id/tables/:table").blockingHandler(blocking(this::handleDropTable), false);
        router.get("/api/v1/datasources/:id/tables/:table/schema").blockingHandler(blocking(this::handleTableSchema), false);
        router.post("/api/v1/datasources/:id/tables/:table/columns").blockingHandler(blocking(this::handleAddColumn), false);
        router.patch("/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(blocking(this::handleRenameColumn), false);
        router.patch("/api/v1/datasources/:id/tables/:table/columns/:col/auto-generate")
                .blockingHandler(blocking(this::handleSetColumnAutoGenerated), false);
        router.delete("/api/v1/datasources/:id/tables/:table/columns/:col").blockingHandler(blocking(this::handleDropColumn), false);
        router.post("/api/v1/datasources/:id/tables/:table/foreign-keys").blockingHandler(blocking(this::handleAddForeignKey), false);
        router.delete("/api/v1/datasources/:id/tables/:table/foreign-keys/:fkName").blockingHandler(blocking(this::handleDropForeignKey), false);
        router.get("/api/v1/datasources/:id/migrations").blockingHandler(blocking(this::handleListMigrations), false);
        router.get("/api/v1/datasources/:id/migrations/audit").blockingHandler(blocking(this::handleAuditMigrations), false);
        router.post("/api/v1/datasources/:id/migrations/:changeSetId/revert").blockingHandler(blocking(this::handleRevertMigration), false);
        router.post("/api/v1/datasources/:id/migrations/prune-reversions").blockingHandler(blocking(this::handlePruneMigrationReversions), false);
        router.get("/api/v1/datasources/:id/migrations/export").blockingHandler(blocking(this::handleExportMigrations), false);
        router.post("/api/v1/datasources/:id/migrations/deploy").blockingHandler(blocking(this::handleDeployMigrations), false);
        router.get("/api/v1/lookups").blockingHandler(blocking(this::handleListLookups), false);
        router.put("/api/v1/lookups").blockingHandler(blocking(this::handleUpsertLookup), false);
        router.post("/api/v1/lookups").blockingHandler(blocking(this::handleUpsertLookup), false);
        router.delete("/api/v1/lookups").blockingHandler(blocking(this::handleDeleteLookup), false);
        router.get("/api/v1/lookups/options").blockingHandler(blocking(this::handleResolveLookupOptions), false);
        router.post("/api/v1/lookups/options").blockingHandler(blocking(this::handleResolveLookupOptions), false);

        // --- Extensible & Shareable Datasheet Types ---
        router.get("/api/v1/types").blockingHandler(blocking(this::handleListTypes), false);
        router.get("/api/v1/types/shared").blockingHandler(blocking(this::handleListSharedTypes), false);
        router.post("/api/v1/types").blockingHandler(blocking(this::handleRegisterType), false);
        router.post("/api/v1/types/discover").blockingHandler(blocking(this::handleDiscoverPeerTypes), false);
        router.post("/api/v1/types/link").blockingHandler(blocking(this::handleLinkRemoteType), false);
        router.put("/api/v1/types/columns").blockingHandler(blocking(this::handleAssignColumnType), false);
        router.post("/api/v1/types/columns").blockingHandler(blocking(this::handleAssignColumnType), false);
        router.delete("/api/v1/types/columns").blockingHandler(blocking(this::handleClearColumnType), false);
        router.get("/api/v1/types/:name").blockingHandler(blocking(this::handleGetType), false);
        router.post("/api/v1/types/:name/share").blockingHandler(blocking(this::handleShareType), false);
        router.post("/api/v1/types/:name/validate").blockingHandler(blocking(this::handleValidateTypeValue), false);
        router.post("/api/v1/types/:name/format").blockingHandler(blocking(this::handleFormatTypeValue), false);
        router.delete("/api/v1/types/:name").blockingHandler(blocking(this::handleDeleteType), false);
        router.get("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(blocking(this::handleListRows), false);
        router.post("/api/v1/datasources/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertRow), false);
        router.patch("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateRow), false);
        router.put("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateRow), false);
        router.delete("/api/v1/datasources/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteRow), false);
        router.post("/api/v1/datasources/:id/query").blockingHandler(blocking(this::handleQuery), false);
        router.get("/api/v1/datasources/:id/sql-sessions").blockingHandler(blocking(this::handleListSqlSessions), false);
        router.post("/api/v1/datasources/:id/sql-sessions").blockingHandler(blocking(this::handleCreateSqlSession), false);
        router.post("/api/v1/datasources/:id/sql-sessions/:sessionId/execute").blockingHandler(blocking(this::handleExecuteSqlSession), false);
        router.post("/api/v1/datasources/:id/sql-sessions/:sessionId/commit").blockingHandler(blocking(this::handleCommitSqlSession), false);
        router.post("/api/v1/datasources/:id/sql-sessions/:sessionId/rollback").blockingHandler(blocking(this::handleRollbackSqlSession), false);
        router.delete("/api/v1/datasources/:id/sql-sessions/:sessionId").blockingHandler(blocking(this::handleCloseSqlSession), false);

        // --- External REST-as-a-Datasheet Surface ---
        router.get("/api/v1/rest").blockingHandler(blocking(this::handleListRestDatasources), false);
        router.post("/api/v1/rest").blockingHandler(blocking(this::handleRegisterRestDatasource), false);
        router.post("/api/v1/rest/preview-openapi").blockingHandler(blocking(this::handlePreviewOpenApi), false);
        router.post("/api/v1/rest/import-openapi").blockingHandler(blocking(this::handleImportOpenApiRestDatasource), false);
        router.get("/api/v1/rest/:id/config").blockingHandler(blocking(this::handleGetRestDatasourceConfig), false);
        router.post("/api/v1/rest/:id/rename").blockingHandler(blocking(this::handleRenameRestDatasource), false);
        router.patch("/api/v1/rest/:id").blockingHandler(blocking(this::handleUpdateRestDatasource), false);
        router.put("/api/v1/rest/:id").blockingHandler(blocking(this::handleUpdateRestDatasource), false);
        router.delete("/api/v1/rest/:id").blockingHandler(blocking(this::handleUnregisterRestDatasource), false);
        router.get("/api/v1/rest/:id/resources").blockingHandler(blocking(this::handleListRestResources), false);
        router.get("/api/v1/rest/:id/resources/:resource/schema").blockingHandler(blocking(this::handleRestResourceSchema), false);
        router.get("/api/v1/rest/:id/resources/:resource/rows").blockingHandler(blocking(this::handleListRestRows), false);
        router.post("/api/v1/rest/:id/resources/:resource/rows").blockingHandler(blocking(this::handleInsertRestRow), false);
        router.patch("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(blocking(this::handleUpdateRestRow), false);
        router.put("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(blocking(this::handleUpdateRestRow), false);
        router.delete("/api/v1/rest/:id/resources/:resource/rows/:pk").blockingHandler(blocking(this::handleDeleteRestRow), false);
        router.post("/api/v1/rest/:id/resources/:resource/actions/:action").blockingHandler(blocking(this::handleInvokeRestAction), false);
        router.post("/api/v1/rest/:id/proxy").blockingHandler(blocking(this::handleProxyRestRequest), false);

        // --- Views (Derived Datasource-to-Datasource) Surface ---
        router.get("/api/v1/views").blockingHandler(blocking(this::handleListDerivedDatasources), false);
        router.post("/api/v1/views/translate").blockingHandler(blocking(this::handleTranslateDerivedDatasource), false);
        router.post("/api/v1/views/preview").blockingHandler(blocking(this::handlePreviewDerivedDatasource), false);
        router.post("/api/v1/views/query").blockingHandler(blocking(this::handleQueryDerivedDatasource), false);
        router.post("/api/v1/views").blockingHandler(blocking(this::handleCreateDerivedDatasource), false);
        router.get("/api/v1/views/:id").blockingHandler(blocking(this::handleGetDerivedDatasource), false);
        router.post("/api/v1/views/:id/rename").blockingHandler(blocking(this::handleRenameDerivedDatasource), false);
        router.patch("/api/v1/views/:id").blockingHandler(blocking(this::handleUpdateDerivedDatasource), false);
        router.put("/api/v1/views/:id").blockingHandler(blocking(this::handleUpdateDerivedDatasource), false);
        router.delete("/api/v1/views/:id").blockingHandler(blocking(this::handleDeleteDerivedDatasource), false);
        router.post("/api/v1/views/:id/refresh").blockingHandler(blocking(this::handleRefreshDerivedDatasource), false);
        router.post("/api/v1/views/:id/invoke").blockingHandler(blocking(this::handleInvokeDerivedDatasource), false);
        router.get("/api/v1/views/:id/schema").blockingHandler(blocking(this::handleDerivedTableSchema), false);
        router.get("/api/v1/views/:id/rows").blockingHandler(blocking(this::handleListDerivedRows), false);
        router.post("/api/v1/views/:id/rows").blockingHandler(blocking(this::handleInsertDerivedRow), false);
        router.patch("/api/v1/views/:id/rows/:pk").blockingHandler(blocking(this::handleUpdateDerivedRow), false);
        router.put("/api/v1/views/:id/rows/:pk").blockingHandler(blocking(this::handleUpdateDerivedRow), false);
        router.delete("/api/v1/views/:id/rows/:pk").blockingHandler(blocking(this::handleDeleteDerivedRow), false);
        router.post("/api/v1/views/:id/query").blockingHandler(blocking(this::handleQueryDerivedDatasource), false);

        // --- Exposed ds:// Resources Surface ---
        router.get("/api/v1/resources").blockingHandler(blocking(this::handleListExposedResources), false);
        router.post("/api/v1/resources").blockingHandler(blocking(this::handleExposeResource), false);
        router.patch("/api/v1/resources/:name").blockingHandler(blocking(this::handlePatchExposedResource), false);
        router.delete("/api/v1/resources/:name").blockingHandler(blocking(this::handleUnexposeResource), false);
        router.get("/api/v1/resources/:name").blockingHandler(blocking(this::handleGetExposedResource), false);
        router.get("/api/v1/resources/:name/tables").blockingHandler(blocking(this::handleListExposedResourceTables), false);
        router.get("/api/v1/resources/:name/tables/:table/schema").blockingHandler(blocking(this::handleExposedResourceSchema), false);
        router.get("/api/v1/resources/:name/tables/:table/rows").blockingHandler(blocking(this::handleListExposedResourceRows), false);
        router.get("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(blocking(this::handleGetExposedResourceRow), false);
        router.post("/api/v1/resources/:name/tables/:table/rows").blockingHandler(blocking(this::handleInsertExposedResourceRow), false);
        router.patch("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateExposedResourceRow), false);
        router.put("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateExposedResourceRow), false);
        router.delete("/api/v1/resources/:name/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteExposedResourceRow), false);
        router.post("/api/v1/resources/:name/query").blockingHandler(blocking(this::handleQueryExposedResource), false);

        // --- External ds:// Linked Resources Surface ---
        router.get("/api/v1/ds").blockingHandler(blocking(this::handleListExternalDs), false);
        router.post("/api/v1/ds/discover").blockingHandler(blocking(this::handleDiscoverPeerResources), false);
        router.post("/api/v1/ds/preview").blockingHandler(blocking(this::handlePreviewExternalDs), false);
        router.post("/api/v1/ds").blockingHandler(blocking(this::handleLinkExternalDs), false);
        router.post("/api/v1/ds/:id/rename").blockingHandler(blocking(this::handleRenameExternalDs), false);
        router.patch("/api/v1/ds/:id").blockingHandler(blocking(this::handleUpdateExternalDs), false);
        router.post("/api/v1/ds/:id/refresh").blockingHandler(blocking(this::handleRefreshExternalDs), false);
        router.delete("/api/v1/ds/:id").blockingHandler(blocking(this::handleUnregisterExternalDs), false);
        router.get("/api/v1/ds/:id/tables").blockingHandler(blocking(this::handleListExternalDsTables), false);
        router.get("/api/v1/ds/:id/tables/:table/schema").blockingHandler(blocking(this::handleExternalDsSchema), false);
        router.get("/api/v1/ds/:id/tables/:table/rows").blockingHandler(blocking(this::handleListExternalDsRows), false);
        router.post("/api/v1/ds/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertExternalDsRow), false);
        router.patch("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateExternalDsRow), false);
        router.put("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateExternalDsRow), false);
        router.delete("/api/v1/ds/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteExternalDsRow), false);
        router.post("/api/v1/ds/:id/query").blockingHandler(blocking(this::handleQueryExternalDs), false);

        // --- Programmatic Datasources (prog:<id>) Surface ---
        router.get("/api/v1/programmatic").blockingHandler(blocking(this::handleListProgrammaticDatasources), false);
        router.post("/api/v1/programmatic").blockingHandler(blocking(this::handleRegisterProgrammaticDatasource), false);
        router.get("/api/v1/programmatic/:id/config").blockingHandler(blocking(this::handleGetProgrammaticConfig), false);
        router.post("/api/v1/programmatic/:id/rename").blockingHandler(blocking(this::handleRenameProgrammaticDatasource), false);
        router.patch("/api/v1/programmatic/:id").blockingHandler(blocking(this::handleUpdateProgrammaticDatasource), false);
        router.put("/api/v1/programmatic/:id").blockingHandler(blocking(this::handleUpdateProgrammaticDatasource), false);
        router.delete("/api/v1/programmatic/:id").blockingHandler(blocking(this::handleUnregisterProgrammaticDatasource), false);
        router.get("/api/v1/programmatic/:id/tables").blockingHandler(blocking(this::handleListProgrammaticTables), false);
        router.get("/api/v1/programmatic/:id/tables/:table/schema").blockingHandler(blocking(this::handleProgrammaticSchema), false);
        router.get("/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(blocking(this::handleListProgrammaticRows), false);
        router.post("/api/v1/programmatic/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertProgrammaticRow), false);
        router.patch("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateProgrammaticRow), false);
        router.put("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateProgrammaticRow), false);
        router.delete("/api/v1/programmatic/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteProgrammaticRow), false);
        router.post("/api/v1/programmatic/:id/query").blockingHandler(blocking(this::handleQueryProgrammatic), false);

        // --- CSV & Excel File Datasources (file:<id>) Surface ---
        router.get("/api/v1/files").blockingHandler(blocking(this::handleListFileDatasources), false);
        router.get("/api/v1/files/browse").blockingHandler(blocking(this::handleBrowseFiles), false);
        router.get("/api/v1/files/probe").blockingHandler(blocking(this::handleProbeFile), false);
        router.post("/api/v1/files/probe").blockingHandler(blocking(this::handleProbeFile), false);
        router.post("/api/v1/files").blockingHandler(blocking(this::handleRegisterFileDatasource), false);
        router.get("/api/v1/files/:id/config").blockingHandler(blocking(this::handleGetFileConfig), false);
        router.post("/api/v1/files/:id/rename").blockingHandler(blocking(this::handleRenameFileDatasource), false);
        router.patch("/api/v1/files/:id").blockingHandler(blocking(this::handleUpdateFileDatasource), false);
        router.put("/api/v1/files/:id").blockingHandler(blocking(this::handleUpdateFileDatasource), false);
        router.delete("/api/v1/files/:id").blockingHandler(blocking(this::handleUnregisterFileDatasource), false);
        router.get("/api/v1/files/:id/tables").blockingHandler(blocking(this::handleListFileTables), false);
        router.get("/api/v1/files/:id/text").blockingHandler(blocking(this::handleGetFileText), false);
        router.put("/api/v1/files/:id/text").blockingHandler(blocking(this::handlePutFileText), false);
        router.get("/api/v1/files/:id/tables/:table/schema").blockingHandler(blocking(this::handleFileSchema), false);
        router.post("/api/v1/files/:id/tables/:table/columns").blockingHandler(blocking(this::handleAddFileColumn), false);
        router.get("/api/v1/files/:id/tables/:table/rows").blockingHandler(blocking(this::handleListFileRows), false);
        router.post("/api/v1/files/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertFileRow), false);
        router.patch("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateFileRow), false);
        router.put("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateFileRow), false);
        router.delete("/api/v1/files/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteFileRow), false);

        // --- Forms & Form Datasource Surface ---
        router.get("/api/v1/forms").blockingHandler(blocking(this::handleListForms), false);
        router.post("/api/v1/forms").blockingHandler(blocking(this::handleCreateForm), false);
        router.post("/api/v1/forms/generate").blockingHandler(blocking(this::handleGenerateForm), false);
        router.get("/api/v1/forms/related-tables").blockingHandler(blocking(this::handleFormRelatedTables), false);
        router.post("/api/v1/forms/subforms/query").blockingHandler(blocking(this::handleQuerySubform), false);
        router.get("/api/v1/forms/code-behind/plugins").blockingHandler(blocking(this::handleListFormCodeBehindPlugins), false);
        router.get("/api/v1/forms/view-write-targets").blockingHandler(blocking(this::handleSuggestFormViewWriteTargets), false);
        router.get("/api/v1/forms/tables").blockingHandler(blocking(this::handleListFormCatalogTables), false);
        router.get("/api/v1/forms/tables/:table/schema").blockingHandler(blocking(this::handleFormCatalogSchema), false);
        router.get("/api/v1/forms/tables/:table/rows").blockingHandler(blocking(this::handleListFormCatalogRows), false);
        router.post("/api/v1/forms/tables/:table/rows").blockingHandler(blocking(this::handleInsertFormCatalogRow), false);
        router.patch("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateFormCatalogRow), false);
        router.put("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateFormCatalogRow), false);
        router.delete("/api/v1/forms/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteFormCatalogRow), false);
        router.get("/api/v1/forms/:id").blockingHandler(blocking(this::handleGetForm), false);
        router.put("/api/v1/forms/:id").blockingHandler(blocking(this::handleUpdateForm), false);
        router.patch("/api/v1/forms/:id").blockingHandler(blocking(this::handleUpdateForm), false);
        router.post("/api/v1/forms/:id/rename").blockingHandler(blocking(this::handleRenameForm), false);
        router.post("/api/v1/forms/:id/duplicate").blockingHandler(blocking(this::handleDuplicateForm), false);
        router.delete("/api/v1/forms/:id").blockingHandler(blocking(this::handleDeleteForm), false);
        router.get("/api/v1/forms/:id/resolved-schema").blockingHandler(blocking(this::handleGetFormResolvedSchema), false);
        router.post("/api/v1/forms/:id/events").blockingHandler(blocking(this::handleDispatchFormEvent), false);
        router.post("/api/v1/forms/:id/code-behind/describe").blockingHandler(blocking(this::handleDescribeFormCodeBehind), false);
        router.post("/api/v1/forms/:id/code-behind/scaffold").blockingHandler(blocking(this::handleScaffoldFormCodeBehind), false);
        router.post("/api/v1/forms/:id/records/save").blockingHandler(blocking(this::handleSaveFormRecord), false);
        router.post("/api/v1/forms/:id/records/delete").blockingHandler(blocking(this::handleDeleteFormRecord), false);
        router.post("/api/v1/forms/:id/subforms/query").blockingHandler(blocking(this::handleQuerySubform), false);
        router.get("/api/v1/forms/:id/tables").blockingHandler(blocking(this::handleListPerFormTables), false);
        router.get("/api/v1/forms/:id/tables/:table/schema").blockingHandler(blocking(this::handlePerFormSchema), false);
        router.get("/api/v1/forms/:id/tables/:table/rows").blockingHandler(blocking(this::handleListPerFormRows), false);
        router.post("/api/v1/forms/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertPerFormRow), false);
        router.patch("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerFormRow), false);
        router.put("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerFormRow), false);
        router.delete("/api/v1/forms/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeletePerFormRow), false);

        // --- Standalone & Deployable Applications + Application Datasources Surface ---
        router.get("/api/v1/applications").blockingHandler(blocking(this::handleListApplications), false);
        router.get("/api/v1/applications/standalone").blockingHandler(blocking(this::handleGetStandaloneApplication), false);
        router.post("/api/v1/applications").blockingHandler(blocking(this::handleCreateApplication), false);
        router.post("/api/v1/applications/icon/generate").blockingHandler(blocking(this::handleGenerateAppIconPreview), false);
        router.post("/api/v1/applications/deploy").blockingHandler(blocking(this::handleDeployApplication), false);
        router.get("/api/v1/applications/tables").blockingHandler(blocking(this::handleListAppCatalogTables), false);
        router.get("/api/v1/applications/tables/:table/schema").blockingHandler(blocking(this::handleAppCatalogSchema), false);
        router.get("/api/v1/applications/tables/:table/rows").blockingHandler(blocking(this::handleListAppCatalogRows), false);
        router.post("/api/v1/applications/tables/:table/rows").blockingHandler(blocking(this::handleInsertAppCatalogRow), false);
        router.patch("/api/v1/applications/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateAppCatalogRow), false);
        router.put("/api/v1/applications/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateAppCatalogRow), false);
        router.delete("/api/v1/applications/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteAppCatalogRow), false);
        router.get("/api/v1/applications/:id").blockingHandler(blocking(this::handleGetApplication), false);
        router.put("/api/v1/applications/:id").blockingHandler(blocking(this::handleUpdateApplication), false);
        router.patch("/api/v1/applications/:id").blockingHandler(blocking(this::handleUpdateApplication), false);
        router.post("/api/v1/applications/:id/rename").blockingHandler(blocking(this::handleRenameApplication), false);
        router.post("/api/v1/applications/:id/duplicate").blockingHandler(blocking(this::handleDuplicateApplication), false);
        router.delete("/api/v1/applications/:id").blockingHandler(blocking(this::handleDeleteApplication), false);
        router.get("/api/v1/applications/:id/icon").blockingHandler(blocking(this::handleGetAppIcon), false);
        router.put("/api/v1/applications/:id/icon").blockingHandler(blocking(this::handleUploadAppIcon), false);
        router.post("/api/v1/applications/:id/icon").blockingHandler(blocking(this::handleUploadAppIcon), false);
        router.post("/api/v1/applications/:id/icon/generate").blockingHandler(blocking(this::handleGenerateAppIcon), false);
        router.delete("/api/v1/applications/:id/icon").blockingHandler(blocking(this::handleDeleteAppIcon), false);
        router.get("/api/v1/applications/:id/runtime").blockingHandler(blocking(this::handleGetApplicationRuntime), false);
        router.post("/api/v1/applications/:id/release").blockingHandler(blocking(this::handleReleaseApplication), false);
        router.get("/api/v1/applications/:id/releases").blockingHandler(blocking(this::handleListAppReleases), false);
        router.get("/api/v1/applications/:id/package/bundle").blockingHandler(blocking(this::handleExportAppBundle), false);
        router.post("/api/v1/applications/:id/package/bundle").blockingHandler(blocking(this::handleExportAppBundle), false);
        router.get("/api/v1/applications/:id/package/standalone").blockingHandler(blocking(this::handleExportAppStandalone), false);
        router.post("/api/v1/applications/:id/package/standalone").blockingHandler(blocking(this::handleExportAppStandalone), false);
        router.post("/api/v1/applications/:id/deploy-remote").blockingHandler(blocking(this::handleDeployApplicationRemote), false);
        router.get("/api/v1/applications/:id/tables").blockingHandler(blocking(this::handleListPerAppTables), false);
        router.get("/api/v1/applications/:id/tables/:table/schema").blockingHandler(blocking(this::handlePerAppSchema), false);
        router.get("/api/v1/applications/:id/tables/:table/rows").blockingHandler(blocking(this::handleListPerAppRows), false);
        router.post("/api/v1/applications/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertPerAppRow), false);
        router.patch("/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerAppRow), false);
        router.put("/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerAppRow), false);
        router.delete("/api/v1/applications/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeletePerAppRow), false);

        // --- Reports & Report Datasources Surface ---
        router.get("/api/v1/reports").blockingHandler(blocking(this::handleListReports), false);
        router.post("/api/v1/reports").blockingHandler(blocking(this::handleCreateReport), false);
        router.post("/api/v1/reports/generate").blockingHandler(blocking(this::handleGenerateReport), false);
        router.post("/api/v1/reports/preview").blockingHandler(blocking(this::handlePreviewAdHocReport), false);
        router.post("/api/v1/reports/render").blockingHandler(blocking(this::handleRenderAdHocReport), false);
        router.get("/api/v1/reports/tables").blockingHandler(blocking(this::handleListReportCatalogTables), false);
        router.get("/api/v1/reports/tables/:table/schema").blockingHandler(blocking(this::handleReportCatalogSchema), false);
        router.get("/api/v1/reports/tables/:table/rows").blockingHandler(blocking(this::handleListReportCatalogRows), false);
        router.post("/api/v1/reports/tables/:table/rows").blockingHandler(blocking(this::handleInsertReportCatalogRow), false);
        router.patch("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateReportCatalogRow), false);
        router.put("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateReportCatalogRow), false);
        router.delete("/api/v1/reports/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteReportCatalogRow), false);
        router.get("/api/v1/reports/:id").blockingHandler(blocking(this::handleGetReport), false);
        router.put("/api/v1/reports/:id").blockingHandler(blocking(this::handleUpdateReport), false);
        router.patch("/api/v1/reports/:id").blockingHandler(blocking(this::handleUpdateReport), false);
        router.delete("/api/v1/reports/:id").blockingHandler(blocking(this::handleDeleteReport), false);
        router.post("/api/v1/reports/:id/rename").blockingHandler(blocking(this::handleRenameReport), false);
        router.post("/api/v1/reports/:id/duplicate").blockingHandler(blocking(this::handleDuplicateReport), false);
        router.post("/api/v1/reports/:id/preview").blockingHandler(blocking(this::handlePreviewReport), false);
        router.get("/api/v1/reports/:id/render").blockingHandler(blocking(this::handleRenderReport), false);
        router.post("/api/v1/reports/:id/render").blockingHandler(blocking(this::handleRenderReport), false);
        router.get("/api/v1/reports/:id/charts/:chartId.png").blockingHandler(blocking(this::handleRenderReportChartPng), false);
        router.get("/api/v1/reports/:id/tables").blockingHandler(blocking(this::handleListPerReportTables), false);
        router.get("/api/v1/reports/:id/tables/:table/schema").blockingHandler(blocking(this::handlePerReportSchema), false);
        router.get("/api/v1/reports/:id/tables/:table/rows").blockingHandler(blocking(this::handleListPerReportRows), false);
        router.post("/api/v1/reports/:id/tables/:table/rows").blockingHandler(blocking(this::handleInsertPerReportRow), false);
        router.patch("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerReportRow), false);
        router.put("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdatePerReportRow), false);
        router.delete("/api/v1/reports/:id/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeletePerReportRow), false);

        // --- System Datasource (cell:system) Surface ---
        router.get("/api/v1/system/tables").blockingHandler(blocking(this::handleListSystemTables), false);
        router.get("/api/v1/system/tables/:table/schema").blockingHandler(blocking(this::handleSystemTableSchema), false);
        router.get("/api/v1/system/tables/:table/rows").blockingHandler(blocking(this::handleListSystemRows), false);
        router.post("/api/v1/system/tables/:table/rows").blockingHandler(blocking(this::handleInsertSystemRow), false);
        router.patch("/api/v1/system/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateSystemRow), false);
        router.put("/api/v1/system/tables/:table/rows/:pk").blockingHandler(blocking(this::handleUpdateSystemRow), false);
        router.delete("/api/v1/system/tables/:table/rows/:pk").blockingHandler(blocking(this::handleDeleteSystemRow), false);

        // --- Hosted REST Endpoints Control Plane ---
        router.get("/api/v1/endpoints").blockingHandler(blocking(this::handleListEndpoints), false);
        router.get("/api/v1/endpoints/schema").blockingHandler(blocking(this::handleEndpointsSchema), false);
        router.get("/api/v1/endpoints/rows").blockingHandler(blocking(this::handleEndpointsRows), false);
        router.get("/api/v1/endpoints/openapi.json").blockingHandler(blocking(this::handleOpenApi), false);
        router.post("/api/v1/endpoints/reload/:repo").blockingHandler(blocking(this::handleReloadEndpointsManifest), false);
        router.post("/api/v1/endpoints").blockingHandler(blocking(this::handleRegisterEndpoint), false);
        router.patch("/api/v1/endpoints/:endpointId").blockingHandler(blocking(this::handlePatchEndpoint), false);
        router.delete("/api/v1/endpoints/:endpointId").blockingHandler(blocking(this::handleDeleteEndpoint), false);

        // --- Logic, Git Artifacts, Polyglot Workers & Git-as-a-Database Surface ---
        router.get("/api/v1/logic/plugins").blockingHandler(blocking(this::handleListPlugins), false);
        router.get("/api/v1/logic/hooks").blockingHandler(blocking(this::handleListHooks), false);
        router.post("/api/v1/logic/hooks").blockingHandler(blocking(this::handleRegisterHook), false);
        router.delete("/api/v1/logic/hooks/:hookId").blockingHandler(blocking(this::handleDeleteHook), false);
        router.post("/api/v1/logic/invoke/:plugin").blockingHandler(blocking(this::handleInvokePlugin), false);
        router.get("/api/v1/logic/artifacts").blockingHandler(blocking(this::handleListArtifacts), false);
        router.post("/api/v1/logic/artifacts/build").blockingHandler(blocking(this::handleBuildArtifact), false);
        router.get("/api/v1/logic/workers").blockingHandler(blocking(this::handleListWorkers), false);
        router.post("/api/v1/logic/workers").blockingHandler(blocking(this::handleRegisterWorker), false);
        router.delete("/api/v1/logic/workers/:id").blockingHandler(blocking(this::handleRemoveWorker), false);

        router.get("/api/v1/logic/repos").blockingHandler(blocking(this::handleListRepos), false);
        router.post("/api/v1/logic/repos/:repo/rename").blockingHandler(blocking(this::handleRenameGitRepo), false);
        router.patch("/api/v1/logic/repos/:repo").blockingHandler(blocking(this::handleRenameGitRepo), false);
        router.get("/api/v1/logic/repos/:repo/tables").blockingHandler(blocking(this::handleListGitTables), false);
        router.get("/api/v1/logic/repos/:repo/tables/:table/schema").blockingHandler(blocking(this::handleGitTableSchema), false);
        router.get("/api/v1/logic/repos/:repo/commits").blockingHandler(blocking(this::handleListCommits), false);
        router.get("/api/v1/logic/repos/:repo/branches").blockingHandler(blocking(this::handleListBranches), false);
        router.get("/api/v1/logic/repos/:repo/files").blockingHandler(blocking(this::handleListFiles), false);
        router.put("/api/v1/logic/repos/:repo/files/*").blockingHandler(blocking(this::handleUpsertGitFile), false);

        // --- Peer Cells ---
        router.get("/api/v1/peers").blockingHandler(blocking(this::handleListPeers), false);
        router.post("/api/v1/peers").blockingHandler(blocking(this::handleRegisterPeer), false);
        router.post("/api/v1/peers/call").blockingHandler(blocking(this::handleCallPeer), false);
        router.post("/api/v1/peers/request").blockingHandler(blocking(this::handlePeerRequest), false);

        // --- Distributed Transactions (2PC Coordinator & Participant Callbacks) ---
        router.get("/api/v1/transactions").blockingHandler(blocking(this::handleListTransactions), false);
        router.post("/api/v1/transactions").blockingHandler(blocking(this::handleBeginTransaction), false);
        router.post("/api/v1/transactions/:txId/enlist").blockingHandler(blocking(this::handleEnlistTransaction), false);
        router.post("/api/v1/transactions/:txId/prepare").blockingHandler(blocking(this::handlePrepareTransaction), false);
        router.post("/api/v1/transactions/:txId/commit").blockingHandler(blocking(this::handleCommitTransaction), false);
        router.post("/api/v1/transactions/:txId/rollback").blockingHandler(blocking(this::handleRollbackTransaction), false);
        router.post("/api/v1/transactions/participant/:txId/prepare").blockingHandler(blocking(this::handleParticipantPrepare), false);
        router.post("/api/v1/transactions/participant/:txId/commit").blockingHandler(blocking(this::handleParticipantCommit), false);
        router.post("/api/v1/transactions/participant/:txId/rollback").blockingHandler(blocking(this::handleParticipantRollback), false);
        router.post("/api/v1/transactions/participant/:txId/abort").blockingHandler(blocking(this::handleParticipantAbort), false);

        // --- Hosted Custom REST Endpoints Data Plane ---
        router.route("/endpoints").blockingHandler(blocking(this::handleHostedEndpoint), false);
        router.route("/endpoints/*").blockingHandler(blocking(this::handleHostedEndpoint), false);

        // --- Model Context Protocol (MCP) Server Surface ---
        McpHttpTransport mcpHttp = new McpHttpTransport(mcpService);
        mcpHttp.setIamService(iamService);
        router.post("/mcp").blockingHandler(mcpHttp::handlePost, false);
        router.get("/mcp").handler(mcpHttp::handleGetSse);
        router.delete("/mcp").handler(mcpHttp::handleDeleteSession);
        router.get("/mcp/sse").handler(mcpHttp::handleLegacySse);
        router.post("/mcp/messages").blockingHandler(mcpHttp::handleLegacyMessages, false);

        // --- Dynamic Grid UI & Form-Only Application Player ---
        Handler<RoutingContext> pageLoadNotifier = ctx -> {
            if (frontendTracker != null
                    && !"1".equals(ctx.request().getHeader("X-Datasheet-SW-Precache"))
                    && !isStaticWebrootAsset(ctx.normalizedPath())) {
                frontendTracker.notePageLoad();
            }
            ctx.next();
        };
        router.get("/").handler(pageLoadNotifier);
        router.get("/index.html").handler(pageLoadNotifier);
        router.get("/app.html").handler(pageLoadNotifier);
        router.get("/forms/:formId").handler(pageLoadNotifier);
        router.get("/reports/:reportId").handler(pageLoadNotifier);
        router.get("/apps/:appId").handler(pageLoadNotifier);
        router.get("/apps/:appId/").handler(pageLoadNotifier);
        router.get("/apps/:appId/forms/:formId").handler(pageLoadNotifier);
        router.get("/apps/:appId/reports/:reportId").handler(pageLoadNotifier);

        // --- Public PWA Manifests, Scoped Service Workers & Public App Icons ---
        router.get("/manifest.webmanifest").blockingHandler(blocking(this::handleRootWebAppManifest), false);
        router.get("/sw.js").blockingHandler(blocking(this::handleRootServiceWorker), false);
        router.get("/apps/:appId/manifest.webmanifest").blockingHandler(blocking(this::handleAppWebAppManifest), false);
        router.get("/apps/:appId/sw.js").blockingHandler(blocking(this::handleAppServiceWorker), false);
        router.get("/apps/:appId/icon.svg").blockingHandler(blocking(this::handleGetPublicAppSvgIcon), false);
        router.get("/apps/:appId/icons/:fileName").blockingHandler(blocking(this::handleGetPublicAppPwaIcon), false);

        if (config.standaloneAppId() != null) {
            Handler<RoutingContext> serveStandaloneShell = this::serveAppPlayerHtml;
            Handler<RoutingContext> serveStandaloneSpaSubroute = ctx -> {
                if (isStaticWebrootAsset(ctx.normalizedPath())) {
                    ctx.next();
                    return;
                }
                serveAppPlayerHtml(ctx);
            };
            Handler<RoutingContext> serveMatchingStandaloneApp = ctx -> {
                String requested = ctx.pathParam("appId");
                if (requested != null && ApplicationDefinition.normalizeId(requested).equalsIgnoreCase(config.standaloneAppId())) {
                    serveAppPlayerHtml(ctx);
                } else {
                    JsonSupport.sendError(ctx, 404, "Application not found in standalone mode: " + requested);
                }
            };
            router.get("/").handler(serveStandaloneShell);
            router.get("/index.html").handler(serveStandaloneShell);
            router.get("/app.html").handler(serveStandaloneShell);
            router.get("/forms/:formId").handler(serveStandaloneSpaSubroute);
            router.get("/reports/:reportId").handler(serveStandaloneSpaSubroute);
            router.get("/apps/:appId").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/forms/:formId").handler(serveMatchingStandaloneApp);
            router.get("/apps/:appId/reports/:reportId").handler(serveMatchingStandaloneApp);
        } else {
            Handler<RoutingContext> serveAppShell = this::serveAppPlayerHtml;
            router.get("/app.html").handler(serveAppShell);
            router.get("/apps/:appId").handler(serveAppShell);
            router.get("/apps/:appId/").handler(serveAppShell);
            router.get("/apps/:appId/forms/:formId").handler(serveAppShell);
            router.get("/apps/:appId/reports/:reportId").handler(serveAppShell);
        }
        router.get("/vendor/plotly.min.js").blockingHandler(blocking(this::handleServePlotlyJs), false);
        router.route("/*").handler(StaticHandler.create("webroot").setCachingEnabled(false));

        router.errorHandler(500, ctx -> {
            Throwable failure = ctx.failure();
            log.error("Unhandled error on {} {}", ctx.request().method(), ctx.request().path(), failure);
            JsonSupport.sendError(ctx, 500, failure != null ? failure.getMessage() : "Internal server error");
        });

        return router;
    }

    private void authenticateRequest(RoutingContext ctx) {
        if (iamService == null) {
            ctx.next();
            return;
        }
        String token = extractBearerToken(ctx);
        try {
            IamPrincipal principal = iamService.authenticate(token);
            ctx.put(CTX_PRINCIPAL, principal);
            ctx.put(CTX_TOKEN, token);
            ctx.next();
        } catch (UnauthorizedException e) {
            ctx.response().putHeader("WWW-Authenticate", "Bearer");
            JsonSupport.sendError(ctx, 401, e.getMessage());
        }
    }

    private Handler<RoutingContext> blocking(Handler<RoutingContext> delegate) {
        return ctx -> {
            IamPrincipal principal = ctx.get(CTX_PRINCIPAL);
            String token = ctx.get(CTX_TOKEN);
            if (principal != null) {
                IamContext.set(principal, token);
            }
            try {
                delegate.handle(ctx);
            } catch (SecurityException se) {
                if (!ctx.response().ended()) {
                    JsonSupport.sendError(ctx, 403, se.getMessage());
                }
            } finally {
                IamContext.clear();
            }
        };
    }

    private static String extractBearerToken(RoutingContext ctx) {
        String auth = ctx.request().getHeader("Authorization");
        if (auth != null && auth.length() > 7 && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        String queryToken = ctx.queryParams().get("token");
        if (queryToken != null && !queryToken.isBlank()) {
            return queryToken.trim();
        }
        return null;
    }

    private List<String> filterReadableTables(String datasourceId, List<String> tables) {
        if (iamService == null || !iamService.isAuthEnabled() || tables == null) {
            return tables;
        }
        IamPrincipal principal = iamService.currentPrincipalOrDefault();
        return tables.stream()
                .filter(t -> iamService.hasTablePermission(principal, datasourceId, t, "read"))
                .toList();
    }

    private void handleHealth(RoutingContext ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("cellId", config.cellId());
        body.put("version", EngineVersion.versionString());
        body.put("sdkVersion", SdkVersion.versionString());
        JsonSupport.sendJson(ctx, 200, body);
    }

    private void handleStartupStatus(RoutingContext ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ready", true);
        body.put("failed", false);
        body.put("phase", "READY");
        body.put("message", "Ready");
        body.put("progress", 100);
        ctx.response().putHeader("Cache-Control", "no-store");
        JsonSupport.sendJson(ctx, 200, body);
    }

    private void handleStartupEventsReady(RoutingContext ctx) {
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store")
                .end("data: {\"ready\":true,\"failed\":false,\"phase\":\"READY\",\"message\":\"Ready\",\"progress\":100}\n\n");
    }

    private void handleVersion(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, EngineVersion.toMetadataMap());
    }

    private void handleHeartbeat(RoutingContext ctx) {
        if (frontendTracker != null) {
            String clientId = ctx.queryParams().get("clientId");
            if (clientId != null && !clientId.isBlank()) {
                frontendTracker.clientHeartbeat(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private void handleFrontendOpen(RoutingContext ctx) {
        if (frontendTracker != null) {
            String clientId = extractFrontendClientId(ctx);
            if (clientId != null) {
                frontendTracker.clientOpened(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private void handleFrontendClose(RoutingContext ctx) {
        if (frontendTracker != null) {
            String clientId = extractFrontendClientId(ctx);
            if (clientId != null) {
                frontendTracker.clientClosed(clientId);
            }
        }
        ctx.response()
                .setStatusCode(204)
                .putHeader("Cache-Control", "no-store")
                .end();
    }

    private static String extractFrontendClientId(RoutingContext ctx) {
        String queryClientId = ctx.queryParams().get("clientId");
        if (queryClientId != null && !queryClientId.isBlank()) {
            return queryClientId;
        }
        try {
            String rawBody = ctx.body().asString();
            if (rawBody != null && !rawBody.isBlank()) {
                JsonNode node = JsonSupport.MAPPER.readTree(rawBody);
                String bodyClientId = textOrNull(node, "clientId");
                if (bodyClientId != null && !bodyClientId.isBlank()) {
                    return bodyClientId;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void handleIamStatus(RoutingContext ctx) {
        if (iamService == null) {
            JsonSupport.sendJson(ctx, 200, Map.of("authEnabled", false, "authenticated", true));
            return;
        }
        String token = extractBearerToken(ctx);
        IamPrincipal principal;
        if (token != null) {
            try {
                principal = iamService.authenticate(token);
            } catch (Exception ignored) {
                principal = IamPrincipal.UNAUTHENTICATED;
            }
        } else if (!iamService.isAuthEnabled()) {
            principal = IamPrincipal.ANONYMOUS_LOCAL_ADMIN;
        } else {
            principal = IamPrincipal.UNAUTHENTICATED;
        }
        JsonSupport.sendJson(ctx, 200, iamService.statusSummary(principal));
    }

    private void handleCellInfo(RoutingContext ctx) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cellId", config.cellId());
        info.put("engineVersion", EngineVersion.versionString());
        info.put("sdkVersion", SdkVersion.versionString());
        info.put("versions", EngineVersion.toMetadataMap());
        info.put("cellDataDir", config.dataDir().toAbsolutePath().normalize().toString());
        info.put("baseUrl", resolveRequestBaseUrl(ctx));
        info.put("runtimeMode", config.workerBaseUrl() == null ? "jvm-inprocess" : "jvm-container");
        String subject = iamService.currentPrincipalOrDefault().subject();
        info.put("activeDatasheet", datasheetManager.getActiveSummary(subject));
        info.put("datasheets", datasheetManager.listSummaries());
        info.put("datasources", catalog.listSummaries());
        info.put("restDatasources", restCatalog.listSummaries());
        info.put("derivedDatasources", derivedCatalog.listSummaries());
        info.put("exposedResources", exposedResourceService.listSummaries(config.cellId()));
        info.put("dsDatasources", externalDsCatalog.listSummaries());
        info.put("programmaticDatasources", buildProgrammaticSummaries());
        info.put("fileDatasources", buildFileSummaries());
        info.put("forms", formCatalog != null ? formCatalog.listForms() : List.of());
        info.put("applications", buildApplicationSummaries());
        info.put("reports", buildReportSummaries());
        if (config.standaloneAppId() != null) {
            info.put("standaloneAppId", config.standaloneAppId());
        }
        info.put("datasourceRenames", datasheetManager.listDatasourceRenames());
        info.put("endpoints", endpointRegistry.listAll());
        info.put("openapiUrl", "/api/v1/endpoints/openapi.json");
        info.put("mcp", Map.of(
                "streamableHttp", "/mcp",
                "sse", "/mcp/sse",
                "protocolVersion", McpServerService.PROTOCOL_VERSION));
        info.put("streaming", Map.of(
                "sse", "/api/v1/stream/events",
                "websocket", "/api/v1/ws/grid",
                "formats", List.of("json", "cbor", "msgpack"),
                "subscribers", eventBus.subscriberCount()));
        info.put("iam", iamService.statusSummary(iamService.currentPrincipalOrDefault()));
        info.put("gitRepos", gitManager.listRepositories());
        info.put("plugins", logicExecutor.listAvailablePlugins());
        info.put("pluginDescriptors", logicExecutor.listPluginDescriptors());
        info.put("hooks", hookRegistry.listAll());
        info.put("workers", workerPool.listAll());
        info.put("artifacts", artifactService.listArtifacts());
        info.put("peers", cellRegistry.listPeers());
        if (typeService != null) {
            info.put("datasheetTypes", typeService.listAllTypes());
            info.put("sharedTypes", typeService.listSharedTypes());
        }
        info.put("systemDatasource", buildSystemDatasourceSummary());
        info.put("systemDatasources", buildSystemDatasourcesSummary());
        JsonSupport.sendJson(ctx, 200, info);
    }

    private static Map<String, Object> systemTableEntry(String tableName, boolean readOnly) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", tableName);
        entry.put("readOnly", readOnly);
        return entry;
    }

    private Map<String, Object> buildSystemDatasourceSummary() {
        List<Map<String, Object>> tableMeta = SystemSchemas.virtualTables().stream()
                .map(t -> systemTableEntry(t, SystemSchemas.isReadOnlyTable(t)))
                .toList();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("id", SystemSchemas.SYSTEM_DATASOURCE_ID);
        sys.put("kind", "SYSTEM");
        sys.put("badge", "SYS");
        sys.put("system", true);
        sys.put("description", "Internal Cell system structures");
        sys.put("tables", tableMeta);
        return sys;
    }

    private List<Map<String, Object>> buildSystemDatasourcesSummary() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(buildSystemDatasourceSummary());

        if (formCatalog != null) {
            Map<String, Object> formsSys = new LinkedHashMap<>();
            formsSys.put("id", FormSchemas.FORMS_DATASOURCE_ID);
            formsSys.put("kind", "FORM");
            formsSys.put("badge", "FORM");
            formsSys.put("system", true);
            formsSys.put("description", "Form definitions virtual datasource");
            formsSys.put("tables", FormSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList());
            List<Map<String, Object>> formChildren = new ArrayList<>();
            List<Map<String, Object>> perFormTables = FormSchemas.perFormTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList();
            for (FormDefinition form : formCatalog.listForms()) {
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", form.fullDatasourceId());
                child.put("shortId", form.id());
                child.put("name", form.title());
                child.put("kind", "FORM");
                child.put("badge", "FORM");
                child.put("system", true);
                child.put("description", "Form '" + form.title() + "' (" + form.rowCount() + "x" + form.columnCount() + ")");
                child.put("tables", perFormTables);
                formChildren.add(child);
            }
            formsSys.put("children", formChildren);
            list.add(formsSys);
        }

        if (applicationCatalog != null) {
            Map<String, Object> appsSys = new LinkedHashMap<>();
            appsSys.put("id", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID);
            appsSys.put("kind", "APPLICATION");
            appsSys.put("badge", "APP");
            appsSys.put("system", true);
            appsSys.put("description", "Application definitions virtual datasource");
            appsSys.put("tables", ApplicationSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, ApplicationSchemas.TABLE_APPLICATION_RELEASES.equalsIgnoreCase(t)))
                    .toList());
            List<Map<String, Object>> appChildren = new ArrayList<>();
            List<Map<String, Object>> perAppTables = ApplicationSchemas.perAppTables().stream()
                    .map(t -> systemTableEntry(t, ApplicationSchemas.TABLE_RELEASES.equalsIgnoreCase(t)))
                    .toList();
            for (ApplicationDefinition app : applicationCatalog.listApplications()) {
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", app.fullDatasourceId());
                child.put("shortId", app.id());
                child.put("name", app.name());
                child.put("kind", "APPLICATION");
                child.put("badge", "APP");
                child.put("system", true);
                child.put("description", "Application '" + app.name() + "' (home: " + app.homeFormId() + ")");
                child.put("tables", perAppTables);
                appChildren.add(child);
            }
            appsSys.put("children", appChildren);
            list.add(appsSys);
        }

        if (reportCatalog != null) {
            Map<String, Object> reportsSys = new LinkedHashMap<>();
            reportsSys.put("id", ReportSchemas.REPORTS_DATASOURCE_ID);
            reportsSys.put("kind", "REPORT");
            reportsSys.put("badge", "RPT");
            reportsSys.put("system", true);
            reportsSys.put("uri", CellUri.forReports(config.cellId()).toString());
            reportsSys.put("description", "Summary report definitions virtual datasource");
            reportsSys.put("tables", ReportSchemas.catalogTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList());
            List<Map<String, Object>> reportChildren = new ArrayList<>();
            List<Map<String, Object>> perReportTables = ReportSchemas.perReportTables().stream()
                    .map(t -> systemTableEntry(t, false))
                    .toList();
            for (ReportDefinition r : reportCatalog.listReports()) {
                Map<String, Object> child = new LinkedHashMap<>();
                child.put("id", r.fullDatasourceId());
                child.put("shortId", r.id());
                child.put("name", r.title());
                child.put("kind", "REPORT");
                child.put("badge", "RPT");
                child.put("system", true);
                child.put("uri", CellUri.forReport(config.cellId(), r.id()).toString());
                String srcLabel = r.datasourceId() != null ? r.datasourceId() + "." + r.tableName() : "unbound";
                child.put("description", "Report '" + r.title() + "' (" + srcLabel + ")");
                child.put("tables", perReportTables);
                reportChildren.add(child);
            }
            reportsSys.put("children", reportChildren);
            list.add(reportsSys);
        }

        return list;
    }

    // ==================== IAM & Access Control ====================

    private void handleIamWhoAmI(RoutingContext ctx) {
        IamPrincipal p = iamService.currentPrincipalOrDefault();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("authEnabled", iamService.isAuthEnabled());
        out.put("authenticated", p.authenticated());
        out.put("subject", p.subject());
        out.put("roles", p.roles());
        out.put("scopes", p.scopes());
        out.put("permissions", p.permissions());
        out.put("admin", iamService.isAdmin(p));
        JsonSupport.sendJson(ctx, 200, out);
    }

    private void handleListIamPolicies(RoutingContext ctx) {
        iamService.requireAdmin();
        JsonSupport.sendJson(ctx, 200, Map.of("policies", iamService.listPolicies()));
    }

    private void handleCreateIamPolicy(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            IamPolicyRule rule = JsonSupport.readBody(ctx, IamPolicyRule.class);
            IamPolicyRule saved = iamService.addPolicy(rule);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteIamPolicy(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        if (!iamService.removePolicy(id)) {
            JsonSupport.sendError(ctx, 404, "IAM policy not found: " + id);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
    }

    private void handleMintIamToken(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String subject = textOrNull(body, "subject");
            List<String> roles = readStringList(body, "roles");
            List<String> permissions = readStringList(body, "permissions");
            long ttlSeconds = body.has("ttlSeconds") && body.get("ttlSeconds").isNumber()
                    ? body.get("ttlSeconds").asLong(3600L)
                    : 3600L;
            String token = iamService.mintLocalToken(subject, roles, permissions, ttlSeconds);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "token", token,
                    "tokenType", "Bearer",
                    "subject", subject == null ? "local-user" : subject,
                    "roles", roles,
                    "permissions", permissions,
                    "ttlSeconds", ttlSeconds));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Streaming SSE & WebSocket ====================

    private void handleSseEvents(RoutingContext ctx) {
        String dsFilter = ctx.queryParams().get("datasourceId");
        String tableFilter = ctx.queryParams().get("tableName");
        String clientId = ctx.queryParams().get("clientId");
        IamPrincipal principal = ctx.get(CTX_PRINCIPAL);
        if (iamService != null && iamService.isAuthEnabled() && dsFilter != null && !dsFilter.isBlank()) {
            if (!iamService.hasTablePermission(principal, dsFilter, tableFilter == null ? "*" : tableFilter, "read")) {
                JsonSupport.sendError(ctx, 403, "Forbidden: missing read permission on " + dsFilter);
                return;
            }
        }
        HttpServerResponse resp = ctx.response();
        resp.setChunked(true)
                .setStatusCode(200)
                .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("Connection", "keep-alive");
        resp.write("event: connected\ndata: {\"cellId\":\"" + config.cellId() + "\",\"status\":\"CONNECTED\"}\n\n");

        AtomicBoolean socketClosed = new AtomicBoolean(false);
        if (frontendTracker != null && clientId != null && !clientId.isBlank()) {
            frontendTracker.socketConnected(clientId);
        }

        GridEventBus.Subscription sub = eventBus.subscribe(event -> {
            if (event.matchesFilter(dsFilter, tableFilter)) {
                if (iamService != null && iamService.isAuthEnabled() && event.datasourceId() != null) {
                    String tbl = event.tableName() == null ? "*" : event.tableName();
                    if (!iamService.hasTablePermission(principal, event.datasourceId(), tbl, "read")) {
                        return;
                    }
                }
                ctx.vertx().runOnContext(v -> {
                    if (!resp.closed()) {
                        try {
                            String json = JsonSupport.MAPPER.writeValueAsString(event);
                            resp.write("id: " + event.seq()
                                    + "\nevent: " + event.eventType()
                                    + "\ndata: " + json + "\n\n");
                        } catch (Exception ignored) {
                        }
                    }
                });
            }
        });

        long keepaliveId = ctx.vertx().setPeriodic(20_000L, id -> {
            if (!resp.closed()) {
                resp.write(": keepalive\n\n");
            }
        });
        Runnable cleanup = () -> {
            ctx.vertx().cancelTimer(keepaliveId);
            sub.close();
            if (socketClosed.compareAndSet(false, true)
                    && frontendTracker != null && clientId != null && !clientId.isBlank()) {
                frontendTracker.socketDisconnected(clientId);
            }
        };
        resp.closeHandler(v -> cleanup.run());
        resp.exceptionHandler(err -> cleanup.run());
    }

    private void handleWebSocketGrid(RoutingContext ctx) {
        IamPrincipal principal = ctx.get(CTX_PRINCIPAL);
        String initialDs = ctx.queryParams().get("datasourceId");
        String initialTable = ctx.queryParams().get("tableName");
        String clientId = ctx.queryParams().get("clientId");
        PayloadCodec.Format initialFormat = PayloadCodec.parseFormat(ctx.queryParams().get("format"));

        if (iamService != null && iamService.isAuthEnabled() && initialDs != null && !initialDs.isBlank()) {
            if (!iamService.hasTablePermission(principal, initialDs, initialTable == null ? "*" : initialTable, "read")) {
                JsonSupport.sendError(ctx, 403, "Forbidden: missing read permission on " + initialDs);
                return;
            }
        }

        AtomicReference<String> dsFilterRef = new AtomicReference<>(initialDs);
        AtomicReference<String> tableFilterRef = new AtomicReference<>(initialTable);
        AtomicReference<PayloadCodec.Format> formatRef = new AtomicReference<>(initialFormat);

        ctx.request().toWebSocket().onSuccess(ws -> {
            AtomicBoolean socketClosed = new AtomicBoolean(false);
            if (frontendTracker != null && clientId != null && !clientId.isBlank()) {
                frontendTracker.socketConnected(clientId);
            }
            sendWsFrame(ws, formatRef.get(), Map.of(
                    "eventType", "CONNECTED",
                    "cellId", config.cellId(),
                    "format", formatRef.get().formatName()));

            GridEventBus.Subscription sub = eventBus.subscribe(event -> {
                if (event.matchesFilter(dsFilterRef.get(), tableFilterRef.get())) {
                    if (iamService != null && iamService.isAuthEnabled() && event.datasourceId() != null) {
                        String tbl = event.tableName() == null ? "*" : event.tableName();
                        if (!iamService.hasTablePermission(principal, event.datasourceId(), tbl, "read")) {
                            return;
                        }
                    }
                    ctx.vertx().runOnContext(v -> {
                        if (!ws.isClosed()) {
                            sendWsFrame(ws, formatRef.get(), event);
                        }
                    });
                }
            });

            ws.textMessageHandler(msg -> handleWsClientMessage(
                    ws, principal, clientId, msg, dsFilterRef, tableFilterRef, formatRef));
            Runnable onWsClose = () -> {
                sub.close();
                if (socketClosed.compareAndSet(false, true)
                        && frontendTracker != null && clientId != null && !clientId.isBlank()) {
                    frontendTracker.socketDisconnected(clientId);
                }
            };
            ws.closeHandler(v -> onWsClose.run());
            ws.exceptionHandler(err -> onWsClose.run());
        }).onFailure(err -> {
            if (!ctx.response().ended()) {
                JsonSupport.sendError(ctx, 400, "WebSocket upgrade failed: " + err.getMessage());
            }
        });
    }

    private void handleWsClientMessage(
            io.vertx.core.http.ServerWebSocket ws,
            IamPrincipal principal,
            String clientId,
            String rawMsg,
            AtomicReference<String> dsFilterRef,
            AtomicReference<String> tableFilterRef,
            AtomicReference<PayloadCodec.Format> formatRef) {
        try {
            JsonNode node = JsonSupport.MAPPER.readTree(rawMsg);
            String type = textOrNull(node, "type");
            if ("ping".equalsIgnoreCase(type)) {
                if (frontendTracker != null && clientId != null && !clientId.isBlank()) {
                    frontendTracker.clientHeartbeat(clientId);
                }
                sendWsFrame(ws, formatRef.get(), Map.of("eventType", "PONG", "cellId", config.cellId()));
            } else if ("subscribe".equalsIgnoreCase(type)) {
                String newDs = textOrNull(node, "datasourceId");
                String newTbl = textOrNull(node, "tableName");
                String fmt = textOrNull(node, "format");
                if (iamService != null && iamService.isAuthEnabled() && newDs != null && !newDs.isBlank()) {
                    if (!iamService.hasTablePermission(principal, newDs, newTbl == null ? "*" : newTbl, "read")) {
                        sendWsFrame(ws, formatRef.get(), Map.of(
                                "eventType", "ERROR",
                                "status", 403,
                                "error", "Forbidden: missing read permission on " + newDs));
                        return;
                    }
                }
                if (node.has("datasourceId")) {
                    dsFilterRef.set(newDs);
                }
                if (node.has("tableName")) {
                    tableFilterRef.set(newTbl);
                }
                if (fmt != null) {
                    formatRef.set(PayloadCodec.parseFormat(fmt));
                }
                Map<String, Object> ack = new LinkedHashMap<>();
                ack.put("eventType", "SUBSCRIBED");
                ack.put("datasourceId", dsFilterRef.get());
                ack.put("tableName", tableFilterRef.get());
                ack.put("format", formatRef.get().formatName());
                sendWsFrame(ws, formatRef.get(), ack);
            }
        } catch (Exception ignored) {
        }
    }

    private static void sendWsFrame(
            io.vertx.core.http.ServerWebSocket ws,
            PayloadCodec.Format format,
            Object payload) {
        try {
            if (format == PayloadCodec.Format.JSON) {
                ws.writeTextMessage(JsonSupport.MAPPER.writeValueAsString(payload));
            } else {
                ws.writeBinaryMessage(Buffer.buffer(PayloadCodec.encode(format, payload)));
            }
        } catch (Exception ignored) {
        }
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
        iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = textOrNull(body, "id");
            if (id == null) {
                JsonSupport.sendError(ctx, 400, "Missing required 'id' field");
                return;
            }
            String name = textOrNull(body, "name");
            String description = textOrNull(body, "description");
            String customDataDir = textOrNull(body, "dataDir");
            boolean cloneActive = body.path("cloneActive").asBoolean(false);
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            DatasheetManifest created = datasheetManager.createDatasheet(
                    id,
                    name,
                    description,
                    cloneActive,
                    activate,
                    customDataDir == null ? null : Path.of(customDataDir));
            eventBus.publish("DATASHEET_CREATED", null, created.id());
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "created",
                    "activeDatasheetId", datasheetManager.getActiveId(),
                    "dataDir", datasheetManager.getDataDir(created.id()).toString(),
                    "datasheet", created.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleMountDatasheet(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dir = textOrNull(body, "dataDir");
            if (dir == null) {
                JsonSupport.sendError(ctx, 400, "Missing required 'dataDir' field");
                return;
            }
            String idOverride = textOrNull(body, "id");
            boolean activate = !body.has("activate") || body.path("activate").asBoolean(true);
            DatasheetManifest mounted = datasheetManager.mountDatasheet(Path.of(dir), idOverride, activate);
            eventBus.publish("DATASHEET_CREATED", null, mounted.id());
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "mounted",
                    "activeDatasheetId", datasheetManager.getActiveId(),
                    "dataDir", datasheetManager.getDataDir(mounted.id()).toString(),
                    "datasheet", mounted.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleActivateDatasheet(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            DatasheetManifest active = datasheetManager.switchDatasheet(id);
            eventBus.publish("DATASHEET_SWITCHED", null, active.id());
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "activated",
                    "activeDatasheetId", active.id(),
                    "dataDir", datasheetManager.getDataDir(active.id()).toString(),
                    "datasheet", active.redactedCopy()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpdateDatasheetMetadata(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        boolean deleteFiles = Boolean.parseBoolean(ctx.queryParams().get("deleteFiles"));
        try {
            datasheetManager.deleteDatasheet(id, deleteFiles);
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", id));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSaveActiveDatasheet(RoutingContext ctx) {
        iamService.requireAdmin();
        DatasheetManifest saved = datasheetManager.persistActive();
        JsonSupport.sendJson(ctx, 200, Map.of("status", "saved", "datasheet", saved.redactedCopy()));
    }

    private void handleSetLastDisplayedView(RoutingContext ctx) {
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String pathId = ctx.pathParam("id");
            String targetId = (pathId != null && !pathId.isBlank())
                    ? pathId
                    : textOrNull(body, "datasheetId");
            if (targetId == null || targetId.isBlank()) {
                targetId = datasheetManager.getActiveId();
            }
            Long updatedAt = (body != null && body.has("updatedAt") && body.get("updatedAt").isNumber())
                    ? body.get("updatedAt").asLong()
                    : null;
            DatasheetUiState.LastDisplayedView view;
            if (body == null
                    || body.path("clear").asBoolean(false)
                    || !body.has("view")
                    || body.get("view").isNull()) {
                view = null;
            } else {
                view = JsonSupport.MAPPER.treeToValue(body.get("view"), DatasheetUiState.LastDisplayedView.class);
            }
            String subject = iamService.currentPrincipalOrDefault().subject();
            DatasheetUiState.LastViewEntry saved = datasheetManager.setLastDisplayedView(targetId, subject, view, updatedAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "ok");
            out.put("datasheetId", targetId);
            out.put("lastDisplayedView", saved);
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            String msg = e.getMessage();
            int status = (msg != null && msg.startsWith("Datasheet not found")) ? 404 : 400;
            JsonSupport.sendError(ctx, status, msg);
        } catch (Exception e) {
            Throwable cause = e.getCause();
            String msg = (cause instanceof IllegalArgumentException && cause.getMessage() != null)
                    ? cause.getMessage()
                    : e.getMessage();
            JsonSupport.sendError(ctx, 400, msg);
        }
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
        iamService.requireAdmin();
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
        iamService.requireAdmin();
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            Map<String, Object> result = catalog.testConnection(ds);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListDatasourceRenames(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasheetId", datasheetManager.getActiveId(),
                "renames", datasheetManager.listDatasourceRenames()));
    }

    private void handleRenameDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String kind = textOrNull(body, "kind");
            String oldId = firstText(body, "oldId", "id", "datasourceId");
            String newId = firstText(body, "newId", "newName");
            Map<String, Object> result = datasheetManager.renameDatasource(kind, oldId, newId);
            publishDatasourceRenamedEvent(result);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("not found")) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRenameSqlDatasource(RoutingContext ctx) {
        executeScopedRename(ctx, "SQL", ctx.pathParam("id"));
    }

    private void handleRenameRestDatasource(RoutingContext ctx) {
        executeScopedRename(ctx, "REST", ctx.pathParam("id"));
    }

    private void handleRenameExternalDs(RoutingContext ctx) {
        executeScopedRename(ctx, "DS", ctx.pathParam("id"));
    }

    private void handleRenameProgrammaticDatasource(RoutingContext ctx) {
        executeScopedRename(ctx, "PROGRAMMATIC", ctx.pathParam("id"));
    }

    private void handleRenameFileDatasource(RoutingContext ctx) {
        executeScopedRename(ctx, "FILE", ctx.pathParam("id"));
    }

    private void handleRenameDerivedDatasource(RoutingContext ctx) {
        executeScopedRename(ctx, "VIEW", ctx.pathParam("id"));
    }

    private void handleRenameGitRepo(RoutingContext ctx) {
        executeScopedRename(ctx, "GIT", ctx.pathParam("repo"));
    }

    private void executeScopedRename(RoutingContext ctx, String kind, String oldId) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "newName", "id", "name");
            Map<String, Object> result = datasheetManager.renameDatasource(kind, oldId, newId);
            publishDatasourceRenamedEvent(result);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceRenamed(ctx, kind, oldId)) {
                return;
            }
            int code = (e.getMessage() != null && e.getMessage().startsWith("Unknown")) ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void publishDatasourceRenamedEvent(Map<String, Object> result) {
        if (eventBus != null && "renamed".equals(result.get("status"))) {
            String dsId = String.valueOf(result.getOrDefault("datasourceId", result.get("newId")));
            eventBus.publish("DATASOURCE_RENAMED", dsId, String.valueOf(result.get("oldId")));
        }
    }

    private boolean rejectIfDatasourceRenamed(RoutingContext ctx, String kind, String requestedId) {
        if (requestedId == null || requestedId.isBlank()) {
            return false;
        }
        Optional<DatasourceRenameRecord> recOpt = (kind == null || kind.isBlank())
                ? datasheetManager.findDatasourceRenameAnyKind(requestedId)
                : datasheetManager.findDatasourceRename(kind, requestedId);
        if (recOpt.isEmpty()) {
            return false;
        }
        sendDatasourceRenamedAdvice(ctx, recOpt.get());
        return true;
    }

    private void sendDatasourceRenamedAdvice(RoutingContext ctx, DatasourceRenameRecord rec) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", rec.adviceMessage());
        payload.put("code", "DATASOURCE_RENAMED");
        payload.put("kind", rec.kind());
        payload.put("oldId", rec.oldId());
        payload.put("newId", rec.newId());
        payload.put("renamedAt", rec.renamedAt());
        payload.put("advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'.");
        JsonSupport.sendJson(ctx, 410, payload);
    }

    private void sendMissingOrRenamedError(
            RoutingContext ctx,
            String kind,
            String requestedId,
            int fallbackStatus,
            String message) {
        if (rejectIfDatasourceRenamed(ctx, kind, requestedId)) {
            return;
        }
        JsonSupport.sendError(ctx, fallbackStatus, message);
    }

    private boolean rejectIfDatasourceIdRenamed(RoutingContext ctx, String fullDatasourceId, String table) {
        if (fullDatasourceId == null || fullDatasourceId.isBlank()) {
            return false;
        }
        String lower = fullDatasourceId.toLowerCase();
        if (DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(fullDatasourceId) && table != null && !table.isBlank()) {
            return rejectIfDatasourceRenamed(ctx, "VIEW", table);
        }
        if (lower.startsWith("rest:")) {
            return rejectIfDatasourceRenamed(ctx, "REST", fullDatasourceId);
        }
        if (lower.startsWith("ds:")) {
            return rejectIfDatasourceRenamed(ctx, "DS", fullDatasourceId);
        }
        if (lower.startsWith("prog:")) {
            return rejectIfDatasourceRenamed(ctx, "PROGRAMMATIC", fullDatasourceId);
        }
        if (lower.startsWith("file:")) {
            return rejectIfDatasourceRenamed(ctx, "FILE", fullDatasourceId);
        }
        if (lower.startsWith("git:")) {
            return rejectIfDatasourceRenamed(ctx, "GIT", fullDatasourceId);
        }
        return rejectIfDatasourceRenamed(ctx, "SQL", fullDatasourceId);
    }

    private void handleRegisterDatasource(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            DatasourceConfig ds = JsonSupport.readBody(ctx, DatasourceConfig.class);
            catalog.register(ds);
            datasheetManager.clearRenameRecord("SQL", ds.id());
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "id", ds.id()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetDatasourceConfig(RoutingContext ctx) {
        iamService.requireAdmin();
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
            out.put("autoIncludeTables", cfg.effectiveAutoIncludeTables());
            out.put("includedTables", cfg.includedTables());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        }
    }

    private void handleUpdateDatasourceConfig(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            DatasourceConfig existing = catalog.getConfig(id);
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
            catalog.register(updated);
            String newId = firstText(body, "newId", "newName");
            if (newId != null && !newId.equals(id)) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("SQL", id, newId);
                publishDatasourceRenamedEvent(renameRes);
                Map<String, Object> out = new LinkedHashMap<>(renameRes);
                out.put("readOnly", updated.readOnly());
                out.put("driverClassName", updated.driverClassName() == null ? "" : updated.driverClassName());
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "readOnly", updated.readOnly(),
                    "driverClassName", updated.driverClassName() == null ? "" : updated.driverClassName()));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, catalog.exists(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterDatasource(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        boolean removed = catalog.unregister(id);
        if (!removed) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, "Datasource not found: " + id);
            return;
        }
        datasheetManager.persistActive();
        eventBus.publish("DATASOURCE_REMOVED", id, null);
        JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
    }

    private void handleListTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        boolean discover = Boolean.parseBoolean(ctx.queryParams().get("discover"));
        try {
            List<String> tables = filterReadableTables(id, introspector.listTables(id));
            if (discover) {
                DatasourceConfig cfg = catalog.getConfig(id);
                List<String> allTables = filterReadableTables(id, introspector.discoverAllTables(id));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("datasourceId", id);
                out.put("tables", tables);
                out.put("allTables", allTables);
                out.put("autoIncludeTables", cfg.effectiveAutoIncludeTables());
                out.put("includedTables", cfg.includedTables());
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("datasourceId", id, "tables", tables));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSyncSqlTables(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            DatasourceConfig existing = catalog.getConfig(id);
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
                    included.addAll(introspector.discoverAllTables(id));
                }
            }
            DatasourceConfig updated = existing.withTableSelection(autoInclude, included);
            catalog.register(updated);
            datasheetManager.persistActive();
            List<String> tables = filterReadableTables(id, introspector.listTables(id));
            List<String> allTables = filterReadableTables(id, introspector.discoverAllTables(id));
            eventBus.publish("SCHEMA_SYNCED", id, null);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "synced",
                    "datasourceId", id,
                    "autoIncludeTables", updated.effectiveAutoIncludeTables(),
                    "includedTables", updated.includedTables(),
                    "tables", tables,
                    "allTables", allTables));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, catalog.exists(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private TableMetadata enrichSchema(TableMetadata meta) {
        TableMetadata enriched = lookupService != null ? lookupService.enrichSchema(meta) : meta;
        return typeService != null ? typeService.enrichSchema(enriched) : enriched;
    }

    private void handleCreateTable(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            CreateTableRequest req = JsonSupport.readBody(ctx, CreateTableRequest.class);
            TableMetadata created = enrichSchema(dataService.createTable(id, req));
            DatasourceConfig cfg = catalog.getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = new ArrayList<>(cfg.includedTables());
                if (nextIncluded.stream().noneMatch(t -> t.equalsIgnoreCase(created.tableName()))) {
                    nextIncluded.add(created.tableName());
                    catalog.register(cfg.withTableSelection(false, nextIncluded));
                }
            }
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_CREATED", id, created.tableName());
            JsonSupport.sendJson(ctx, 201, created);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenameTable(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newName = textOrNull(body, "newTableName");
            if (newName == null) {
                newName = textOrNull(body, "tableName");
            }
            TableMetadata updated = dataService.renameTable(id, table, newName);
            if (lookupRegistry != null) {
                lookupRegistry.renameTable(id, table, updated.tableName());
            }
            DatasourceConfig cfg = catalog.getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = new ArrayList<>();
                for (String inc : cfg.includedTables()) {
                    nextIncluded.add(inc.equalsIgnoreCase(table) ? updated.tableName() : inc);
                }
                catalog.register(cfg.withTableSelection(false, nextIncluded));
            }
            datasheetManager.persistActive();
            TableMetadata enriched = enrichSchema(updated);
            eventBus.publish("SCHEMA_RENAMED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropTable(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            dataService.dropTable(id, table);
            if (lookupRegistry != null) {
                lookupRegistry.dropTable(id, table);
            }
            DatasourceConfig cfg = catalog.getConfig(id);
            if (!cfg.effectiveAutoIncludeTables()) {
                List<String> nextIncluded = cfg.includedTables().stream()
                        .filter(inc -> !inc.equalsIgnoreCase(table))
                        .toList();
                catalog.register(cfg.withTableSelection(false, nextIncluded));
            }
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_DROPPED", id, table);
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
        iamService.requireTablePermission(id, table, "read");
        try {
            TableMetadata metadata = enrichSchema(introspector.inspectTable(id, table));
            JsonSupport.sendJson(ctx, 200, metadata);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAddColumn(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            AddColumnRequest req = JsonSupport.readBody(ctx, AddColumnRequest.class);
            TableMetadata updated = enrichSchema(dataService.addColumn(id, table, req));
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", id, updated.tableName());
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
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newName = textOrNull(body, "newName");
            if (newName == null) {
                newName = textOrNull(body, "name");
            }
            TableMetadata updated = dataService.renameColumn(id, table, col, newName);
            if (lookupRegistry != null && newName != null) {
                lookupRegistry.renameColumn(id, table, col, newName.trim());
            }
            datasheetManager.persistActive();
            TableMetadata enriched = enrichSchema(updated);
            eventBus.publish("SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSetColumnAutoGenerated(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        try {
            if (catalog.getConfig(id).readOnly()) {
                throw new SecurityException("Datasource '" + id + "' is read-only");
            }
            TableMetadata schema = enrichSchema(introspector.inspectTable(id, table));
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
            if (typeService != null) {
                typeService.setColumnAutoGenerated(id, schema.tableName(), existing.name(), enabled);
            }
            datasheetManager.persistActive();
            TableMetadata enriched = enrichSchema(introspector.inspectTable(id, schema.tableName()));
            eventBus.publish("SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropColumn(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String col = ctx.pathParam("col");
        try {
            TableMetadata updated = dataService.dropColumn(id, table, col);
            if (lookupRegistry != null) {
                lookupRegistry.remove(id, table, col);
            }
            datasheetManager.persistActive();
            TableMetadata enriched = enrichSchema(updated);
            eventBus.publish("SCHEMA_ALTERED", id, enriched.tableName());
            JsonSupport.sendJson(ctx, 200, enriched);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAddForeignKey(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            ForeignKeySpec spec = JsonSupport.readBody(ctx, ForeignKeySpec.class);
            TableMetadata updated = enrichSchema(dataService.addForeignKey(id, table, spec));
            eventBus.publish("SCHEMA_ALTERED", id, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDropForeignKey(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String fkName = URLDecoder.decode(ctx.pathParam("fkName"), StandardCharsets.UTF_8);
        try {
            TableMetadata updated = enrichSchema(dataService.dropForeignKey(id, table, fkName));
            eventBus.publish("SCHEMA_ALTERED", id, updated.tableName());
            JsonSupport.sendJson(ctx, 200, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    // ==================== Liquibase Migrations & Pre-Deploy Audit ====================

    private void handleListMigrations(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(id, "*", "read");
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            JsonSupport.sendJson(ctx, 200, migrationService.listMigrations(id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleAuditMigrations(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(id, "*", "read");
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            MigrationAuditReport report = migrationService.auditChangelog(id);
            JsonSupport.sendJson(ctx, 200, report);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRevertMigration(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        String changeSetId = URLDecoder.decode(ctx.pathParam("changeSetId"), StandardCharsets.UTF_8);
        try {
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            Map<String, Object> res = migrationService.revertChangeSet(id, changeSetId);
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", id, null);
            JsonSupport.sendJson(ctx, 200, res);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePruneMigrationReversions(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            JsonSupport.sendJson(ctx, 200, migrationService.pruneReversions(id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExportMigrations(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(id, "*", "read");
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            String targetDbms = ctx.queryParams().get("targetDbms");
            boolean pruneReversions = !"false".equalsIgnoreCase(ctx.queryParams().get("pruneReversions"));
            JsonSupport.sendJson(ctx, 200, migrationService.exportDeploymentChangelog(id, targetDbms, pruneReversions));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException | SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployMigrations(RoutingContext ctx) {
        iamService.requireAdmin();
        String id = ctx.pathParam("id");
        try {
            if (migrationService == null) {
                JsonSupport.sendError(ctx, 500, "Migration service is not initialized");
                return;
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetDatasourceId = textOrNull(body, "targetDatasourceId");
            boolean pruneReversions = body.path("pruneReversions").asBoolean(false);
            boolean force = body.path("force").asBoolean(false);
            Map<String, Object> res = migrationService.deployChangelogToDatasource(
                    id, targetDatasourceId, pruneReversions, force);
            eventBus.publish("SCHEMA_ALTERED", targetDatasourceId, null);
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

    // ==================== Column Lookups ====================

    private void handleListLookups(RoutingContext ctx) {
        String dsFilter = ctx.queryParams().get("datasourceId");
        String tableFilter = ctx.queryParams().get("tableName");
        try {
            List<ColumnLookupConfig> list;
            if (lookupRegistry == null) {
                list = List.of();
            } else if (dsFilter != null && !dsFilter.isBlank() && tableFilter != null && !tableFilter.isBlank()) {
                list = lookupRegistry.findForTable(dsFilter, tableFilter);
            } else if (dsFilter != null && !dsFilter.isBlank()) {
                String norm = dsFilter.trim();
                list = lookupRegistry.listAll().stream()
                        .filter(c -> c.datasourceId().equalsIgnoreCase(norm))
                        .toList();
            } else {
                list = lookupRegistry.listAll();
            }
            JsonSupport.sendJson(ctx, 200, Map.of("lookups", list));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertLookup(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            if (lookupRegistry == null) {
                JsonSupport.sendError(ctx, 500, "Lookup registry is not initialized");
                return;
            }
            ColumnLookupConfig cfg = JsonSupport.readBody(ctx, ColumnLookupConfig.class);
            ColumnLookupConfig saved = lookupRegistry.register(cfg);
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", saved.datasourceId(), saved.tableName());
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "saved",
                    "lookup", saved,
                    "metadata", saved.toMetadata()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteLookup(RoutingContext ctx) {
        iamService.requireAdmin();
        try {
            if (lookupRegistry == null) {
                JsonSupport.sendError(ctx, 500, "Lookup registry is not initialized");
                return;
            }
            String ds = ctx.queryParams().get("datasourceId");
            String tbl = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            if ((ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank())
                    && ctx.body() != null && !ctx.body().isEmpty()) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (ds == null || ds.isBlank()) ds = textOrNull(body, "datasourceId");
                if (tbl == null || tbl.isBlank()) tbl = textOrNull(body, "tableName");
                if (col == null || col.isBlank()) col = textOrNull(body, "columnName");
            }
            if (ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank()) {
                JsonSupport.sendError(ctx, 400, "datasourceId, tableName, and columnName are required");
                return;
            }
            boolean removed = lookupRegistry.remove(ds, tbl, col);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Lookup not found for " + ds + "." + tbl + "." + col);
                return;
            }
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", ds, tbl);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "deleted",
                    "datasourceId", ds,
                    "tableName", tbl,
                    "columnName", col));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleResolveLookupOptions(RoutingContext ctx) {
        try {
            if (lookupService == null) {
                JsonSupport.sendError(ctx, 500, "Lookup service is not initialized");
                return;
            }
            String ds = ctx.queryParams().get("datasourceId");
            String tbl = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            String query = ctx.queryParams().get("query");
            int limit = parseIntParam(ctx, "limit", 100);
            Map<String, Object> rowContext = null;
            ColumnLookupMetadata adhocLookup = null;

            if (HttpMethod.POST.equals(ctx.request().method()) && ctx.body() != null && !ctx.body().isEmpty()) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (ds == null || ds.isBlank()) ds = textOrNull(body, "datasourceId");
                if (tbl == null || tbl.isBlank()) tbl = textOrNull(body, "tableName");
                if (col == null || col.isBlank()) col = textOrNull(body, "columnName");
                if (query == null) query = textOrNull(body, "query");
                if (body.has("limit") && body.get("limit").isNumber()) {
                    limit = body.get("limit").asInt();
                }
                if (body.has("rowContext") && body.get("rowContext").isObject()) {
                    rowContext = JsonSupport.MAPPER.convertValue(body.get("rowContext"), new TypeReference<>() {});
                }
                if (body.has("lookup") && body.get("lookup").isObject()) {
                    adhocLookup = JsonSupport.MAPPER.treeToValue(body.get("lookup"), ColumnLookupMetadata.class);
                }
            }

            if (ds != null && !ds.isBlank() && tbl != null && !tbl.isBlank()) {
                iamService.requireTablePermission(ds, tbl, "read");
            }
            if (adhocLookup != null && adhocLookup.targetTable() != null && !adhocLookup.targetTable().isBlank()) {
                String targetDs = (adhocLookup.targetDatasourceId() == null || adhocLookup.targetDatasourceId().isBlank())
                        ? ds
                        : adhocLookup.targetDatasourceId();
                if (targetDs != null && !targetDs.isBlank()) {
                    iamService.requireTablePermission(targetDs, adhocLookup.targetTable(), "read");
                }
            }

            List<LookupOption> options;
            if (adhocLookup != null) {
                options = lookupService.resolveForMetadata(ds, tbl, adhocLookup, query, limit, rowContext);
            } else {
                if (ds == null || ds.isBlank() || tbl == null || tbl.isBlank() || col == null || col.isBlank()) {
                    JsonSupport.sendError(ctx, 400, "datasourceId, tableName, and columnName are required");
                    return;
                }
                options = lookupService.resolveOptions(ds, tbl, col, query, limit, rowContext);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("options", options));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        iamService.requireTablePermission(id, table, "read");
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
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 400, e.getMessage());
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
            iamService.requireTablePermission(id, "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            @SuppressWarnings("unchecked")
            List<Object> params = (List<Object>) body.getOrDefault("params", List.of());
            QueryResult result = dataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListSqlSessions(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(id, "*", "read");
            if (!catalog.exists(id)) {
                sendMissingOrRenamedError(ctx, "SQL", id, 404, "Unknown datasource: " + id);
                return;
            }
            SqlSessionManager mgr = this.sqlSessionManager;
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", id,
                    "sessions", mgr == null ? List.of() : mgr.listSessions(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCreateSqlSession(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        if (sqlSessionManager == null) {
            JsonSupport.sendError(ctx, 503, "Interactive SQL sessions are unavailable");
            return;
        }
        try {
            iamService.requireTablePermission(id, "*", "read");
            SqlSessionManager.SessionInfo session = sqlSessionManager.createSession(id);
            JsonSupport.sendJson(ctx, 201, session);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 404, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExecuteSqlSession(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        if (sqlSessionManager == null) {
            JsonSupport.sendError(ctx, 503, "Interactive SQL sessions are unavailable");
            return;
        }
        try {
            iamService.requireTablePermission(id, "*", "read");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String sql = textOrNull(body, "sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            Integer maxRows = body.has("maxRows") && body.get("maxRows").isNumber()
                    ? body.get("maxRows").asInt()
                    : null;
            SqlSessionManager.ExecutionResponse result = sqlSessionManager.execute(id, sessionId, sql, maxRows);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 400, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCommitSqlSession(RoutingContext ctx) {
        handleSqlSessionTransaction(ctx, true);
    }

    private void handleRollbackSqlSession(RoutingContext ctx) {
        handleSqlSessionTransaction(ctx, false);
    }

    private void handleSqlSessionTransaction(RoutingContext ctx, boolean commit) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        if (sqlSessionManager == null) {
            JsonSupport.sendError(ctx, 503, "Interactive SQL sessions are unavailable");
            return;
        }
        try {
            iamService.requireTablePermission(id, "*", "read");
            SqlSessionManager.SessionInfo info = commit
                    ? sqlSessionManager.commitSession(id, sessionId)
                    : sqlSessionManager.rollbackSession(id, sessionId);
            JsonSupport.sendJson(ctx, 200, info);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "SQL", id, 400, e.getMessage());
        } catch (SQLException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleCloseSqlSession(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String sessionId = ctx.pathParam("sessionId");
        if (sqlSessionManager == null) {
            JsonSupport.sendError(ctx, 503, "Interactive SQL sessions are unavailable");
            return;
        }
        try {
            iamService.requireTablePermission(id, "*", "read");
            boolean closed = sqlSessionManager.closeSession(id, sessionId);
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

    // ==================== External REST-as-a-Datasheet ====================

    private void handleListRestDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("restDatasources", restCatalog.listSummaries()));
    }

    private void handleRegisterRestDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            RestDatasourceConfig cfg = JsonSupport.readBody(ctx, RestDatasourceConfig.class);
            restCatalog.register(cfg);
            datasheetManager.clearRenameRecord("REST", cfg.id());
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "registered",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewOpenApi(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String baseUrl = textOrNull(body, "baseUrl");
            JsonNode spec = resolveOpenApiSpec(body);
            OpenApiImporter.ImportOptions options = parseImportOptions(body);
            JsonSupport.sendJson(ctx, 200, OpenApiImporter.preview(spec, baseUrl, options));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleImportOpenApiRestDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
            datasheetManager.clearRenameRecord("REST", cfg.id());
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of(
                    "status", "imported",
                    "id", cfg.id(),
                    "datasourceId", "rest:" + cfg.id(),
                    "baseUrl", cfg.baseUrl(),
                    "resources", cfg.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", cfg.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetRestDatasourceConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            RestDatasourceConfig cfg = restCatalog.get(id);
            Map<String, String> safeHeaders = new LinkedHashMap<>(cfg.defaultHeaders());
            safeHeaders.replaceAll((k, v) -> isSensitiveHeader(k) ? "***" : v);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", cfg.id());
            out.put("datasourceId", "rest:" + cfg.id());
            out.put("baseUrl", cfg.baseUrl());
            out.put("authType", cfg.authType());
            boolean hasAuthToken = cfg.authToken() != null && !cfg.authToken().isBlank();
            out.put("authToken", hasAuthToken ? "***" : null);
            out.put("hasAuthToken", hasAuthToken);
            out.put("authHeader", cfg.authHeader());
            out.put("defaultHeaders", safeHeaders);
            out.put("resources", cfg.resources());
            out.put("operations", cfg.operations());
            out.put("readOnly", cfg.readOnly());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
        }
    }

    private void handleUpdateRestDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            RestDatasourceConfig existing = restCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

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
            String newId = firstText(body, "newId", "newName");
            if (newId != null && !RestDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("REST", updated.id(), newId);
                publishDatasourceRenamedEvent(renameRes);
                Map<String, Object> out = new LinkedHashMap<>(renameRes);
                out.put("baseUrl", updated.baseUrl());
                out.put("readOnly", updated.readOnly());
                out.put("resources", updated.resources().stream().map(RestResourceMapping::name).toList());
                out.put("operations", updated.operations().stream().map(RestActionMapping::name).toList());
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            datasheetManager.persistActive();

            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "id", updated.id(),
                    "datasourceId", "rest:" + updated.id(),
                    "baseUrl", updated.baseUrl(),
                    "readOnly", updated.readOnly(),
                    "resources", updated.resources().stream().map(RestResourceMapping::name).toList(),
                    "operations", updated.operations().stream().map(RestActionMapping::name).toList()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, restCatalog.contains(id) ? 400 : 404, e.getMessage());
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
        try {
            iamService.requireAdmin();
            if (!restCatalog.unregister(id)) {
                sendMissingOrRenamedError(ctx, "REST", id, 404, "REST datasource not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListRestResources(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "rest:" + RestDatasourceCatalog.normalizeId(id);
        try {
            List<String> resources = filterReadableTables(normDs, restDataService.listResources(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "resources", resources));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
        }
    }

    private void handleRestResourceSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String resource = ctx.pathParam("resource");
        try {
            iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "read");
            TableMetadata meta = enrichSchema(restDataService.inspectResource(id, resource));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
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
            iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "read");
            QueryResult result = restDataService.listRows(
                    id, resource, collectQueryParams(ctx), limit, offset, cursor, sortBy, sortDir, filter, filterColumn);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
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
            iamService.requireTablePermission("rest:" + RestDatasourceCatalog.normalizeId(id), resource, "write");
            Map<String, Object> reqBody = readOptionalJsonMap(ctx);
            @SuppressWarnings("unchecked")
            Map<String, String> pathParams = toStringMap((Map<String, Object>) reqBody.get("pathParams"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = restDataService.invokeAction(id, resource, action, pathParams, queryParams, payload, txId);
            JsonSupport.sendJson(ctx, response.statusCode(), response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleProxyRestRequest(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            iamService.requireAdmin();
            Map<String, Object> reqBody = readOptionalJsonMap(ctx);
            String method = String.valueOf(reqBody.getOrDefault("method", "GET"));
            String path = String.valueOf(reqBody.getOrDefault("path", "/"));
            @SuppressWarnings("unchecked")
            Map<String, String> queryParams = toStringMap((Map<String, Object>) reqBody.get("queryParams"));
            Object payload = reqBody.containsKey("body") ? reqBody.get("body") : reqBody.get("payload");
            CellResponse response = restDataService.rawRequest(id, method, path, queryParams, payload, txId);
            JsonSupport.sendJson(ctx, response.statusCode(), response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "REST", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    // ==================== Views (views/<id>) ====================

    private void handleListDerivedDatasources(RoutingContext ctx) {
        List<Map<String, Object>> views = derivedCatalog.listSummaries();
        JsonSupport.sendJson(ctx, 200, Map.of(
                "datasourceId", DerivedDatasourceConfig.DATASOURCE_ID,
                "derivedDatasources", views));
    }

    private void handleTranslateDerivedDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DerivedDefinitionMode sourceMode = body.has("sourceMode") && !body.get("sourceMode").isNull() && !body.get("sourceMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("sourceMode").asText().trim().toUpperCase())
                    : DerivedDefinitionMode.SQL;
            DerivedDefinitionMode targetMode = body.has("targetMode") && !body.get("targetMode").isNull() && !body.get("targetMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("targetMode").asText().trim().toUpperCase())
                    : sourceMode;
            DerivedDatasourceConfig.DerivationKind kind = body.has("kind") && !body.get("kind").isNull() && !body.get("kind").asText().isBlank()
                    ? DerivedDatasourceConfig.DerivationKind.valueOf(body.get("kind").asText().trim().toUpperCase())
                    : DerivedDatasourceConfig.DerivationKind.CROSS_SOURCE_SQL;
            String sourceDatasourceId = textOrNull(body, "sourceDatasourceId");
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

            DerivedDefinitionTranslator.TranslationResult res = derivedDataService.translateDefinition(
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
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            DerivedDatasourceConfig cfg = JsonSupport.MAPPER.treeToValue(body, DerivedDatasourceConfig.class);
            Map<String, Object> paramValues = extractParamValuesFromJson(body);
            Map<String, Object> result = derivedDataService.preview(cfg, paramValues);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCreateDerivedDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);
            DerivedDatasourceConfig cfg = JsonSupport.MAPPER.treeToValue(body, DerivedDatasourceConfig.class);
            if (derivedCatalog.contains(cfg.id()) && !body.path("overwrite").asBoolean(false)) {
                JsonSupport.sendError(ctx, 400, "View already exists: " + cfg.id());
                return;
            }
            Map<String, Object> paramValues = extractParamValuesFromJson(body);
            DerivedDatasourceConfig saved = derivedDataService.createOrUpdate(cfg, refresh, paramValues);
            datasheetManager.clearRenameRecord("VIEW", saved.id());
            datasheetManager.persistActive();
            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(saved.id()).orElseThrow()));
            out.put("status", "created");
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        derivedCatalog.findEntry(id)
                .ifPresentOrElse(
                        entry -> JsonSupport.sendJson(ctx, 200, DerivedDatasourceCatalog.summaryMap(entry)),
                        () -> sendMissingOrRenamedError(ctx, "VIEW", id, 404, "View not found: " + id));
    }

    private void handleUpdateDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            DerivedDatasourceConfig existing = derivedCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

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
            DerivedDefinitionMode defMode = body.has("definitionMode") && !body.get("definitionMode").isNull() && !body.get("definitionMode").asText().isBlank()
                    ? DerivedDefinitionMode.valueOf(body.get("definitionMode").asText().trim().toUpperCase())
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
            boolean refresh = !body.has("refresh") || body.path("refresh").asBoolean(true);
            Map<String, Object> paramValues = extractParamValuesFromJson(body);

            DerivedDatasourceConfig updated = new DerivedDatasourceConfig(
                    existing.id(), kind, sourceDatasourceId, inputs,
                    sql, primaryKeyColumn, materialized, editable, readOnly, description,
                    defMode, graph, qbe, parameters);
            derivedDataService.createOrUpdate(updated, refresh, paramValues);
            String newId = firstText(body, "newId", "newName");
            if (newId != null && !DerivedDatasourceConfig.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("VIEW", updated.id(), newId);
                publishDatasourceRenamedEvent(renameRes);
                String finalViewId = String.valueOf(renameRes.get("bareNewId"));
                Map<String, Object> out = new LinkedHashMap<>(
                        DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(finalViewId).orElseThrow()));
                out.put("status", "renamed");
                out.put("oldId", renameRes.get("oldId"));
                out.put("newId", renameRes.get("newId"));
                out.put("updatedReferences", renameRes.get("updatedReferences"));
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }
            datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>(
                    DerivedDatasourceCatalog.summaryMap(derivedCatalog.findEntry(updated.id()).orElseThrow()));
            out.put("status", "updated");
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            if (!derivedDataService.delete(id)) {
                sendMissingOrRenamedError(ctx, "VIEW", id, 404, "View not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", DerivedDatasourceConfig.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRefreshDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            Map<String, Object> paramValues = new LinkedHashMap<>(extractViewParamValues(ctx));
            JsonNode body = JsonSupport.readBodyTree(ctx);
            if (body != null && body.isObject()) {
                paramValues.putAll(extractParamValuesFromJson(body));
            }
            DerivedDatasourceCatalog.Entry entry = derivedDataService.refresh(id, paramValues);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish(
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
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleInvokeDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            Map<String, Object> paramValues = new LinkedHashMap<>(extractViewParamValues(ctx));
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
                paramValues.putAll(extractParamValuesFromJson(body));
                if (body.has("limit") && body.get("limit").isNumber()) limit = body.get("limit").asInt(limit);
                if (body.has("offset") && body.get("offset").isNumber()) offset = body.get("offset").asInt(offset);
                if (body.has("cursor") && !body.get("cursor").isNull()) cursor = body.get("cursor").asText();
                if (body.has("sortBy") && !body.get("sortBy").isNull()) sortBy = body.get("sortBy").asText();
                if (body.has("sortDir") && !body.get("sortDir").isNull()) sortDir = body.get("sortDir").asText();
                if (body.has("filter") && !body.get("filter").isNull()) filter = body.get("filter").asText();
                if (body.has("filterColumn") && !body.get("filterColumn").isNull()) filterColumn = body.get("filterColumn").asText();
                if (body.has("includeTotal") && body.get("includeTotal").isBoolean()) includeTotal = body.get("includeTotal").asBoolean();
            }
            Map<String, Object> result = derivedDataService.invoke(
                    id, paramValues, limit, offset, cursor, sortBy, sortDir, filter, filterColumn, includeTotal);
            if (result.get("schema") instanceof org.reldb.datasheet.cell.sdk.TableMetadata tm) {
                result.put("schema", enrichSchema(tm));
            }
            if (derivedCatalog.findEntry(id).map(e -> e.config().materialized()).orElse(false)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            sendMissingOrRenamedError(ctx, "VIEW", id, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDerivedTableSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            TableMetadata meta = enrichSchema(derivedDataService.inspectTable(id, extractViewParamValues(ctx)));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "VIEW", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListDerivedRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, id, "read");
            QueryResult result = derivedDataService.listRows(
                    id, extractViewParamValues(ctx), q.limit(), q.offset(), q.cursor(),
                    q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "VIEW", id, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private static Map<String, Object> extractParamValuesFromJson(JsonNode body) {
        if (body == null || !body.isObject()) {
            return Map.of();
        }
        JsonNode node = null;
        if (body.has("paramValues") && body.get("paramValues").isObject()) {
            node = body.get("paramValues");
        } else if (body.has("params") && body.get("params").isObject()) {
            node = body.get("params");
        } else if (body.has("parameters") && body.get("parameters").isObject()) {
            node = body.get("parameters");
        }
        if (node == null) {
            return Map.of();
        }
        return JsonSupport.MAPPER.convertValue(node, new TypeReference<>() {});
    }

    private static Map<String, String> extractViewParamValues(RoutingContext ctx) {
        Map<String, String> out = new LinkedHashMap<>();
        ctx.queryParams().forEach(entry -> {
            String k = entry.getKey();
            if (k == null || k.isBlank()) {
                return;
            }
            if (k.startsWith("param.") && k.length() > "param.".length()) {
                out.put(k.substring("param.".length()), entry.getValue());
                return;
            }
            if (!RESERVED_VIEW_QUERY_PARAMS.contains(k)) {
                out.put(k, entry.getValue());
            }
        });
        return out;
    }

    private static final java.util.Set<String> RESERVED_VIEW_QUERY_PARAMS = java.util.Set.of(
            "limit", "offset", "cursor", "sortBy", "sortDir", "filter", "filterColumn", "includeTotal", "format", "token");

    private static void sendMissingViewParametersError(RoutingContext ctx, MissingViewParametersException e) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", e.getMessage());
        err.put("code", "MISSING_VIEW_PARAMETERS");
        err.put("viewId", e.getViewId());
        err.put("missingParameters", e.getMissingParameters());
        err.put("parameters", e.getParameters());
        JsonSupport.sendJson(ctx, 400, err);
    }

    private void handleInsertDerivedRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"));
    }

    private void handleUpdateDerivedRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteDerivedRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, DerivedDatasourceConfig.DATASOURCE_ID, ctx.pathParam("id"), ctx.pathParam("pk"));
    }

    private void handleQueryDerivedDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireTablePermission(
                    DerivedDatasourceConfig.DATASOURCE_ID,
                    id != null && !id.isBlank() ? id : "*",
                    "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null || sql.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'sql' field");
                return;
            }
            @SuppressWarnings("unchecked")
            List<Object> params = (List<Object>) body.getOrDefault("params", List.of());
            QueryResult result = derivedDataService.executeQuery(sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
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
            iamService.requireAdmin();
            ExposedResourceRequest req = JsonSupport.readBody(ctx, ExposedResourceRequest.class);
            ExposedDatasourceResource saved = exposedResourceService.expose(config.cellId(), req);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, exposedResourceService.toSummary(config.cellId(), saved, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePatchExposedResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            iamService.requireAdmin();
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            ExposedDatasourceResource updated = exposedResourceService.patch(name, updates);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, exposedResourceService.toSummary(config.cellId(), updated, false));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnexposeResource(RoutingContext ctx) {
        String name = ctx.pathParam("name");
        try {
            iamService.requireAdmin();
            if (!exposedResourceService.unexpose(name)) {
                JsonSupport.sendError(ctx, 404, "Exposed resource not found: " + name);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unexposed", "resourceName", name));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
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
            TableMetadata meta = enrichSchema(exposedResourceService.inspectTable(name, table));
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
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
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
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String rawUri = firstText(body, "resourceUri", "uri");
            if (rawUri == null || rawUri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'resourceUri' field");
                return;
            }
            String peerBaseUrl = textOrNull(body, "peerBaseUrl");
            JsonSupport.sendJson(ctx, 200, externalDsDataService.preview(rawUri, peerBaseUrl));
        } catch (DatasourceRenamedException e) {
            sendResourceException(ctx, e, 410);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleLinkExternalDs(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
            datasheetManager.clearRenameRecord("DS", cfg.id());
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
        } catch (DatasourceRenamedException e) {
            sendResourceException(ctx, e, 410);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleUpdateExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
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
            String newId = firstText(body, "newId", "newName");
            if (newId != null && !ExternalDsCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("DS", updated.id(), newId);
                publishDatasourceRenamedEvent(renameRes);
                updated = externalDsCatalog.get(String.valueOf(renameRes.get("bareNewId")));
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
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "DS", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 400);
        }
    }

    private void handleRefreshExternalDs(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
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
        try {
            iamService.requireAdmin();
            if (!externalDsCatalog.unregister(id)) {
                sendMissingOrRenamedError(ctx, "DS", id, 404, "External ds:// datasource not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", id));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListExternalDsTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "ds:" + ExternalDsCatalog.normalizeId(id);
        try {
            List<String> tables = filterReadableTables(normDs, externalDsDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables));
        } catch (Exception e) {
            if (!externalDsCatalog.contains(id) && rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleExternalDsSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        try {
            iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            TableMetadata meta = enrichSchema(externalDsDataService.inspectTable(id, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (Exception e) {
            if (!externalDsCatalog.contains(id) && rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleListExternalDsRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), table, "read");
            QueryResult result = externalDsDataService.listRows(
                    id, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (Exception e) {
            if (!externalDsCatalog.contains(id) && rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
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
            iamService.requireTablePermission("ds:" + ExternalDsCatalog.normalizeId(id), "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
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
            if (!externalDsCatalog.contains(id) && rejectIfDatasourceRenamed(ctx, "DS", id)) {
                return;
            }
            sendResourceException(ctx, e, 502);
        }
    }

    // ==================== Programmatic Datasources (prog:<id>) ====================

    private List<Map<String, Object>> buildProgrammaticSummaries() {
        if (programmaticCatalog == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProgrammaticDatasourceConfig cfg : programmaticCatalog.listConfigs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", cfg.id());
            item.put("datasourceId", cfg.fullDatasourceId());
            item.put("pluginName", cfg.pluginName());
            item.put("runtime", cfg.runtime());
            item.put("gitRepo", cfg.gitRepo());
            item.put("gitCommitHash", cfg.gitCommitHash());
            item.put("configuredReadOnly", cfg.readOnly());
            item.put("description", cfg.description());
            item.put("config", cfg.config());
            boolean ro = cfg.readOnly();
            boolean sq = Boolean.TRUE.equals(cfg.supportsQuery());
            if (programmaticDataService != null) {
                try {
                    ro = programmaticDataService.isReadOnly(cfg.id());
                    sq = programmaticDataService.supportsQuery(cfg.id());
                } catch (Exception ignored) {
                }
            }
            item.put("readOnly", ro);
            item.put("supportsQuery", sq);
            out.add(item);
        }
        return out;
    }

    private void handleListProgrammaticDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("programmaticDatasources", buildProgrammaticSummaries()));
    }

    private void handleRegisterProgrammaticDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            if (programmaticCatalog == null || programmaticDataService == null) {
                JsonSupport.sendError(ctx, 500, "Programmatic datasources are unavailable");
                return;
            }
            ProgrammaticDatasourceConfig cfg = JsonSupport.readBody(ctx, ProgrammaticDatasourceConfig.class);
            programmaticCatalog.register(cfg);
            programmaticDataService.invalidateCache(cfg.id());
            datasheetManager.clearRenameRecord("PROGRAMMATIC", cfg.id());
            datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "registered");
            out.put("id", cfg.id());
            out.put("datasourceId", cfg.fullDatasourceId());
            out.put("pluginName", cfg.pluginName());
            out.put("runtime", cfg.runtime());
            out.put("configuredReadOnly", cfg.readOnly());
            try {
                out.put("tables", programmaticDataService.listTables(cfg.id()));
                out.put("readOnly", programmaticDataService.isReadOnly(cfg.id()));
                out.put("supportsQuery", programmaticDataService.supportsQuery(cfg.id()));
            } catch (Exception e) {
                out.put("tables", List.of());
                out.put("probeError", e.getMessage());
                out.put("readOnly", cfg.readOnly());
                out.put("supportsQuery", Boolean.TRUE.equals(cfg.supportsQuery()));
            }
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGetProgrammaticConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            ProgrammaticDatasourceConfig cfg = programmaticCatalog.get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        }
    }

    private void handleUpdateProgrammaticDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            ProgrammaticDatasourceConfig existing = programmaticCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String pluginName = textOrNull(body, "pluginName") != null
                    ? textOrNull(body, "pluginName")
                    : existing.pluginName();
            String runtime = textOrNull(body, "runtime") != null
                    ? textOrNull(body, "runtime")
                    : existing.runtime();
            String gitRepo = body.has("gitRepo") ? textOrNull(body, "gitRepo") : existing.gitRepo();
            String gitCommitHash = body.has("gitCommitHash")
                    ? textOrNull(body, "gitCommitHash")
                    : existing.gitCommitHash();
            boolean readOnly = body.has("readOnly") && !body.get("readOnly").isNull()
                    ? body.get("readOnly").asBoolean()
                    : existing.readOnly();
            Boolean supportsQuery = body.has("supportsQuery")
                    ? (body.get("supportsQuery").isNull() ? null : body.get("supportsQuery").asBoolean())
                    : existing.supportsQuery();
            String description = body.has("description")
                    ? textOrNull(body, "description")
                    : existing.description();
            Map<String, Object> cfgMap = body.has("config") && body.get("config").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("config"), new TypeReference<>() {})
                    : existing.config();

            ProgrammaticDatasourceConfig updated = new ProgrammaticDatasourceConfig(
                    existing.id(), pluginName, runtime, gitRepo, gitCommitHash,
                    readOnly, supportsQuery, description, cfgMap);
            programmaticCatalog.register(updated);
            programmaticDataService.invalidateCache(updated.id());

            String newId = firstText(body, "newId", "newName");
            if (newId != null && !ProgrammaticDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("PROGRAMMATIC", updated.id(), newId);
                publishDatasourceRenamedEvent(renameRes);
                updated = programmaticCatalog.get(String.valueOf(renameRes.get("bareNewId")));
            }
            datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("pluginName", updated.pluginName());
            out.put("runtime", updated.runtime());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", programmaticDataService.isReadOnly(updated.id()));
            out.put("supportsQuery", programmaticDataService.supportsQuery(updated.id()));
            out.put("description", updated.description());
            out.put("config", updated.config());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterProgrammaticDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            if (!programmaticCatalog.unregister(id)) {
                sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, "Programmatic datasource not found: " + id);
                return;
            }
            programmaticDataService.invalidateCache(id);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", ProgrammaticDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListProgrammaticTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = filterReadableTables(normDs, programmaticDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "tables", tables,
                    "readOnly", programmaticDataService.isReadOnly(id),
                    "supportsQuery", programmaticDataService.supportsQuery(id)));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleProgrammaticSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = enrichSchema(programmaticDataService.inspectTable(id, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleListProgrammaticRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(normDs, table, "read");
            QueryResult result = programmaticDataService.listRows(
                    id, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    private void handleInsertProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteProgrammaticRow(RoutingContext ctx) {
        String dsId = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleQueryProgrammatic(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "prog:" + ProgrammaticDatasourceCatalog.normalizeId(id);
        try {
            iamService.requireTablePermission(normDs, "*", "read");
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String sql = (String) body.get("sql");
            if (sql == null) {
                sql = "";
            }
            @SuppressWarnings("unchecked")
            List<Object> params = (List<Object>) body.getOrDefault("params", List.of());
            QueryResult result = programmaticDataService.executeQuery(id, sql, params.toArray());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "PROGRAMMATIC", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 502);
        }
    }

    // ==================== CSV & Excel File Datasources (file:<id>) ====================

    private List<Map<String, Object>> buildFileSummaries() {
        if (fileCatalog == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (FileDatasourceConfig cfg : fileCatalog.listConfigs()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", cfg.id());
            item.put("datasourceId", cfg.fullDatasourceId());
            item.put("filePath", cfg.filePath());
            item.put("resolvedPath", fileCatalog.resolveFilePath(cfg).toString());
            String fmtName = cfg.effectiveFormat().name();
            try {
                fmtName = fileCatalog.resolveFormat(cfg).name();
            } catch (Exception ignored) {
            }
            item.put("format", fmtName);
            item.put("configuredFormat", cfg.effectiveFormat().name());
            item.put("configuredReadOnly", cfg.readOnly());
            item.put("hasHeader", cfg.effectiveHasHeader());
            item.put("delimiter", cfg.delimiter() == null ? "," : cfg.delimiter());
            item.put("charset", cfg.effectiveCharset().name());
            item.put("primaryKeyColumn", cfg.primaryKeyColumn());
            item.put("tableName", cfg.tableName());
            item.put("sheetName", cfg.sheetName());
            item.put("startRow", cfg.startRow());
            item.put("startColumn", cfg.startColumn());
            item.put("sheetOffsets", cfg.sheetOffsets());
            item.put("txtMode", cfg.effectiveTxtMode());
            item.put("description", cfg.description());
            boolean ro = cfg.readOnly();
            if (fileDataService != null) {
                try {
                    ro = fileDataService.isReadOnly(cfg.id());
                    item.put("tables", fileDataService.listTables(cfg.id()));
                } catch (Exception e) {
                    item.put("tables", List.of());
                    item.put("probeError", e.getMessage());
                }
            }
            item.put("readOnly", ro);
            item.put("supportsQuery", false);
            out.add(item);
        }
        return out;
    }

    private void handleListFileDatasources(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("fileDatasources", buildFileSummaries()));
    }

    private void handleBrowseFiles(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            if (fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            String dir = ctx.request().getParam("dir");
            JsonSupport.sendJson(ctx, 200, fileDataService.browseDirectory(dir));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleProbeFile(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            if (fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            String filePath;
            String rawFormat;
            String contentBase64 = null;
            String uploadedName = null;
            if (HttpMethod.POST.equals(ctx.request().method())) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                filePath = textOrNull(body, "filePath");
                rawFormat = textOrNull(body, "format");
                contentBase64 = textOrNull(body, "contentBase64");
                uploadedName = textOrNull(body, "fileName");
            } else {
                filePath = ctx.request().getParam("filePath");
                rawFormat = ctx.request().getParam("format");
            }
            FileDatasourceFormat format = rawFormat == null || rawFormat.isBlank()
                    ? FileDatasourceFormat.AUTO
                    : FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase());
            JsonSupport.sendJson(ctx, 200, fileDataService.probeFile(filePath, format, contentBase64, uploadedName));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleRegisterFileDatasource(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            if (fileCatalog == null || fileDataService == null) {
                JsonSupport.sendError(ctx, 500, "File datasources are unavailable");
                return;
            }
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String id = firstText(body, "id");
            String filePath = textOrNull(body, "filePath");
            String contentBase64 = textOrNull(body, "contentBase64");
            String uploadedName = textOrNull(body, "fileName");
            String rawFormat = textOrNull(body, "format");
            FileDatasourceFormat format = rawFormat == null
                    ? FileDatasourceFormat.AUTO
                    : FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase());
            if (contentBase64 != null) {
                String fallbackExt = switch (format) {
                    case TXT -> ".txt";
                    case XLS -> ".xls";
                    case XLSX -> ".xlsx";
                    default -> ".csv";
                };
                String targetName = uploadedName != null ? uploadedName : (filePath != null ? filePath : (id + fallbackExt));
                filePath = fileDataService.saveUploadedFile(targetName, contentBase64);
            }
            boolean readOnly = body.path("readOnly").asBoolean(false);
            Boolean hasHeader = body.has("hasHeader") && !body.get("hasHeader").isNull()
                    ? body.get("hasHeader").asBoolean()
                    : Boolean.TRUE;
            String delimiter = body.has("delimiter") && !body.get("delimiter").isNull()
                    ? body.get("delimiter").asText()
                    : null;
            String charset = textOrNull(body, "charset");
            String primaryKeyColumn = textOrNull(body, "primaryKeyColumn");
            String tableName = textOrNull(body, "tableName");
            String description = textOrNull(body, "description");
            boolean createIfMissing = body.path("createIfMissing").asBoolean(false);
            List<String> initialColumns = new ArrayList<>();
            if (body.has("columns") && body.get("columns").isArray()) {
                for (JsonNode colNode : body.get("columns")) {
                    if (colNode != null && !colNode.isNull()) {
                        String c = colNode.asText("").trim();
                        if (!c.isEmpty()) initialColumns.add(c);
                    }
                }
            }
            String sheetName = textOrNull(body, "sheetName");
            Integer startRow = FileDatasourceConfig.parseRowNumber(body.get("startRow"));
            Integer startColumn = FileDatasourceConfig.parseColumnNumber(
                    body.has("startColumn") ? body.get("startColumn") : body.get("startCol"));
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets =
                    FileDatasourceConfig.parseSheetOffsets(body.get("sheetOffsets"));
            String txtMode = textOrNull(body, "txtMode");
            boolean splitSheets = body.path("splitSheets").asBoolean(false);

            if (!splitSheets && sheetName != null && sheetOffsets != null) {
                FileDatasourceConfig.SheetOffset resolvedOffset = new FileDatasourceConfig(
                        id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                        tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description)
                        .effectiveOffsetForSheet(sheetName);
                startRow = resolvedOffset.startRow();
                startColumn = resolvedOffset.startColumn();
                if (!body.has("hasHeader") && resolvedOffset.hasHeader() != null) {
                    hasHeader = resolvedOffset.hasHeader();
                }
                sheetOffsets = null;
            }

            FileDatasourceConfig baseCfg = new FileDatasourceConfig(
                    id, filePath, format, readOnly, hasHeader, delimiter, charset, primaryKeyColumn,
                    tableName, sheetName, startRow, startColumn, sheetOffsets, txtMode, description);
            if (createIfMissing) {
                fileDataService.createFileIfMissing(baseCfg, initialColumns, sheetName);
            }

            FileDatasourceFormat resolvedFmt = fileCatalog.resolveFormat(baseCfg);
            if (splitSheets && resolvedFmt.isExcel()) {
                List<String> sheets = fileDataService.listWorkbookSheets(fileCatalog.resolveFilePath(baseCfg));
                if (sheets.size() > 1) {
                    List<FileDatasourceConfig> toRegister = fileCatalog.buildSplitSheetConfigs(baseCfg, sheets);
                    List<Map<String, Object>> registered = new ArrayList<>(toRegister.size());
                    try {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            fileCatalog.register(tabCfg);
                            List<String> tabTables = fileDataService.listTables(tabCfg.id());
                            datasheetManager.clearRenameRecord("FILE", tabCfg.id());
                            registered.add(buildRegisteredFileResponse(tabCfg, resolvedFmt, tabTables));
                        }
                    } catch (Exception e) {
                        for (FileDatasourceConfig tabCfg : toRegister) {
                            fileCatalog.unregister(tabCfg.id());
                        }
                        throw e;
                    }
                    datasheetManager.persistActive();
                    Map<String, Object> splitOut = new LinkedHashMap<>(registered.getFirst());
                    splitOut.put("splitSheets", true);
                    splitOut.put("fileDatasources", registered);
                    JsonSupport.sendJson(ctx, 201, splitOut);
                    return;
                }
            }

            fileCatalog.register(baseCfg);
            List<String> tables;
            try {
                tables = fileDataService.listTables(baseCfg.id());
            } catch (Exception e) {
                fileCatalog.unregister(baseCfg.id());
                throw e;
            }
            datasheetManager.clearRenameRecord("FILE", baseCfg.id());
            datasheetManager.persistActive();

            JsonSupport.sendJson(ctx, 201, buildRegisteredFileResponse(baseCfg, resolvedFmt, tables));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private Map<String, Object> buildRegisteredFileResponse(
            FileDatasourceConfig cfg,
            FileDatasourceFormat resolvedFmt,
            List<String> tables) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "registered");
        out.put("id", cfg.id());
        out.put("datasourceId", cfg.fullDatasourceId());
        out.put("filePath", cfg.filePath());
        out.put("resolvedPath", fileCatalog.resolveFilePath(cfg).toString());
        out.put("format", resolvedFmt.name());
        out.put("configuredReadOnly", cfg.readOnly());
        out.put("readOnly", fileDataService.isReadOnly(cfg.id()));
        out.put("supportsQuery", false);
        out.put("hasHeader", cfg.effectiveHasHeader());
        out.put("delimiter", cfg.delimiter() == null ? "," : cfg.delimiter());
        out.put("charset", cfg.effectiveCharset().name());
        out.put("primaryKeyColumn", cfg.primaryKeyColumn());
        out.put("tableName", cfg.tableName());
        out.put("sheetName", cfg.sheetName());
        out.put("startRow", cfg.startRow());
        out.put("startColumn", cfg.startColumn());
        out.put("sheetOffsets", cfg.sheetOffsets());
        out.put("txtMode", cfg.effectiveTxtMode());
        out.put("description", cfg.description());
        out.put("tables", tables);
        return out;
    }

    private void handleGetFileConfig(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            FileDatasourceConfig cfg = fileCatalog.get(id);
            JsonSupport.sendJson(ctx, 200, cfg);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        }
    }

    private void handleUpdateFileDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            FileDatasourceConfig existing = fileCatalog.get(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);

            String filePath = textOrNull(body, "filePath") != null ? textOrNull(body, "filePath") : existing.filePath();
            String contentBase64 = textOrNull(body, "contentBase64");
            String uploadedName = textOrNull(body, "fileName");
            if (contentBase64 != null) {
                String targetName = uploadedName != null ? uploadedName : filePath;
                filePath = fileDataService.saveUploadedFile(targetName, contentBase64);
            }
            String rawFormat = textOrNull(body, "format");
            FileDatasourceFormat format = rawFormat != null
                    ? FileDatasourceFormat.valueOf(rawFormat.trim().toUpperCase())
                    : existing.format();
            boolean readOnly = body.has("readOnly") && !body.get("readOnly").isNull()
                    ? body.get("readOnly").asBoolean()
                    : existing.readOnly();
            Boolean hasHeader = body.has("hasHeader") && !body.get("hasHeader").isNull()
                    ? body.get("hasHeader").asBoolean()
                    : existing.hasHeader();
            String delimiter = body.has("delimiter")
                    ? (body.get("delimiter").isNull() || body.get("delimiter").asText().isEmpty() ? null : body.get("delimiter").asText())
                    : existing.delimiter();
            String charset = body.has("charset") ? textOrNull(body, "charset") : existing.charset();
            String primaryKeyColumn = body.has("primaryKeyColumn") ? textOrNull(body, "primaryKeyColumn") : existing.primaryKeyColumn();
            String tableName = body.has("tableName") ? textOrNull(body, "tableName") : existing.tableName();
            String sheetName = body.has("sheetName") ? textOrNull(body, "sheetName") : existing.sheetName();
            Integer startRow = body.has("startRow")
                    ? FileDatasourceConfig.parseRowNumber(body.get("startRow"))
                    : existing.startRow();
            Integer startColumn = body.has("startColumn")
                    ? FileDatasourceConfig.parseColumnNumber(body.get("startColumn"))
                    : (body.has("startCol")
                        ? FileDatasourceConfig.parseColumnNumber(body.get("startCol"))
                        : existing.startColumn());
            Map<String, FileDatasourceConfig.SheetOffset> sheetOffsets = body.has("sheetOffsets")
                    ? FileDatasourceConfig.parseSheetOffsets(body.get("sheetOffsets"))
                    : existing.sheetOffsets();
            String txtMode = body.has("txtMode") ? textOrNull(body, "txtMode") : existing.txtMode();
            String description = body.has("description") ? textOrNull(body, "description") : existing.description();

            FileDatasourceConfig updated = new FileDatasourceConfig(
                    existing.id(), filePath, format, readOnly, hasHeader, delimiter,
                    charset, primaryKeyColumn, tableName, sheetName, startRow, startColumn, sheetOffsets,
                    txtMode, description);
            fileCatalog.register(updated);

            String newId = firstText(body, "newId", "newName");
            if (newId != null && !FileDatasourceCatalog.normalizeId(newId).equals(updated.id())) {
                Map<String, Object> renameRes = datasheetManager.renameDatasource("FILE", updated.id(), newId);
                publishDatasourceRenamedEvent(renameRes);
                updated = fileCatalog.get(String.valueOf(renameRes.get("bareNewId")));
            }
            datasheetManager.persistActive();

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("id", updated.id());
            out.put("datasourceId", updated.fullDatasourceId());
            out.put("filePath", updated.filePath());
            out.put("resolvedPath", fileCatalog.resolveFilePath(updated).toString());
            out.put("format", fileCatalog.resolveFormat(updated).name());
            out.put("configuredReadOnly", updated.readOnly());
            out.put("readOnly", fileDataService.isReadOnly(updated.id()));
            out.put("supportsQuery", false);
            out.put("hasHeader", updated.effectiveHasHeader());
            out.put("delimiter", updated.delimiter() == null ? "," : updated.delimiter());
            out.put("charset", updated.effectiveCharset().name());
            out.put("primaryKeyColumn", updated.primaryKeyColumn());
            out.put("tableName", updated.tableName());
            out.put("sheetName", updated.sheetName());
            out.put("startRow", updated.startRow());
            out.put("startColumn", updated.startColumn());
            out.put("sheetOffsets", updated.sheetOffsets());
            out.put("txtMode", updated.effectiveTxtMode());
            out.put("description", updated.description());
            out.put("tables", fileDataService.listTables(updated.id()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, fileCatalog != null && fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUnregisterFileDatasource(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            if (fileCatalog == null || !fileCatalog.unregister(id)) {
                sendMissingOrRenamedError(ctx, "FILE", id, 404, "File datasource not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "unregistered", "id", FileDatasourceCatalog.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetFileText(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = fileDataService.listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            iamService.requireTablePermission(normDs, table, "read");
            JsonSupport.sendJson(ctx, 200, fileDataService.readRawText(id));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, fileCatalog != null && fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handlePutFileText(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            List<String> tables = fileDataService.listTables(id);
            String table = tables.isEmpty() ? id : tables.getFirst();
            iamService.requireTablePermission(normDs, table, "update");
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String content = body.has("content") && !body.get("content").isNull()
                    ? body.get("content").asText()
                    : "";
            Map<String, Object> result = fileDataService.writeRawText(id, content);
            eventBus.publish("ROW_UPDATED", normDs, table);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, fileCatalog != null && fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleListFileTables(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            FileDatasourceConfig cfg = fileCatalog.get(id);
            List<String> tables = filterReadableTables(normDs, fileDataService.listTables(id));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", normDs,
                    "format", fileCatalog.resolveFormat(cfg).name(),
                    "tables", tables,
                    "readOnly", fileDataService.isReadOnly(id),
                    "supportsQuery", false));
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleFileSchema(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            iamService.requireTablePermission(normDs, table, "read");
            TableMetadata meta = enrichSchema(fileDataService.inspectTable(id, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleAddFileColumn(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String name = firstText(body, "name", "columnName");
            String defaultValue = body.has("defaultValue") && !body.get("defaultValue").isNull()
                    ? body.get("defaultValue").asText()
                    : null;
            TableMetadata updated = enrichSchema(fileDataService.addColumn(id, table, name, defaultValue));
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", normDs, updated.tableName());
            JsonSupport.sendJson(ctx, 201, updated);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, fileCatalog != null && fileCatalog.contains(id) ? 400 : 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFileRows(RoutingContext ctx) {
        String id = ctx.pathParam("id");
        String table = ctx.pathParam("table");
        String normDs = "file:" + FileDatasourceCatalog.normalizeId(id);
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(normDs, table, "read");
            FileDataService.FileRowPage page = fileDataService.listRowsWithKeys(
                    id, table, q.limit(), q.offset(), q.cursor(),
                    q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("columns", page.result().getColumns());
            payload.put("rows", page.result().getRows());
            if (page.result().getPageInfo() != null) {
                payload.put("pageInfo", page.result().getPageInfo());
            }
            if (page.rowKeys() != null) {
                payload.put("rowKeys", page.rowKeys());
            }
            JsonSupport.sendJson(ctx, 200, payload);
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "FILE", id, 404, e.getMessage());
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleInsertFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdateFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFileRow(RoutingContext ctx) {
        String dsId = "file:" + FileDatasourceCatalog.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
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
        if (e instanceof DatasourceRenamedException ren) {
            DatasourceRenameRecord rec = ren.getRenameRecord();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("error", rec.adviceMessage());
            payload.put("code", "DATASOURCE_RENAMED");
            payload.put("kind", rec.kind());
            payload.put("oldId", rec.oldId());
            payload.put("newId", rec.newId());
            payload.put("renamedAt", rec.renamedAt());
            payload.put("advice", "Update your reference from '" + rec.oldId() + "' to '" + rec.newId() + "'.");
            JsonSupport.sendJson(ctx, 410, payload);
            return;
        }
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
            List<String> tables = filterReadableTables(
                    SystemSchemas.SYSTEM_DATASOURCE_ID,
                    provider.listTables(SystemSchemas.SYSTEM_DATASOURCE_ID));
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "datasourceId", SystemSchemas.SYSTEM_DATASOURCE_ID,
                    "sourceKind", provider.sourceKind(),
                    "tables", tables));
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleSystemTableSchema(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        try {
            iamService.requireTablePermission(SystemSchemas.SYSTEM_DATASOURCE_ID, table, "read");
            GridDataProvider provider = providerRegistry.resolve(SystemSchemas.SYSTEM_DATASOURCE_ID);
            TableMetadata meta = enrichSchema(provider.inspectTable(SystemSchemas.SYSTEM_DATASOURCE_ID, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (Exception e) {
            sendResourceException(ctx, e, 500);
        }
    }

    private void handleListSystemRows(RoutingContext ctx) {
        String table = ctx.pathParam("table");
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(SystemSchemas.SYSTEM_DATASOURCE_ID, table, "read");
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
        JsonSupport.sendJson(ctx, 200, enrichSchema(EndpointRegistry.gridSchema()));
    }

    private void handleEndpointsRows(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, endpointRegistry.toGridRows());
    }

    private void handleRegisterEndpoint(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            EndpointDefinition def = JsonSupport.readBody(ctx, EndpointDefinition.class);
            EndpointDefinition saved = endpointRegistry.register(def);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("ENDPOINTS_UPDATED", null, saved.endpointId());
            }
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePatchEndpoint(RoutingContext ctx) {
        String endpointId = ctx.pathParam("endpointId");
        try {
            iamService.requireAdmin();
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
            EndpointDefinition updated = endpointRegistry.patch(endpointId, updates);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("ENDPOINTS_UPDATED", null, updated.endpointId());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "UPDATED", "endpoint", updated));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteEndpoint(RoutingContext ctx) {
        String endpointId = ctx.pathParam("endpointId");
        try {
            iamService.requireAdmin();
            if (!endpointRegistry.remove(endpointId)) {
                JsonSupport.sendError(ctx, 404, "Endpoint not found: " + endpointId);
                return;
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("ENDPOINTS_UPDATED", null, endpointId);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "endpointId", endpointId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleReloadEndpointsManifest(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            iamService.requireAdmin();
            int loaded = manifestLoader.reloadRepo(repo);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("ENDPOINTS_UPDATED", "git:" + repo, null);
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "RELOADED", "repo", repo, "endpointsLoaded", loaded));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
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

        byte[] rawBytes = PayloadCodec.readRawBytes(ctx);
        PayloadCodec.Format reqFormat = PayloadCodec.detectRequestFormat(ctx);
        String rawBody = null;
        Object parsedBody = null;
        if (rawBytes.length > 0) {
            if (reqFormat == PayloadCodec.Format.JSON) {
                rawBody = new String(rawBytes, StandardCharsets.UTF_8);
            }
            try {
                parsedBody = PayloadCodec.decode(reqFormat, rawBytes, Object.class);
                if (rawBody == null) {
                    rawBody = JsonSupport.MAPPER.writeValueAsString(parsedBody);
                }
            } catch (Exception e) {
                if (rawBody == null) {
                    rawBody = new String(rawBytes, StandardCharsets.UTF_8);
                }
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

    // ==================== Logic, Git Artifacts, Workers & Git-as-a-Database ====================

    private void handleListPlugins(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "plugins", logicExecutor.listAvailablePlugins(),
                "pluginDescriptors", logicExecutor.listPluginDescriptors()));
    }

    private void handleListHooks(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("hooks", hookRegistry.listAll()));
    }

    private void handleRegisterHook(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            PluginHook hook = JsonSupport.readBody(ctx, PluginHook.class);
            PluginHook saved = hookRegistry.register(hook);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteHook(RoutingContext ctx) {
        String hookId = ctx.pathParam("hookId");
        try {
            iamService.requireAdmin();
            if (!hookRegistry.remove(hookId)) {
                JsonSupport.sendError(ctx, 404, "Hook not found: " + hookId);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "hookId", hookId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleInvokePlugin(RoutingContext ctx) {
        String pluginName = ctx.pathParam("plugin");
        try {
            iamService.requirePluginPermission(pluginName, "invoke");
            JsonNode rawTree = JsonSupport.readBodyTree(ctx);
            String requestedRuntime = textOrNull(rawTree, "runtime");
            if (requestedRuntime == null) {
                requestedRuntime = ctx.queryParams().get("runtime");
            }
            String gitRepo = textOrNull(rawTree, "gitRepo");
            if (gitRepo == null) {
                gitRepo = ctx.queryParams().get("gitRepo");
            }
            String gitCommitHash = textOrNull(rawTree, "gitCommitHash");
            if (gitCommitHash == null) {
                gitCommitHash = ctx.queryParams().get("gitCommitHash");
            }

            ObjectNode eventNode = rawTree instanceof ObjectNode obj
                    ? obj.deepCopy()
                    : JsonSupport.MAPPER.createObjectNode();
            eventNode.remove("runtime");
            eventNode.remove("gitRepo");
            eventNode.remove("gitCommitHash");
            eventNode.remove("loadWorkers");

            TriggerEvent event = JsonSupport.MAPPER.treeToValue(eventNode, TriggerEvent.class);
            CellContext cellContext = mutationService.createContext(event.getDatasourceId(), event.getTransactionId());
            ActionResponse response;
            if (logicExecutor instanceof CompositeLogicExecutor composite) {
                response = composite.executeWithRuntime(
                        requestedRuntime, gitRepo, gitCommitHash, pluginName, event, cellContext);
            } else {
                response = logicExecutor.execute(pluginName, event, cellContext);
            }
            JsonSupport.sendJson(ctx, 200, response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListArtifacts(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("artifacts", artifactService.listArtifacts()));
    }

    private void handleBuildArtifact(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String gitRepo = body.get("gitRepo") == null ? null : String.valueOf(body.get("gitRepo"));
            String commit = body.get("commitHash") != null
                    ? String.valueOf(body.get("commitHash"))
                    : (body.get("ref") != null ? String.valueOf(body.get("ref")) : "HEAD");
            String runtime = body.get("runtime") == null ? null : String.valueOf(body.get("runtime"));
            boolean loadWorkers = !Boolean.FALSE.equals(body.get("loadWorkers"));

            GitArtifactService.BuiltArtifact artifact = artifactService.buildArtifact(gitRepo, commit, runtime);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "BUILT");
            out.put("artifact", artifact);
            if (loadWorkers && logicExecutor instanceof CompositeLogicExecutor composite) {
                out.put("loadResult", composite.loadBuiltArtifact(artifact, runtime));
            }
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListWorkers(RoutingContext ctx) {
        String runtime = ctx.queryParams().get("runtime");
        List<WorkerPoolRegistry.WorkerNode> nodes = workerPool.listWorkers(runtime);
        List<Map<String, Object>> enriched = nodes.stream().map(n -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", n.id());
            row.put("runtime", n.runtime());
            row.put("baseUrl", n.baseUrl());
            row.put("loadedArtifacts", workerPool.loadedArtifactsFor(n.baseUrl()));
            return row;
        }).toList();
        JsonSupport.sendJson(ctx, 200, Map.of("workers", enriched));
    }

    private void handleRegisterWorker(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String id = body.get("id") == null ? null : String.valueOf(body.get("id"));
            String runtime = body.get("runtime") == null ? "jvm-container" : String.valueOf(body.get("runtime"));
            String baseUrl = body.get("baseUrl") == null ? null : String.valueOf(body.get("baseUrl"));
            WorkerPoolRegistry.WorkerNode saved = workerPool.register(id, runtime, baseUrl);
            JsonSupport.sendJson(ctx, 201, saved);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRemoveWorker(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            String idOrUrl = ctx.queryParams().get("baseUrl");
            if (idOrUrl == null || idOrUrl.isBlank()) {
                String rawId = ctx.pathParam("id");
                idOrUrl = rawId == null ? "" : URLDecoder.decode(rawId, StandardCharsets.UTF_8);
            }
            if (!workerPool.remove(idOrUrl)) {
                JsonSupport.sendError(ctx, 404, "Worker not found: " + idOrUrl);
                return;
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "removed", "worker", idOrUrl));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleListRepos(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repos", gitManager.listRepositories(),
                "virtualTables", GitGridSchemas.virtualTables()));
    }

    private void handleListGitTables(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        if (gitManager.listRepositories().stream().noneMatch(r -> r.equalsIgnoreCase(repo))) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 404, "Unknown Git repository: " + repo);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of(
                "repo", repo,
                "tables", GitGridSchemas.virtualTables()));
    }

    private void handleGitTableSchema(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String table = ctx.pathParam("table");
        try {
            if (gitManager.listRepositories().stream().noneMatch(r -> r.equalsIgnoreCase(repo))) {
                sendMissingOrRenamedError(ctx, "GIT", repo, 404, "Unknown Git repository: " + repo);
                return;
            }
            iamService.requireTablePermission("git:" + repo, table, "read");
            JsonSupport.sendJson(ctx, 200, enrichSchema(GitGridSchemas.schemaFor(repo, table)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        }
    }

    private void handleListCommits(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        int limit = parseIntParam(ctx, "limit", 50);
        try {
            iamService.requireTablePermission("git:" + repo, "commits", "read");
            JsonSupport.sendJson(ctx, 200, gitManager.listCommits(repo, limit));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListBranches(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        try {
            iamService.requireTablePermission("git:" + repo, "branches", "read");
            JsonSupport.sendJson(ctx, 200, gitManager.listBranches(repo));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListFiles(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String ref = ctx.queryParams().get("ref");
        try {
            iamService.requireTablePermission("git:" + repo, "files", "read");
            JsonSupport.sendJson(ctx, 200, gitManager.listFiles(repo, ref));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleUpsertGitFile(RoutingContext ctx) {
        String repo = ctx.pathParam("repo");
        String rawWildcard = ctx.pathParam("*");
        String filePath = URLDecoder.decode(rawWildcard == null ? "" : rawWildcard, StandardCharsets.UTF_8);
        try {
            iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String content = body.get("content") == null ? "" : String.valueOf(body.get("content"));
            String message = body.get("message") == null ? null : String.valueOf(body.get("message"));
            String author = body.get("author") == null ? null : String.valueOf(body.get("author"));
            String email = body.get("email") == null ? null : String.valueOf(body.get("email"));

            String commitHash = gitManager.upsertFileAndCommit(repo, filePath, content, message, author, email);
            if (eventBus != null) {
                eventBus.publish("GIT_COMMIT", "git:" + repo, filePath);
            }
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
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            sendMissingOrRenamedError(ctx, "GIT", repo, 400, e.getMessage());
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
            iamService.requireAdmin();
            CellRegistry.PeerCell peer = JsonSupport.readBody(ctx, CellRegistry.PeerCell.class);
            cellRegistry.register(peer.cellId(), peer.baseUrl());
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, peer);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleCallPeer(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
            String cellUri = (String) body.get("cellUri");
            String function = (String) body.get("function");
            Object payload = body.get("payload");
            CellResponse response = peerClient.invokeFunction(cellUri, function, payload);
            JsonSupport.sendJson(ctx, response.success() ? 200 : response.statusCode(), response);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handlePeerRequest(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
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
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Distributed Transactions (2PC Coordinator & Participant Callbacks) ====================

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
            Map<String, Object> body = JsonSupport.readBodyMap(ctx);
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

    private void handleParticipantPrepare(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.prepareParticipant(txId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantCommit(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.commitParticipant(txId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantRollback(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            JsonSupport.sendJson(ctx, 200, txCoordinator.rollbackParticipant(txId));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleParticipantAbort(RoutingContext ctx) {
        String txId = ctx.pathParam("txId");
        try {
            Map<String, Object> body = readOptionalJsonMap(ctx);
            String reason = body.get("reason") == null ? "Aborted by caller" : String.valueOf(body.get("reason"));
            txCoordinator.abortParticipant(txId, reason);
            JsonSupport.sendJson(ctx, 200, Map.of("txId", txId, "status", "ABORTED"));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Shared Guarded Mutation Helpers ====================

    private void executeGuardedInsert(RoutingContext ctx, String datasourceId, String table) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            iamService.requireTablePermission(datasourceId, table, "insert");
            Map<String, Object> values = JsonSupport.readBodyMap(ctx);
            GuardedMutationService.MutationResult res = mutationService.insertRow(datasourceId, table, values, txId);
            if (!res.approved()) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("status", "REJECTED");
                if (res.rejectedColumn() != null) err.put("column", res.rejectedColumn());
                err.put("reason", res.rejectionReason());
                JsonSupport.sendJson(ctx, 422, err);
                return;
            }
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "APPROVED", "row", res.row()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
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
            iamService.requireTablePermission(datasourceId, table, "update");
            Map<String, Object> updates = JsonSupport.readBodyMap(ctx);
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
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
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
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void executeGuardedDelete(RoutingContext ctx, String datasourceId, String table, String pk) {
        String txId = ctx.request().getHeader("X-Datasheet-Tx");
        try {
            iamService.requireTablePermission(datasourceId, table, "delete");
            GuardedMutationService.MutationResult res = mutationService.deleteRow(datasourceId, table, pk, txId);
            if (res.notFound()) {
                JsonSupport.sendError(ctx, 404, res.rejectionReason());
                return;
            }
            if (!res.approved()) {
                JsonSupport.sendJson(ctx, 422, Map.of("status", "REJECTED", "reason", res.rejectionReason()));
                return;
            }
            if (shouldPersistAfterCatalogMutation(datasourceId)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "APPROVED", "deleted", res.affected()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            int code = (e.getMessage() != null && e.getMessage().toLowerCase().contains("disabled")) ? 409 : 500;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (rejectIfDatasourceIdRenamed(ctx, datasourceId, table)) {
                return;
            }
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
        return JsonSupport.readBodyMap(ctx);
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

    // ==================== Extensible & Shareable Datasheet Types ====================

    private void handleListTypes(RoutingContext ctx) {
        List<DatasheetTypeDefinition> types = typeService != null ? typeService.listAllTypes() : List.of();
        JsonSupport.sendJson(ctx, 200, Map.of("types", types));
    }

    private void handleListSharedTypes(RoutingContext ctx) {
        List<DatasheetTypeDefinition> types = typeService != null ? typeService.listSharedTypes() : List.of();
        JsonSupport.sendJson(ctx, 200, Map.of("cellId", config.cellId(), "types", types));
    }

    private void handleGetType(RoutingContext ctx) {
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        Optional<DatasheetTypeDefinition> def = typeService.findType(name);
        if (def.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Unknown datasheet type: " + name);
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("type", def.get()));
    }

    private void handleRegisterType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            CustomDatasheetTypeConfig cfg = JsonSupport.readBody(ctx, CustomDatasheetTypeConfig.class);
            CustomDatasheetTypeConfig saved = typeService.registerCustomType(cfg);
            datasheetManager.persistActive();
            DatasheetTypeDefinition def = saved.toDefinition(config.cellId());
            eventBus.publish("TYPE_REGISTERED", null, def.name());
            JsonSupport.sendJson(ctx, 201, Map.of("status", "registered", "type", def));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleShareType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean shareable = !body.has("shareable") || body.get("shareable").asBoolean(true);
            CustomDatasheetTypeConfig updated = typeService.setShareable(name, shareable);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "type", updated.toDefinition(config.cellId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            boolean removed = typeService.unregisterCustomType(name);
            if (!removed) {
                JsonSupport.sendError(ctx, 404, "Custom datasheet type not found: " + name);
                return;
            }
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "name", name.trim().toUpperCase()));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDiscoverPeerTypes(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String target = firstText(body, "peerBaseUrl", "baseUrl", "cellId", "peer", "typeUri", "uri");
            if (target == null || target.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Provide 'peerBaseUrl', 'cellId', or 'typeUri'");
                return;
            }
            List<DatasheetTypeDefinition> shared = typeService.discoverPeerSharedTypes(target);
            JsonSupport.sendJson(ctx, 200, Map.of("types", shared));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleLinkRemoteType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String uri = firstText(body, "typeUri", "uri", "sourceUri");
            if (uri == null || uri.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing 'typeUri' field");
                return;
            }
            String peerBaseUrl = firstText(body, "peerBaseUrl", "baseUrl");
            String localName = firstText(body, "localName", "name");
            CustomDatasheetTypeConfig linked = typeService.linkRemoteType(uri, peerBaseUrl, localName);
            datasheetManager.persistActive();
            JsonSupport.sendJson(ctx, 201, Map.of("status", "linked", "type", linked.toDefinition(config.cellId())));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleAssignColumnType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dsId = textOrNull(body, "datasourceId");
            String table = textOrNull(body, "tableName");
            String col = textOrNull(body, "columnName");
            if (dsId == null || table == null || col == null) {
                JsonSupport.sendError(ctx, 400, "Provide datasourceId, tableName, and columnName");
                return;
            }
            String typeName = firstText(body, "typeName", "customType", "name");
            ColumnTypeBinding binding = typeService.assignColumnType(dsId, table, col, typeName);
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "updated",
                    "binding", binding == null ? Map.of() : binding));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleClearColumnType(RoutingContext ctx) {
        iamService.requireAdmin();
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        try {
            String dsId = ctx.queryParams().get("datasourceId");
            String table = ctx.queryParams().get("tableName");
            String col = ctx.queryParams().get("columnName");
            if (dsId == null || table == null || col == null) {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                if (dsId == null) dsId = textOrNull(body, "datasourceId");
                if (table == null) table = textOrNull(body, "tableName");
                if (col == null) col = textOrNull(body, "columnName");
            }
            if (dsId == null || table == null || col == null) {
                JsonSupport.sendError(ctx, 400, "Provide datasourceId, tableName, and columnName");
                return;
            }
            boolean cleared = typeService.clearColumnType(dsId, table, col);
            datasheetManager.persistActive();
            eventBus.publish("SCHEMA_ALTERED", dsId, table);
            JsonSupport.sendJson(ctx, 200, Map.of("status", cleared ? "cleared" : "unchanged"));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleValidateTypeValue(RoutingContext ctx) {
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = readOptionalJsonMap(ctx);
            Object val = Boolean.TRUE.equals(body.get("nullValue")) ? null : body.get("value");
            DatasheetTypeResponse resp = typeService.validateValue(
                    name,
                    val,
                    body.get("datasourceId") == null ? null : String.valueOf(body.get("datasourceId")),
                    body.get("tableName") == null ? null : String.valueOf(body.get("tableName")),
                    body.get("columnName") == null ? null : String.valueOf(body.get("columnName")),
                    Map.of());
            JsonSupport.sendJson(ctx, resp.isValid() ? 200 : 422, resp);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleFormatTypeValue(RoutingContext ctx) {
        if (typeService == null) {
            JsonSupport.sendError(ctx, 503, "DatasheetTypeService unavailable");
            return;
        }
        String name = URLDecoder.decode(ctx.pathParam("name"), StandardCharsets.UTF_8);
        try {
            Map<String, Object> body = readOptionalJsonMap(ctx);
            DatasheetTypeResponse resp = typeService.formatValue(name, body.get("value"));
            JsonSupport.sendJson(ctx, 200, resp);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    // ==================== Forms & Form Datasource Handlers ====================

    private static boolean shouldPersistAfterCatalogMutation(String datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        String trimmed = datasourceId.trim();
        String lower = trimmed.toLowerCase();
        return SystemSchemas.SYSTEM_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || FormSchemas.FORMS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(FormSchemas.FORM_PREFIX)
                || ApplicationSchemas.APPLICATIONS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ApplicationSchemas.APP_PREFIX)
                || ReportSchemas.REPORTS_DATASOURCE_ID.equalsIgnoreCase(trimmed)
                || lower.startsWith(ReportSchemas.REPORT_PREFIX);
    }

    private void handleListForms(RoutingContext ctx) {
        List<FormDefinition> forms = formService != null ? formService.listForms() : List.of();
        JsonSupport.sendJson(ctx, 200, Map.of("forms", forms));
    }

    private void handleGetForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        formService.findForm(id).ifPresentOrElse(
                form -> JsonSupport.sendJson(ctx, 200, form),
                () -> JsonSupport.sendError(ctx, 404, "Form not found: " + id));
    }

    private void handleCreateForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            FormDefinition incoming = JsonSupport.MAPPER.treeToValue(body, FormDefinition.class);
            if (formService.findForm(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + incoming.id());
                return;
            }
            FormDefinition saved = formService.saveForm(incoming);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", saved);
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            FormDefinition existing = formService.getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode obj = body.isObject() ? ((ObjectNode) body.deepCopy()) : JsonSupport.MAPPER.createObjectNode();
            obj.put("id", existing.id());
            FormDefinition incoming = JsonSupport.MAPPER.treeToValue(obj, FormDefinition.class);
            FormDefinition saved = formService.saveForm(incoming);
            String newId = firstText(body, "newId", "newName");
            if (newId != null && !FormDefinition.normalizeId(newId).equals(saved.id())) {
                saved = formService.renameForm(saved.id(), newId);
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "updated");
            out.put("form", saved);
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String title = textOrNull(body, "title");
            FormDefinition duplicated = formService.duplicateForm(sourceId, newId, title);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, duplicated.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", duplicated);
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dsId = textOrNull(body, "datasourceId");
            String tableName = textOrNull(body, "tableName");
            if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Both 'datasourceId' and 'tableName' are required");
                return;
            }
            iamService.requireTablePermission(dsId, tableName, "read");
            GridDataProvider provider = providerRegistry.resolve(dsId);
            String canonicalDs = provider.canonicalizeDatasourceId(dsId);
            TableMetadata schema = enrichSchema(provider.inspectTable(canonicalDs, tableName));
            List<FormWriteTarget> writeTargets = List.of();
            boolean includeTargets = !body.has("includeWriteTargets") || body.get("includeWriteTargets").asBoolean(true);
            if (includeTargets && formViewWriteService != null
                    && DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(canonicalDs)) {
                Map<String, Object> suggested = formViewWriteService.suggestWriteTargetsForView(schema.tableName());
                Object rawTargets = suggested.get("targets");
                if (rawTargets instanceof List<?> list) {
                    writeTargets = list.stream()
                            .filter(FormWriteTarget.class::isInstance)
                            .map(FormWriteTarget.class::cast)
                            .toList();
                    schema = formViewWriteService.mergeWriteTargetMetadata(schema, writeTargets, false);
                }
            }
            String formId = textOrNull(body, "id");
            String title = textOrNull(body, "title");
            String layout = textOrNull(body, "layout");
            boolean save = body.path("save").asBoolean(false);
            boolean overwrite = body.path("overwrite").asBoolean(false);

            FormDefinition generated = formService.generateFromTable(
                    formId, title, canonicalDs, schema.tableName(), schema, layout, writeTargets);
            if (!save) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "generated");
                out.put("form", generated);
                JsonSupport.sendJson(ctx, 200, out);
                return;
            }

            iamService.requireAdmin();
            if (formService.findForm(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Form already exists: " + generated.id());
                return;
            }
            FormDefinition saved = formService.saveForm(generated);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_SAVED", FormSchemas.FORMS_DATASOURCE_ID, saved.id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "created");
            out.put("form", saved);
            JsonSupport.sendJson(ctx, 201, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleFormRelatedTables(RoutingContext ctx) {
        String dsId = ctx.queryParams().get("datasourceId");
        String tableName = ctx.queryParams().get("tableName");
        if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
            JsonSupport.sendError(ctx, 400, "Query parameters 'datasourceId' and 'tableName' are required");
            return;
        }
        if (subformQueryService == null) {
            JsonSupport.sendError(ctx, 503, "SubformQueryService unavailable");
            return;
        }
        try {
            String childDsId = ctx.queryParams().get("childDatasourceId");
            String childTable = ctx.queryParams().get("childTableName");
            JsonSupport.sendJson(ctx, 200, subformQueryService.discoverRelationships(dsId, tableName, childDsId, childTable));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleQuerySubform(RoutingContext ctx) {
        if (subformQueryService == null) {
            JsonSupport.sendError(ctx, 503, "SubformQueryService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String parentFormId = ctx.pathParam("id");
            if (parentFormId == null || parentFormId.isBlank()) {
                parentFormId = textOrNull(body, "parentFormId");
            }
            String parentDsId = textOrNull(body, "parentDatasourceId");
            String parentTable = textOrNull(body, "parentTableName");
            SubformRef subform = (body.has("subform") && body.get("subform").isObject())
                    ? JsonSupport.MAPPER.treeToValue(body.get("subform"), SubformRef.class)
                    : null;
            String subformFormId = firstText(body, "subformFormId", "subformId");
            Integer rowIndex = body.has("rowIndex") && body.get("rowIndex").isNumber()
                    ? body.get("rowIndex").asInt()
                    : null;
            Integer colIndex = body.has("columnIndex") && body.get("columnIndex").isNumber()
                    ? body.get("columnIndex").asInt()
                    : null;
            Map<String, Object> parentValues = (body.has("parentValues") && body.get("parentValues").isObject())
                    ? JsonSupport.MAPPER.convertValue(body.get("parentValues"), new TypeReference<>() {})
                    : Map.of();
            boolean isNewParent = body.path("isNewParent").asBoolean(false);
            int limit = body.has("limit") && body.get("limit").isNumber() ? body.get("limit").asInt(200) : 200;
            int offset = body.has("offset") && body.get("offset").isNumber() ? body.get("offset").asInt(0) : 0;

            SubformQueryService.QuerySubformRequest req = new SubformQueryService.QuerySubformRequest(
                    parentFormId, parentDsId, parentTable, subform, subformFormId,
                    rowIndex, colIndex, parentValues, isNewParent, limit, offset);
            JsonSupport.sendJson(ctx, 200, subformQueryService.querySubformRows(req));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            Throwable root = e.getCause() != null ? e.getCause() : e;
            JsonSupport.sendError(ctx, 400, root.getMessage());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenameForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            FormDefinition renamed = formService.renameForm(oldId, newId);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_RENAMED", FormSchemas.FORMS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", FormDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "form", renamed));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteForm(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        boolean force = "true".equalsIgnoreCase(ctx.queryParams().get("force"));
        try {
            iamService.requireAdmin();
            if (!formService.deleteForm(id, force)) {
                JsonSupport.sendError(ctx, 404, "Form not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("FORM_DELETED", FormSchemas.FORMS_DATASOURCE_ID, FormDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", FormDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        }
    }

    private void handleListFormCatalogTables(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", FormSchemas.catalogTables()));
    }

    private void handleFormCatalogSchema(RoutingContext ctx) {
        handleFormDatasourceSchema(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListFormCatalogRows(RoutingContext ctx) {
        handleListFormDatasourceRows(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertFormCatalogRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateFormCatalogRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteFormCatalogRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, FormSchemas.FORMS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerFormTables(RoutingContext ctx) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        try {
            JsonSupport.sendJson(ctx, 200, Map.of("tables", formService.listTables(dsId)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerFormSchema(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleFormDatasourceSchema(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleListPerFormRows(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        handleListFormDatasourceRows(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerFormRow(RoutingContext ctx) {
        String dsId = FormSchemas.FORM_PREFIX + FormDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleFormDatasourceSchema(RoutingContext ctx, String dsId, String table) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        try {
            iamService.requireTablePermission(dsId, table, "read");
            TableMetadata meta = enrichSchema(formService.inspectTable(dsId, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormDatasourceRows(RoutingContext ctx, String dsId, String table) {
        if (formService == null) {
            JsonSupport.sendError(ctx, 503, "FormService unavailable");
            return;
        }
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(dsId, table, "read");
            QueryResult result = formService.listRows(
                    dsId, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleListFormCodeBehindPlugins(RoutingContext ctx) {
        if (formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("plugins", formCodeBehindService.listAvailableFormPlugins()));
    }

    private void handleSuggestFormViewWriteTargets(RoutingContext ctx) {
        if (formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String viewId = ctx.queryParams().get("viewId");
        if (viewId == null || viewId.isBlank()) {
            viewId = ctx.queryParams().get("tableName");
        }
        if (viewId == null || viewId.isBlank()) {
            JsonSupport.sendError(ctx, 400, "Query parameter 'viewId' or 'tableName' is required");
            return;
        }
        try {
            iamService.requireTablePermission(DerivedDatasourceConfig.DATASOURCE_ID, viewId, "read");
            JsonSupport.sendJson(ctx, 200, formViewWriteService.suggestWriteTargetsForView(viewId));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown view") ? 404 : 400;
            sendMissingOrRenamedError(ctx, "VIEW", viewId, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleGetFormResolvedSchema(RoutingContext ctx) {
        if (formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormDefinition form = formService.getForm(id);
            if (form.datasourceId() != null && form.tableName() != null) {
                iamService.requireTablePermission(form.datasourceId(), form.tableName(), "read");
            }
            TableMetadata schema = formViewWriteService.resolveEffectiveFormSchema(id, extractViewParamValues(ctx));
            if (schema == null) {
                JsonSupport.sendJson(ctx, 200, Map.of("unbound", true, "columns", List.of(), "lookups", List.of()));
                return;
            }
            JsonSupport.sendJson(ctx, 200, enrichSchema(schema));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDispatchFormEvent(RoutingContext ctx) {
        if (formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormEventRequest req = ctx.body() != null && !ctx.body().isEmpty()
                    ? JsonSupport.MAPPER.treeToValue(JsonSupport.readBodyTree(ctx), FormEventRequest.class)
                    : FormEventRequest.builder().build();
            FormEventResponse resp = formCodeBehindService.dispatchEvent(id, req);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDescribeFormCodeBehind(RoutingContext ctx) {
        if (formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormDefinition form = formService.getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            var cb = form.codeBehind();
            String pluginName = firstText(body, "pluginName");
            if (pluginName == null && cb != null) pluginName = cb.pluginName();
            String runtime = firstText(body, "runtime");
            if (runtime == null && cb != null) runtime = cb.runtime();
            String gitRepo = firstText(body, "gitRepo");
            if (gitRepo == null && cb != null) gitRepo = cb.gitRepo();
            String gitCommit = firstText(body, "gitCommitHash");
            if (gitCommit == null && cb != null) gitCommit = cb.gitCommitHash();
            FormEventResponse resp = formCodeBehindService.describePlugin(pluginName, runtime, gitRepo, gitCommit);
            JsonSupport.sendJson(ctx, resp.isSuccess() ? 200 : resp.getStatusCode(), resp);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleScaffoldFormCodeBehind(RoutingContext ctx) {
        if (formCodeBehindService == null) {
            JsonSupport.sendError(ctx, 503, "FormCodeBehindService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            FormDefinition form = formService.getForm(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String language = textOrNull(body, "language");
            String pluginName = textOrNull(body, "pluginName");
            String gitRepo = textOrNull(body, "gitRepo");
            String filePath = textOrNull(body, "filePath");
            boolean commitToGit = body.path("commitToGit").asBoolean(false);
            boolean buildArtifact = body.path("buildArtifact").asBoolean(false);
            Map<String, Object> result = formCodeBehindService.scaffoldCodeBehind(
                    form, language, pluginName, gitRepo, filePath, commitToGit, buildArtifact);
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleSaveFormRecord(RoutingContext ctx) {
        if (formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean isNew = body.path("isNewRecord").asBoolean(false);
            Map<String, Object> values = body.has("values") && body.get("values").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("values"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> originalValues = body.has("originalValues") && body.get("originalValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("originalValues"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> viewParams = extractParamValuesFromJson(body);
            if (viewParams.isEmpty() && body.has("viewParams") && body.get("viewParams").isObject()) {
                viewParams = JsonSupport.MAPPER.convertValue(body.get("viewParams"), new TypeReference<>() {});
            }
            Map<String, List<Map<String, Object>>> subforms = body.has("subforms") && body.get("subforms").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("subforms"), new TypeReference<>() {})
                    : Map.of();
            String pk = textOrNull(body, "primaryKey");
            String txId = firstText(body, "transactionId", "txId");
            if (txId == null) txId = ctx.request().getHeader("X-Datasheet-Tx");
            Map<String, Object> result = formViewWriteService.saveRecord(
                    id, isNew, values, originalValues, pk, viewParams, subforms, txId);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && formService.findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, status, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeleteFormRecord(RoutingContext ctx) {
        if (formViewWriteService == null) {
            JsonSupport.sendError(ctx, 503, "FormViewWriteService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            Map<String, Object> values = body.has("values") && body.get("values").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("values"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> originalValues = body.has("originalValues") && body.get("originalValues").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("originalValues"), new TypeReference<>() {})
                    : Map.of();
            Map<String, Object> viewParams = extractParamValuesFromJson(body);
            if (viewParams.isEmpty() && body.has("viewParams") && body.get("viewParams").isObject()) {
                viewParams = JsonSupport.MAPPER.convertValue(body.get("viewParams"), new TypeReference<>() {});
            }
            Map<String, List<Map<String, Object>>> subforms = body.has("subforms") && body.get("subforms").isObject()
                    ? JsonSupport.MAPPER.convertValue(body.get("subforms"), new TypeReference<>() {})
                    : Map.of();
            String pk = textOrNull(body, "primaryKey");
            String txId = firstText(body, "transactionId", "txId");
            if (txId == null) txId = ctx.request().getHeader("X-Datasheet-Tx");
            Map<String, Object> result = formViewWriteService.deleteRecord(
                    id, values, originalValues, pk, viewParams, subforms, txId);
            int status = result.get("httpStatus") instanceof Number n ? n.intValue() : 200;
            if (status == 200 && formService.findForm(id)
                    .map(f -> DerivedDatasourceConfig.DATASOURCE_ID.equalsIgnoreCase(f.datasourceId())).orElse(false)) {
                datasheetManager.persistActive();
            }
            JsonSupport.sendJson(ctx, status, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown form") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    // ==================== Standalone Mode Guard & HTML Shell ====================

    private void serveAppPlayerHtml(RoutingContext ctx) {
        String resourcePath = "webroot/app.html";
        try (var in = CellRouter.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                JsonSupport.sendError(ctx, 404, "Web resource not found: " + resourcePath);
                return;
            }
            String html = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            boolean rootScope = config.standaloneAppId() != null;
            String targetAppId = rootScope ? config.standaloneAppId() : ctx.pathParam("appId");
            if (!rootScope && (targetAppId == null || targetAppId.isBlank())) {
                targetAppId = ctx.queryParams().get("app");
            }
            if (applicationService != null && targetAppId != null && !targetAppId.isBlank()) {
                Optional<ApplicationDefinition> appOpt = applicationService.findApplication(targetAppId);
                if (appOpt.isPresent()) {
                    html = PwaSupport.injectAppShellMetadata(html, appOpt.get(), rootScope);
                }
            }
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "text/html; charset=utf-8")
                    .putHeader("Cache-Control", "no-cache, no-store, must-revalidate")
                    .end(Buffer.buffer(html.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed serving web resource: " + e.getMessage());
        }
    }

    // ==================== PWA Manifests, Service Workers & Public Icons ====================

    private void handleRootWebAppManifest(RoutingContext ctx) {
        try {
            if (config.standaloneAppId() != null) {
                Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, config.standaloneAppId());
                if (appOpt.isEmpty()) {
                    return;
                }
                ApplicationDefinition app = appOpt.get();
                ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);
                boolean includeShortcuts = isOptionallyAuthenticatedForManifest(ctx);
                sendManifestJson(ctx, PwaSupport.buildApplicationManifest(app, resolved, true, includeShortcuts));
                return;
            }
            sendManifestJson(ctx, PwaSupport.buildDatasheetManifest());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating web app manifest: " + e.getMessage());
        }
    }

    private void handleRootServiceWorker(RoutingContext ctx) {
        try {
            String script;
            if (config.standaloneAppId() != null) {
                Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, config.standaloneAppId());
                if (appOpt.isEmpty()) {
                    return;
                }
                script = PwaSupport.buildApplicationServiceWorker(appOpt.get(), true, EngineVersion.versionString());
            } else {
                script = PwaSupport.buildWorkbenchServiceWorker(EngineVersion.versionString());
            }
            sendServiceWorkerJs(ctx, script, "/");
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating service worker: " + e.getMessage());
        }
    }

    private void handleAppWebAppManifest(RoutingContext ctx) {
        try {
            String appId = ctx.pathParam("appId");
            Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, appId);
            if (appOpt.isEmpty()) {
                return;
            }
            ApplicationDefinition app = appOpt.get();
            boolean rootScope = config.standaloneAppId() != null;
            ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);
            boolean includeShortcuts = isOptionallyAuthenticatedForManifest(ctx);
            sendManifestJson(ctx, PwaSupport.buildApplicationManifest(app, resolved, rootScope, includeShortcuts));
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating application manifest: " + e.getMessage());
        }
    }

    private void handleAppServiceWorker(RoutingContext ctx) {
        try {
            String appId = ctx.pathParam("appId");
            Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, appId);
            if (appOpt.isEmpty()) {
                return;
            }
            ApplicationDefinition app = appOpt.get();
            boolean rootScope = config.standaloneAppId() != null;
            String scope = rootScope
                    ? "/"
                    : "/apps/" + URLEncoder.encode(app.id(), StandardCharsets.UTF_8).replace("+", "%20");
            String script = PwaSupport.buildApplicationServiceWorker(app, rootScope, EngineVersion.versionString());
            sendServiceWorkerJs(ctx, script, scope);
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, "Failed generating application service worker: " + e.getMessage());
        }
    }

    private void handleGetPublicAppSvgIcon(RoutingContext ctx) {
        String appId = ctx.pathParam("appId");
        Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, appId);
        if (appOpt.isEmpty()) {
            return;
        }
        ApplicationDefinition app = appOpt.get();
        byte[] svgBytes = null;
        String etag = "\"" + PwaSupport.iconVersionToken(app) + "-svg\"";
        if (app.hasIcon()) {
            try {
                ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(app.icon());
                if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(parsed.mimeType())) {
                    svgBytes = parsed.bytes();
                }
            } catch (IllegalArgumentException ignored) {
                // Fall back to default Datasheet SVG logo
            }
        }
        if (svgBytes == null) {
            svgBytes = loadWebResourceBytes("webroot/logo.svg");
        }
        if (svgBytes == null || svgBytes.length == 0) {
            JsonSupport.sendError(ctx, 404, "SVG logo resource not found");
            return;
        }
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", ApplicationIconSupport.MIME_SVG)
                .putHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'")
                .putHeader("X-Content-Type-Options", "nosniff")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("ETag", etag)
                .end(Buffer.buffer(svgBytes));
    }

    private void handleGetPublicAppPwaIcon(RoutingContext ctx) {
        String appId = ctx.pathParam("appId");
        String fileName = Optional.ofNullable(ctx.pathParam("fileName")).orElse("").trim();
        int size;
        boolean maskable;
        String fallbackResource;
        switch (fileName) {
            case "icon-180.png" -> {
                size = 180;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-180.png";
            }
            case "icon-192.png" -> {
                size = 192;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-192.png";
            }
            case "icon-512.png" -> {
                size = 512;
                maskable = false;
                fallbackResource = "webroot/icons/datasheet-icon-512.png";
            }
            case "icon-maskable-192.png" -> {
                size = 192;
                maskable = true;
                fallbackResource = "webroot/icons/datasheet-icon-maskable-192.png";
            }
            case "icon-maskable-512.png" -> {
                size = 512;
                maskable = true;
                fallbackResource = "webroot/icons/datasheet-icon-maskable-512.png";
            }
            default -> {
                JsonSupport.sendError(ctx, 404, "Unknown PWA icon asset: " + fileName);
                return;
            }
        }
        Optional<ApplicationDefinition> appOpt = resolvePublicApp(ctx, appId);
        if (appOpt.isEmpty()) {
            return;
        }
        ApplicationDefinition app = appOpt.get();
        byte[] defaultBytes = loadWebResourceBytes(fallbackResource);
        byte[] pngBytes = ApplicationIconSupport.rasterizeAppIconForPwa(app, size, maskable, defaultBytes);
        String etag = "\"" + PwaSupport.iconVersionToken(app) + "-" + fileName + "\"";
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", ApplicationIconSupport.MIME_PNG)
                .putHeader("X-Content-Type-Options", "nosniff")
                .putHeader("Cache-Control", "no-cache")
                .putHeader("ETag", etag)
                .end(Buffer.buffer(pngBytes));
    }

    private Optional<ApplicationDefinition> resolvePublicApp(RoutingContext ctx, String requestedAppId) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return Optional.empty();
        }
        String standaloneAppId = config.standaloneAppId();
        if (standaloneAppId != null) {
            if (requestedAppId == null
                    || !ApplicationDefinition.normalizeId(requestedAppId).equalsIgnoreCase(standaloneAppId)) {
                JsonSupport.sendError(ctx, 404, "Application not found in standalone mode: " + requestedAppId);
                return Optional.empty();
            }
            Optional<ApplicationDefinition> found = applicationService.findApplication(standaloneAppId);
            if (found.isEmpty()) {
                JsonSupport.sendError(ctx, 404, "Standalone application not found: " + standaloneAppId);
            }
            return found;
        }
        Optional<ApplicationDefinition> found = applicationService.findApplication(requestedAppId);
        if (found.isEmpty()) {
            JsonSupport.sendError(ctx, 404, "Application not found: " + requestedAppId);
        }
        return found;
    }

    private boolean isOptionallyAuthenticatedForManifest(RoutingContext ctx) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return true;
        }
        String token = extractBearerToken(ctx);
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            iamService.authenticate(token);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void sendManifestJson(RoutingContext ctx, Map<String, Object> manifest) throws IOException {
        byte[] bytes = JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/manifest+json; charset=utf-8")
                .putHeader("Cache-Control", "no-cache")
                .end(Buffer.buffer(bytes));
    }

    private static void sendServiceWorkerJs(RoutingContext ctx, String script, String scope) {
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/javascript; charset=utf-8")
                .putHeader("Cache-Control", "no-cache, no-store, must-revalidate")
                .putHeader("Service-Worker-Allowed", scope)
                .end(script);
    }

    private static boolean isStaticWebrootAsset(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.isBlank() || normalizedPath.contains("..")) {
            return false;
        }
        String path = normalizedPath.startsWith("/") ? normalizedPath : "/" + normalizedPath;
        if ("/".equals(path) || "/index.html".equalsIgnoreCase(path) || "/app.html".equalsIgnoreCase(path)) {
            return false;
        }
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        for (String ext : List.of(
                ".js", ".mjs", ".css", ".map", ".svg", ".png", ".ico",
                ".jpg", ".jpeg", ".webp", ".gif", ".woff", ".woff2")) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        int lastSlash = path.lastIndexOf('/');
        int lastDot = path.lastIndexOf('.');
        return lastDot > lastSlash && CellRouter.class.getClassLoader().getResource("webroot" + path) != null;
    }

    private static byte[] loadWebResourceBytes(String resourcePath) {
        try (InputStream in = CellRouter.class.getClassLoader().getResourceAsStream(resourcePath)) {
            return in != null ? in.readAllBytes() : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private void enforceStandaloneMode(RoutingContext ctx) {
        String standaloneAppId = config.standaloneAppId();
        if (standaloneAppId == null || standaloneAppId.isBlank()) {
            ctx.next();
            return;
        }
        String rawPath = ctx.normalizedPath();
        String path = rawPath == null ? "/" : rawPath;
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (isStandaloneApiAllowed(path, ctx.request().method(), standaloneAppId)) {
            ctx.next();
            return;
        }
        JsonSupport.sendJson(ctx, 403, Map.of(
                "error", "Operation not permitted in standalone application mode",
                "code", "STANDALONE_APP_MODE",
                "standaloneAppId", standaloneAppId));
    }

    private boolean isStandaloneApiAllowed(String path, HttpMethod method, String standaloneAppId) {
        String[] segs = java.util.Arrays.stream(path.split("/"))
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        if (segs.length < 3 || !"api".equalsIgnoreCase(segs[0]) || !"v1".equalsIgnoreCase(segs[1])) {
            return false;
        }
        boolean isGet = HttpMethod.GET.equals(method);
        boolean isHead = HttpMethod.HEAD.equals(method);
        boolean isPost = HttpMethod.POST.equals(method);
        boolean ro = isStandaloneAppReadOnly(standaloneAppId);

        String area = segs[2].toLowerCase();
        return switch (area) {
            case "health", "heartbeat", "version" -> segs.length == 3 && (isGet || isHead);
            case "frontend" -> segs.length == 4 && isPost
                    && ("open".equalsIgnoreCase(segs[3]) || "close".equalsIgnoreCase(segs[3]));
            case "iam" -> segs.length == 4 && isGet
                    && ("status".equalsIgnoreCase(segs[3]) || "whoami".equalsIgnoreCase(segs[3]));
            case "stream" -> segs.length == 4 && isGet && "events".equalsIgnoreCase(segs[3]);
            case "ws" -> segs.length == 4 && isGet && "grid".equalsIgnoreCase(segs[3]);
            case "applications" -> {
                if (segs.length == 4 && isGet && "standalone".equalsIgnoreCase(segs[3])) {
                    yield true;
                }
                if (segs.length == 5 && isGet && ("runtime".equalsIgnoreCase(segs[4]) || "icon".equalsIgnoreCase(segs[4]))) {
                    yield ApplicationDefinition.normalizeId(urlDecode(segs[3])).equalsIgnoreCase(standaloneAppId);
                }
                if (isGet && segs.length >= 4 && "tables".equalsIgnoreCase(segs[3])) {
                    yield true;
                }
                yield isGet && segs.length >= 5 && "tables".equalsIgnoreCase(segs[4])
                        && ApplicationDefinition.normalizeId(urlDecode(segs[3])).equalsIgnoreCase(standaloneAppId);
            }
            case "forms" -> {
                if (segs.length == 5 && isPost && "subforms".equalsIgnoreCase(segs[3]) && "query".equalsIgnoreCase(segs[4])) {
                    yield true;
                }
                if (segs.length < 4) {
                    yield false;
                }
                String formIdSeg = urlDecode(segs[3]);
                if ("tables".equalsIgnoreCase(formIdSeg)
                        || "related-tables".equalsIgnoreCase(formIdSeg)
                        || "view-write-targets".equalsIgnoreCase(formIdSeg)
                        || "generate".equalsIgnoreCase(formIdSeg)
                        || "code-behind".equalsIgnoreCase(formIdSeg)
                        || "subforms".equalsIgnoreCase(formIdSeg)) {
                    yield false;
                }
                if (!isFormAllowedInStandalone(standaloneAppId, formIdSeg)) {
                    yield false;
                }
                if (segs.length == 4) {
                    yield isGet;
                }
                if (segs.length == 5) {
                    if (isGet && "resolved-schema".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield isPost && "events".equalsIgnoreCase(segs[4]);
                }
                if (segs.length == 6 && isPost) {
                    if ("subforms".equalsIgnoreCase(segs[4]) && "query".equalsIgnoreCase(segs[5])) {
                        yield true;
                    }
                    if (!ro && "records".equalsIgnoreCase(segs[4])
                            && ("save".equalsIgnoreCase(segs[5]) || "delete".equalsIgnoreCase(segs[5]))) {
                        yield true;
                    }
                }
                yield false;
            }
            case "reports" -> {
                if (segs.length < 4) {
                    yield false;
                }
                String reportIdSeg = urlDecode(segs[3]);
                if ("tables".equalsIgnoreCase(reportIdSeg)
                        || "generate".equalsIgnoreCase(reportIdSeg)
                        || "preview".equalsIgnoreCase(reportIdSeg)
                        || "render".equalsIgnoreCase(reportIdSeg)) {
                    yield false;
                }
                if (!isReportAllowedInStandalone(standaloneAppId, reportIdSeg)) {
                    yield false;
                }
                if (segs.length == 4) {
                    yield isGet;
                }
                if (segs.length == 5) {
                    if (isPost && "preview".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield (isGet || isPost) && "render".equalsIgnoreCase(segs[4]);
                }
                yield segs.length == 6 && isGet && "charts".equalsIgnoreCase(segs[4]);
            }
            case "lookups" -> segs.length == 4 && "options".equalsIgnoreCase(segs[3]) && (isGet || isPost);
            case "types" -> segs.length == 5 && isPost
                    && ("validate".equalsIgnoreCase(segs[4]) || "format".equalsIgnoreCase(segs[4]));
            case "views" -> {
                if (segs.length == 5) {
                    if (isGet && ("schema".equalsIgnoreCase(segs[4]) || "rows".equalsIgnoreCase(segs[4]))) {
                        yield true;
                    }
                    if (isPost && "invoke".equalsIgnoreCase(segs[4])) {
                        yield true;
                    }
                    yield !ro && isPost && "rows".equalsIgnoreCase(segs[4]);
                }
                yield segs.length == 6 && "rows".equalsIgnoreCase(segs[4]) && isBoundRowAccessAllowed(method, ro);
            }
            case "datasources", "ds", "programmatic", "files" ->
                    isBoundTableRouteAllowed(segs, "tables", method, ro);
            case "rest" ->
                    isBoundTableRouteAllowed(segs, "resources", method, ro);
            default -> false;
        };
    }

    private static boolean isBoundTableRouteAllowed(String[] segs, String containerSeg, HttpMethod method, boolean ro) {
        if (segs.length < 7 || !containerSeg.equalsIgnoreCase(segs[4])) {
            return false;
        }
        String leaf = segs[6].toLowerCase();
        if (segs.length == 7) {
            if (HttpMethod.GET.equals(method)) {
                return "schema".equals(leaf) || "rows".equals(leaf);
            }
            return !ro && HttpMethod.POST.equals(method) && "rows".equals(leaf);
        }
        return segs.length == 8 && "rows".equals(leaf) && isBoundRowAccessAllowed(method, ro);
    }

    private static boolean isBoundRowAccessAllowed(HttpMethod method, boolean ro) {
        if (HttpMethod.GET.equals(method)) {
            return true;
        }
        return !ro && (HttpMethod.PATCH.equals(method) || HttpMethod.PUT.equals(method) || HttpMethod.DELETE.equals(method));
    }

    private boolean isStandaloneAppReadOnly(String appId) {
        if (applicationCatalog == null) {
            return false;
        }
        return applicationCatalog.find(appId).map(ApplicationDefinition::isReadOnly).orElse(false);
    }

    private boolean isFormAllowedInStandalone(String appId, String requestedFormId) {
        if (applicationService == null || applicationCatalog == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = applicationCatalog.find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String norm = FormDefinition.normalizeId(requestedFormId);
        ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(appOpt.get());
        return resolved.allowedFormIds().stream().anyMatch(f -> f.equalsIgnoreCase(norm));
    }

    private boolean isReportAllowedInStandalone(String appId, String requestedReportId) {
        if (applicationService == null || applicationCatalog == null) {
            return false;
        }
        Optional<ApplicationDefinition> appOpt = applicationCatalog.find(appId);
        if (appOpt.isEmpty()) {
            return false;
        }
        String norm = ReportDefinition.normalizeId(requestedReportId);
        ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(appOpt.get());
        return resolved.allowedReportIds().stream().anyMatch(r -> r.equalsIgnoreCase(norm));
    }

    private static String urlDecode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    // ==================== Standalone & Deployable Applications ====================

    private List<Map<String, Object>> buildApplicationSummaries() {
        if (applicationService == null) {
            return List.of();
        }
        return applicationService.listApplications().stream()
                .map(this::toApplicationSummary)
                .toList();
    }

    private Map<String, Object> toApplicationSummary(ApplicationDefinition app) {
        Map<String, Object> item = JsonSupport.MAPPER.convertValue(app, new TypeReference<>() {});
        item.put("launchPath", "/apps/" + app.id());
        item.put("manifestPath", "/apps/" + app.id() + "/manifest.webmanifest");
        item.put("serviceWorkerPath", "/apps/" + app.id() + "/sw.js");
        item.put("uri", CellUri.forApp(config.cellId(), app.id()).toString());
        item.put("hasIcon", app.hasIcon());
        item.put("iconUrl", app.hasIcon()
                ? "/api/v1/applications/" + app.id() + "/icon?v=" + ApplicationIconSupport.shortHash(app.icon())
                : null);
        item.put("versionBumpMode", app.effectiveVersionBumpMode());
        item.put("lastReleasedVersion", app.lastReleasedVersion());
        item.put("releaseCount", app.releases().size());
        item.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
        return item;
    }

    private void handleListApplications(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("applications", buildApplicationSummaries()));
    }

    private void handleGetStandaloneApplication(RoutingContext ctx) {
        if (config.standaloneAppId() == null) {
            JsonSupport.sendJson(ctx, 200, Map.of("standaloneMode", false));
            return;
        }
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        try {
            ApplicationDefinition app = applicationService.getApplication(config.standaloneAppId());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("standaloneMode", true);
            out.put("standaloneAppId", app.id());
            out.put("application", toApplicationSummary(app));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleGetApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        applicationService.findApplication(id).ifPresentOrElse(
                app -> JsonSupport.sendJson(ctx, 200, toApplicationSummary(app)),
                () -> JsonSupport.sendError(ctx, 404, "Application not found: " + id));
    }

    private void handleCreateApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(body, ApplicationDefinition.class);
            if (applicationService.findApplication(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Application already exists: " + incoming.id());
                return;
            }
            ApplicationDefinition saved = applicationService.saveApplication(incoming);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, saved.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "application", toApplicationSummary(saved)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            ApplicationDefinition existing = applicationService.getApplication(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode merged = JsonSupport.MAPPER.valueToTree(existing);
            if (body.isObject()) {
                for (Map.Entry<String, JsonNode> entry : body.properties()) {
                    if (!"newId".equals(entry.getKey()) && !"newName".equals(entry.getKey())) {
                        merged.set(entry.getKey(), entry.getValue());
                    }
                }
            }
            merged.put("id", existing.id());
            ApplicationDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ApplicationDefinition.class);
            ApplicationDefinition saved = applicationService.saveApplication(incoming);
            String newId = firstText(body, "newId");
            if (newId != null && !ApplicationDefinition.normalizeId(newId).equals(saved.id())) {
                saved = applicationService.renameApplication(saved.id(), newId);
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, saved.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "application", toApplicationSummary(saved)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleRenameApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            ApplicationDefinition renamed = applicationService.renameApplication(oldId, newId);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_RENAMED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", ApplicationDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "application", toApplicationSummary(renamed)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String newName = firstText(body, "name", "newName");
            ApplicationDefinition duplicated = applicationService.duplicateApplication(sourceId, newId, newName);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, duplicated.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "application", toApplicationSummary(duplicated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            if (!applicationService.deleteApplication(id)) {
                JsonSupport.sendError(ctx, 404, "Application not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_DELETED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ApplicationDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", ApplicationDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleGetAppIcon(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ApplicationDefinition app = applicationService.getApplication(id);
            String effectiveUri = app.icon();
            if (effectiveUri == null && "auto".equalsIgnoreCase(ctx.queryParams().get("fallback"))) {
                effectiveUri = ApplicationIconSupport.generateIcon(
                        app.id(), app.name(), app.description(), null).dataUri();
            }
            if (effectiveUri == null || effectiveUri.isBlank()) {
                JsonSupport.sendError(ctx, 404, "Application '" + app.id() + "' has no icon");
                return;
            }
            ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(effectiveUri);
            String format = Optional.ofNullable(ctx.queryParams().get("format")).orElse("").trim().toLowerCase();
            byte[] outBytes;
            String outMime;
            String etagSuffix;
            if ("png".equals(format)) {
                int size = ApplicationIconSupport.DEFAULT_PNG_SIZE;
                String rawSize = ctx.queryParams().get("size");
                if (rawSize != null && !rawSize.isBlank()) {
                    try {
                        size = Integer.parseInt(rawSize.trim());
                    } catch (NumberFormatException e) {
                        JsonSupport.sendError(ctx, 400, "Invalid icon PNG size: " + rawSize);
                        return;
                    }
                }
                int clamped = Math.clamp(size, 16, 1024);
                Optional<byte[]> pngOpt = ApplicationIconSupport.rasterizeToPng(effectiveUri, clamped);
                if (pngOpt.isEmpty()) {
                    JsonSupport.sendError(ctx, 400,
                            "Unable to convert stored icon format (" + parsed.mimeType() + ") to PNG");
                    return;
                }
                outBytes = pngOpt.get();
                outMime = ApplicationIconSupport.MIME_PNG;
                etagSuffix = "-png-" + clamped;
            } else if ("ico".equals(format)) {
                Optional<byte[]> icoOpt = ApplicationIconSupport.rasterizeToIco(effectiveUri);
                if (icoOpt.isEmpty()) {
                    JsonSupport.sendError(ctx, 400,
                            "Unable to convert stored icon format (" + parsed.mimeType() + ") to ICO");
                    return;
                }
                outBytes = icoOpt.get();
                outMime = ApplicationIconSupport.MIME_ICO;
                etagSuffix = "-ico";
            } else {
                outBytes = parsed.bytes();
                outMime = parsed.mimeType();
                etagSuffix = "";
            }

            var resp = ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", outMime)
                    .putHeader("X-Content-Type-Options", "nosniff")
                    .putHeader("Cache-Control", "no-cache")
                    .putHeader("ETag", "\"" + ApplicationIconSupport.shortHash(effectiveUri) + etagSuffix + "\"");
            if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(outMime)) {
                resp.putHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
            }
            resp.end(Buffer.buffer(outBytes));
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        }
    }

    private void handleUploadAppIcon(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            applicationService.getApplication(id);
            String contentType = Optional.ofNullable(ctx.request().getHeader("Content-Type")).orElse("").trim();
            String lowerCt = contentType.toLowerCase();
            String dataUri;
            if (lowerCt.startsWith("image/") || lowerCt.startsWith("application/octet-stream")) {
                Buffer buf = ctx.body().buffer();
                byte[] rawBytes = buf == null ? new byte[0] : buf.getBytes();
                dataUri = ApplicationIconSupport.fromRawBytes(rawBytes, contentType).dataUri();
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                String rawIcon = textOrNull(body, "icon");
                String dataBase64 = textOrNull(body, "dataBase64");
                if (rawIcon != null && !rawIcon.isBlank()) {
                    dataUri = ApplicationIconSupport.normalizeAndValidateIconDataUri(rawIcon);
                } else if (dataBase64 != null && !dataBase64.isBlank()) {
                    byte[] rawBytes = Base64.getMimeDecoder().decode(dataBase64.trim());
                    String mimeType = firstText(body, "mimeType", "contentType");
                    dataUri = ApplicationIconSupport.fromRawBytes(rawBytes, mimeType).dataUri();
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected binary image/* body or JSON containing 'icon' or 'dataBase64'");
                    return;
                }
            }
            ApplicationDefinition updated = applicationService.setApplicationIcon(id, dataUri);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "application", toApplicationSummary(updated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateAppIcon(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ApplicationIconSupport.IconSpec spec = parseIconSpec(body);
            boolean apply = !body.has("apply") || body.path("apply").asBoolean(true);
            ApplicationIconSupport.GeneratedIcon generated = applicationService.generateApplicationIcon(id, spec, apply);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", apply ? "generated" : "preview");
            out.put("icon", generated.dataUri());
            out.put("mimeType", generated.mimeType());
            out.put("sizeBytes", generated.bytes().length);
            out.put("spec", generated.resolvedSpec());
            if (apply) {
                ApplicationDefinition updated = applicationService.getApplication(id);
                datasheetManager.persistActive();
                if (eventBus != null) {
                    eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
                }
                out.put("application", toApplicationSummary(updated));
            }
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateAppIconPreview(RoutingContext ctx) {
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String appId = firstText(body, "id", "appId");
            String name = textOrNull(body, "name");
            String desc = textOrNull(body, "description");
            ApplicationIconSupport.IconSpec spec = parseIconSpec(body);
            ApplicationIconSupport.GeneratedIcon generated = ApplicationIconSupport.generateIcon(appId, name, desc, spec);
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "icon", generated.dataUri(),
                    "mimeType", generated.mimeType(),
                    "sizeBytes", generated.bytes().length,
                    "spec", generated.resolvedSpec()));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteAppIcon(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            ApplicationDefinition updated = applicationService.clearApplicationIcon(id);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, updated.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "application", toApplicationSummary(updated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        }
    }

    private ApplicationIconSupport.IconSpec parseIconSpec(JsonNode body) {
        if (body == null || body.isNull() || !body.isObject()) {
            return null;
        }
        return new ApplicationIconSupport.IconSpec(
                textOrNull(body, "style"),
                textOrNull(body, "shape"),
                textOrNull(body, "symbol"),
                textOrNull(body, "initials"),
                textOrNull(body, "primaryColor"),
                textOrNull(body, "secondaryColor"),
                textOrNull(body, "seed"));
    }

    private void handleGetApplicationRuntime(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ApplicationDefinition app = applicationService.getApplication(id);
            ApplicationService.ResolvedApplicationForms resolved = applicationService.resolveApplicationForms(app);
            List<Map<String, Object>> views = new ArrayList<>();
            for (String viewName : resolved.referencedViewNames()) {
                derivedCatalog.findEntry(viewName)
                        .ifPresent(entry -> views.add(DerivedDatasourceCatalog.summaryMap(entry)));
            }
            List<DatasheetTypeDefinition> types = typeService != null ? typeService.listAllTypes() : List.of();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("cellId", config.cellId());
            out.put("standaloneMode", config.standaloneAppId() != null);
            if (config.standaloneAppId() != null) {
                out.put("standaloneAppId", config.standaloneAppId());
            }
            out.put("application", toApplicationSummary(app));
            out.put("homeFormId", app.homeFormId());
            out.put("navigableFormIds", resolved.navigableFormIds());
            out.put("allowedFormIds", resolved.allowedFormIds());
            out.put("forms", resolved.forms());
            out.put("navigableReportIds", resolved.navigableReportIds());
            out.put("allowedReportIds", resolved.allowedReportIds());
            out.put("reports", resolved.reports().stream().map(this::toReportSummary).toList());
            out.put("views", views);
            out.put("types", types);
            out.put("datasheetTypes", types);
            out.put("iam", iamService.statusSummary(iamService.currentPrincipalOrDefault()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handleReleaseApplication(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            String rawBody = ctx.body() != null ? ctx.body().asString() : null;
            JsonNode body = (rawBody != null && !rawBody.isBlank())
                    ? JsonSupport.MAPPER.readTree(rawBody)
                    : JsonSupport.MAPPER.createObjectNode();
            String bump = firstText(body, "bump", "level");
            String explicitVersion = textOrNull(body, "version");
            String notes = textOrNull(body, "notes");
            String channel = textOrNull(body, "channel");
            String target = textOrNull(body, "target");
            boolean forceBump = body.path("forceBump").asBoolean(false);

            ApplicationService.ReleaseResult res = applicationService.releaseApplication(
                    id, bump, explicitVersion, notes, channel, target, forceBump);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, res.application().id());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "released");
            out.put("previousVersion", res.previousVersion());
            out.put("version", res.version());
            out.put("versionBumped", res.versionBumped());
            out.put("release", res.release());
            out.put("application", toApplicationSummary(res.application()));
            JsonSupport.sendJson(ctx, 200, out);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleListAppReleases(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ApplicationDefinition app = applicationService.getApplication(id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("applicationId", app.id());
            out.put("version", app.version());
            out.put("versionBumpMode", app.effectiveVersionBumpMode());
            out.put("lastReleasedVersion", app.lastReleasedVersion());
            out.put("nextVersions", ApplicationVersionSupport.previewNextVersions(
                    app.version(), app.lastReleasedVersion(), app.effectiveVersionBumpMode()));
            out.put("releases", app.releases());
            JsonSupport.sendJson(ctx, 200, out);
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private record ExportRequestParams(boolean redactSecrets, String bump, String notes, boolean forceBump) {
    }

    private static ExportRequestParams parseExportRequestParams(RoutingContext ctx) throws Exception {
        boolean redactSecrets = !"false".equalsIgnoreCase(ctx.queryParams().get("redactSecrets"));
        String bump = ctx.queryParams().get("bump");
        String notes = ctx.queryParams().get("notes");
        boolean forceBump = "true".equalsIgnoreCase(ctx.queryParams().get("forceBump"));
        String rawBody = ctx.body() != null ? ctx.body().asString() : null;
        if (rawBody != null && !rawBody.isBlank()) {
            JsonNode body = JsonSupport.MAPPER.readTree(rawBody);
            if (body.isObject()) {
                if (body.has("redactSecrets")) {
                    redactSecrets = body.path("redactSecrets").asBoolean(redactSecrets);
                }
                if (bump == null || bump.isBlank()) {
                    bump = textOrNull(body, "bump");
                }
                if (notes == null || notes.isBlank()) {
                    notes = textOrNull(body, "notes");
                }
                if (body.has("forceBump")) {
                    forceBump = body.path("forceBump").asBoolean(forceBump);
                }
            }
        }
        return new ExportRequestParams(redactSecrets, bump, notes, forceBump);
    }

    private void sendApplicationPackageResponse(
            RoutingContext ctx,
            String fileName,
            byte[] zipBytes,
            String version,
            ApplicationService.ReleaseResult release) {
        if (release != null && eventBus != null) {
            eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, release.application().id());
        }
        boolean bumped = release != null && release.versionBumped();
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", "application/zip")
                .putHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .putHeader("X-Application-Version", version != null ? version : "")
                .putHeader("X-Application-Version-Bumped", Boolean.toString(bumped))
                .putHeader("Access-Control-Expose-Headers",
                        "Content-Disposition, X-Application-Version, X-Application-Version-Bumped")
                .end(Buffer.buffer(zipBytes));
    }

    private void handleExportAppBundle(RoutingContext ctx) {
        if (applicationPackageService == null || applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ExportRequestParams params = parseExportRequestParams(ctx);
            if (applicationService.willArtifactExportMutateVersion(id, params.bump())) {
                iamService.requireAdmin();
            }
            ApplicationPackageService.BundlePackage pkg = applicationPackageService.exportBundleZip(
                    id, params.redactSecrets(), params.bump(), params.notes(), params.forceBump());
            sendApplicationPackageResponse(
                    ctx, pkg.fileName(), pkg.zipBytes(),
                    pkg.manifest().application().version(), pkg.release());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleExportAppStandalone(RoutingContext ctx) {
        if (applicationPackageService == null || applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ExportRequestParams params = parseExportRequestParams(ctx);
            if (applicationService.willArtifactExportMutateVersion(id, params.bump())) {
                iamService.requireAdmin();
            }
            ApplicationPackageService.StandalonePackage pkg = applicationPackageService.exportStandaloneZip(
                    id, params.redactSecrets(), params.bump(), params.notes(), params.forceBump());
            sendApplicationPackageResponse(
                    ctx, pkg.fileName(), pkg.zipBytes(),
                    pkg.manifest().application().version(), pkg.release());
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployApplication(RoutingContext ctx) {
        if (applicationPackageService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        try {
            iamService.requireAdmin();
            String contentType = Optional.ofNullable(ctx.request().getHeader("Content-Type")).orElse("").toLowerCase();
            boolean isBinaryZip = contentType.contains("application/zip")
                    || contentType.contains("application/octet-stream");

            Map<String, Object> result;
            if (isBinaryZip) {
                Buffer buf = ctx.body().buffer();
                byte[] zipBytes = buf == null ? new byte[0] : buf.getBytes();
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        ctx.queryParams().get("mode"),
                        ctx.queryParams().get("appId"),
                        ctx.queryParams().get("targetDatasheetId"),
                        "true".equalsIgnoreCase(ctx.queryParams().get("overwrite")),
                        "true".equalsIgnoreCase(ctx.queryParams().get("activate")));
                result = applicationPackageService.deployBundle(zipBytes, options);
            } else {
                JsonNode body = JsonSupport.readBodyTree(ctx);
                ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                        firstText(body, "mode"),
                        firstText(body, "appId", "appIdOverride"),
                        firstText(body, "targetDatasheetId"),
                        body.path("overwrite").asBoolean(false),
                        body.path("activate").asBoolean(false));
                String bundleBase64 = textOrNull(body, "bundleBase64");
                String bundlePath = textOrNull(body, "bundlePath");
                if (bundleBase64 != null && !bundleBase64.isBlank()) {
                    byte[] zipBytes = Base64.getDecoder().decode(bundleBase64.trim());
                    result = applicationPackageService.deployBundle(zipBytes, options);
                } else if (bundlePath != null && !bundlePath.isBlank()) {
                    result = applicationPackageService.deployBundleFile(Path.of(bundlePath.trim()), options);
                } else if (body.has("application") && body.get("application").isObject()) {
                    ApplicationDefinition app = JsonSupport.MAPPER.treeToValue(body.get("application"), ApplicationDefinition.class);
                    List<FormDefinition> forms = (body.has("forms") && body.get("forms").isArray())
                            ? JsonSupport.MAPPER.convertValue(body.get("forms"), new TypeReference<>() {})
                            : List.of();
                    List<ReportDefinition> reports = (body.has("reports") && body.get("reports").isArray())
                            ? JsonSupport.MAPPER.convertValue(body.get("reports"), new TypeReference<>() {})
                            : List.of();
                    result = applicationPackageService.deployInline(app, forms, reports, options);
                } else {
                    JsonSupport.sendError(ctx, 400,
                            "Expected application/zip body or JSON containing bundleBase64, bundlePath, or application");
                    return;
                }
            }

            if (eventBus != null) {
                Object appObj = result.get("application");
                String deployedId = appObj instanceof ApplicationDefinition a ? a.id() : "";
                eventBus.publish("APP_DEPLOYED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, deployedId);
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalStateException e) {
            JsonSupport.sendError(ctx, 409, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleDeployApplicationRemote(RoutingContext ctx) {
        if (applicationPackageService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationPackageService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String targetCellUrl = firstText(body, "targetCellUrl", "baseUrl");
            if (targetCellUrl == null || targetCellUrl.isBlank()) {
                String peerCellId = firstText(body, "peerCellId", "cellId");
                if (peerCellId != null && !peerCellId.isBlank()) {
                    targetCellUrl = cellRegistry.resolveBaseUrl(peerCellId.trim())
                            .orElseThrow(() -> new IllegalArgumentException("Unknown peer Cell: " + peerCellId));
                }
            }
            if (targetCellUrl == null || targetCellUrl.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Either 'targetCellUrl' or 'peerCellId' is required");
                return;
            }
            String bearerToken = firstText(body, "bearerToken", "token");
            boolean redactSecrets = !body.has("redactSecrets") || body.path("redactSecrets").asBoolean(true);
            String bump = firstText(body, "bump", "level");
            String notes = textOrNull(body, "notes");
            boolean forceBump = body.path("forceBump").asBoolean(false);
            ApplicationPackageService.DeployOptions options = new ApplicationPackageService.DeployOptions(
                    firstText(body, "mode"),
                    firstText(body, "appId", "appIdOverride"),
                    firstText(body, "targetDatasheetId"),
                    body.path("overwrite").asBoolean(false),
                    body.path("activate").asBoolean(true));
            Map<String, Object> result = applicationPackageService.deployToRemoteCell(
                    id, targetCellUrl, bearerToken, options, redactSecrets, bump, notes, forceBump);
            if (result.containsKey("release")) {
                if (eventBus != null) {
                    eventBus.publish("APP_SAVED", ApplicationSchemas.APPLICATIONS_DATASOURCE_ID,
                            ApplicationDefinition.normalizeId(id));
                }
                result.put("sourceApplication", toApplicationSummary(applicationService.getApplication(id)));
            }
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown application") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 502, e.getMessage());
        }
    }

    private void handleListAppCatalogTables(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", ApplicationSchemas.catalogTables()));
    }

    private void handleAppCatalogSchema(RoutingContext ctx) {
        handleVirtualSchema(ctx, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListAppCatalogRows(RoutingContext ctx) {
        handleVirtualRows(ctx, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertAppCatalogRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateAppCatalogRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteAppCatalogRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, ApplicationSchemas.APPLICATIONS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerAppTables(RoutingContext ctx) {
        if (applicationService == null) {
            JsonSupport.sendError(ctx, 503, "ApplicationService unavailable");
            return;
        }
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        try {
            JsonSupport.sendJson(ctx, 200, Map.of("tables", applicationService.listTables(dsId)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerAppSchema(RoutingContext ctx) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        handleVirtualSchema(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleListPerAppRows(RoutingContext ctx) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        handleVirtualRows(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerAppRow(RoutingContext ctx) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerAppRow(RoutingContext ctx) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerAppRow(RoutingContext ctx) {
        String dsId = ApplicationSchemas.APP_PREFIX + ApplicationDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleVirtualSchema(RoutingContext ctx, String dsId, String table) {
        try {
            iamService.requireTablePermission(dsId, table, "read");
            GridDataProvider provider = providerRegistry.resolve(dsId);
            TableMetadata meta = enrichSchema(provider.inspectTable(dsId, table));
            JsonSupport.sendJson(ctx, 200, meta);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleVirtualRows(RoutingContext ctx, String dsId, String table) {
        RowPageQuery q = RowPageQuery.from(ctx);
        try {
            iamService.requireTablePermission(dsId, table, "read");
            GridDataProvider provider = providerRegistry.resolve(dsId);
            QueryResult result = provider.listRows(
                    dsId, table, collectQueryParams(ctx), q.limit(), q.offset(),
                    q.cursor(), q.sortBy(), q.sortDir(), q.filter(), q.filterColumn(), q.includeTotal());
            JsonSupport.sendJson(ctx, 200, result);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    // ==================== Reports & Report Datasources ====================

    private void handleServePlotlyJs(RoutingContext ctx) {
        try {
            byte[] bytes = loadPlotlyJsBytes();
            if (bytes == null) {
                JsonSupport.sendError(ctx, 404, "Plotly bundle not found");
                return;
            }
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "application/javascript; charset=utf-8")
                    .putHeader("Cache-Control", "public, max-age=86400")
                    .end(Buffer.buffer(bytes));
        } catch (IOException e) {
            JsonSupport.sendError(ctx, 500, "Failed serving plotly bundle: " + e.getMessage());
        }
    }

    private byte[] loadPlotlyJsBytes() throws IOException {
        byte[] current = cachedPlotlyJs;
        if (current != null) {
            return current;
        }
        try (InputStream is = CellRouter.class.getClassLoader().getResourceAsStream(ReportHtmlExporter.PLOTLY_WEBJAR_RESOURCE)) {
            if (is == null) {
                return null;
            }
            byte[] loaded = is.readAllBytes();
            cachedPlotlyJs = loaded;
            return loaded;
        }
    }

    private List<Map<String, Object>> buildReportSummaries() {
        if (reportService == null) {
            return List.of();
        }
        return reportService.listReports().stream()
                .map(this::toReportSummary)
                .toList();
    }

    private Map<String, Object> toReportSummary(ReportDefinition report) {
        Map<String, Object> item = JsonSupport.MAPPER.convertValue(report, new TypeReference<>() {});
        item.put("uri", CellUri.forReport(config.cellId(), report.id()).toString());
        item.put("reportDatasourceId", report.fullDatasourceId());
        item.put("columnCount", report.columns().size());
        item.put("breakpointCount", report.breakpoints().size());
        item.put("sectionCount", report.sections().size());
        item.put("chartCount", report.charts().size());
        return item;
    }

    private void handleListReports(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        JsonSupport.sendJson(ctx, 200, Map.of("reports", buildReportSummaries()));
    }

    private void handleGetReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        reportService.findReport(id).ifPresentOrElse(
                report -> JsonSupport.sendJson(ctx, 200, toReportSummary(report)),
                () -> JsonSupport.sendError(ctx, 404, "Report not found: " + id));
    }

    private void handleCreateReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            boolean overwrite = body.path("overwrite").asBoolean(false);
            ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(body, ReportDefinition.class);
            if (reportService.findReport(incoming.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + incoming.id());
                return;
            }
            ReportDefinition saved = reportService.saveReport(incoming);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", toReportSummary(saved)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleUpdateReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            ReportDefinition existing = reportService.getReport(id);
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ObjectNode merged = JsonSupport.MAPPER.valueToTree(existing);
            if (body.isObject()) {
                for (Map.Entry<String, JsonNode> entry : body.properties()) {
                    if (!"newId".equals(entry.getKey())
                            && !"uri".equals(entry.getKey())
                            && !"reportDatasourceId".equals(entry.getKey())) {
                        merged.set(entry.getKey(), entry.getValue());
                    }
                }
            }
            merged.put("id", existing.id());
            ReportDefinition incoming = JsonSupport.MAPPER.treeToValue(merged, ReportDefinition.class);
            ReportDefinition saved = reportService.saveReport(incoming);
            String newId = firstText(body, "newId");
            if (newId != null && !ReportDefinition.normalizeId(newId).equals(saved.id())) {
                saved = reportService.renameReport(saved.id(), newId);
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "updated", "report", toReportSummary(saved)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDeleteReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            if (!reportService.deleteReport(id)) {
                JsonSupport.sendError(ctx, 404, "Report not found: " + id);
                return;
            }
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_DELETED", ReportSchemas.REPORTS_DATASOURCE_ID, ReportDefinition.normalizeId(id));
            }
            JsonSupport.sendJson(ctx, 200, Map.of("status", "deleted", "id", ReportDefinition.normalizeId(id)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        }
    }

    private void handleRenameReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String oldId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "newName", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            ReportDefinition renamed = reportService.renameReport(oldId, newId);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_RENAMED", ReportSchemas.REPORTS_DATASOURCE_ID, renamed.id());
            }
            JsonSupport.sendJson(ctx, 200, Map.of(
                    "status", "renamed",
                    "oldId", ReportDefinition.normalizeId(oldId),
                    "newId", renamed.id(),
                    "report", toReportSummary(renamed)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleDuplicateReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String sourceId = ctx.pathParam("id");
        try {
            iamService.requireAdmin();
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String newId = firstText(body, "newId", "id");
            if (newId == null || newId.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Missing required 'newId'");
                return;
            }
            String title = firstText(body, "title", "newTitle");
            ReportDefinition duplicated = reportService.duplicateReport(sourceId, newId, title);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, duplicated.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", toReportSummary(duplicated)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        }
    }

    private void handleGenerateReport(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            String dsId = textOrNull(body, "datasourceId");
            String tableName = textOrNull(body, "tableName");
            if (dsId == null || dsId.isBlank() || tableName == null || tableName.isBlank()) {
                JsonSupport.sendError(ctx, 400, "Both 'datasourceId' and 'tableName' are required");
                return;
            }
            iamService.requireTablePermission(dsId, tableName, "read");
            String reportId = textOrNull(body, "id");
            String title = textOrNull(body, "title");
            String groupBy = firstText(body, "groupByField", "groupBy", "breakpointField");
            boolean includeCharts = !body.has("includeCharts") || body.get("includeCharts").asBoolean(true);
            boolean save = body.path("save").asBoolean(false);
            boolean overwrite = body.path("overwrite").asBoolean(false);

            ReportDefinition generated = reportService.generateReportFromTable(
                    reportId, title, dsId, tableName, groupBy, includeCharts, false);
            if (!save) {
                JsonSupport.sendJson(ctx, 200, Map.of("status", "generated", "report", toReportSummary(generated)));
                return;
            }
            iamService.requireAdmin();
            if (reportService.findReport(generated.id()).isPresent() && !overwrite) {
                JsonSupport.sendError(ctx, 400, "Report already exists: " + generated.id());
                return;
            }
            ReportDefinition saved = reportService.saveReport(generated);
            datasheetManager.persistActive();
            if (eventBus != null) {
                eventBus.publish("REPORT_SAVED", ReportSchemas.REPORTS_DATASOURCE_ID, saved.id());
            }
            JsonSupport.sendJson(ctx, 201, Map.of("status", "created", "report", toReportSummary(saved)));
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewReport(RoutingContext ctx) {
        if (reportService == null || reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ReportDefinition report = reportService.getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = reportExportService.preview(report, viewParams, filter, dark);
            JsonSupport.sendJson(ctx, 200, evaluated);
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handlePreviewAdHocReport(RoutingContext ctx) {
        if (reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            Map<String, String> viewParams = collectReportViewParams(ctx, body);
            String filter = firstNonBlank(ctx.queryParams().get("filter"), textOrNull(body, "filter"));
            boolean dark = parseDarkFlag(ctx, body);
            EvaluatedReport evaluated = reportExportService.preview(report, viewParams, filter, dark);
            JsonSupport.sendJson(ctx, 200, evaluated);
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenderReport(RoutingContext ctx) {
        if (reportService == null || reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        try {
            ReportDefinition report = reportService.getReport(id);
            JsonNode body = readOptionalBodyTree(ctx);
            sendRenderedReportResponse(ctx, report, body);
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            int code = e.getMessage() != null && e.getMessage().startsWith("Unknown report") ? 404 : 400;
            JsonSupport.sendError(ctx, code, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleRenderAdHocReport(RoutingContext ctx) {
        if (reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        try {
            JsonNode body = JsonSupport.readBodyTree(ctx);
            ReportDefinition report = extractReportFromBody(body);
            sendRenderedReportResponse(ctx, report, body);
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 400, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void sendRenderedReportResponse(RoutingContext ctx, ReportDefinition report, JsonNode body) throws Exception {
        String rawFormat = firstNonBlank(ctx.queryParams().get("format"), textOrNull(body, "format"));
        ReportOutputFormat format = rawFormat == null ? ReportOutputFormat.HTML : ReportOutputFormat.parse(rawFormat);
        Map<String, String> viewParams = collectReportViewParams(ctx, body);
        String filter = firstNonBlank(ctx.queryParams().get("filter"), textOrNull(body, "filter"));
        boolean dark = parseDarkFlag(ctx, body);
        boolean download = "true".equalsIgnoreCase(ctx.queryParams().get("download"))
                || body.path("download").asBoolean(false);
        boolean interactive = body.has("interactive")
                ? body.path("interactive").asBoolean(true)
                : !"false".equalsIgnoreCase(ctx.queryParams().get("interactive"));
        boolean embedPlotly = body.has("embedPlotlyScript")
                ? body.path("embedPlotlyScript").asBoolean(download)
                : (ctx.queryParams().get("embedPlotlyScript") != null
                        ? "true".equalsIgnoreCase(ctx.queryParams().get("embedPlotlyScript"))
                        : download);

        ReportExportService.ExportOptions options = new ReportExportService.ExportOptions(
                interactive, embedPlotly, "/vendor/plotly.min.js", dark);
        ReportExportService.RenderedReport rendered = reportExportService.executeAndRender(
                report, format, viewParams, filter, options);

        if (format == ReportOutputFormat.JSON && !download) {
            JsonSupport.sendJson(ctx, 200, rendered.evaluated());
            return;
        }
        String dispositionType = (download || format != ReportOutputFormat.HTML) ? "attachment" : "inline";
        ctx.response()
                .setStatusCode(200)
                .putHeader("Content-Type", rendered.contentType())
                .putHeader("Content-Disposition", dispositionType + "; filename=\"" + rendered.filename() + "\"")
                .putHeader("Access-Control-Expose-Headers", "Content-Disposition")
                .end(Buffer.buffer(rendered.bytes()));
    }

    private void handleRenderReportChartPng(RoutingContext ctx) {
        if (reportService == null || reportExportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportExportService unavailable");
            return;
        }
        String id = ctx.pathParam("id");
        String chartId = ctx.pathParam("chartId");
        try {
            ReportDefinition report = reportService.getReport(id);
            Map<String, String> viewParams = collectReportViewParams(ctx, null);
            String filter = ctx.queryParams().get("filter");
            boolean dark = parseDarkFlag(ctx, null);
            byte[] png = reportExportService.renderChartPng(report, chartId, viewParams, filter, dark);
            ctx.response()
                    .setStatusCode(200)
                    .putHeader("Content-Type", "image/png")
                    .end(Buffer.buffer(png));
        } catch (MissingViewParametersException e) {
            sendMissingViewParametersError(ctx, e);
        } catch (SecurityException e) {
            JsonSupport.sendError(ctx, 403, e.getMessage());
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        } catch (Exception e) {
            JsonSupport.sendError(ctx, 500, e.getMessage());
        }
    }

    private void handleListReportCatalogTables(RoutingContext ctx) {
        JsonSupport.sendJson(ctx, 200, Map.of("tables", ReportSchemas.catalogTables()));
    }

    private void handleReportCatalogSchema(RoutingContext ctx) {
        handleVirtualSchema(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleListReportCatalogRows(RoutingContext ctx) {
        handleVirtualRows(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleInsertReportCatalogRow(RoutingContext ctx) {
        executeGuardedInsert(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"));
    }

    private void handleUpdateReportCatalogRow(RoutingContext ctx) {
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeleteReportCatalogRow(RoutingContext ctx) {
        executeGuardedDelete(ctx, ReportSchemas.REPORTS_DATASOURCE_ID, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private void handleListPerReportTables(RoutingContext ctx) {
        if (reportService == null) {
            JsonSupport.sendError(ctx, 503, "ReportService unavailable");
            return;
        }
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        try {
            JsonSupport.sendJson(ctx, 200, Map.of("tables", reportService.listTables(dsId)));
        } catch (IllegalArgumentException e) {
            JsonSupport.sendError(ctx, 404, e.getMessage());
        }
    }

    private void handlePerReportSchema(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        handleVirtualSchema(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleListPerReportRows(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        handleVirtualRows(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleInsertPerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedInsert(ctx, dsId, ctx.pathParam("table"));
    }

    private void handleUpdatePerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        String override = HttpMethod.PUT.equals(ctx.request().method()) ? "PUT" : null;
        executeGuardedUpdate(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"), override);
    }

    private void handleDeletePerReportRow(RoutingContext ctx) {
        String dsId = ReportSchemas.REPORT_PREFIX + ReportDefinition.normalizeId(ctx.pathParam("id"));
        executeGuardedDelete(ctx, dsId, ctx.pathParam("table"), ctx.pathParam("pk"));
    }

    private static ReportDefinition extractReportFromBody(JsonNode body) throws Exception {
        if (body != null && body.has("report") && body.get("report").isObject()) {
            return JsonSupport.MAPPER.treeToValue(body.get("report"), ReportDefinition.class);
        }
        return JsonSupport.MAPPER.treeToValue(body, ReportDefinition.class);
    }

    private static JsonNode readOptionalBodyTree(RoutingContext ctx) throws Exception {
        if (ctx.body() == null || ctx.body().isEmpty()) {
            return JsonSupport.MAPPER.createObjectNode();
        }
        String raw = ctx.body().asString();
        if (raw == null || raw.isBlank()) {
            return JsonSupport.MAPPER.createObjectNode();
        }
        return JsonSupport.readBodyTree(ctx);
    }

    private static Map<String, String> collectReportViewParams(RoutingContext ctx, JsonNode body) {
        Map<String, String> out = new LinkedHashMap<>();
        if (body != null && body.isObject()) {
            for (String key : List.of("viewParams", "params", "viewParameters")) {
                JsonNode node = body.get(key);
                if (node != null && node.isObject()) {
                    for (Map.Entry<String, JsonNode> e : node.properties()) {
                        out.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asText(""));
                    }
                }
            }
        }
        if (ctx.queryParams() != null) {
            for (Map.Entry<String, String> entry : ctx.queryParams().entries()) {
                String k = entry.getKey();
                if (k != null && k.startsWith("param.") && k.length() > "param.".length()) {
                    out.put(k.substring("param.".length()), entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }
        return out;
    }

    private static boolean parseDarkFlag(RoutingContext ctx, JsonNode body) {
        String qDark = ctx.queryParams().get("dark");
        if (qDark != null) {
            return "true".equalsIgnoreCase(qDark);
        }
        return body != null && body.path("darkThemeCharts").asBoolean(false);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return (b != null && !b.isBlank()) ? b : null;
    }
}
