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
import org.reldb.datasheet.iam.IamPrincipal;
import org.reldb.datasheet.iam.IamResourceType;
import org.reldb.datasheet.iam.IamService;
import org.reldb.datasheet.provider.DataProviderRegistry;
import org.reldb.datasheet.sdk.SiteUri;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.store.DatasheetContext;
import org.reldb.datasheet.store.DatasheetManager;
import org.reldb.datasheet.store.DatasheetRuntime;
import org.reldb.datasheet.tx.TransactionCoordinator;

import java.io.Serial;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
    @Getter
    private final DatasheetManager datasheetManager;
    private final IamService iamService;
    @Getter
    private final McpAccessPolicy accessPolicy = new McpAccessPolicy();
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
        McpAccessPolicy.validateConfiguredToolNames(config.mcpPolicy(), "Site CLI/environment");
    }

    public McpAccessPolicy.ResolvedPolicy resolvePolicyForDatasheet(
            String datasheetId,
            McpServerContext.TransportKind transport,
            boolean fixedDatasheet) {
        boolean authEnabled = iamService != null && iamService.isAuthEnabled();
        IamService.PrincipalAccessSummary rbac;
        if (!authEnabled) {
            rbac = IamService.PrincipalAccessSummary.FULL_ADMIN;
        } else {
            IamPrincipal principal = iamService.currentPrincipalOrDefault();
            rbac = iamService.summarizePrincipalAccess(principal, datasheetId);
        }
        McpPolicyConfig dsPolicy = datasheetManager != null ? datasheetManager.getMcpPolicy(datasheetId) : null;
        return accessPolicy.resolve(
                config.mcpPolicy(),
                dsPolicy,
                transport == null ? McpServerContext.TransportKind.HTTP : transport,
                fixedDatasheet,
                authEnabled,
                config.coreOnly(),
                rbac,
                datasheetId);
    }

    public McpProfile resolveStartupProfile(
            McpServerContext.TransportKind transport,
            McpServerContext.SessionState sessionState) {
        String dsId = sessionState != null
                ? sessionState.currentDatasheetId(datasheetManager)
                : datasheetManager.getDefaultDatasheetId();
        boolean fixed = sessionState != null && sessionState.fixedDatasheet();
        return resolvePolicyForDatasheet(dsId, transport, fixed).effectiveProfile();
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
            McpServerContext.TransportKind transport = sessionState != null
                    ? sessionState.transport()
                    : McpServerContext.TransportKind.HTTP;
            boolean fixed = sessionState != null && sessionState.fixedDatasheet();
            return switch (method) {
                case "initialize" -> new SingleOutcome(true, resultObj(id, handleInitialize(params, sessionDsId, sessionState)));
                case "ping" -> new SingleOutcome(false, resultObj(id, Map.of()));
                case "tools/list" -> {
                    McpAccessPolicy.ResolvedPolicy resolved = resolvePolicyForDatasheet(sessionDsId, transport, fixed);
                    yield new SingleOutcome(false, resultObj(id, Map.of("tools", toolRegistry.listToolDescriptors(accessPolicy, resolved))));
                }
                case "tools/call" -> new SingleOutcome(false, resultObj(id, handleToolsCall(params, sessionState)));
                case "resources/list" -> new SingleOutcome(false, resultObj(id, Map.of("resources", resourceProvider.listResources(sessionDsId))));
                case "resources/templates/list" -> new SingleOutcome(false, resultObj(id, Map.of("resourceTemplates", resourceProvider.listResourceTemplates())));
                case "resources/read" -> new SingleOutcome(false, resultObj(id, handleResourcesRead(params, sessionState)));
                case "prompts/list" -> new SingleOutcome(false, resultObj(id, Map.of("prompts", promptProvider.listPrompts())));
                case "prompts/get" -> new SingleOutcome(false, resultObj(id, handlePromptsGet(params)));
                default -> new SingleOutcome(false, errorObj(id, ERR_METHOD_NOT_FOUND, "Method not found: " + method));
            };
        } catch (McpForbiddenException e) {
            return new SingleOutcome(false, errorObj(id, ERR_FORBIDDEN, e.getMessage(), e.data()));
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

    private Map<String, Object> handleInitialize(
            JsonNode params,
            String sessionDsId,
            McpServerContext.SessionState sessionState) {
        if (params != null && params.has("clientInfo") && params.get("clientInfo").isObject()) {
            JsonNode nameNode = params.get("clientInfo").get("name");
            if (nameNode != null && nameNode.isTextual() && !nameNode.asText().isBlank() && sessionState != null) {
                sessionState.clientName().set(nameNode.asText().trim());
            }
        }
        String requestedVersion = params != null && params.has("protocolVersion") && params.get("protocolVersion").isTextual()
                ? params.get("protocolVersion").asText()
                : PROTOCOL_VERSION;
        String negotiatedVersion = SUPPORTED_VERSIONS.contains(requestedVersion) ? requestedVersion : PROTOCOL_VERSION;

        McpServerContext.TransportKind transport = sessionState != null
                ? sessionState.transport()
                : McpServerContext.TransportKind.HTTP;
        boolean fixed = sessionState != null && sessionState.fixedDatasheet();
        McpAccessPolicy.ResolvedPolicy resolved = resolvePolicyForDatasheet(sessionDsId, transport, fixed);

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
                + "Active MCP profile: '" + resolved.effectiveProfile().wireName() + "'. "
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
        long startNanos = System.nanoTime();
        String sessionDsId = sessionState != null
                ? sessionState.currentDatasheetId(datasheetManager)
                : datasheetManager.getDefaultDatasheetId();
        McpServerContext.TransportKind transport = sessionState != null
                ? sessionState.transport()
                : McpServerContext.TransportKind.HTTP;
        boolean fixed = sessionState != null && sessionState.fixedDatasheet();
        String clientName = sessionState != null ? sessionState.clientName().get() : null;
        String principal = currentPrincipalSubject();
        String auditToolName = "unknown";
        String auditDsId = sessionDsId;
        String auditTargetUri = null;
        JsonNode auditArgs = null;
        String auditHookStatus = McpAuditRecord.HOOK_NONE;
        String auditHookMessage = null;
        String auditOutcome = McpAuditRecord.OUTCOME_ERROR;
        try {
            if (params == null || !params.isObject()) {
                throw new InvalidParamsException("tools/call requires an object 'params'");
            }
            String name = params.has("name") && params.get("name").isTextual() ? params.get("name").asText() : null;
            if (name == null || name.isBlank()) {
                throw new InvalidParamsException("Missing tool 'name'");
            }
            auditToolName = name.trim();
            auditArgs = params.get("arguments");
            if (!toolRegistry.hasTool(name)) {
                throw new InvalidParamsException("Unknown tool: " + name);
            }
            String canonicalName = toolRegistry.canonicalToolName(name);
            auditToolName = canonicalName;
            String targetDsId = resolveToolDatasheetId(canonicalName, auditArgs, sessionState);
            // Site-level tools that don't require an existing target datasheet (e.g. create/mount/restore/list_datasheets)
            boolean skipLoad = "list_datasheets".equals(canonicalName)
                    || "create_datasheet".equals(canonicalName)
                    || "mount_datasheet".equals(canonicalName)
                    || "restore_datasheet".equals(canonicalName)
                    || "transfer_datasheet".equals(canonicalName)
                    || "switch_datasheet".equals(canonicalName);
            String policyDsId = skipLoad ? sessionDsId : targetDsId;
            auditDsId = policyDsId;
            auditTargetUri = deriveTargetUri(policyDsId, auditArgs);

            McpAccessPolicy.ResolvedPolicy resolved = resolvePolicyForDatasheet(policyDsId, transport, fixed);
            McpAccessPolicy.AuthorizationDecision decision = accessPolicy.authorizeCall(canonicalName, auditArgs, resolved);
            if (!decision.allowed()) {
                throw new McpForbiddenException(decision.message(), decision.data());
            }

            Map<String, Object> result;
            if (skipLoad) {
                result = toolRegistry.callTool(canonicalName, auditArgs);
            } else {
                final JsonNode callArgs = auditArgs;
                DatasheetRuntime rt = datasheetManager.getOrLoadRuntime(targetDsId);
                result = DatasheetContext.withRuntime(rt, () -> toolRegistry.callTool(canonicalName, callArgs));
            }
            AuditClassification cls = classifyToolResult(result);
            auditOutcome = cls.outcome();
            auditHookStatus = cls.hookStatus();
            auditHookMessage = cls.hookMessage();
            return result;
        } catch (McpForbiddenException | SecurityException e) {
            auditOutcome = McpAuditRecord.OUTCOME_DENIED;
            auditHookMessage = e.getMessage();
            throw e;
        } catch (RuntimeException re) {
            auditOutcome = McpAuditRecord.OUTCOME_ERROR;
            auditHookMessage = re.getMessage();
            throw re;
        } catch (Exception e) {
            auditOutcome = McpAuditRecord.OUTCOME_ERROR;
            auditHookMessage = e.getMessage();
            throw new RuntimeException(e);
        } finally {
            recordAuditQuietly(
                    transport,
                    auditDsId,
                    principal,
                    clientName,
                    auditToolName,
                    auditTargetUri,
                    auditArgs,
                    auditHookStatus,
                    auditHookMessage,
                    auditOutcome,
                    startNanos);
        }
    }

    private record AuditClassification(String outcome, String hookStatus, String hookMessage) {
    }

    private static AuditClassification classifyToolResult(Map<String, Object> result) {
        if (result == null) {
            return new AuditClassification(McpAuditRecord.OUTCOME_OK, McpAuditRecord.HOOK_NONE, null);
        }
        boolean isError = Boolean.TRUE.equals(result.get("isError"));
        Object scObj = result.get("structuredContent");
        String status = null;
        String reason = null;
        if (scObj instanceof Map<?, ?> sc) {
            Object statusVal = sc.get("status");
            if (statusVal != null) {
                status = String.valueOf(statusVal).trim().toUpperCase(Locale.ROOT);
            }
            Object reasonVal = sc.get("reason");
            if (reasonVal == null) {
                reasonVal = sc.get("error");
            }
            if (reasonVal == null) {
                reasonVal = sc.get("message");
            }
            if (reasonVal != null) {
                reason = String.valueOf(reasonVal);
            }
            if ("DRY_RUN".equals(status)) {
                Object approvedObj = sc.get("approved");
                boolean ok = !Boolean.FALSE.equals(approvedObj);
                return new AuditClassification(
                        isError || !ok ? McpAuditRecord.OUTCOME_DENIED : McpAuditRecord.OUTCOME_OK,
                        ok ? McpAuditRecord.HOOK_APPROVED : McpAuditRecord.HOOK_REJECTED,
                        reason);
            }
            if (sc.get("rejectedCount") instanceof Number n && n.intValue() > 0) {
                String rejMsg = reason;
                if (rejMsg == null && sc.get("sampleOutcomes") instanceof List<?> outcomes) {
                    for (Object item : outcomes) {
                        if (item instanceof Map<?, ?> m && "REJECTED".equalsIgnoreCase(String.valueOf(m.get("action")))) {
                            Object msgObj = m.get("message");
                            if (msgObj != null && !String.valueOf(msgObj).isBlank()) {
                                rejMsg = String.valueOf(msgObj);
                                break;
                            }
                        }
                    }
                }
                return new AuditClassification(McpAuditRecord.OUTCOME_DENIED, McpAuditRecord.HOOK_REJECTED, rejMsg);
            }
        }
        if ("REJECTED".equals(status)) {
            return new AuditClassification(McpAuditRecord.OUTCOME_DENIED, McpAuditRecord.HOOK_REJECTED, reason);
        }
        if ("APPROVED".equals(status) || "STAGED".equals(status)) {
            return new AuditClassification(
                    isError ? McpAuditRecord.OUTCOME_ERROR : McpAuditRecord.OUTCOME_OK,
                    McpAuditRecord.HOOK_APPROVED,
                    reason);
        }
        return new AuditClassification(
                isError ? McpAuditRecord.OUTCOME_ERROR : McpAuditRecord.OUTCOME_OK,
                McpAuditRecord.HOOK_NONE,
                isError ? reason : null);
    }

    private String deriveTargetUri(String dsId, JsonNode args) {
        if (args != null && args.isObject()) {
            JsonNode uriNode = args.get("uri");
            if (uriNode != null && uriNode.isTextual() && !uriNode.asText().isBlank()) {
                return McpAuditRedactor.redactUri(uriNode.asText().trim());
            }
            String subDs = args.has("datasourceId") && args.get("datasourceId").isTextual()
                    ? args.get("datasourceId").asText("").trim() : "";
            String tbl = args.has("tableName") && args.get("tableName").isTextual()
                    ? args.get("tableName").asText("").trim() : "";
            String pk = args.has("primaryKey") && args.get("primaryKey").isTextual()
                    ? args.get("primaryKey").asText("").trim() : "";
            if (!subDs.isEmpty()) {
                StringBuilder sb = new StringBuilder("ds://").append(config.siteId())
                        .append("/datasheets/").append(dsId == null ? "" : dsId)
                        .append("/").append(subDs);
                if (!tbl.isEmpty()) {
                    sb.append("/").append(tbl);
                    if (!pk.isEmpty()) {
                        sb.append("/").append(pk);
                    }
                }
                return McpAuditRedactor.redactUri(sb.toString());
            }
        }
        return dsId == null || dsId.isBlank()
                ? "ds://" + config.siteId()
                : McpAuditRedactor.redactUri("ds://" + config.siteId() + "/datasheets/" + dsId);
    }

    private String currentPrincipalSubject() {
        if (iamService == null) {
            return "anonymous";
        }
        try {
            IamPrincipal p = iamService.currentPrincipalOrDefault();
            if (p == null || p.subject() == null || p.subject().isBlank()) {
                return "anonymous";
            }
            return p.subject();
        } catch (Exception e) {
            return "anonymous";
        }
    }

    private void recordAuditQuietly(
            McpServerContext.TransportKind transport,
            String datasheetId,
            String principal,
            String clientName,
            String toolName,
            String targetUri,
            JsonNode args,
            String hookStatus,
            String hookMessage,
            String outcome,
            long startNanos) {
        if (iamService == null) {
            return;
        }
        try {
            long nowMs = System.currentTimeMillis();
            long durationMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            String id = "mcpa_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            McpAuditRecord record = new McpAuditRecord(
                    id,
                    nowMs,
                    Instant.ofEpochMilli(nowMs).toString(),
                    transport == null ? McpServerContext.TransportKind.HTTP.name() : transport.name(),
                    config.siteId(),
                    datasheetId,
                    principal,
                    clientName,
                    toolName,
                    McpAuditRedactor.redactUri(targetUri),
                    McpAuditRedactor.redactArguments(args),
                    hookStatus,
                    McpAuditRedactor.redactMessage(hookMessage),
                    outcome,
                    durationMs);
            iamService.recordMcpAudit(record);
        } catch (Exception auditEx) {
            log.warn("Failed to record MCP audit entry for '{}': {}", toolName, auditEx.getMessage());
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
        long startNanos = System.nanoTime();
        McpServerContext.TransportKind transport = sessionState != null
                ? sessionState.transport()
                : McpServerContext.TransportKind.HTTP;
        String clientName = sessionState != null ? sessionState.clientName().get() : null;
        String principal = currentPrincipalSubject();
        String auditUri = (params != null && params.isObject() && params.has("uri") && params.get("uri").isTextual())
                ? params.get("uri").asText()
                : null;
        String auditDsId = sessionState != null
                ? sessionState.currentDatasheetId(datasheetManager)
                : datasheetManager.getDefaultDatasheetId();
        try {
            if (params == null || !params.isObject()) {
                throw new InvalidParamsException("resources/read requires an object 'params'");
            }
            String uri = params.has("uri") && params.get("uri").isTextual() ? params.get("uri").asText() : null;
            if (uri == null || uri.isBlank()) {
                throw new InvalidParamsException("Missing resource 'uri'");
            }
            auditUri = uri;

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
            auditDsId = targetDsId;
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
                    List<String> resSegs = parsed.getResourceSegments();
                    if (config.coreOnly() && !resSegs.isEmpty()
                            && DataProviderRegistry.isTier3VirtualDatasource(resSegs.getFirst())) {
                        throw new McpForbiddenException(
                                "Resource URI '" + uri + "' is disabled in --core-only mode",
                                Map.of("reason", "CORE_ONLY_MODE", "uri", uri));
                    }
                    enforceResourceReadIam(parsed);
                    return Map.of("contents", resourceProvider.readResource(uri));
                });
            } catch (McpForbiddenException | SecurityException se) {
                throw se;
            } catch (IllegalArgumentException e) {
                throw new ResourceNotFoundException(e.getMessage());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        } catch (McpForbiddenException | SecurityException se) {
            recordAuditQuietly(
                    transport, auditDsId, principal, clientName, "resources/read", auditUri, params,
                    McpAuditRecord.HOOK_NONE, se.getMessage(), McpAuditRecord.OUTCOME_DENIED, startNanos);
            throw se;
        } catch (RuntimeException re) {
            recordAuditQuietly(
                    transport, auditDsId, principal, clientName, "resources/read", auditUri, params,
                    McpAuditRecord.HOOK_NONE, re.getMessage(), McpAuditRecord.OUTCOME_ERROR, startNanos);
            throw re;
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
        return errorObj(id, code, message, null);
    }

    private static Map<String, Object> errorObj(Object id, int code, String message, Map<String, Object> data) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message == null ? "MCP error" : message);
        if (data != null && !data.isEmpty()) {
            err.put("data", data);
        }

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

    private static final class McpForbiddenException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final transient Map<String, Object> data;

        McpForbiddenException(String message, Map<String, Object> data) {
            super(message);
            this.data = data == null ? Map.of() : data;
        }

        Map<String, Object> data() {
            return data;
        }
    }
}
