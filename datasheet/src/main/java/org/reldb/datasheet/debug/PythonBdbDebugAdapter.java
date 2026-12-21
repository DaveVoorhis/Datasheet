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
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Debug adapter for Python plugins communicating over authenticated loopback endpoints
 * on the managed local {@code worker.py} ({@code sys.settrace} + {@code threading.Condition}).
 */
@Slf4j
public class PythonBdbDebugAdapter implements LanguageDebugAdapter {

    private final CodeWorkspaceManager codeWorkspaceManager;
    private final LocalWorkerManager localWorkerManager;
    private final ContainerLogicExecutor containerExecutor;
    private final DebugEventListener listener;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile CountDownLatch stopLatch = new CountDownLatch(1);
    private final AtomicLong lastSeq = new AtomicLong(0);
    private volatile String workerBaseUrl;
    private volatile Thread pollerThread;
    private volatile DebugModels.DebugPausedState pausedState;
    private volatile List<DebugModels.DebugBreakpoint> currentBreakpoints = List.of();
    private volatile boolean breakOnUncaughtExceptions = false;

    public PythonBdbDebugAdapter(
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
        return "python";
    }

    @Override
    public void start() throws Exception {
        if (running.get()) {
            return;
        }
        String exe = LocalWorkerManager.findPythonExecutable();
        if (exe == null) {
            throw new IllegalStateException("Python ('python3') executable not found");
        }
        localWorkerManager.ensureLocalWorker("python", codeWorkspaceManager.getActiveCodeDir());
        String baseUrl = localWorkerManager.getManagedWorkerBaseUrl("python");
        if (baseUrl == null) {
            throw new IllegalStateException("Local Python worker is not running");
        }
        this.workerBaseUrl = baseUrl;

        JsonNode enableResp = postJson("/_debug/enable", Map.of());
        lastSeq.set(enableResp.path("eventSeq").asLong(0));
        if (breakOnUncaughtExceptions) {
            postJson("/_debug/options", Map.of("breakOnUncaughtExceptions", true));
        }
        containerExecutor.pushLiveWorkspaceBundleToWorker(workerBaseUrl, "python");

        stopLatch = new CountDownLatch(1);
        running.set(true);
        startPoller();
        log.info("Attached Python trace debugger at {}", baseUrl);
    }

