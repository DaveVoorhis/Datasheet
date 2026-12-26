package org.reldb.datasheet.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.experimental.StandardException;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.backup.DatasheetBackupService;
import org.reldb.datasheet.config.SiteConfig;
import org.reldb.datasheet.execution.WorkerPoolRegistry;
import org.reldb.datasheet.iam.IamAction;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.tx.TransactionCoordinator;

import java.io.Serial;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Transport-agnostic Model Context Protocol (MCP) JSON-RPC 2.0 server for a Datasheet Site
 * hosting multiple simultaneously active datasheets.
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

    private final SiteConfig config;
    private final DatasheetManager datasheetManager;
    private final IamService iamService;
    @Getter
    private final McpToolRegistry toolRegistry;
    @Getter
    private final McpResourceProvider resourceProvider;
    @Getter
    private final McpPromptProvider promptProvider;

    public McpServerService(
            SiteConfig config,
            DatasheetManager datasheetManager,
            DatasheetBackupService datasheetBackupService,
            IamService iamService,
            WorkerPoolRegistry workerPool,
            TransactionCoordinator txCoordinator) {
        this.config = config;
        this.datasheetManager = datasheetManager;
        this.iamService = iamService;
        this.toolRegistry = new McpToolRegistry(
                config, datasheetManager, datasheetBackupService, iamService, workerPool, txCoordinator);
        this.resourceProvider = new McpResourceProvider(config, datasheetManager, iamService);
        this.promptProvider = new McpPromptProvider();
    }

    public DispatchResult handleJsonRpc(String rawBody) {
        return handleJsonRpc(rawBody, null);
    }

    public DispatchResult handleJsonRpc(String rawBody, McpServerContext.SessionState sessionState) {
        if (rawBody == null || rawBody.isBlank()) {
            return new DispatchResult(false, false, toJson(errorObj(null, ERR_INVALID_REQUEST, "Empty JSON-RPC payload")));
        }
        JsonNode root;
        try {
            root = JsonSupport.MAPPER.readTree(rawBody);
        } catch (Exception e) {
            return new DispatchResult(false, false, toJson(errorObj(null, ERR_PARSE, "Invalid JSON: " + e.getMessage())));
        }

        McpServerContext.SessionState prevSession = McpServerContext.getSessionState();
        McpServerContext.setSessionState(sessionState);
        try {
            if (root.isArray()) {
                if (root.isEmpty()) {
                    return new DispatchResult(false, false, toJson(errorObj(null, ERR_INVALID_REQUEST, "Empty JSON-RPC batch")));
                }
                List<Map<String, Object>> responses = new ArrayList<>();
                boolean anyInit = false;
                for (JsonNode item : root) {
                    SingleOutcome outcome = processSingle(item, sessionState);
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

            SingleOutcome outcome = processSingle(root, sessionState);
            if (outcome.response() == null) {
                return new DispatchResult(true, outcome.initialized(), null);
            }
            return new DispatchResult(false, outcome.initialized(), toJson(outcome.response()));
        } finally {
            McpServerContext.setSessionState(prevSession);
        }
    }

    private record SingleOutcome(boolean initialized, Map<String, Object> response) {
    }

    private SingleOutcome processSingle(JsonNode req, McpServerContext.SessionState sessionState) {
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

        if (!hasId || method.startsWith("notifications/")) {
            log.debug("MCP notification received: {}", method);
            return new SingleOutcome(false, null);
        }

        try {
            String sessionDsId = sessionState != null
                    ? sessionState.currentDatasheetId(datasheetManager)
                    : datasheetManager.getDefaultDatasheetId();
            return switch (method) {
                case "initialize" -> new SingleOutcome(true, resultObj(id, handleInitialize(params, sessionDsId)));
                case "ping" -> new SingleOutcome(false, resultObj(id, Map.of()));
                case "tools/list" -> new SingleOutcome(false, resultObj(id, Map.of("tools", toolRegistry.listToolDescriptors())));
                case "tools/call" -> new SingleOutcome(false, resultObj(id, handleToolsCall(params, sessionState)));
                case "resources/list" -> new SingleOutcome(false, resultObj(id, Map.of("resources", resourceProvider.listResources(sessionDsId))));
                case "resources/templates/list" -> new SingleOutcome(false, resultObj(id, Map.of("resourceTemplates", resourceProvider.listResourceTemplates())));
                case "resources/read" -> new SingleOutcome(false, resultObj(id, handleResourcesRead(params, sessionState)));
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

    private Map<String, Object> handleInitialize(JsonNode params, String sessionDsId) {
        String requestedVersion = params != null && params.has("protocolVersion") && params.get("protocolVersion").isTextual()
                ? params.get("protocolVersion").asText()
                : PROTOCOL_VERSION;
        String negotiatedVersion = SUPPORTED_VERSIONS.contains(requestedVersion) ? requestedVersion : PROTOCOL_VERSION;

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", Map.of("listChanged", false));
        capabilities.put("resources", Map.of("subscribe", false, "listChanged", false));
        capabilities.put("prompts", Map.of("listChanged", false));

        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", "datasheet-site-mcp");
        serverInfo.put("title", "The Datasheet Site (" + config.siteId() + ")");
        serverInfo.put("version", EngineVersion.versionString());

        String instructions = "Connected to Datasheet Site '" + config.siteId()
                + "' (session datasheet: '" + sessionDsId + "'). "
                + "All resource URIs use full scoped form ds://" + config.siteId() + "/datasheets/<dsId>/... "
                + "Use `list_datasources` and `get_table_schema` to inspect SQL, REST (rest:<id>), "
                + "Git (git:<repo>), and linked ds:// (ds:<id>) datasheets. "
                + "All row mutations (`insert_row`, `update_row`, `delete_row`) are enforced by SitePlugin hooks.";

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("protocolVersion", negotiatedVersion);
        res.put("capabilities", capabilities);
        res.put("serverInfo", serverInfo);
        res.put("instructions", instructions);
        return res;
    }

    private Map<String, Object> handleToolsCall(JsonNode params, McpServerContext.SessionState sessionState) {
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
        String targetDsId = resolveToolDatasheetId(name, arguments, sessionState);
        // Site-level tools that don't require an existing target datasheet (e.g. create/mount/restore/list_datasheets)
        boolean skipLoad = "list_datasheets".equals(name)
                || "create_datasheet".equals(name)
                || "mount_datasheet".equals(name)
                || "restore_datasheet".equals(name)
                || "transfer_datasheet".equals(name)
                || "switch_datasheet".equals(name);
        if (skipLoad) {
            return toolRegistry.callTool(name, arguments);
        }
        DatasheetRuntime rt = datasheetManager.getOrLoadRuntime(targetDsId);
        try {
            return DatasheetContext.withRuntime(rt, () -> toolRegistry.callTool(name, arguments));
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String resolveToolDatasheetId(
            String toolName,
            JsonNode args,
            McpServerContext.SessionState sessionState) {
        String argDsId = (args != null && args.isObject() && args.has("datasheetId") && args.get("datasheetId").isTextual())
                ? args.get("datasheetId").asText("").trim()
                : "";
        boolean fixed = sessionState != null && sessionState.fixedDatasheet();
        String sessionDsId = sessionState != null
                ? sessionState.currentDatasheetId(datasheetManager)
                : datasheetManager.getDefaultDatasheetId();
        if (!argDsId.isEmpty()) {
            if (fixed && !argDsId.equalsIgnoreCase(sessionDsId)) {
                throw new InvalidParamsException(
                        "Tool '" + toolName + "' cannot target datasheet '" + argDsId
                                + "': this MCP session is pinned to '" + sessionDsId + "'");
            }
            return argDsId;
        }
        return sessionDsId;
    }

    private Map<String, Object> handleResourcesRead(JsonNode params, McpServerContext.SessionState sessionState) {
        if (params == null || !params.isObject()) {
            throw new InvalidParamsException("resources/read requires an object 'params'");
        }
        String uri = params.has("uri") && params.get("uri").isTextual() ? params.get("uri").asText() : null;
        if (uri == null || uri.isBlank()) {
            throw new InvalidParamsException("Missing resource 'uri'");
        }

        SiteUri parsed;
        try {
            parsed = SiteUri.parse(uri);
        } catch (Exception e) {
            throw new InvalidParamsException("Invalid ds:// URI: " + uri);
        }
        if (!parsed.getSiteId().equalsIgnoreCase(config.siteId())) {
            throw new ResourceNotFoundException(
                    "Resource URI belongs to Site '" + parsed.getSiteId() + "', but this Site is '" + config.siteId() + "'");
        }

        List<String> rawSegs = parsed.getSegments();
        boolean isSiteInfo = rawSegs.size() == 1 && "info".equalsIgnoreCase(rawSegs.getFirst());
        if (isSiteInfo) {
            try {
                return Map.of("contents", resourceProvider.readResource(uri));
            } catch (IllegalArgumentException e) {
                throw new ResourceNotFoundException(e.getMessage());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        if (!parsed.hasDatasheetScope()) {
            throw new InvalidParamsException(
                    "Resource URI must include datasheet scope (ds://<siteId>/datasheets/<dsId>/...): " + uri);
        }
        String targetDsId = parsed.getDatasheetId();
        if (sessionState != null && sessionState.fixedDatasheet()) {
            String fixed = sessionState.currentDatasheetId(datasheetManager);
            if (!fixed.equalsIgnoreCase(targetDsId)) {
                throw new SecurityException(
                        "Forbidden: this MCP session is pinned to datasheet '" + fixed + "'");
            }
        }

        DatasheetRuntime rt = datasheetManager.getOrLoadRuntime(targetDsId);
        try {
            return DatasheetContext.withRuntime(rt, () -> {
                enforceResourceReadIam(parsed);
                return Map.of("contents", resourceProvider.readResource(uri));
            });
        } catch (SecurityException se) {
            throw se;
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException(e.getMessage());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void enforceResourceReadIam(SiteUri parsed) {
        if (iamService == null || !iamService.isAuthEnabled()) {
            return;
        }
        List<String> segs = parsed.getResourceSegments();
        if (segs.isEmpty()) {
            iamService.requireAdmin();
            return;
        }
        boolean isOpenApi = parsed.isEndpointUri()
                && segs.size() == 2
                && "openapi.json".equalsIgnoreCase(segs.get(1));
        boolean isRootMeta = segs.size() == 1
                && ("info".equalsIgnoreCase(segs.getFirst())
                        || "views".equalsIgnoreCase(segs.getFirst())
                        || "updates".equalsIgnoreCase(segs.getFirst())
                        || "reports".equalsIgnoreCase(segs.getFirst()));
        if (segs.size() == 2 && "updates".equalsIgnoreCase(segs.getFirst())) {
            iamService.requireResourcePermission(IamResourceType.UPDATE, segs.get(1), IamAction.READ);
        } else if (parsed.isReportUri() && segs.size() == 2) {
            var p = iamService.currentPrincipalOrDefault();
            if (!iamService.hasResourcePermission(p, IamResourceType.REPORT, segs.get(1), IamAction.READ)
                    && !iamService.hasTablePermission(p, "reports", segs.get(1), "read")) {
                throw new SecurityException("Forbidden: missing 'read' permission on report '" + segs.get(1) + "'");
            }
        } else if (!isOpenApi && !isRootMeta && segs.size() >= 3
                && segs.getFirst().toLowerCase(Locale.ROOT).startsWith("git:")
                && "files".equalsIgnoreCase(segs.get(1))) {
            iamService.requireTablePermission(segs.getFirst(), "files", "read");
        } else if (!isOpenApi && !isRootMeta && segs.size() == 3
                && ("schema".equalsIgnoreCase(segs.get(2)) || "rows".equalsIgnoreCase(segs.get(2)))) {
            if ("views".equalsIgnoreCase(segs.get(0))) {
                var p = iamService.currentPrincipalOrDefault();
                if (!iamService.hasResourcePermission(p, IamResourceType.VIEW, segs.get(1), IamAction.READ)
                        && !iamService.hasTablePermission(p, "views", segs.get(1), "read")) {
                    throw new SecurityException("Forbidden: missing 'read' permission on view '" + segs.get(1) + "'");
                }
            } else {
                iamService.requireTablePermission(segs.get(0), segs.get(1), "read");
            }
        } else if (!isOpenApi && !isRootMeta && parsed.isViewUri() && parsed.getViewName() != null) {
            var p = iamService.currentPrincipalOrDefault();
            if (!iamService.hasResourcePermission(p, IamResourceType.VIEW, parsed.getViewName(), IamAction.READ)
                    && !iamService.hasTablePermission(p, "views", parsed.getViewName(), "read")) {
                throw new SecurityException("Forbidden: missing 'read' permission on view '" + parsed.getViewName() + "'");
            }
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
