package org.reldb.datasheet.debug;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.Field;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StackFrame;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.ExceptionEvent;
import com.sun.jdi.event.StepEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.ExceptionRequest;
import com.sun.jdi.request.StepRequest;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.code.CodeWorkspaceManager;
import org.reldb.datasheet.code.LocalWorkerManager;
import org.reldb.datasheet.execution.CompositeLogicExecutor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Debug adapter for live Java workspace plugins running inside a managed loopback
 * {@code SiteWorkerMain} subprocess attached via JDK's built-in {@code com.sun.jdi}.
 */
@Slf4j
public class JavaJdiDebugAdapter implements LanguageDebugAdapter {

    private static final String JAVA_SRC_PREFIX = "java/src/main/java/";
    private static final String[] STEP_EXCLUSIONS = {
            "java.*", "javax.*", "jdk.*", "sun.*", "com.sun.*",
            "org.slf4j.*", "ch.qos.logback.*", "com.fasterxml.jackson.*",
            "org.reldb.datasheet.worker.*", "org.reldb.datasheet.sdk.*"
    };

    private final CodeWorkspaceManager codeWorkspaceManager;
    private final LocalWorkerManager localWorkerManager;
    private final CompositeLogicExecutor compositeExecutor;
    private final DebugEventListener listener;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object lock = new Object();
    private volatile VirtualMachine vm;
    private volatile String workerBaseUrl;
    private volatile Thread eventThread;
    private volatile ThreadReference pausedThread;
    private volatile DebugModels.DebugPausedState pausedState;

    private final List<BreakpointRequest> activeBpRequests = new ArrayList<>();
    private final List<BreakpointRequest> tempBpRequests = new ArrayList<>();
    private final Map<String, DebugModels.DebugBreakpoint> modelIdToBp = new ConcurrentHashMap<>();
    private final Map<BreakpointRequest, DebugModels.DebugBreakpoint> reqToBp = new ConcurrentHashMap<>();
    private final Set<String> preparedPackagePatterns = ConcurrentHashMap.newKeySet();
    private final Set<Long> evaluatingThreadIds = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> frameIdToIndex = new ConcurrentHashMap<>();
    private final Map<Long, ObjectReference> varRefToObject = new ConcurrentHashMap<>();
    private final AtomicLong nextVarRef = new AtomicLong(1);
    private volatile boolean breakOnUncaughtExceptions = false;
    private volatile ExceptionRequest activeExceptionRequest = null;

    public JavaJdiDebugAdapter(
            CodeWorkspaceManager codeWorkspaceManager,
            LocalWorkerManager localWorkerManager,
            CompositeLogicExecutor compositeExecutor,
            DebugEventListener listener) {
        this.codeWorkspaceManager = codeWorkspaceManager;
        this.localWorkerManager = localWorkerManager;
        this.compositeExecutor = compositeExecutor;
        this.listener = listener;
    }

    @Override
    public String runtime() {
        return "java";
    }

    @Override
    public void start() throws Exception {
        if (running.get()) {
            return;
        }
        // Ensure classes are freshly compiled with -g debug symbols
        codeWorkspaceManager.build("java", false);

        LocalWorkerManager.LocalJavaDebugWorker worker = localWorkerManager.startLocalJavaDebugWorker(
                line -> listener.onConsole(new DebugModels.DebugConsoleEvent(
                        "java", "stdout", line, null, null, System.currentTimeMillis())));
        this.workerBaseUrl = worker.baseUrl();

        VirtualMachine attached;
        try {
            attached = attachJdi(worker.jdwpPort());
        } catch (Exception e) {
            localWorkerManager.stopLocalJavaDebugWorker();
            this.workerBaseUrl = null;
            throw e;
        }
        this.vm = attached;
        running.set(true);

        registerClassPrepareRequests(attached);
        synchronized (lock) {
            syncExceptionRequestLocked(attached);
        }
        compositeExecutor.setJavaDebugWorkerUrl(worker.baseUrl());
        startEventLoop(attached);

        // Push live JVM workspace JAR immediately so classes load and breakpoints verify
        try {
            compositeExecutor.getContainerExecutor().pushLiveWorkspaceBundleToWorker(worker.baseUrl(), "jvm-debug");
        } catch (Exception e) {
            log.debug("Initial push to Java debug worker skipped: {}", e.getMessage());
        }
        log.info("Attached Java JDI debugger to 127.0.0.1:{} (worker {})", worker.jdwpPort(), worker.baseUrl());
    }

