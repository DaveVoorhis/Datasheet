package org.reldb.datasheet.debug;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.code.CodeComponentDescriptor;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.execution.CompositeLogicExecutor;
import org.reldb.datasheet.execution.HookRegistry;
import org.reldb.datasheet.execution.PluginHook;
import org.reldb.datasheet.sdk.CellContext;
import org.reldb.datasheet.sdk.DatasheetTypeRequest;
import org.reldb.datasheet.sdk.DatasourceRequest;
import org.reldb.datasheet.sdk.EndpointRequest;
import org.reldb.datasheet.sdk.FormEventRequest;
import org.reldb.datasheet.sdk.ReportEventRequest;
import org.reldb.datasheet.sdk.TriggerEvent;
import org.reldb.datasheet.execution.GuardedMutationService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Coordinates live debugging sessions across Java, Python, and JavaScript plugins inside
 * the Code Workbench, manages breakpoints, broadcasts real-time events to WebSocket
 * subscribers, and handles the in-Workbench plugin invocation runner.
 */
@Slf4j
public final class CodeDebugService implements AutoCloseable, LanguageDebugAdapter.DebugEventListener {

    private final CodeWorkspaceManager codeWorkspaceManager;
    private final LocalWorkerManager localWorkerManager;
    private final CompositeLogicExecutor compositeExecutor;
    private final HookRegistry hookRegistry;
    private final GuardedMutationService mutationService;
    @Getter
    private final boolean supported;
    private final String unsupportedReason;

    private final Object lock = new Object();
    private final Map<String, LanguageDebugAdapter> adapters = new ConcurrentHashMap<>();
    private final Map<String, DebugModels.DebugBreakpoint> breakpoints = new ConcurrentHashMap<>();
    private final Map<String, String> runtimeErrors = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> lastLivePayloads = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<Map<String, Object>>> subscribers = new CopyOnWriteArrayList<>();
    private volatile boolean breakpointsMuted = false;
    private volatile boolean breakOnUncaughtExceptions = false;

    public CodeDebugService(
            CodeWorkspaceManager codeWorkspaceManager,
            LocalWorkerManager localWorkerManager,
            CompositeLogicExecutor compositeExecutor,
            HookRegistry hookRegistry,
            GuardedMutationService mutationService,
            boolean strictContainerMode,
            String standaloneAppId) {
        this.codeWorkspaceManager = codeWorkspaceManager;
        this.localWorkerManager = localWorkerManager;
        this.compositeExecutor = compositeExecutor;
        this.hookRegistry = hookRegistry;
        this.mutationService = mutationService;
        if (standaloneAppId != null && !standaloneAppId.isBlank()) {
            this.supported = false;
            this.unsupportedReason = "Live debugging is disabled in standalone application mode.";
        } else if (strictContainerMode) {
            this.supported = false;
            this.unsupportedReason = "Live debugging is disabled in strict container runtime mode.";
        } else {
            this.supported = true;
            this.unsupportedReason = null;
        }
        if (this.compositeExecutor != null) {
            this.compositeExecutor.setDebugTimeoutExtendedPredicate(this::isRuntimeDebugging);
        }
        if (this.codeWorkspaceManager != null) {
            this.codeWorkspaceManager.setOnCodeReloadedListener(this::handleCodeReloaded);
            this.codeWorkspaceManager.setOnWorkspaceSwitchedListener(this::handleWorkspaceSwitched);
        }
    }

    public boolean isRuntimeDebugging(String runtime) {
        if (runtime == null || runtime.isBlank()) {
            return false;
        }
        String norm = normalizeRuntime(runtime);
        if (norm == null) {
            return false;
        }
        LanguageDebugAdapter a = adapters.get(norm);
        return a != null && a.isRunning();
    }

    public AutoCloseable subscribe(Consumer<Map<String, Object>> listener) {
        subscribers.add(listener);
        return () -> subscribers.remove(listener);
    }

    public DebugModels.DebugSessionStatus getStatus() {
        List<String> activeRts = new ArrayList<>();
        DebugModels.DebugPausedState paused = null;
        for (String rt : List.of("java", "python", "js")) {
            LanguageDebugAdapter a = adapters.get(rt);
            if (a != null && a.isRunning()) {
                activeRts.add(rt);
                if (paused == null && a.isPaused()) {
                    paused = a.currentPausedState();
                }
            }
        }
        List<DebugModels.DebugBreakpoint> bps = new ArrayList<>(breakpoints.values());
        bps.sort((a, b) -> {
            int cmp = a.file().compareToIgnoreCase(b.file());
            return cmp != 0 ? cmp : Integer.compare(a.line(), b.line());
        });
        return new DebugModels.DebugSessionStatus(
                supported,
                unsupportedReason,
                !activeRts.isEmpty(),
                activeRts,
                paused != null,
                paused,
                bps,
                new LinkedHashMap<>(runtimeErrors),
                breakpointsMuted,
                breakOnUncaughtExceptions);
    }