    @Override
    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        stopLatch.countDown();
        this.pausedState = null;
        if (workerBaseUrl != null) {
            try {
                postJson("/_debug/disable", Map.of());
            } catch (Exception ignored) {
            }
        }
        Thread t = this.pollerThread;
        this.pollerThread = null;
        if (t != null) {
            t.interrupt();
        }
        if (wasRunning) {
            listener.onSessionStopped("python", "Stopped");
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
        List<DebugModels.DebugBreakpoint> pyBps = (breakpoints == null ? List.<DebugModels.DebugBreakpoint>of() : breakpoints)
                .stream()
                .filter(bp -> "python".equals(DebugModels.DebugBreakpoint.inferLanguage(bp.file())))
                .toList();
        this.currentBreakpoints = pyBps;
        if (!running.get() || workerBaseUrl == null) {
            return pyBps;
        }
        try {
            List<Map<String, Object>> payload = new ArrayList<>();
            for (DebugModels.DebugBreakpoint bp : pyBps) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", bp.id());
                row.put("file", bp.file());
                row.put("line", bp.line());
                row.put("enabled", bp.enabled());
                if (bp.condition() != null) row.put("condition", bp.condition());
                if (bp.logMessage() != null) row.put("logMessage", bp.logMessage());
                payload.add(row);
            }
            JsonNode resp = postJson("/_debug/breakpoints", Map.of("breakpoints", payload));
            List<DebugModels.DebugBreakpoint> out = new ArrayList<>();
            JsonNode arr = resp.path("breakpoints");
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    out.add(new DebugModels.DebugBreakpoint(
                            n.path("id").asText(),
                            n.path("file").asText(),
                            n.path("line").asInt(),
                            n.path("enabled").asBoolean(true),
                            n.path("condition").isNull() ? null : n.path("condition").asText(null),
                            n.path("logMessage").isNull() ? null : n.path("logMessage").asText(null),
                            n.path("verified").asBoolean(false)));
                }
            }
            return out;
        } catch (Exception e) {
            log.debug("Failed syncing Python breakpoints: {}", e.getMessage());
            return pyBps;
        }
    }

    @Override
    public void onWorkspaceReloaded() {
        if (!running.get() || workerBaseUrl == null) {
            return;
        }
        containerExecutor.pushLiveWorkspaceBundleToWorker(workerBaseUrl, "python");
        List<DebugModels.DebugBreakpoint> updated = syncBreakpoints(currentBreakpoints);
        listener.onBreakpointsChanged("python", updated);
    }

    @Override
    public void command(String action, String threadId) throws Exception {
        if (!running.get()) {
            throw new IllegalStateException("Python debug session is not running");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", action == null ? "continue" : action);
        if (threadId != null && !threadId.isBlank()) {
            try {
                body.put("threadId", Long.parseLong(threadId));
            } catch (NumberFormatException ignored) {
            }
        }
        postJson("/_debug/command", body);
    }

    @Override
    public void runToCursor(String file, int line, String threadId) throws Exception {
        if (!running.get()) {
            throw new IllegalStateException("Python debug session is not running");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "runToCursor");
        body.put("file", file);
        body.put("line", line);
        if (threadId != null && !threadId.isBlank()) {
            try {
                body.put("threadId", Long.parseLong(threadId));
            } catch (NumberFormatException ignored) {
            }
        }
        JsonNode resp = postJson("/_debug/command", body);
        if (!resp.path("ok").asBoolean(true)) {
            throw new IllegalStateException(resp.path("error").asText("Python runToCursor failed"));
        }
    }

    @Override
    public void setBreakOnUncaughtExceptions(boolean enabled) throws Exception {
        this.breakOnUncaughtExceptions = enabled;
        if (running.get() && workerBaseUrl != null) {
            postJson("/_debug/options", Map.of("breakOnUncaughtExceptions", enabled));
        }
    }

    @Override
    public List<DebugModels.DebugVariable> getVariables(String frameId, long variablesReference) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (frameId != null && !frameId.isBlank()) {
            body.put("frameId", frameId);
        }
        body.put("variablesReference", variablesReference);
        JsonNode resp = postJson("/_debug/variables", body);
        return parseVariables(resp.path("variables"));
    }

    @Override
    public DebugModels.DebugEvalResult evaluate(String frameId, String expression) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (frameId != null && !frameId.isBlank()) {
            body.put("frameId", frameId);
        }
        body.put("expression", expression == null ? "" : expression);
        JsonNode resp = postJson("/_debug/evaluate", body);
        if (!resp.path("ok").asBoolean(false)) {
            return DebugModels.DebugEvalResult.failure(resp.path("error").asText("Evaluation failed"));
        }
        return DebugModels.DebugEvalResult.success(
                resp.path("value").asText(""),
                resp.path("type").asText(""),
                resp.path("variablesReference").asLong(0L));
    }

    private void startPoller() {
        pollerThread = Thread.ofPlatform()
                .daemon(true)
                .name("python-debug-events")
                .start(() -> {
                    while (running.get()) {
                        try {
                            String url = workerBaseUrl + "/_debug/events?since=" + lastSeq.get() + "&timeout=15";
                            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                                    .timeout(Duration.ofSeconds(25))
                                    .GET();
                            String secret = localWorkerManager.getWorkerSecret();
                            if (secret != null && !secret.isBlank()) {
                                req.header("X-Worker-Secret", secret);
                            }
                            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
                            if (!running.get()) {
                                break;
                            }
                            if (resp.statusCode() != 200) {
                                if (stopLatch.await(250, TimeUnit.MILLISECONDS)) {
                                    break;
                                }
                                continue;
                            }
                            JsonNode root = JsonSupport.MAPPER.readTree(resp.body());
                            long nextSeq = root.path("lastSeq").asLong(lastSeq.get());
                            if (nextSeq > lastSeq.get()) {
                                lastSeq.set(nextSeq);
                            }
                            JsonNode events = root.path("events");
                            if (events.isArray()) {
                                for (JsonNode evt : events) {
                                    handleWorkerEvent(evt);
                                }
                            }
                            if (!root.path("enabled").asBoolean(true) && running.compareAndSet(true, false)) {
                                this.pausedState = null;
                                listener.onSessionStopped("python", "Worker debugger disabled");
                                break;
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (Exception e) {
                            if (!running.get()) {
                                break;
                            }
                            log.debug("Python debug event poll error: {}", e.getMessage());
                            try {
                                if (stopLatch.await(300, TimeUnit.MILLISECONDS)) {
                                    break;
                                }
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                });
    }

    private void handleWorkerEvent(JsonNode evt) {
        String eventType = evt.path("eventType").asText("");
        switch (eventType) {
            case "PAUSED" -> {
                List<DebugModels.DebugStackFrame> frames = new ArrayList<>();
                if (evt.path("frames").isArray()) {
                    for (JsonNode f : evt.path("frames")) {
                        frames.add(new DebugModels.DebugStackFrame(
                                f.path("frameId").asText(),
                                f.path("name").asText(),
                                f.path("file").asText(),
                                f.path("line").asInt(1),
                                f.path("column").asInt(1),
                                f.path("inWorkspace").asBoolean(true)));
                    }
                }
                DebugModels.DebugPausedState ps = new DebugModels.DebugPausedState(
                        "python",
                        evt.path("reason").asText("step"),
                        evt.path("threadId").asText("0"),
                        evt.has("hitBreakpointId") && !evt.get("hitBreakpointId").isNull()
                                ? evt.get("hitBreakpointId").asText()
                                : null,
                        evt.path("file").asText(),
                        evt.path("line").asInt(1),
                        evt.path("column").asInt(1),
                        frames,
                        parseVariables(evt.path("variables")));
                this.pausedState = ps;
                listener.onPaused(ps);
            }
            case "RESUMED" -> {
                this.pausedState = null;
                listener.onResumed("python");
            }
            case "CONSOLE" -> listener.onConsole(new DebugModels.DebugConsoleEvent(
                    "python",
                    evt.path("level").asText("stdout"),
                    evt.path("message").asText(""),
                    evt.has("file") && !evt.get("file").isNull() ? evt.get("file").asText() : null,
                    evt.has("line") && !evt.get("line").isNull() ? evt.get("line").asInt() : null,
                    System.currentTimeMillis()));
            default -> {
            }
        }
    }

    private static List<DebugModels.DebugVariable> parseVariables(JsonNode arr) {
        List<DebugModels.DebugVariable> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode v : arr) {
                out.add(new DebugModels.DebugVariable(
                        v.path("name").asText(),
                        v.path("type").asText(),
                        v.path("value").asText(),
                        v.path("variablesReference").asLong(0L)));
            }
        }
        return out;
    }

    private JsonNode postJson(String path, Map<String, Object> body) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(workerBaseUrl + path))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(JsonSupport.MAPPER.writeValueAsString(body)));
        String secret = localWorkerManager.getWorkerSecret();
        if (secret != null && !secret.isBlank()) {
            req.header("X-Worker-Secret", secret);
        }
        HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("Python worker debug request " + path + " failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return JsonSupport.MAPPER.readTree(resp.body());
    }
}
