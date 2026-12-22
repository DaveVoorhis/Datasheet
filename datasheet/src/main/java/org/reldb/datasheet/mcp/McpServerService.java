package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.experimental.StandardException;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.app.ApplicationPackageService;
import org.reldb.datasheet.app.ApplicationService;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.catalog.DatasourceCatalog;
import org.reldb.datasheet.catalog.JdbcDataService;
import org.reldb.datasheet.catalog.SchemaIntrospector;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.config.CellConfig;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.derived.DerivedDataService;
import org.reldb.datasheet.derived.DerivedDatasourceCatalog;
import org.reldb.datasheet.endpoint.EndpointDispatcher;
import org.reldb.datasheet.endpoint.EndpointRegistry;
import org.reldb.datasheet.endpoint.GitEndpointManifestLoader;
import org.reldb.datasheet.execution.GitArtifactService;
import org.reldb.datasheet.execution.GuardedMutationService;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.LogicExecutor;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.file.FileDataService;
import org.reldb.datasheet.file.FileDatasourceCatalog;
import org.reldb.datasheet.form.FormCodeBehindService;
import org.reldb.datasheet.form.FormService;
import org.reldb.datasheet.form.FormViewWriteService;
import org.reldb.datasheet.form.SubformQueryService;
import org.reldb.datasheet.git.GitRepositoryManager;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.lookup.LookupRegistry;
import org.reldb.datasheet.lookup.LookupService;
import org.reldb.datasheet.migration.LiquibaseMigrationService;
import org.reldb.datasheet.migrator.DatabaseMigratorService;
import org.reldb.datasheet.peer.CellRegistry;
import org.reldb.datasheet.programmatic.ProgrammaticDataService;
import org.reldb.datasheet.programmatic.ProgrammaticDatasourceCatalog;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.report.ReportCodeBehindService;
import org.reldb.datasheet.report.ReportExportService;
import org.reldb.datasheet.report.ReportService;
import org.reldb.datasheet.resource.ExposedResourceService;
import org.reldb.datasheet.resource.ExternalDsCatalog;
import org.reldb.datasheet.resource.ExternalDsDataService;
import org.reldb.datasheet.rest.RestDataService;
import org.reldb.datasheet.rest.RestDatasourceCatalog;
import org.reldb.datasheet.tx.TransactionCoordinator;
import org.reldb.datasheet.type.DatasheetTypeService;
import org.reldb.datasheet.update.UpdateCatalog;
import org.reldb.datasheet.update.UpdateService;

import java.io.Serial;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Transport-agnostic Model Context Protocol (MCP) JSON-RPC 2.0 server for a Datasheet Cell.
 *
 * <p>Exposes tools, resources, resource templates, and prompts allowing AI assistants to create,
 * evolve, derive, query, mutate (through {@link GuardedMutationService}), share, and host Datasheets.</p>
 */
@Slf4j
public class McpServerService {

    public static final String PROTOCOL_VERSION = "2025-06-18";
    private static final Set<String> SUPPORTED_VERSIONS = Set.of("2024-11-05", "2025-03-26", "2025-06-18");

    public static final int ERR_PARSE = -32700;
    public static final int ERR_INVALID_REQUEST = -32600;
    public static final int ERR_METHOD_NOT_FOUND = -32601;
    public static final int ERR_INVALID_PARAMS = -32602;
    public static final int ERR_INTERNAL = -32603;
    public static final int ERR_RESOURCE_NOT_FOUND = -32002;
    public static final int ERR_FORBIDDEN = -32003;

    public record DispatchResult(
            boolean notificationOnly,
            boolean initialized,
            String responseJson) {
    }

    private final CellConfig config;
    @Getter
    private final McpToolRegistry toolRegistry;
    @Getter
    private final McpResourceProvider resourceProvider;
    @Getter
    private final McpPromptProvider promptProvider;
    private volatile IamService iamService;

