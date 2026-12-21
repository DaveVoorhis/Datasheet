package org.reldb.datasheet.debug;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.execution.ContainerLogicExecutor;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Debug adapter for Node.js plugins using Node's built-in V8 Inspector
 * ({@code node:inspector}) speaking Chrome DevTools Protocol over loopback WebSocket.
 */
@Slf4j
public class JsV8DebugAdapter implements LanguageDebugAdapter {

    private static final Pattern ARTIFACT_SUFFIX_PATTERN =
            Pattern.compile("/artifacts/workspace_[^/]+/(.+)$");
    private static final Pattern LOGPOINT_EXPR_PATTERN = Pattern.compile("\\{([^{}]+)}");

    private final CodeWorkspaceManager codeWorkspaceManager;
    private final LocalWorkerManager localWorkerManager;
    private final ContainerLogicExecutor containerExecutor;
    private final DebugEventListener listener;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final AtomicInteger nextCmdId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, CompletableFuture<JsonNode>> pendingCmds = new ConcurrentHashMap<>();
    private final ExecutorService eventExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "js-debug-cdp-events");
        t.setDaemon(true);
        return t;
    });

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile String workerBaseUrl;
    private volatile WebSocket cdpSocket;
    private volatile DebugModels.DebugPausedState pausedState;

    private final Map<String, String> scriptIdToWsPath = new ConcurrentHashMap<>();
    private final Map<String, String> realPathToWsPath = new ConcurrentHashMap<>();
    private final Map<String, DebugModels.DebugBreakpoint> cdpBpIdToModel = new ConcurrentHashMap<>();
    private final Map<String, DebugModels.DebugBreakpoint> modelIdToBp = new ConcurrentHashMap<>();
    private final Map<String, List<JsonNode>> frameIdToScopes = new ConcurrentHashMap<>();
    private final Map<String, JsonNode> frameIdToThis = new ConcurrentHashMap<>();
    private final Map<Long, String> varRefToObjectId = new ConcurrentHashMap<>();
    private final AtomicLong nextVarRef = new AtomicLong(1);
    private final Object bpLock = new Object();
    private volatile String tempCdpBpId = null;
    private volatile boolean breakOnUncaughtExceptions = false;

    public JsV8DebugAdapter(
            CodeWorkspaceManager codeWorkspaceManager,
            LocalWorkerManager localWorkerManager,
            ContainerLogicExecutor containerExecutor,
            DebugEventListener listener) {
        this.codeWorkspaceManager = codeWorkspaceManager;
        this.localWorkerManager = localWorkerManager;
        this.containerExecutor = containerExecutor;
        this.listener = listener;
    }

    @Override
    public String runtime() {
        return "js";
    }

    @Override
    public void start() throws Exception {
        if (running.get()) {
            return;
        }
        String exe = LocalWorkerManager.findNodeExecutable();
        if (exe == null) {
            throw new IllegalStateException("Node.js ('node') executable not found");
        }
        localWorkerManager.ensureLocalWorker("js", codeWorkspaceManager.getActiveCodeDir());
        String baseUrl = localWorkerManager.getManagedWorkerBaseUrl("js");
        if (baseUrl == null) {
            throw new IllegalStateException("Local Node.js worker is not running");
        }
        this.workerBaseUrl = baseUrl;

        JsonNode enableResp = postWorkerDebug("/_debug/enable", Map.of());
        String wsUrl = enableResp.path("wsUrl").asText("");
        if (wsUrl.isBlank()) {
            throw new IllegalStateException("Node.js worker did not return an inspector wsUrl");
        }

        StringBuilder msgBuf = new StringBuilder();
        this.cdpSocket = httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        msgBuf.append(data);
                        if (last) {
                            String full = msgBuf.toString();
                            msgBuf.setLength(0);
                            handleCdpMessage(full);
                        }
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        if (running.compareAndSet(true, false)) {
                            failPendingCommands("CDP WebSocket closed");
                            listener.onSessionStopped("js", reason == null || reason.isBlank() ? "Inspector disconnected" : reason);
                        }
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        failPendingCommands("CDP WebSocket error: " + error.getMessage());
                    }
                })
                .get(10, TimeUnit.SECONDS);

        running.set(true);

        sendCdp("Debugger.enable", Map.of());
        sendCdp("Runtime.enable", Map.of());
        if (breakOnUncaughtExceptions) {
            try {
                sendCdp("Debugger.setPauseOnExceptions", Map.of("state", "all"));
            } catch (Exception ignored) {
            }
        }
        try {
            sendCdp("Debugger.setAsyncCallStackDepth", Map.of("maxDepth", 16));
        } catch (Exception ignored) {
        }

        pushWorkspaceBundleAndRecordPaths();
        log.info("Attached JS V8 Inspector debugger at {}", wsUrl);
    }

    @Override
    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        clearPauseState();
        WebSocket ws = this.cdpSocket;
        this.cdpSocket = null;
        if (ws != null) {
            try {
                for (String cdpId : List.copyOf(cdpBpIdToModel.keySet())) {
                    try {
                        sendCdpWithSocket(ws, "Debugger.removeBreakpoint", Map.of("breakpointId", cdpId), 2);
                    } catch (Exception ignored) {
                    }
                }
                cdpBpIdToModel.clear();
                String tempId = this.tempCdpBpId;
                this.tempCdpBpId = null;
                if (tempId != null && !tempId.isBlank()) {
                    try {
                        sendCdpWithSocket(ws, "Debugger.removeBreakpoint", Map.of("breakpointId", tempId), 2);
                    } catch (Exception ignored) {
                    }
                }
                try {
                    sendCdpWithSocket(ws, "Debugger.setPauseOnExceptions", Map.of("state", "none"), 2);
                } catch (Exception ignored) {
                }
                try {
                    sendCdpWithSocket(ws, "Debugger.resume", Map.of(), 2);
                } catch (Exception ignored) {
                }
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "stop").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
        }
        failPendingCommands("JS debug session stopped");
        if (workerBaseUrl != null) {
            try {
                postWorkerDebug("/_debug/disable", Map.of());
            } catch (Exception ignored) {
            }
        }
        eventExecutor.shutdownNow();
        if (wasRunning) {
            listener.onSessionStopped("js", "Stopped");
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isPaused() {
        return pausedState != null;
    }

    @Override
    public DebugModels.DebugPausedState currentPausedState() {
        return pausedState;
    }

    @Override
    public List<DebugModels.DebugBreakpoint> syncBreakpoints(List<DebugModels.DebugBreakpoint> breakpoints) {
        List<DebugModels.DebugBreakpoint> jsBps = (breakpoints == null ? List.<DebugModels.DebugBreakpoint>of() : breakpoints)
                .stream()
                .filter(bp -> "js".equals(DebugModels.DebugBreakpoint.inferLanguage(bp.file())))
                .toList();
        synchronized (bpLock) {
            modelIdToBp.clear();
            for (DebugModels.DebugBreakpoint bp : jsBps) {
                modelIdToBp.put(bp.id(), bp);
            }
            if (!running.get() || cdpSocket == null) {
                return jsBps;
            }
            for (String cdpId : List.copyOf(cdpBpIdToModel.keySet())) {
                try {
                    sendCdp("Debugger.removeBreakpoint", Map.of("breakpointId", cdpId));
                } catch (Exception ignored) {
                }
            }
            cdpBpIdToModel.clear();

            List<DebugModels.DebugBreakpoint> result = new ArrayList<>();
            for (DebugModels.DebugBreakpoint bp : jsBps) {
                if (!bp.enabled()) {
                    result.add(bp.withVerified(false));
                    continue;
                }
                String urlRegex = buildArtifactUrlRegex(bp.file());
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("lineNumber", Math.max(0, bp.line() - 1));
                params.put("urlRegex", urlRegex);
                boolean isLogpoint = bp.logMessage() != null && !bp.logMessage().isBlank();
                if (!isLogpoint && bp.condition() != null && !bp.condition().isBlank()) {
                    params.put("condition", bp.condition().trim());
                }
                try {
                    JsonNode resp = sendCdp("Debugger.setBreakpointByUrl", params);
                    String cdpId = resp.path("breakpointId").asText("");
                    boolean hasLoc = resp.path("locations").isArray() && !resp.path("locations").isEmpty();
                    boolean knownScript = scriptIdToWsPath.values().stream()
                            .anyMatch(p -> p.equalsIgnoreCase(DebugModels.DebugBreakpoint.normalizeFile(bp.file())));
                    DebugModels.DebugBreakpoint updated = bp.withVerified(hasLoc || knownScript);
                    if (!cdpId.isBlank()) {
                        cdpBpIdToModel.put(cdpId, updated);
                    }
                    result.add(updated);
                } catch (Exception e) {
                    log.debug("Failed setting JS breakpoint {}:{}: {}", bp.file(), bp.line(), e.getMessage());
                    result.add(bp.withVerified(false));
                }
            }
            return result;
        }
    }

    @Override
    public void onWorkspaceReloaded() {
        if (!running.get()) {
            return;
        }
        pushWorkspaceBundleAndRecordPaths();
        List<DebugModels.DebugBreakpoint> current = new ArrayList<>(modelIdToBp.values());
        List<DebugModels.DebugBreakpoint> synced = syncBreakpoints(current);
        listener.onBreakpointsChanged("js", synced);
    }

    @Override
    public void command(String action, String threadId) throws Exception {
        if (!running.get()) {
            throw new IllegalStateException("JS debug session is not running");
        }
        String act = action == null ? "continue" : action.trim();
        String method = switch (act) {
            case "continue" -> "Debugger.resume";
            case "stepOver" -> "Debugger.stepOver";
            case "stepInto" -> "Debugger.stepInto";
            case "stepOut" -> "Debugger.stepOut";
            case "pause" -> "Debugger.pause";
            default -> throw new IllegalArgumentException("Unsupported debug command: " + act);
        };
        if (!"pause".equals(act)) {
            clearTempBreakpoint();
        }
        sendCdp(method, Map.of());
    }

    @Override
    public void runToCursor(String file, int line, String threadId) throws Exception {
        if (!running.get() || cdpSocket == null || pausedState == null) {
            throw new IllegalStateException("No paused JS frame to run to cursor");
        }
        clearTempBreakpoint();
        JsonNode resp = sendCdp("Debugger.setBreakpointByUrl", Map.of(
                "lineNumber", Math.max(0, line - 1),
                "urlRegex", buildArtifactUrlRegex(file)));
        String cdpId = resp.path("breakpointId").asText("");
        if (!cdpId.isBlank() && !cdpBpIdToModel.containsKey(cdpId)) {
            tempCdpBpId = cdpId;
        }
        sendCdp("Debugger.resume", Map.of());
    }

    @Override
    public void setBreakOnUncaughtExceptions(boolean enabled) throws Exception {
        this.breakOnUncaughtExceptions = enabled;
        if (running.get() && cdpSocket != null) {
            sendCdp("Debugger.setPauseOnExceptions", Map.of("state", enabled ? "all" : "none"));
        }
    }

    private void clearTempBreakpoint() {
        String tempId = this.tempCdpBpId;
        this.tempCdpBpId = null;
        if (tempId != null && !tempId.isBlank() && !cdpBpIdToModel.containsKey(tempId)) {
            try {
                sendCdp("Debugger.removeBreakpoint", Map.of("breakpointId", tempId));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public List<DebugModels.DebugVariable> getVariables(String frameId, long variablesReference) throws Exception {
        if (variablesReference > 0) {
            String objectId = varRefToObjectId.get(variablesReference);
            if (objectId == null) {
                return List.of();
            }
            return fetchObjectProperties(objectId);
        }
        List<JsonNode> scopes = frameId != null ? frameIdToScopes.get(frameId) : null;
        if (scopes == null && pausedState != null && !pausedState.frames().isEmpty()) {
            scopes = frameIdToScopes.get(pausedState.frames().getFirst().frameId());
            frameId = pausedState.frames().getFirst().frameId();
        }
        if (scopes == null) {
            return List.of();
        }
        List<DebugModels.DebugVariable> out = new ArrayList<>();
        JsonNode thisObj = frameId != null ? frameIdToThis.get(frameId) : null;
        if (thisObj != null && !"undefined".equals(thisObj.path("type").asText())) {
            out.add(toDebugVariable("this", thisObj));
        }
        for (JsonNode scope : scopes) {
            String scopeType = scope.path("type").asText("");
            if ("local".equals(scopeType) || "closure".equals(scopeType) || "block".equals(scopeType)) {
                String objId = scope.path("object").path("objectId").asText("");
                if (!objId.isBlank()) {
                    out.addAll(fetchObjectProperties(objId));
                }
            }
        }
        return out;
    }

    @Override
    public DebugModels.DebugEvalResult evaluate(String frameId, String expression) throws Exception {
        if (pausedState == null) {
            return DebugModels.DebugEvalResult.failure("JS debugger is not paused");
        }
        String effectiveFrameId = (frameId != null && !frameId.isBlank())
                ? frameId
                : (pausedState.frames().isEmpty() ? null : pausedState.frames().getFirst().frameId());
        if (effectiveFrameId == null) {
            return DebugModels.DebugEvalResult.failure("No active JS call frame");
        }
        JsonNode resp = sendCdp("Debugger.evaluateOnCallFrame", Map.of(
                "callFrameId", effectiveFrameId,
                "expression", expression,
                "generatePreview", true,
                "includeCommandLineAPI", true,
                "silent", true));
        if (resp.has("exceptionDetails")) {
            JsonNode ex = resp.path("exceptionDetails");
            String msg = ex.path("exception").path("description").asText(ex.path("text").asText("Evaluation error"));
            return DebugModels.DebugEvalResult.failure(msg);
        }
        JsonNode result = resp.path("result");
        DebugModels.DebugVariable v = toDebugVariable("result", result);
        return DebugModels.DebugEvalResult.success(v.value(), v.type(), v.variablesReference());
    }

    private void pushWorkspaceBundleAndRecordPaths() {
        try {
            JsonNode loadResp = containerExecutor.pushLiveWorkspaceBundleToWorker(workerBaseUrl, "js");
            if (loadResp != null && loadResp.has("fileMap") && loadResp.get("fileMap").isObject()) {
                for (var entry : loadResp.get("fileMap").properties()) {
                    String normRel = DebugModels.DebugBreakpoint.normalizeFile(entry.getKey());
                    String wsPath = normRel.startsWith("js/") ? normRel : "js/" + normRel;
                    realPathToWsPath.put(entry.getValue().asText().replace('\\', '/'), wsPath);
                }
            }
        } catch (Exception e) {
            log.debug("Failed pushing JS workspace bundle for debugging: {}", e.getMessage());
        }
    }

    private void handleCdpMessage(String raw) {
        JsonNode msg;
        try {
            msg = JsonSupport.MAPPER.readTree(raw);
        } catch (Exception e) {
            return;
        }
        if (msg.has("id")) {
            int id = msg.get("id").asInt();
            CompletableFuture<JsonNode> fut = pendingCmds.remove(id);
            if (fut != null) {
                if (msg.has("error")) {
                    fut.completeExceptionally(new RuntimeException(msg.path("error").path("message").asText("CDP error")));
                } else {
                    fut.complete(msg.path("result"));
                }
            }
            return;
        }
        String method = msg.path("method").asText("");
        JsonNode params = msg.path("params");
        eventExecutor.submit(() -> handleCdpEvent(method, params));
    }

    private void handleCdpEvent(String method, JsonNode params) {
        try {
            switch (method) {
                case "Debugger.scriptParsed" -> {
                    String scriptId = params.path("scriptId").asText("");
                    String url = params.path("url").asText("");
                    String wsPath = mapUrlToWorkspacePath(url);
                    if (!scriptId.isBlank() && wsPath != null) {
                        scriptIdToWsPath.put(scriptId, wsPath);
                        markBreakpointsVerifiedForFile(wsPath);
                    }
                }
                case "Debugger.breakpointResolved" -> {
                    String cdpId = params.path("breakpointId").asText("");
                    DebugModels.DebugBreakpoint existing = cdpBpIdToModel.get(cdpId);
                    if (existing != null && !existing.verified()) {
                        DebugModels.DebugBreakpoint updated = existing.withVerified(true);
                        cdpBpIdToModel.put(cdpId, updated);
                        modelIdToBp.put(updated.id(), updated);
                        listener.onBreakpointsChanged("js", new ArrayList<>(modelIdToBp.values()));
                    }
                }
                case "Debugger.paused" -> handlePausedEvent(params);
                case "Debugger.resumed" -> {
                    clearPauseState();
                    listener.onResumed("js");
                }
                case "Runtime.consoleAPICalled" -> {
                    String type = params.path("type").asText("log");
                    StringBuilder sb = new StringBuilder();
                    JsonNode args = params.path("args");
                    if (args.isArray()) {
                        for (int i = 0; i < args.size(); i++) {
                            if (i > 0) sb.append(' ');
                            sb.append(formatRemoteObject(args.get(i)));
                        }
                    }
                    String level = "error".equals(type) ? "error" : ("warning".equals(type) || "warn".equals(type) ? "warn" : "stdout");
                    listener.onConsole(new DebugModels.DebugConsoleEvent("js", level, sb.toString(), null, null, System.currentTimeMillis()));
                }
                default -> {
                }
            }
        } catch (Exception e) {
            log.debug("Error handling CDP event {}: {}", method, e.getMessage());
        }
    }

    private void handlePausedEvent(JsonNode params) {
        JsonNode callFrames = params.path("callFrames");
        if (!callFrames.isArray() || callFrames.isEmpty()) {
            try {
                sendCdp("Debugger.resume", Map.of());
            } catch (Exception ignored) {
            }
            return;
        }
        JsonNode topFrame = callFrames.get(0);
        String topFrameId = topFrame.path("callFrameId").asText("");
        String topScriptId = topFrame.path("location").path("scriptId").asText("");
        int topLine = topFrame.path("location").path("lineNumber").asInt(0) + 1;
        String topFile = scriptIdToWsPath.get(topScriptId);
        if (topFile == null) {
            topFile = mapUrlToWorkspacePath(topFrame.path("url").asText(""));
        }

        // Check logpoint hits first: evaluate, emit CONSOLE, and resume unless a step landed here
        String reasonRaw = params.path("reason").asText("other");
        boolean pauseForStep = "step".equals(reasonRaw) || "ambiguous".equals(reasonRaw);
        JsonNode hitBps = params.path("hitBreakpoints");
        String currentTempId = this.tempCdpBpId;
        boolean hitTemp = false;
        if (currentTempId != null) {
            if (hitBps.isArray()) {
                for (JsonNode hit : hitBps) {
                    if (currentTempId.equals(hit.asText())) {
                        hitTemp = true;
                        break;
                    }
                }
            }
            clearTempBreakpoint();
            if (hitTemp) {
                pauseForStep = true;
            }
        }
        String hitBpModelId = null;
        if (hitBps.isArray()) {
            for (JsonNode hit : hitBps) {
                DebugModels.DebugBreakpoint bp = cdpBpIdToModel.get(hit.asText());
                if (bp != null) {
                    hitBpModelId = bp.id();
                    if (bp.logMessage() != null && !bp.logMessage().isBlank()) {
                        boolean condOk = true;
                        if (bp.condition() != null && !bp.condition().isBlank()) {
                            try {
                                JsonNode condResp = sendCdp("Debugger.evaluateOnCallFrame", Map.of(
                                        "callFrameId", topFrameId,
                                        "expression", "Boolean(" + bp.condition() + ")",
                                        "silent", true));
                                if (condResp.has("exceptionDetails")) {
                                    condOk = false;
                                } else {
                                    condOk = condResp.path("result").path("value").asBoolean(false);
                                }
                            } catch (Exception e) {
                                condOk = false;
                            }
                        }
                        if (condOk) {
                            String rendered = renderLogpoint(bp.logMessage(), topFrameId);
                            listener.onConsole(new DebugModels.DebugConsoleEvent(
                                    "js", "logpoint", rendered, topFile != null ? topFile : bp.file(), topLine, System.currentTimeMillis()));
                        }
                        if (!pauseForStep) {
                            try {
                                sendCdp("Debugger.resume", Map.of());
                            } catch (Exception ignored) {
                            }
                            return;
                        }
                    }
                }
            }
        }

        clearPauseState();
        List<DebugModels.DebugStackFrame> frames = new ArrayList<>();
        for (int i = 0; i < callFrames.size(); i++) {
            JsonNode cf = callFrames.get(i);
            String fid = cf.path("callFrameId").asText("");
            String sid = cf.path("location").path("scriptId").asText("");
            String wsFile = scriptIdToWsPath.get(sid);
            if (wsFile == null) {
                wsFile = mapUrlToWorkspacePath(cf.path("url").asText(""));
            }
            if (wsFile == null) {
                continue;
            }
            int line = cf.path("location").path("lineNumber").asInt(0) + 1;
            int col = cf.path("location").path("columnNumber").asInt(0) + 1;
            String fnName = cf.path("functionName").asText("(anonymous)");
            if (fnName.isBlank()) {
                fnName = "(anonymous)";
            }
            List<JsonNode> scopes = new ArrayList<>();
            if (cf.path("scopeChain").isArray()) {
                cf.path("scopeChain").forEach(scopes::add);
            }
            frameIdToScopes.put(fid, scopes);
            if (cf.has("this")) {
                frameIdToThis.put(fid, cf.get("this"));
            }
            frames.add(new DebugModels.DebugStackFrame(fid, fnName, wsFile, line, col, true));
        }

        if (frames.isEmpty()) {
            try {
                sendCdp("Debugger.resume", Map.of());
            } catch (Exception ignored) {
            }
            return;
        }

        boolean isException = "exception".equals(reasonRaw) || "promiseRejection".equals(reasonRaw);
        if (isException) {
            JsonNode exData = params.path("data");
            String msg = exData.path("description").asText(exData.path("value").asText("Uncaught exception"));
            listener.onConsole(new DebugModels.DebugConsoleEvent(
                    "js", "error", "Exception: " + msg,
                    frames.getFirst().file(), frames.getFirst().line(), System.currentTimeMillis()));
        }

        String reason = isException
                ? "exception"
                : (hitTemp ? "step" : (hitBpModelId != null ? "breakpoint" : ("other".equals(reasonRaw) ? "step" : reasonRaw)));
        List<DebugModels.DebugVariable> vars = List.of();
        try {
            vars = getVariables(frames.getFirst().frameId(), 0L);
        } catch (Exception ignored) {
        }

        DebugModels.DebugPausedState next = new DebugModels.DebugPausedState(
                "js",
                reason,
                "main",
                hitBpModelId,
                frames.getFirst().file(),
                frames.getFirst().line(),
                frames.getFirst().column(),
                frames,
                vars);
        this.pausedState = next;
        listener.onPaused(next);
    }

    private String renderLogpoint(String template, String callFrameId) {
        Matcher m = LOGPOINT_EXPR_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String expr = m.group(1).trim();
            String valStr;
            try {
                JsonNode resp = sendCdp("Debugger.evaluateOnCallFrame", Map.of(
                        "callFrameId", callFrameId,
                        "expression", expr,
                        "generatePreview", true,
                        "silent", true));
                if (resp.has("exceptionDetails")) {
                    valStr = "<err: " + resp.path("exceptionDetails").path("text").asText("error") + ">";
                } else {
                    valStr = formatRemoteObject(resp.path("result"));
                }
            } catch (Exception e) {
                valStr = "<err: " + e.getMessage() + ">";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(valStr));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private void markBreakpointsVerifiedForFile(String wsPath) {
        boolean changed = false;
        synchronized (bpLock) {
            for (Map.Entry<String, DebugModels.DebugBreakpoint> e : new ArrayList<>(modelIdToBp.entrySet())) {
                DebugModels.DebugBreakpoint bp = e.getValue();
                if (bp.enabled() && !bp.verified() && bp.file().equalsIgnoreCase(wsPath)) {
                    DebugModels.DebugBreakpoint updated = bp.withVerified(true);
                    modelIdToBp.put(e.getKey(), updated);
                    changed = true;
                }
            }
            if (changed) {
                listener.onBreakpointsChanged("js", new ArrayList<>(modelIdToBp.values()));
            }
        }
    }

    private List<DebugModels.DebugVariable> fetchObjectProperties(String objectId) throws Exception {
        JsonNode resp = sendCdp("Runtime.getProperties", Map.of(
                "objectId", objectId,
                "ownProperties", true,
                "generatePreview", true));
        List<DebugModels.DebugVariable> out = new ArrayList<>();
        JsonNode arr = resp.path("result");
        if (arr.isArray()) {
            for (int i = 0; i < arr.size() && out.size() < 100; i++) {
                JsonNode prop = arr.get(i);
                String name = prop.path("name").asText("");
                if (name.isBlank() || "__proto__".equals(name)) {
                    continue;
                }
                if (!prop.has("value")) {
                    continue;
                }
                out.add(toDebugVariable(name, prop.get("value")));
            }
        }
        return out;
    }

    private DebugModels.DebugVariable toDebugVariable(String name, JsonNode remoteObj) {
        String type = remoteObj.path("subtype").asText(remoteObj.path("type").asText("any"));
        String val = formatRemoteObject(remoteObj);
        long ref = 0L;
        String objId = remoteObj.path("objectId").asText("");
        if (!objId.isBlank() && "object".equals(remoteObj.path("type").asText())) {
            ref = nextVarRef.getAndIncrement();
            varRefToObjectId.put(ref, objId);
        }
        return new DebugModels.DebugVariable(name, type, val, ref);
    }

    private static String formatRemoteObject(JsonNode obj) {
        if (obj == null || obj.isMissingNode() || obj.isNull()) {
            return "undefined";
        }
        String type = obj.path("type").asText("");
        String subtype = obj.path("subtype").asText("");
        if ("null".equals(subtype)) {
            return "null";
        }
        if ("undefined".equals(type)) {
            return "undefined";
        }
        if ("string".equals(type)) {
            return "\"" + obj.path("value").asText("") + "\"";
        }
        if (obj.has("value") && !obj.get("value").isNull()) {
            return obj.get("value").asText();
        }
        if (obj.has("description")) {
            return obj.get("description").asText();
        }
        return type;
    }

    private String mapUrlToWorkspacePath(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String norm = rawUrl.replace('\\', '/');
        if (norm.startsWith("file://")) {
            try {
                norm = URI.create(norm).getPath().replace('\\', '/');
            } catch (Exception ignored) {
            }
        }
        String mapped = realPathToWsPath.get(norm);
        if (mapped != null) {
            return mapped;
        }
        Matcher m = ARTIFACT_SUFFIX_PATTERN.matcher(norm);
        if (m.find()) {
            String rel = DebugModels.DebugBreakpoint.normalizeFile(m.group(1));
            return rel.startsWith("js/") ? rel : "js/" + rel;
        }
        return null;
    }

    private static String buildArtifactUrlRegex(String wsFile) {
        String norm = DebugModels.DebugBreakpoint.normalizeFile(wsFile);
        if (norm.startsWith("js/")) {
            norm = norm.substring("js/".length());
        }
        String[] parts = norm.split("/");
        StringBuilder sb = new StringBuilder(".*[/\\\\]artifacts[/\\\\]workspace_[^/\\\\]+[/\\\\]");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append("[/\\\\]");
            }
            sb.append(escapeJsRegex(parts[i]));
        }
        sb.append("$");
        return sb.toString();
    }

    private static String escapeJsRegex(String raw) {
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ("\\.*+?^${}()|[]".indexOf(c) >= 0) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    private void clearPauseState() {
        this.pausedState = null;
        frameIdToScopes.clear();
        frameIdToThis.clear();
        varRefToObjectId.clear();
    }

    private JsonNode sendCdp(String method, Map<String, Object> params) throws Exception {
        WebSocket ws = this.cdpSocket;
        if (ws == null) {
            throw new IllegalStateException("CDP WebSocket is closed");
        }
        return sendCdpWithSocket(ws, method, params, 10);
    }

    private JsonNode sendCdpWithSocket(WebSocket ws, String method, Map<String, Object> params, int timeoutSec) throws Exception {
        int id = nextCmdId.getAndIncrement();
        CompletableFuture<JsonNode> fut = new CompletableFuture<>();
        pendingCmds.put(id, fut);
        String payload = JsonSupport.MAPPER.writeValueAsString(Map.of(
                "id", id,
                "method", method,
                "params", params == null ? Map.of() : params));
        ws.sendText(payload, true).whenComplete((_, err) -> {
            if (err != null) {
                CompletableFuture<JsonNode> removed = pendingCmds.remove(id);
                if (removed != null) {
                    removed.completeExceptionally(err);
                }
            }
        });
        return fut.get(timeoutSec, TimeUnit.SECONDS);
    }

    private void failPendingCommands(String message) {
        for (Map.Entry<Integer, CompletableFuture<JsonNode>> e : pendingCmds.entrySet()) {
            CompletableFuture<JsonNode> f = pendingCmds.remove(e.getKey());
            if (f != null) {
                f.completeExceptionally(new IllegalStateException(message));
            }
        }
    }

    private JsonNode postWorkerDebug(String path, Map<String, Object> body) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(workerBaseUrl + path))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        String secret = localWorkerManager.getWorkerSecret();
        if (secret != null && !secret.isBlank()) {
            req.header("X-Worker-Secret", secret);
        }
        HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("JS worker debug request " + path + " failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return JsonSupport.MAPPER.readTree(resp.body());
    }
}