    @Override
    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        compositeExecutor.setJavaDebugWorkerUrl(null);
        clearPauseState();
        VirtualMachine currentVm = this.vm;
        this.vm = null;
        if (currentVm != null) {
            try {
                EventRequestManager erm = currentVm.eventRequestManager();
                erm.deleteAllBreakpoints();
                erm.deleteEventRequests(new ArrayList<>(erm.classPrepareRequests()));
                erm.deleteEventRequests(new ArrayList<>(erm.stepRequests()));
                erm.deleteEventRequests(new ArrayList<>(erm.exceptionRequests()));
            } catch (Exception ignored) {
            }
            try {
                currentVm.resume();
            } catch (Exception ignored) {
            }
            try {
                currentVm.dispose();
            } catch (Exception ignored) {
            }
        }
        Thread t = this.eventThread;
        this.eventThread = null;
        if (t != null) {
            t.interrupt();
        }
        synchronized (lock) {
            activeBpRequests.clear();
            tempBpRequests.clear();
            activeExceptionRequest = null;
            reqToBp.clear();
            preparedPackagePatterns.clear();
        }
        localWorkerManager.stopLocalJavaDebugWorker();
        this.workerBaseUrl = null;
        if (wasRunning) {
            listener.onSessionStopped("java", "Stopped");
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
        List<DebugModels.DebugBreakpoint> javaBps = (breakpoints == null ? List.<DebugModels.DebugBreakpoint>of() : breakpoints)
                .stream()
                .filter(bp -> "java".equals(DebugModels.DebugBreakpoint.inferLanguage(bp.file())))
                .toList();
        synchronized (lock) {
            modelIdToBp.clear();
            for (DebugModels.DebugBreakpoint bp : javaBps) {
                modelIdToBp.put(bp.id(), bp);
            }
            VirtualMachine currentVm = this.vm;
            if (!running.get() || currentVm == null) {
                return javaBps;
            }
            registerClassPrepareRequests(currentVm);
            EventRequestManager erm = currentVm.eventRequestManager();
            for (BreakpointRequest req : activeBpRequests) {
                try {
                    erm.deleteEventRequest(req);
                } catch (Exception ignored) {
                }
            }
            activeBpRequests.clear();
            reqToBp.clear();

            List<DebugModels.DebugBreakpoint> result = new ArrayList<>();
            List<ReferenceType> allClasses;
            try {
                allClasses = currentVm.allClasses();
            } catch (VMDisconnectedException e) {
                return javaBps;
            }
            for (DebugModels.DebugBreakpoint bp : javaBps) {
                if (!bp.enabled()) {
                    result.add(bp.withVerified(false));
                    continue;
                }
                boolean boundAny = false;
                for (ReferenceType rt : allClasses) {
                    if (matchesBreakpointFile(rt, bp.file())) {
                        boundAny |= bindBreakpointOnType(erm, rt, bp);
                    }
                }
                DebugModels.DebugBreakpoint updated = bp.withVerified(boundAny);
                modelIdToBp.put(updated.id(), updated);
                result.add(updated);
            }
            return result;
        }
    }

    @Override
    public void onWorkspaceReloaded() {
        if (!running.get() || workerBaseUrl == null) {
            return;
        }
        VirtualMachine currentVm = this.vm;
        if (currentVm != null) {
            registerClassPrepareRequests(currentVm);
        }
        try {
            compositeExecutor.getContainerExecutor().pushLiveWorkspaceBundleToWorker(workerBaseUrl, "jvm-debug");
        } catch (Exception e) {
            log.debug("Failed pushing reloaded Java bundle to debug worker: {}", e.getMessage());
        }
        List<DebugModels.DebugBreakpoint> synced = syncBreakpoints(new ArrayList<>(modelIdToBp.values()));
        listener.onBreakpointsChanged("java", synced);
    }