    public McpServerService(
            CellConfig config,
            DatasourceCatalog catalog,
            RestDatasourceCatalog restCatalog,
            ExternalDsCatalog externalDsCatalog,
            DerivedDatasourceCatalog derivedCatalog,
            SchemaIntrospector introspector,
            JdbcDataService dataService,
            RestDataService restDataService,
            ExternalDsDataService externalDsDataService,
            DerivedDataService derivedDataService,
            ExposedResourceService exposedResourceService,
            DataProviderRegistry providerRegistry,
            GitRepositoryManager gitManager,
            HookRegistry hookRegistry,
            LogicExecutor logicExecutor,
            GuardedMutationService mutationService,
            EndpointRegistry endpointRegistry,
            EndpointDispatcher endpointDispatcher,
            GitEndpointManifestLoader manifestLoader,
            CellRegistry cellRegistry,
            DatasheetManager datasheetManager) {
        this.config = config;
        this.toolRegistry = new McpToolRegistry(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                dataService, restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor, mutationService,
                endpointRegistry, endpointDispatcher, manifestLoader, cellRegistry, datasheetManager);
        this.resourceProvider = new McpResourceProvider(
                config, catalog, restCatalog, externalDsCatalog, derivedCatalog, introspector,
                restDataService, externalDsDataService, derivedDataService, exposedResourceService,
                providerRegistry, gitManager, hookRegistry, logicExecutor,
                endpointRegistry, cellRegistry, datasheetManager);
        this.promptProvider = new McpPromptProvider();
    }

    public void setIamService(IamService iamService) {
        this.iamService = iamService;
        this.toolRegistry.setIamService(iamService);
        this.resourceProvider.setIamService(iamService);
    }

    public void setArtifactService(GitArtifactService artifactService) {
        this.toolRegistry.setArtifactService(artifactService);
    }

    public void setWorkerPool(WorkerPoolRegistry workerPool) {
        this.toolRegistry.setWorkerPool(workerPool);
    }

    public void setCodeWorkspaceManager(CodeWorkspaceManager codeWorkspaceManager) {
        this.toolRegistry.setCodeWorkspaceManager(codeWorkspaceManager);
    }

    public void setMigrationService(LiquibaseMigrationService migrationService) {
        this.toolRegistry.setMigrationService(migrationService);
    }

    public void setDatabaseMigratorService(DatabaseMigratorService databaseMigratorService) {
        this.toolRegistry.setDatabaseMigratorService(databaseMigratorService);
    }

    public void setLookupRegistry(LookupRegistry lookupRegistry) {
        this.toolRegistry.setLookupRegistry(lookupRegistry);
    }

    public void setLookupService(LookupService lookupService) {
        this.toolRegistry.setLookupService(lookupService);
    }

    public void setTxCoordinator(TransactionCoordinator txCoordinator) {
        this.toolRegistry.setTxCoordinator(txCoordinator);
    }

    public void setProgrammaticServices(
            ProgrammaticDatasourceCatalog programmaticCatalog,
            ProgrammaticDataService programmaticDataService) {
        this.toolRegistry.setProgrammaticCatalog(programmaticCatalog);
        this.toolRegistry.setProgrammaticDataService(programmaticDataService);
        this.resourceProvider.setProgrammaticCatalog(programmaticCatalog);
        this.resourceProvider.setProgrammaticDataService(programmaticDataService);
    }

    public void setFileServices(
            FileDatasourceCatalog fileCatalog,
            FileDataService fileDataService) {
        this.toolRegistry.setFileCatalog(fileCatalog);
        this.toolRegistry.setFileDataService(fileDataService);
        this.resourceProvider.setFileCatalog(fileCatalog);
        this.resourceProvider.setFileDataService(fileDataService);
    }

    public void setTypeService(DatasheetTypeService typeService) {
        this.toolRegistry.setTypeService(typeService);
    }

    public void setFormService(FormService formService) {
        this.toolRegistry.setFormService(formService);
        this.resourceProvider.setFormService(formService);
    }

    public void setFormCodeBehindService(FormCodeBehindService formCodeBehindService) {
        this.toolRegistry.setFormCodeBehindService(formCodeBehindService);
    }

    public void setFormViewWriteService(FormViewWriteService formViewWriteService) {
        this.toolRegistry.setFormViewWriteService(formViewWriteService);
    }

    public void setSubformQueryService(SubformQueryService subformQueryService) {
        this.toolRegistry.setSubformQueryService(subformQueryService);
    }

    public void setApplicationService(ApplicationService applicationService) {
        this.toolRegistry.setApplicationService(applicationService);
        this.resourceProvider.setApplicationService(applicationService);
    }

    public void setApplicationPackageService(ApplicationPackageService applicationPackageService) {
        this.toolRegistry.setApplicationPackageService(applicationPackageService);
    }