    public DebugModels.DebugSessionStatus start(List<String> requestedRuntimes) {
        if (!supported) {
            throw new SecurityException(unsupportedReason == null ? "Live debugging is unavailable" : unsupportedReason);
        }
        List<String> targets = resolveTargetRuntimes(requestedRuntimes);
        synchronized (lock) {
            for (String rt : targets) {
                runtimeErrors.remove(rt);
                LanguageDebugAdapter existing = adapters.get(rt);
                if (existing != null && existing.isRunning()) {
                    continue;
                }
                LanguageDebugAdapter adapter = createAdapter(rt);
                try {
                    adapter.start();
                    adapters.put(rt, adapter);
                    if (breakpointsMuted) {
                        adapter.syncBreakpoints(List.of());
                    } else {
                        List<DebugModels.DebugBreakpoint> synced = adapter.syncBreakpoints(new ArrayList<>(breakpoints.values()));
                        mergeVerifiedBreakpoints(rt, synced);
                    }
                    try {
                        adapter.setBreakOnUncaughtExceptions(breakOnUncaughtExceptions);
                    } catch (Exception ex) {
                        log.warn("Failed setting breakOnUncaughtExceptions={} on {} debug adapter: {}",
                                breakOnUncaughtExceptions, rt, ex.getMessage());
                    }
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                    runtimeErrors.put(rt, msg);
                    log.warn("Failed starting {} debug adapter: {}", rt, msg);
                    try {
                        adapter.stop();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        DebugModels.DebugSessionStatus st = getStatus();
        broadcast("SESSION_STATUS", statusPayload(st));
        return st;
    }

    public DebugModels.DebugSessionStatus stop(String runtimeOrNull) {
        synchronized (lock) {
            if (runtimeOrNull == null || runtimeOrNull.isBlank() || "all".equalsIgnoreCase(runtimeOrNull)) {
                for (String rt : List.copyOf(adapters.keySet())) {
                    stopSingleAdapter(rt);
                }
                runtimeErrors.clear();
            } else {
                String norm = normalizeRuntime(runtimeOrNull);
                if (norm != null) {
                    stopSingleAdapter(norm);
                    runtimeErrors.remove(norm);
                }
            }
        }
        DebugModels.DebugSessionStatus st = getStatus();
        broadcast("SESSION_STATUS", statusPayload(st));
        return st;
    }

    public DebugModels.DebugSessionStatus restart(String runtimeOrNull) {
        if (!supported) {
            throw new SecurityException(unsupportedReason == null ? "Live debugging is unavailable" : unsupportedReason);
        }
        List<String> targets;
        String norm = normalizeRuntime(runtimeOrNull);
        if (norm != null) {
            targets = List.of(norm);
        } else {
            List<String> active = getStatus().activeRuntimes();
            targets = active.isEmpty() ? resolveTargetRuntimes(null) : active;
        }
        stop(runtimeOrNull);
        return start(targets);
    }

    public DebugModels.DebugSessionStatus updateOptions(Boolean muted, Boolean breakOnUncaught) {
        synchronized (lock) {
            if (muted != null && muted != breakpointsMuted) {
                breakpointsMuted = muted;
                if (breakpointsMuted) {
                    for (Map.Entry<String, LanguageDebugAdapter> e : adapters.entrySet()) {
                        if (e.getValue().isRunning()) {
                            e.getValue().syncBreakpoints(List.of());
                        }
                    }
                    for (Map.Entry<String, DebugModels.DebugBreakpoint> e : new ArrayList<>(breakpoints.entrySet())) {
                        breakpoints.put(e.getKey(), e.getValue().withVerified(false));
                    }
                } else {
                    List<DebugModels.DebugBreakpoint> all = new ArrayList<>(breakpoints.values());
                    for (Map.Entry<String, LanguageDebugAdapter> e : adapters.entrySet()) {
                        if (e.getValue().isRunning()) {
                            List<DebugModels.DebugBreakpoint> synced = e.getValue().syncBreakpoints(all);
                            mergeVerifiedBreakpoints(e.getKey(), synced);
                        }
                    }
                }
            }
            if (breakOnUncaught != null && breakOnUncaught != breakOnUncaughtExceptions) {
                breakOnUncaughtExceptions = breakOnUncaught;
                for (Map.Entry<String, LanguageDebugAdapter> e : adapters.entrySet()) {
                    if (e.getValue().isRunning()) {
                        try {
                            e.getValue().setBreakOnUncaughtExceptions(breakOnUncaughtExceptions);
                        } catch (Exception ex) {
                            log.debug("Failed updating breakOnUncaughtExceptions on {}: {}", e.getKey(), ex.getMessage());
                        }
                    }
                }
            }
        }
        DebugModels.DebugSessionStatus st = getStatus();
        broadcast("SESSION_STATUS", statusPayload(st));
        return st;
    }

    public List<DebugModels.DebugBreakpoint> getBreakpoints() {
        return getStatus().breakpoints();
    }

    public List<DebugModels.DebugBreakpoint> replaceBreakpoints(String fileFilter, List<DebugModels.DebugBreakpoint> incoming) {
        synchronized (lock) {
            if (fileFilter != null && !fileFilter.isBlank()) {
                String normFilter = DebugModels.DebugBreakpoint.normalizeFile(fileFilter);
                breakpoints.entrySet().removeIf(e -> e.getValue().file().equalsIgnoreCase(normFilter));
            } else {
                breakpoints.clear();
            }
            if (incoming != null) {
                for (DebugModels.DebugBreakpoint raw : incoming) {
                    String file = DebugModels.DebugBreakpoint.normalizeFile(raw.file());
                    if (file.isBlank() || raw.line() <= 0) {
                        continue;
                    }
                    String id = (raw.id() == null || raw.id().isBlank())
                            ? file + ":" + raw.line()
                            : raw.id().trim();
                    String cond = (raw.condition() == null || raw.condition().isBlank()) ? null : raw.condition().trim();
                    String logMsg = (raw.logMessage() == null || raw.logMessage().isBlank()) ? null : raw.logMessage().trim();
                    breakpoints.put(id, new DebugModels.DebugBreakpoint(id, file, raw.line(), raw.enabled(), cond, logMsg, false));
                }
            }
            List<DebugModels.DebugBreakpoint> all = new ArrayList<>(breakpoints.values());
            for (Map.Entry<String, LanguageDebugAdapter> e : adapters.entrySet()) {
                if (e.getValue().isRunning()) {
                    if (breakpointsMuted) {
                        e.getValue().syncBreakpoints(List.of());
                    } else {
                        List<DebugModels.DebugBreakpoint> synced = e.getValue().syncBreakpoints(all);
                        mergeVerifiedBreakpoints(e.getKey(), synced);
                    }
                }
            }
        }
        List<DebugModels.DebugBreakpoint> updated = getBreakpoints();
        broadcast("BREAKPOINTS_UPDATED", Map.of("breakpoints", updated));
        return updated;
    }

    public void runToCursor(String file, int line, String runtimeOrNull, String threadId) throws Exception {
        if (file == null || file.isBlank() || line <= 0) {
            throw new IllegalArgumentException("Valid 'file' and positive 'line' are required for runToCursor");
        }
        String normFile = DebugModels.DebugBreakpoint.normalizeFile(file);
        String fileLang = DebugModels.DebugBreakpoint.inferLanguage(normFile);
        String targetRt = normalizeRuntime(runtimeOrNull);
        if (targetRt == null) {
            targetRt = fileLang;
        }
        LanguageDebugAdapter target = resolvePausedOrActiveAdapter(targetRt);
        if (target == null || !target.isPaused()) {
            throw new IllegalStateException("Debugger must be paused to run to cursor");
        }
        if (fileLang != null && !target.runtime().equals(fileLang)) {
            throw new IllegalArgumentException(
                    "Target file language '" + fileLang + "' does not match paused runtime '" + target.runtime() + "'");
        }
        target.runToCursor(normFile, line, threadId);
    }

    public void command(String action, String runtimeOrNull, String threadId) throws Exception {
        LanguageDebugAdapter target = resolvePausedOrActiveAdapter(runtimeOrNull);
        if (target == null) {
            throw new IllegalStateException("No active debug session to send command '" + action + "'");
        }
        target.command(action, threadId);
    }

    public List<DebugModels.DebugVariable> getVariables(String runtimeOrNull, String frameId, long variablesReference) throws Exception {
        LanguageDebugAdapter target = resolvePausedOrActiveAdapter(runtimeOrNull);
        if (target == null) {
            return List.of();
        }
        return target.getVariables(frameId, variablesReference);
    }

    public DebugModels.DebugEvalResult evaluate(String runtimeOrNull, String frameId, String expression) throws Exception {
        LanguageDebugAdapter target = resolvePausedOrActiveAdapter(runtimeOrNull);
        if (target == null) {
            return DebugModels.DebugEvalResult.failure("Debugger is not paused");
        }
        return target.evaluate(frameId, expression);
    }

    public void recordLastLivePayload(String pluginName, Map<String, Object> payload) {
        if (pluginName == null || pluginName.isBlank() || payload == null) {
            return;
        }
        lastLivePayloads.put(pluginName.toLowerCase(Locale.ROOT), new LinkedHashMap<>(payload));
    }

    public Map<String, Object> buildSamplePayload(String pluginName, String filePath) {
        Optional<CodeComponentDescriptor> compOpt = Optional.empty();
        if (pluginName != null && !pluginName.isBlank()) {
            compOpt = codeWorkspaceManager.findComponentByPlugin(pluginName);
        }
        if (compOpt.isEmpty() && filePath != null && !filePath.isBlank()) {
            compOpt = codeWorkspaceManager.findComponentByPath(filePath);
        }
        String effectivePlugin = compOpt.map(CodeComponentDescriptor::pluginName).orElse(pluginName);
        String kind = compOpt.map(CodeComponentDescriptor::kind).orElse("HOOK");
        String language = compOpt.map(CodeComponentDescriptor::language)
                .orElse(DebugModels.DebugBreakpoint.inferLanguage(filePath));
        String relPath = compOpt.map(CodeComponentDescriptor::relativePath).orElse(filePath);

        Map<String, Object> sample = defaultSampleForKind(kind, effectivePlugin);
        Map<String, Object> lastLive = effectivePlugin != null
                ? lastLivePayloads.get(effectivePlugin.toLowerCase(Locale.ROOT))
                : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pluginName", effectivePlugin == null ? "" : effectivePlugin);
        out.put("kind", kind);
        out.put("language", language == null ? "" : language);
        out.put("filePath", relPath == null ? "" : relPath);
        out.put("samplePayload", sample);
        out.put("lastLivePayload", lastLive);
        return out;
    }

    public Map<String, Object> invokePluginForDebug(String pluginName, String kind, Map<String, Object> payload) {
        if (!supported) {
            throw new SecurityException(unsupportedReason == null ? "Live debugging is unavailable" : unsupportedReason);
        }
        Optional<CodeComponentDescriptor> compOpt = codeWorkspaceManager.findComponentByPlugin(pluginName);
        String effectiveKind = (kind != null && !kind.isBlank())
                ? kind.trim().toUpperCase(Locale.ROOT)
                : compOpt.map(CodeComponentDescriptor::kind).orElse("HOOK");
        String runtime = compOpt.map(CodeComponentDescriptor::language).orElse("java");
        Map<String, Object> safePayload = payload == null ? Map.of() : payload;
        String dsId = safePayload.get("datasourceId") == null ? null : String.valueOf(safePayload.get("datasourceId"));
        String txId = safePayload.get("transactionId") == null ? null : String.valueOf(safePayload.get("transactionId"));
        CellContext ctx = mutationService.createContext(dsId, txId);

        long startNs = System.nanoTime();
        try {
            Object result = switch (effectiveKind) {
                case "ENDPOINT" -> compositeExecutor.executeEndpoint(
                        pluginName,
                        JsonSupport.MAPPER.convertValue(safePayload, EndpointRequest.class),
                        ctx);
                case "DATASOURCE" -> compositeExecutor.executeDatasource(
                        pluginName,
                        JsonSupport.MAPPER.convertValue(safePayload, DatasourceRequest.class),
                        ctx);
                case "TYPE" -> compositeExecutor.executeType(
                        pluginName, null, null, null,
                        JsonSupport.MAPPER.convertValue(safePayload, DatasheetTypeRequest.class),
                        ctx);
                case "FORM" -> compositeExecutor.executeFormEvent(
                        pluginName, null, null, null,
                        JsonSupport.MAPPER.convertValue(safePayload, FormEventRequest.class),
                        ctx);
                case "REPORT" -> compositeExecutor.executeReportEvent(
                        pluginName, null, null, null,
                        JsonSupport.MAPPER.convertValue(safePayload, ReportEventRequest.class),
                        ctx);
                case "LOOKUP" -> {
                    String tbl = safePayload.get("tableName") == null ? "" : String.valueOf(safePayload.get("tableName"));
                    String col = safePayload.get("columnName") == null ? "" : String.valueOf(safePayload.get("columnName"));
                    @SuppressWarnings("unchecked")
                    Map<String, Object> params = safePayload.get("params") instanceof Map<?, ?> m
                            ? (Map<String, Object>) m
                            : Map.of();
                    yield compositeExecutor.executeLookup(pluginName, null, null, null, dsId, tbl, col, params, ctx);
                }
                default -> compositeExecutor.execute(
                        pluginName,
                        JsonSupport.MAPPER.convertValue(safePayload, TriggerEvent.class),
                        ctx);
            };
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("pluginName", pluginName);
            out.put("kind", effectiveKind);
            out.put("runtime", runtime);
            out.put("durationMs", durationMs);
            out.put("result", result);
            return out;
        } catch (Exception e) {
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("pluginName", pluginName);
            out.put("kind", effectiveKind);
            out.put("runtime", runtime);
            out.put("durationMs", durationMs);
            out.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            return out;
        }
    }

    private Map<String, Object> defaultSampleForKind(String kind, String pluginName) {
        String k = kind == null ? "HOOK" : kind.toUpperCase(Locale.ROOT);
        if ("HOOK".equals(k)) {
            if (hookRegistry != null && pluginName != null) {
                for (PluginHook h : hookRegistry.listAll()) {
                    if (pluginName.equalsIgnoreCase(h.pluginName())) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("eventType", "UPDATE");
                        m.put("datasourceId", h.datasourceId());
                        m.put("tableName", h.tableName());
                        if (h.columnName() != null) m.put("columnName", h.columnName());
                        m.put("oldValue", 100.0);
                        m.put("newValue", 150.0);
                        m.put("row", Map.of("id", 1, h.columnName() != null ? h.columnName() : "value", 150.0));
                        return m;
                    }
                }
            }
            return Map.of(
                    "eventType", "UPDATE",
                    "datasourceId", "inventory",
                    "tableName", "Inventory",
                    "columnName", "price",
                    "oldValue", 100.0,
                    "newValue", 150.0,
                    "row", Map.of("id", 1, "price", 150.0));
        }
        return switch (k) {
            case "FORM" -> Map.of("eventType", "FORM_OPEN", "formId", "sample-form", "values", Map.of());
            case "REPORT" -> Map.of("eventType", "BEFORE_EXECUTE", "reportId", "sample-report", "rows", List.of());
            case "ENDPOINT" -> Map.of("method", "GET", "path", "/debug", "queryParams", Map.of());
            case "DATASOURCE" -> Map.of("operation", "LIST_TABLES");
            case "TYPE" -> Map.of("operation", "VALIDATE", "value", "USD");
            case "LOOKUP" -> Map.of("datasourceId", "inventory", "tableName", "Inventory", "columnName", "sku", "params", Map.of());
            default -> Map.of("eventType", "UPDATE");
        };
    }

    private void handleCodeReloaded(String language) {
        String norm = normalizeRuntime(language);
        if (norm == null) {
            return;
        }
        LanguageDebugAdapter a = adapters.get(norm);
        if (a != null && a.isRunning()) {
            try {
                a.onWorkspaceReloaded();
            } catch (Exception e) {
                log.debug("Failed refreshing {} debug adapter on reload: {}", norm, e.getMessage());
            }
        }
    }

    private void handleWorkspaceSwitched() {
        try {
            stop("all");
        } catch (Exception ignored) {
        }
        breakpoints.clear();
        lastLivePayloads.clear();
        breakpointsMuted = false;
        breakOnUncaughtExceptions = false;
    }

    private LanguageDebugAdapter createAdapter(String runtime) {
        return switch (runtime) {
            case "js" -> new JsV8DebugAdapter(codeWorkspaceManager, localWorkerManager, compositeExecutor.getContainerExecutor(), this);
            case "python" -> new PythonBdbDebugAdapter(codeWorkspaceManager, localWorkerManager, compositeExecutor.getContainerExecutor(), this);
            case "java" -> new JavaJdiDebugAdapter(codeWorkspaceManager, localWorkerManager, compositeExecutor, this);
            default -> throw new IllegalArgumentException("Unsupported debug runtime: " + runtime);
        };
    }

    private void stopSingleAdapter(String rt) {
        LanguageDebugAdapter a = adapters.remove(rt);
        if (a != null) {
            try {
                a.stop();
            } catch (Exception e) {
                log.debug("Error stopping {} debug adapter: {}", rt, e.getMessage());
            }
        }
    }

    private LanguageDebugAdapter resolvePausedOrActiveAdapter(String runtimeOrNull) {
        if (runtimeOrNull != null && !runtimeOrNull.isBlank()) {
            String norm = normalizeRuntime(runtimeOrNull);
            if (norm != null) {
                LanguageDebugAdapter a = adapters.get(norm);
                if (a != null && a.isRunning()) {
                    return a;
                }
            }
        }
        for (LanguageDebugAdapter a : adapters.values()) {
            if (a.isRunning() && a.isPaused()) {
                return a;
            }
        }
        for (LanguageDebugAdapter a : adapters.values()) {
            if (a.isRunning()) {
                return a;
            }
        }
        return null;
    }

    private List<String> resolveTargetRuntimes(List<String> requested) {
        if (requested != null && !requested.isEmpty()) {
            List<String> out = new ArrayList<>();
            for (String raw : requested) {
                if ("all".equalsIgnoreCase(raw)) {
                    return List.of("java", "python", "js");
                }
                String norm = normalizeRuntime(raw);
                if (norm != null && !out.contains(norm)) {
                    out.add(norm);
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        Set<String> inferred = new java.util.LinkedHashSet<>();
        for (DebugModels.DebugBreakpoint bp : breakpoints.values()) {
            String lang = DebugModels.DebugBreakpoint.inferLanguage(bp.file());
            if (lang != null) {
                inferred.add(lang);
            }
        }
        return inferred.isEmpty() ? List.of("java", "python", "js") : List.copyOf(inferred);
    }

    private static String normalizeRuntime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("java") && !lower.contains("script")) {
            return "java";
        }
        if (lower.contains("jvm")) {
            return "java";
        }
        if (lower.contains("python") || lower.equals("py")) {
            return "python";
        }
        if (lower.equals("js") || lower.contains("javascript") || lower.contains("node")) {
            return "js";
        }
        return null;
    }

    private void mergeVerifiedBreakpoints(String runtime, List<DebugModels.DebugBreakpoint> synced) {
        if (synced == null) {
            return;
        }
        for (DebugModels.DebugBreakpoint bp : synced) {
            if (runtime.equals(DebugModels.DebugBreakpoint.inferLanguage(bp.file())) && breakpoints.containsKey(bp.id())) {
                breakpoints.put(bp.id(), bp);
            }
        }
    }

    @Override
    public void onPaused(DebugModels.DebugPausedState state) {
        broadcast("PAUSED", Map.of("runtime", state.runtime(), "pausedState", state));
    }

    @Override
    public void onResumed(String runtime) {
        broadcast("RESUMED", Map.of("runtime", runtime));
    }

    @Override
    public void onConsole(DebugModels.DebugConsoleEvent event) {
        broadcast("CONSOLE", Map.of("runtime", event.runtime(), "entry", event));
    }

    @Override
    public void onBreakpointsChanged(String runtime, List<DebugModels.DebugBreakpoint> updated) {
        synchronized (lock) {
            mergeVerifiedBreakpoints(runtime, updated);
        }
        broadcast("BREAKPOINTS_UPDATED", Map.of("breakpoints", getBreakpoints()));
    }

    @Override
    public void onSessionStopped(String runtime, String reason) {
        adapters.remove(runtime);
        DebugModels.DebugSessionStatus st = getStatus();
        Map<String, Object> payload = new LinkedHashMap<>(statusPayload(st));
        payload.put("stoppedRuntime", runtime);
        payload.put("reason", reason == null ? "" : reason);
        broadcast("SESSION_STOPPED", payload);
    }

    private static Map<String, Object> statusPayload(DebugModels.DebugSessionStatus st) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", st);
        return m;
    }

    private void broadcast(String eventType, Map<String, Object> fields) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("eventType", eventType);
        if (fields != null) {
            msg.putAll(fields);
        }
        for (Consumer<Map<String, Object>> sub : subscribers) {
            try {
                sub.accept(msg);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void close() {
        stop("all");
        subscribers.clear();
    }
}