    @Override
    public void command(String action, String threadId) throws Exception {
        ThreadReference thread = this.pausedThread;
        VirtualMachine currentVm = this.vm;
        if (!running.get() || currentVm == null) {
            throw new IllegalStateException("Java debug session is not running");
        }
        String act = action == null ? "continue" : action.trim();
        if ("pause".equals(act)) {
            listener.onConsole(new DebugModels.DebugConsoleEvent(
                    "java", "warn", "Pause on running Java worker occurs at the next breakpoint.", null, null, System.currentTimeMillis()));
            return;
        }
        if (thread == null) {
            throw new IllegalStateException("No paused Java thread");
        }
        EventRequestManager erm = currentVm.eventRequestManager();
        for (StepRequest existing : new ArrayList<>(erm.stepRequests())) {
            if (existing.thread().equals(thread)) {
                erm.deleteEventRequest(existing);
            }
        }
        clearTempBreakpoints();
        switch (act) {
            case "continue" -> {
            }
            case "stepOver" -> {
                StepRequest sr = erm.createStepRequest(thread, StepRequest.STEP_LINE, StepRequest.STEP_OVER);
                sr.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                for (String excl : STEP_EXCLUSIONS) {
                    sr.addClassExclusionFilter(excl);
                }
                sr.addCountFilter(1);
                sr.enable();
            }
            case "stepInto" -> {
                StepRequest sr = erm.createStepRequest(thread, StepRequest.STEP_LINE, StepRequest.STEP_INTO);
                sr.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                for (String excl : STEP_EXCLUSIONS) {
                    sr.addClassExclusionFilter(excl);
                }
                sr.addCountFilter(1);
                sr.enable();
            }
            case "stepOut" -> {
                StepRequest sr = erm.createStepRequest(thread, StepRequest.STEP_LINE, StepRequest.STEP_OUT);
                sr.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                for (String excl : STEP_EXCLUSIONS) {
                    sr.addClassExclusionFilter(excl);
                }
                sr.addCountFilter(1);
                sr.enable();
            }
            default -> throw new IllegalArgumentException("Unsupported debug command: " + act);
        }
        clearPauseState();
        thread.resume();
        listener.onResumed("java");
    }

    @Override
    public void runToCursor(String file, int line, String threadId) {
        ThreadReference thread = this.pausedThread;
        VirtualMachine currentVm = this.vm;
        if (!running.get() || currentVm == null || thread == null) {
            throw new IllegalStateException("No paused Java thread to run to cursor");
        }
        EventRequestManager erm = currentVm.eventRequestManager();
        for (StepRequest existing : new ArrayList<>(erm.stepRequests())) {
            if (existing.thread().equals(thread)) {
                erm.deleteEventRequest(existing);
            }
        }
        clearTempBreakpoints();
        synchronized (lock) {
            List<ReferenceType> allClasses = currentVm.allClasses();
            for (ReferenceType rt : allClasses) {
                if (!matchesBreakpointFile(rt, file)) {
                    continue;
                }
                try {
                    List<Location> locs = rt.locationsOfLine(line);
                    if (locs == null || locs.isEmpty()) {
                        continue;
                    }
                    BreakpointRequest req = erm.createBreakpointRequest(locs.getFirst());
                    req.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                    req.addThreadFilter(thread);
                    req.enable();
                    tempBpRequests.add(req);
                } catch (AbsentInformationException ignored) {
                } catch (Exception e) {
                    log.debug("Unable to set Java run-to-cursor breakpoint {}:{} on {}: {}",
                            file, line, rt.name(), e.getMessage());
                }
            }
            if (tempBpRequests.isEmpty()) {
                throw new IllegalArgumentException("No executable code found at " + file + ":" + line);
            }
        }
        clearPauseState();
        thread.resume();
        listener.onResumed("java");
    }