    public void setDatasheetBackupService(DatasheetBackupService datasheetBackupService) {
        this.toolRegistry.setDatasheetBackupService(datasheetBackupService);
    }

    public void setReportServices(
            ReportService reportService,
            ReportExportService reportExportService) {
        this.toolRegistry.setReportService(reportService);
        this.toolRegistry.setReportExportService(reportExportService);
        this.resourceProvider.setReportService(reportService);
    }

    public void setReportCodeBehindService(ReportCodeBehindService reportCodeBehindService) {
        this.toolRegistry.setReportCodeBehindService(reportCodeBehindService);
    }

    public void setUpdateServices(
            UpdateCatalog updateCatalog,
            UpdateService updateService) {
        this.toolRegistry.setUpdateCatalog(updateCatalog);
        this.toolRegistry.setUpdateService(updateService);
        this.resourceProvider.setUpdateCatalog(updateCatalog);
        this.resourceProvider.setUpdateService(updateService);
    }

    public DispatchResult handleJsonRpc(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return new DispatchResult(false, false, toJson(errorObj(null, ERR_INVALID_REQUEST, "Empty JSON-RPC payload")));
        }
        JsonNode root;
        try {
            root = JsonSupport.MAPPER.readTree(rawBody);
        } catch (Exception e) {
            return new DispatchResult(false, false, toJson(errorObj(null, ERR_PARSE, "Invalid JSON: " + e.getMessage())));
        }

        if (root.isArray()) {
            if (root.isEmpty()) {
                return new DispatchResult(false, false, toJson(errorObj(null, ERR_INVALID_REQUEST, "Empty JSON-RPC batch")));
            }
            List<Map<String, Object>> responses = new ArrayList<>();
            boolean anyInit = false;
            for (JsonNode item : root) {
                SingleOutcome outcome = processSingle(item);
                anyInit |= outcome.initialized();
                if (outcome.response() != null) {
                    responses.add(outcome.response());
                }
            }
            if (responses.isEmpty()) {
                return new DispatchResult(true, anyInit, null);
            }
            return new DispatchResult(false, anyInit, toJson(responses));
        }

        if (!root.isObject()) {
            return new DispatchResult(false, false, toJson(errorObj(null, ERR_INVALID_REQUEST, "JSON-RPC payload must be an object or array")));
        }

        SingleOutcome outcome = processSingle(root);
        if (outcome.response() == null) {
            return new DispatchResult(true, outcome.initialized(), null);
        }
        return new DispatchResult(false, outcome.initialized(), toJson(outcome.response()));
    }

    private record SingleOutcome(boolean initialized, Map<String, Object> response) {
    }

    private SingleOutcome processSingle(JsonNode req) {
        if (req == null || !req.isObject()) {
            return new SingleOutcome(false, errorObj(null, ERR_INVALID_REQUEST, "Request must be a JSON object"));
        }
        boolean hasId = req.has("id");
        Object id = hasId ? JsonSupport.MAPPER.convertValue(req.get("id"), Object.class) : null;

        String jsonrpc = req.path("jsonrpc").asText("");
        if (!"2.0".equals(jsonrpc)) {
            return new SingleOutcome(false, errorObj(id, ERR_INVALID_REQUEST, "Expected jsonrpc '2.0'"));
        }
        String method = req.has("method") && req.get("method").isTextual() ? req.get("method").asText() : null;
        if (method == null || method.isBlank()) {
            return new SingleOutcome(false, errorObj(id, ERR_INVALID_REQUEST, "Missing JSON-RPC 'method'"));
        }
        JsonNode params = req.get("params");

        // Notifications (omitted id or notifications/*)
        if (!hasId || method.startsWith("notifications/")) {
            log.debug("MCP notification received: {}", method);
            return new SingleOutcome(false, null);
        }

        try {
            return switch (method) {
                case "initialize" -> new SingleOutcome(true, resultObj(id, handleInitialize(params)));
                case "ping" -> new SingleOutcome(false, resultObj(id, Map.of()));
                case "tools/list" -> new SingleOutcome(false, resultObj(id, Map.of("tools", toolRegistry.listToolDescriptors())));
                case "tools/call" -> new SingleOutcome(false, resultObj(id, handleToolsCall(params)));
                case "resources/list" -> new SingleOutcome(false, resultObj(id, Map.of("resources", resourceProvider.listResources())));
                case "resources/templates/list" -> new SingleOutcome(false, resultObj(id, Map.of("resourceTemplates", resourceProvider.listResourceTemplates())));
                case "resources/read" -> new SingleOutcome(false, resultObj(id, handleResourcesRead(params)));
                case "prompts/list" -> new SingleOutcome(false, resultObj(id, Map.of("prompts", promptProvider.listPrompts())));
                case "prompts/get" -> new SingleOutcome(false, resultObj(id, handlePromptsGet(params)));
                default -> new SingleOutcome(false, errorObj(id, ERR_METHOD_NOT_FOUND, "Method not found: " + method));
            };
        } catch (SecurityException e) {
            return new SingleOutcome(false, errorObj(id, ERR_FORBIDDEN, e.getMessage()));
        } catch (InvalidParamsException e) {
            return new SingleOutcome(false, errorObj(id, ERR_INVALID_PARAMS, e.getMessage()));
        } catch (ResourceNotFoundException e) {
            return new SingleOutcome(false, errorObj(id, ERR_RESOURCE_NOT_FOUND, e.getMessage()));
        } catch (Exception e) {
            log.warn("MCP error handling method '{}': {}", method, e.getMessage(), e);
            return new SingleOutcome(false, errorObj(id, ERR_INTERNAL,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private Map<String, Object> handleInitialize(JsonNode params) {
        String requestedVersion = params != null && params.has("protocolVersion") && params.get("protocolVersion").isTextual()
                ? params.get("protocolVersion").asText()
                : PROTOCOL_VERSION;
        String negotiatedVersion = SUPPORTED_VERSIONS.contains(requestedVersion) ? requestedVersion : PROTOCOL_VERSION;

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", Map.of("listChanged", false));
        capabilities.put("resources", Map.of("subscribe", false, "listChanged", false));
        capabilities.put("prompts", Map.of("listChanged", false));

        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", "datasheet-cell-mcp");
        serverInfo.put("title", "The Datasheet Cell (" + config.cellId() + ")");
        serverInfo.put("version", EngineVersion.versionString());

        String instructions = "Connected to Datasheet Cell '" + config.cellId() + "'. "
                + "Use `list_datasources` and `get_table_schema` to inspect SQL, REST (rest:<id>), "
                + "Git (git:<repo>), and linked ds:// (ds:<id>) datasheets. "
                + "Use `create_sqlite_datasource`, `create_table`, and `add_column` to create and evolve datasheets. "
                + "All row mutations (`insert_row`, `update_row`, `delete_row`) are enforced by CellPlugin hooks.";

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("protocolVersion", negotiatedVersion);
        res.put("capabilities", capabilities);
        res.put("serverInfo", serverInfo);
        res.put("instructions", instructions);
        return res;
    }

    private Map<String, Object> handleToolsCall(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new InvalidParamsException("tools/call requires an object 'params'");
        }
        String name = params.has("name") && params.get("name").isTextual() ? params.get("name").asText() : null;
        if (name == null || name.isBlank()) {
            throw new InvalidParamsException("Missing tool 'name'");
        }
        if (!toolRegistry.hasTool(name)) {
            throw new InvalidParamsException("Unknown tool: " + name);
        }
        JsonNode arguments = params.get("arguments");
        return toolRegistry.callTool(name, arguments);
    }

    private Map<String, Object> handleResourcesRead(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new InvalidParamsException("resources/read requires an object 'params'");
        }
        String uri = params.has("uri") && params.get("uri").isTextual() ? params.get("uri").asText() : null;
        if (uri == null || uri.isBlank()) {
            throw new InvalidParamsException("Missing resource 'uri'");
        }
        if (iamService != null && iamService.isAuthEnabled()) {
            try {
                org.reldb.datasheet.sdk.CellUri parsed = org.reldb.datasheet.sdk.CellUri.parse(uri);
                List<String> segs = parsed.getSegments();
                boolean isOpenApi = parsed.isEndpointUri()
                        && segs.size() == 2
                        && "openapi.json".equalsIgnoreCase(segs.get(1));
                boolean isManifest = segs.size() == 1 && "datasheet".equalsIgnoreCase(segs.getFirst())
                        || (segs.size() == 2 && "datasheets".equalsIgnoreCase(segs.getFirst()));
                boolean isRootMeta = segs.size() == 1
                        && ("info".equalsIgnoreCase(segs.getFirst())
                                || "views".equalsIgnoreCase(segs.getFirst())
                                || "updates".equalsIgnoreCase(segs.getFirst())
                                || "reports".equalsIgnoreCase(segs.getFirst()));
                if (isManifest) {
                    iamService.requireAdmin();
                } else if (segs.size() == 2 && "updates".equalsIgnoreCase(segs.getFirst())) {
                    iamService.requireResourcePermission(
                            org.reldb.datasheet.iam.IamResourceType.UPDATE, segs.get(1),
                            org.reldb.datasheet.iam.IamAction.READ);
                } else if (parsed.isReportUri() && segs.size() == 2) {
                    var p = iamService.currentPrincipalOrDefault();
                    if (!iamService.hasResourcePermission(p, org.reldb.datasheet.iam.IamResourceType.REPORT, segs.get(1), org.reldb.datasheet.iam.IamAction.READ)
                            && !iamService.hasTablePermission(p, "reports", segs.get(1), "read")) {
                        throw new SecurityException("Forbidden: missing 'read' permission on report '" + segs.get(1) + "'");
                    }
                } else if (!isOpenApi && !isRootMeta && segs.size() >= 3 && segs.getFirst().toLowerCase(java.util.Locale.ROOT).startsWith("git:")
                        && "files".equalsIgnoreCase(segs.get(1))) {
                    iamService.requireTablePermission(segs.getFirst(), "files", "read");
                } else if (!isOpenApi && !isRootMeta && segs.size() == 3
                        && ("schema".equalsIgnoreCase(segs.get(2)) || "rows".equalsIgnoreCase(segs.get(2)))) {
                    if ("views".equalsIgnoreCase(segs.get(0))) {
                        var p = iamService.currentPrincipalOrDefault();
                        if (!iamService.hasResourcePermission(p, org.reldb.datasheet.iam.IamResourceType.VIEW, segs.get(1), org.reldb.datasheet.iam.IamAction.READ)
                                && !iamService.hasTablePermission(p, "views", segs.get(1), "read")) {
                            throw new SecurityException("Forbidden: missing 'read' permission on view '" + segs.get(1) + "'");
                        }
                    } else {
                        iamService.requireTablePermission(segs.get(0), segs.get(1), "read");
                    }
                } else if (!isOpenApi && !isRootMeta && parsed.isViewUri() && parsed.getViewName() != null) {
                    var p = iamService.currentPrincipalOrDefault();
                    if (!iamService.hasResourcePermission(p, org.reldb.datasheet.iam.IamResourceType.VIEW, parsed.getViewName(), org.reldb.datasheet.iam.IamAction.READ)
                            && !iamService.hasTablePermission(p, "views", parsed.getViewName(), "read")) {
                        throw new SecurityException("Forbidden: missing 'read' permission on view '" + parsed.getViewName() + "'");
                    }
                }
            } catch (SecurityException se) {
                throw se;
            } catch (Exception ignored) {
                // Other URI forms handled by resourceProvider
            }
        }
        try {
            return Map.of("contents", resourceProvider.readResource(uri));
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException(e.getMessage());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private Map<String, Object> handlePromptsGet(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new InvalidParamsException("prompts/get requires an object 'params'");
        }
        String name = params.has("name") && params.get("name").isTextual() ? params.get("name").asText() : null;
        if (name == null || name.isBlank()) {
            throw new InvalidParamsException("Missing prompt 'name'");
        }
        try {
            return promptProvider.getPrompt(name, params.get("arguments"));
        } catch (IllegalArgumentException e) {
            throw new InvalidParamsException(e.getMessage());
        }
    }

    private static Map<String, Object> resultObj(Object id, Object result) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("jsonrpc", "2.0");
        map.put("id", id);
        map.put("result", result);
        return map;
    }

    private static Map<String, Object> errorObj(Object id, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message == null ? "MCP error" : message);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("jsonrpc", "2.0");
        map.put("id", id);
        map.put("error", err);
        return map;
    }

    private static String toJson(Object obj) {
        try {
            return JsonSupport.MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            return "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"Serialization failure\"}}";
        }
    }

    @StandardException
    private static final class InvalidParamsException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    @StandardException
    private static final class ResourceNotFoundException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
    }
}