    @Override
    public void setBreakOnUncaughtExceptions(boolean enabled) {
        this.breakOnUncaughtExceptions = enabled;
        synchronized (lock) {
            syncExceptionRequestLocked(this.vm);
        }
    }

    private void syncExceptionRequestLocked(VirtualMachine currentVm) {
        if (activeExceptionRequest != null && currentVm != null) {
            try {
                currentVm.eventRequestManager().deleteEventRequest(activeExceptionRequest);
            } catch (Exception ignored) {
            }
        }
        activeExceptionRequest = null;
        if (breakOnUncaughtExceptions && running.get() && currentVm != null) {
            try {
                ExceptionRequest er = currentVm.eventRequestManager().createExceptionRequest(null, true, true);
                er.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                er.enable();
                activeExceptionRequest = er;
            } catch (Exception e) {
                log.debug("Failed enabling Java exception request: {}", e.getMessage());
            }
        }
    }

    private void clearTempBreakpoints() {
        VirtualMachine currentVm = this.vm;
        synchronized (lock) {
            if (tempBpRequests.isEmpty()) {
                return;
            }
            EventRequestManager erm = currentVm != null ? currentVm.eventRequestManager() : null;
            for (BreakpointRequest req : tempBpRequests) {
                if (erm != null) {
                    try {
                        erm.deleteEventRequest(req);
                    } catch (Exception ignored) {
                    }
                }
            }
            tempBpRequests.clear();
        }
    }

    private boolean isTempBreakpoint(BreakpointRequest req) {
        synchronized (lock) {
            return tempBpRequests.contains(req);
        }
    }

    @Override
    public List<DebugModels.DebugVariable> getVariables(String frameId, long variablesReference) throws Exception {
        ThreadReference thread = this.pausedThread;
        if (thread == null) {
            return List.of();
        }
        if (variablesReference > 0) {
            ObjectReference obj = varRefToObject.get(variablesReference);
            if (obj == null) {
                return List.of();
            }
            return expandObject(thread, obj);
        }
        int frameIdx = frameId != null ? frameIdToIndex.getOrDefault(frameId, 0) : 0;
        return collectFrameVariables(thread, frameIdx);
    }

    @Override
    public DebugModels.DebugEvalResult evaluate(String frameId, String expression) {
        ThreadReference thread = this.pausedThread;
        if (thread == null) {
            return DebugModels.DebugEvalResult.failure("Java debugger is not paused");
        }
        int frameIdx = frameId != null ? frameIdToIndex.getOrDefault(frameId, 0) : 0;
        long tid = thread.uniqueID();
        evaluatingThreadIds.add(tid);
        try {
            Value val = JavaJdiExpressionEvaluator.evaluate(thread, frameIdx, expression);
            String type = val == null ? "null" : val.type().name();
            String formatted = JavaJdiExpressionEvaluator.formatValue(thread, val);
            long ref = registerIfExpandable(val);
            return DebugModels.DebugEvalResult.success(formatted, type, ref);
        } catch (Exception e) {
            return DebugModels.DebugEvalResult.failure(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            evaluatingThreadIds.remove(tid);
        }
    }

    private VirtualMachine attachJdi(int jdwpPort) throws Exception {
        AttachingConnector socketConnector = null;
        for (AttachingConnector c : Bootstrap.virtualMachineManager().attachingConnectors()) {
            if ("com.sun.jdi.SocketAttach".equals(c.name())) {
                socketConnector = c;
                break;
            }
        }
        if (socketConnector == null) {
            throw new IllegalStateException("JDK SocketAttach JDI connector unavailable");
        }
        Map<String, Connector.Argument> args = socketConnector.defaultArguments();
        args.get("hostname").setValue("127.0.0.1");
        args.get("port").setValue(String.valueOf(jdwpPort));
        Connector.Argument timeoutArg = args.get("timeout");
        if (timeoutArg != null) {
            timeoutArg.setValue("10000");
        }
        return socketConnector.attach(args);
    }

    private void registerClassPrepareRequests(VirtualMachine currentVm) {
        Set<String> prefixes = new LinkedHashSet<>();
        prefixes.add("org.reldb.datasheet.workspace");
        prefixes.addAll(codeWorkspaceManager.listJavaSourcePackagePrefixes());
        EventRequestManager erm = currentVm.eventRequestManager();
        for (String prefix : prefixes) {
            String pattern = prefix.endsWith(".*") ? prefix : prefix + ".*";
            if (preparedPackagePatterns.add(pattern)) {
                ClassPrepareRequest cpr = erm.createClassPrepareRequest();
                cpr.addClassFilter(pattern);
                cpr.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                cpr.enable();
            }
        }
    }

    private void startEventLoop(VirtualMachine currentVm) {
        eventThread = Thread.ofPlatform()
                .daemon(true)
                .name("java-jdi-events")
                .start(() -> {
                    EventQueue queue = currentVm.eventQueue();
                    while (running.get()) {
                        try {
                            EventSet eventSet = queue.remove(1000);
                            if (eventSet == null) {
                                continue;
                            }
                            boolean keepSuspended = false;
                            try {
                                for (Event event : eventSet) {
                                    if (event instanceof VMDisconnectEvent || event instanceof VMDeathEvent) {
                                        if (running.compareAndSet(true, false)) {
                                            compositeExecutor.setJavaDebugWorkerUrl(null);
                                            clearPauseState();
                                            listener.onSessionStopped("java", "Java debug worker exited");
                                        }
                                        return;
                                    }
                                    if (event instanceof ClassPrepareEvent cpe) {
                                        handleClassPrepare(currentVm.eventRequestManager(), cpe);
                                    } else if (event instanceof BreakpointEvent bpe) {
                                        keepSuspended |= handleBreakpointEvent(bpe);
                                    } else if (event instanceof StepEvent se) {
                                        keepSuspended |= handleStepEvent(currentVm.eventRequestManager(), se);
                                    } else if (event instanceof ExceptionEvent ee) {
                                        keepSuspended |= handleExceptionEvent(ee);
                                    }
                                }
                            } catch (VMDisconnectedException e) {
                                throw e;
                            } catch (Exception e) {
                                log.warn("JDI event handling error: {}", e.getMessage(), e);
                            } finally {
                                if (!keepSuspended) {
                                    try {
                                        eventSet.resume();
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        } catch (VMDisconnectedException e) {
                            if (running.compareAndSet(true, false)) {
                                compositeExecutor.setJavaDebugWorkerUrl(null);
                                clearPauseState();
                                listener.onSessionStopped("java", "Java debug worker disconnected");
                            }
                            return;
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        } catch (Exception e) {
                            log.debug("JDI event loop error: {}", e.getMessage());
                        }
                    }
                });
    }

    private void handleClassPrepare(EventRequestManager erm, ClassPrepareEvent cpe) {
        ReferenceType rt = cpe.referenceType();
        boolean changed = false;
        synchronized (lock) {
            for (Map.Entry<String, DebugModels.DebugBreakpoint> e : new ArrayList<>(modelIdToBp.entrySet())) {
                DebugModels.DebugBreakpoint bp = e.getValue();
                if (!bp.enabled()) {
                    continue;
                }
                if (matchesBreakpointFile(rt, bp.file())) {
                    if (bindBreakpointOnType(erm, rt, bp) && !bp.verified()) {
                        modelIdToBp.put(e.getKey(), bp.withVerified(true));
                        changed = true;
                    }
                }
            }
            if (changed) {
                listener.onBreakpointsChanged("java", new ArrayList<>(modelIdToBp.values()));
            }
        }
    }

    private boolean bindBreakpointOnType(EventRequestManager erm, ReferenceType rt, DebugModels.DebugBreakpoint bp) {
        try {
            List<Location> locs = rt.locationsOfLine(bp.line());
            if (locs == null || locs.isEmpty()) {
                return false;
            }
            BreakpointRequest req = erm.createBreakpointRequest(locs.getFirst());
            req.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            req.enable();
            activeBpRequests.add(req);
            reqToBp.put(req, bp);
            return true;
        } catch (AbsentInformationException e) {
            return false;
        } catch (Exception e) {
            log.debug("Unable to bind Java breakpoint {}:{} on {}: {}", bp.file(), bp.line(), rt.name(), e.getMessage());
            return false;
        }
    }

    private boolean handleBreakpointEvent(BreakpointEvent bpe) {
        ThreadReference thread = bpe.thread();
        if (evaluatingThreadIds.contains(thread.uniqueID())) {
            return false;
        }
        if (bpe.request() instanceof BreakpointRequest bpr && isTempBreakpoint(bpr)) {
            clearTempBreakpoints();
            pauseOnThread(thread, "step", null);
            return true;
        }
        DebugModels.DebugBreakpoint bp = (bpe.request() instanceof BreakpointRequest bpr) ? reqToBp.get(bpr) : null;
        if (bp == null) {
            return false;
        }
        evaluatingThreadIds.add(thread.uniqueID());
        try {
            if (bp.condition() != null && !bp.condition().isBlank()) {
                Value condVal = JavaJdiExpressionEvaluator.evaluate(thread, 0, bp.condition());
                if (!JavaJdiExpressionEvaluator.isTruthy(thread, condVal)) {
                    return false;
                }
            }
            if (bp.logMessage() != null && !bp.logMessage().isBlank()) {
                String rendered = JavaJdiExpressionEvaluator.interpolateLogpoint(thread, 0, bp.logMessage());
                listener.onConsole(new DebugModels.DebugConsoleEvent(
                        "java", "logpoint", rendered, bp.file(), bp.line(), System.currentTimeMillis()));
                return false;
            }
        } catch (Exception e) {
            listener.onConsole(new DebugModels.DebugConsoleEvent(
                    "java", "warn", "Breakpoint condition error: " + e.getMessage(),
                    bp.file(), bp.line(), System.currentTimeMillis()));
            return false;
        } finally {
            evaluatingThreadIds.remove(thread.uniqueID());
        }
        pauseOnThread(thread, "breakpoint", bp.id());
        return true;
    }

    private boolean handleStepEvent(EventRequestManager erm, StepEvent se) {
        try {
            erm.deleteEventRequest(se.request());
        } catch (Exception ignored) {
        }
        ThreadReference thread = se.thread();
        String wsFile = locationToWorkspaceFile(se.location());
        if (wsFile == null) {
            return false;
        }
        pauseOnThread(thread, "step", null);
        return true;
    }

    private boolean handleExceptionEvent(ExceptionEvent ee) {
        ThreadReference thread = ee.thread();
        if (evaluatingThreadIds.contains(thread.uniqueID())) {
            return false;
        }
        try {
            Location catchLoc = ee.catchLocation();
            if (catchLoc != null) {
                String catchCls = catchLoc.declaringType().name();
                if (!catchCls.startsWith("org.reldb.datasheet.worker.")) {
                    return false;
                }
            }
            String topWsFile = null;
            int topLine = 1;
            for (StackFrame sf : thread.frames()) {
                String wsFile = locationToWorkspaceFile(sf.location());
                if (wsFile != null) {
                    topWsFile = wsFile;
                    topLine = Math.max(1, sf.location().lineNumber());
                    break;
                }
            }
            if (topWsFile == null) {
                return false;
            }
            ObjectReference exObj = ee.exception();
            String exSummary = exObj.referenceType().name();
            Field msgField = exObj.referenceType().fieldByName("detailMessage");
            if (msgField != null) {
                Value msgVal = exObj.getValue(msgField);
                if (msgVal instanceof StringReference sr && sr.value() != null && !sr.value().isBlank()) {
                    exSummary = exSummary + ": " + sr.value();
                }
            }
            listener.onConsole(new DebugModels.DebugConsoleEvent(
                    "java", "error", "Uncaught " + exSummary, topWsFile, topLine, System.currentTimeMillis()));
            pauseOnThread(thread, "exception", null);
            return true;
        } catch (Exception e) {
            log.debug("Failed inspecting Java exception event: {}", e.getMessage());
            return false;
        }
    }

    private void pauseOnThread(ThreadReference thread, String reason, String hitBpId) {
        clearTempBreakpoints();
        clearPauseState();
        this.pausedThread = thread;
        List<DebugModels.DebugStackFrame> frames = new ArrayList<>();
        try {
            List<StackFrame> rawFrames = thread.frames();
            for (int i = 0; i < rawFrames.size(); i++) {
                StackFrame sf = rawFrames.get(i);
                Location loc = sf.location();
                String wsFile = locationToWorkspaceFile(loc);
                if (wsFile == null) {
                    continue;
                }
                String fid = thread.uniqueID() + ":" + i;
                frameIdToIndex.put(fid, i);
                frames.add(new DebugModels.DebugStackFrame(
                        fid,
                        loc.declaringType().name() + "." + loc.method().name(),
                        wsFile,
                        Math.max(1, loc.lineNumber()),
                        1,
                        true));
            }
        } catch (Exception e) {
            log.debug("Failed reading JDI stack frames: {}", e.getMessage());
        }
        if (frames.isEmpty()) {
            clearPauseState();
            return;
        }
        int topFrameIdx = frameIdToIndex.getOrDefault(frames.getFirst().frameId(), 0);
        List<DebugModels.DebugVariable> vars = List.of();
        try {
            vars = collectFrameVariables(thread, topFrameIdx);
        } catch (Exception e) {
            log.debug("Failed reading JDI frame variables: {}", e.getMessage());
        }
        DebugModels.DebugPausedState ps = new DebugModels.DebugPausedState(
                "java",
                reason,
                String.valueOf(thread.uniqueID()),
                hitBpId,
                frames.getFirst().file(),
                frames.getFirst().line(),
                1,
                frames,
                vars);
        this.pausedState = ps;
        listener.onPaused(ps);
    }

    private List<DebugModels.DebugVariable> collectFrameVariables(ThreadReference thread, int frameIdx) throws Exception {
        List<DebugModels.DebugVariable> out = new ArrayList<>();
        evaluatingThreadIds.add(thread.uniqueID());
        try {
            StackFrame frame = thread.frame(frameIdx);
            boolean hasSelf = frame.thisObject() != null;
            List<String> varNames = new ArrayList<>();
            boolean missingDebugInfo = false;
            try {
                for (LocalVariable lv : frame.visibleVariables()) {
                    varNames.add(lv.name());
                }
            } catch (AbsentInformationException e) {
                missingDebugInfo = true;
            }
            if (hasSelf) {
                try {
                    ObjectReference self = thread.frame(frameIdx).thisObject();
                    if (self != null) {
                        long selfRef = registerIfExpandable(self);
                        out.add(new DebugModels.DebugVariable(
                                "this",
                                self.referenceType().name(),
                                JavaJdiExpressionEvaluator.formatValue(thread, self),
                                selfRef));
                    }
                } catch (Exception e) {
                    out.add(new DebugModels.DebugVariable("this", "Object", "<error: " + e.getMessage() + ">", 0L));
                }
            }
            if (missingDebugInfo) {
                out.add(new DebugModels.DebugVariable("<info>", "notice", "Local variable info unavailable (rebuild with -g)", 0L));
            }
            for (String vn : varNames) {
                try {
                    StackFrame fresh = thread.frame(frameIdx);
                    LocalVariable lv = fresh.visibleVariableByName(vn);
                    if (lv == null) continue;
                    Value val = fresh.getValue(lv);
                    String typeName = val == null ? lv.typeName() : val.type().name();
                    String formatted = JavaJdiExpressionEvaluator.formatValue(thread, val);
                    long ref = registerIfExpandable(val);
                    out.add(new DebugModels.DebugVariable(vn, typeName, formatted, ref));
                } catch (Exception e) {
                    out.add(new DebugModels.DebugVariable(vn, "unknown", "<error: " + e.getMessage() + ">", 0L));
                }
            }
        } finally {
            evaluatingThreadIds.remove(thread.uniqueID());
        }
        return out;
    }

    private List<DebugModels.DebugVariable> expandObject(ThreadReference thread, ObjectReference obj) {
        List<DebugModels.DebugVariable> out = new ArrayList<>();
        evaluatingThreadIds.add(thread.uniqueID());
        try {
            if (obj instanceof ArrayReference arr) {
                int limit = Math.min(arr.length(), 100);
                for (int i = 0; i < limit; i++) {
                    Value v = arr.getValue(i);
                    out.add(new DebugModels.DebugVariable(
                            "[" + i + "]",
                            v == null ? "null" : v.type().name(),
                            JavaJdiExpressionEvaluator.formatValue(thread, v),
                            registerIfExpandable(v)));
                }
                return out;
            }
            ReferenceType rt = obj.referenceType();
            List<Field> fields = rt.allFields();
            for (int i = 0; i < fields.size() && out.size() < 100; i++) {
                Field f = fields.get(i);
                if (f.isStatic()) {
                    continue;
                }
                Value v = obj.getValue(f);
                out.add(new DebugModels.DebugVariable(
                        f.name(),
                        v == null ? f.typeName() : v.type().name(),
                        JavaJdiExpressionEvaluator.formatValue(thread, v),
                        registerIfExpandable(v)));
            }
        } catch (Exception e) {
            out.add(new DebugModels.DebugVariable("<error>", "error", e.getMessage(), 0L));
        } finally {
            evaluatingThreadIds.remove(thread.uniqueID());
        }
        return out;
    }

    private long registerIfExpandable(Value val) {
        if (val instanceof ArrayReference arr) {
            if (arr.length() == 0) return 0L;
            long id = nextVarRef.getAndIncrement();
            varRefToObject.put(id, arr);
            return id;
        }
        if (val instanceof ObjectReference obj) {
            String tname = obj.referenceType().name();
            if ("java.lang.String".equals(tname) || tname.startsWith("java.lang.Integer")
                    || tname.startsWith("java.lang.Double") || tname.startsWith("java.lang.Long")
                    || tname.startsWith("java.lang.Boolean") || tname.startsWith("java.lang.Float")) {
                return 0L;
            }
            long id = nextVarRef.getAndIncrement();
            varRefToObject.put(id, obj);
            return id;
        }
        return 0L;
    }

    private boolean matchesBreakpointFile(ReferenceType rt, String wsFile) {
        String normBp = DebugModels.DebugBreakpoint.normalizeFile(wsFile);
        String expectedSuffix = normBp.startsWith(JAVA_SRC_PREFIX)
                ? normBp.substring(JAVA_SRC_PREFIX.length())
                : normBp;
        try {
            for (String sp : rt.sourcePaths(null)) {
                String normSp = sp.replace('\\', '/');
                if (normSp.equalsIgnoreCase(expectedSuffix) || normBp.endsWith("/" + normSp)) {
                    return true;
                }
            }
        } catch (AbsentInformationException ignored) {
        }
        // Fallback: match package + outer class name
        String fqcn = rt.name();
        int dollar = fqcn.indexOf('$');
        String outer = dollar > 0 ? fqcn.substring(0, dollar) : fqcn;
        String derived = JAVA_SRC_PREFIX + outer.replace('.', '/') + ".java";
        return derived.equalsIgnoreCase(normBp);
    }

    private String locationToWorkspaceFile(Location loc) {
        if (loc == null) {
            return null;
        }
        Path root = codeWorkspaceManager.getActiveCodeDir();
        try {
            String sp = loc.sourcePath().replace('\\', '/');
            String candidate = JAVA_SRC_PREFIX + sp;
            if (root == null || Files.isRegularFile(root.resolve(candidate))) {
                return candidate;
            }
        } catch (AbsentInformationException ignored) {
        }
        String fqcn = loc.declaringType().name();
        int dollar = fqcn.indexOf('$');
        String outer = dollar > 0 ? fqcn.substring(0, dollar) : fqcn;
        String candidate = JAVA_SRC_PREFIX + outer.replace('.', '/') + ".java";
        if (root != null && Files.isRegularFile(root.resolve(candidate))) {
            return candidate;
        }
        return null;
    }

    private void clearPauseState() {
        this.pausedThread = null;
        this.pausedState = null;
        frameIdToIndex.clear();
        varRefToObject.clear();
    }
}
