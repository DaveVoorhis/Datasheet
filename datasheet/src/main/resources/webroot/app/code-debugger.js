import { actions as appActions } from "./actions.js";
import { apiJson, dsUrl } from "./api.js";
import { els, getWorkspacePanels } from "./dom.js";
import { readStorage, readStorageJson, writeStorage } from "./storage.js";
import { state } from "./state.js";
import { escapeHtml, formatApiErrorMessage, showBanner } from "./utils.js";

const WATCH_STORAGE_KEY = "datasheet.debugWatches";
const AUTO_OPEN_KEY = "datasheet.debugAutoOpen";
const DEBUG_PANEL_WIDTH_KEY = "datasheet.codeDebugPanelWidth";
const DEBUG_PANEL_DEFAULT_WIDTH = 340;
const DEBUG_PANEL_MIN_WIDTH = 260;
const DEBUG_PANEL_MAX_WIDTH = 560;
const MAX_CONSOLE_ENTRIES = 500;

function readDebugPanelWidth() {
    const raw = Number(readStorage(DEBUG_PANEL_WIDTH_KEY, String(DEBUG_PANEL_DEFAULT_WIDTH)));
    if (!Number.isFinite(raw) || raw <= 0) return DEBUG_PANEL_DEFAULT_WIDTH;
    return Math.max(DEBUG_PANEL_MIN_WIDTH, Math.min(DEBUG_PANEL_MAX_WIDTH, Math.round(raw)));
}

const dbgState = {
    supported: true,
    unsupportedReason: null,
    active: false,
    activeRuntimes: [],
    paused: false,
    pausedState: null,
    breakpointsMuted: false,
    breakOnUncaughtExceptions: false,
    selectedFrameId: null,
    selectedFrameIndex: 0,
    frameVariables: [],
    varChildrenCache: new Map(), // key: `${runtime}:${ref}` -> DebugVariable[]
    expandedVarKeys: new Set(),
    breakpoints: [], // DebugBreakpoint[]
    runtimeErrors: {},
    consoleEntries: [],
    watches: loadWatches(),
    watchResults: new Map(), // expr -> { ok, value, type, error }
    drawerTab: "problems", // "problems" | "console"
    drawerOpen: true,
    panelOpen: false,
    panelWidth: readDebugPanelWidth(),
    collapsedSections: new Set(),
    runnerBarVisible: false,
    runnerInfo: null, // { pluginName, kind, language, filePath, samplePayload, lastLivePayload }
    autoOpenOnPause: readStorage(AUTO_OPEN_KEY, "true") !== "false",
    returnPanelEl: null,
    currentEditorGetter: null, // () => cmInstance
    currentPathGetter: null,   // () => wbState.currentPath
    currentModeGetter: null,   // () => wbState.mode
    openFileFn: null,          // (filePath, opts) => Promise<boolean>
    isWorkbenchOpenFn: null,   // () => boolean
    ws: null,
    cmdHistory: [],
    cmdHistoryIdx: -1,
    popoverBpTarget: null,     // { file, line, existing }
    wired: false
};

function loadWatches() {
    const raw = readStorageJson(WATCH_STORAGE_KEY, []);
    if (!Array.isArray(raw)) return [];
    return raw.map(v => String(v || "").trim()).filter(Boolean);
}

function saveWatches() {
    writeStorage(WATCH_STORAGE_KEY, JSON.stringify(dbgState.watches));
}

function normalizeWsPath(raw) {
    return String(raw || "").replace(/\\/g, "/").replace(/^\/+/, "").trim();
}

function inferLanguage(filePath) {
    const p = normalizeWsPath(filePath).toLowerCase();
    if (p.startsWith("java/") || p.endsWith(".java")) return "java";
    if (p.startsWith("python/") || p.endsWith(".py")) return "python";
    if (p.startsWith("js/") || p.endsWith(".js") || p.endsWith(".cjs") || p.endsWith(".mjs")) return "js";
    return null;
}

function isDebuggableFile(filePath) {
    if (!filePath) return false;
    const mode = dbgState.currentModeGetter ? dbgState.currentModeGetter() : "workspace";
    if (mode !== "workspace") return false;
    return inferLanguage(filePath) !== null;
}

function getCurrentCm() {
    return dbgState.currentEditorGetter ? dbgState.currentEditorGetter() : null;
}

function getCurrentPath() {
    return dbgState.currentPathGetter ? dbgState.currentPathGetter() : null;
}

export function configureCodeDebugger(hooks) {
    if (!hooks) return;
    dbgState.currentEditorGetter = hooks.getEditor || null;
    dbgState.currentPathGetter = hooks.getCurrentPath || null;
    dbgState.currentModeGetter = hooks.getMode || null;
    dbgState.openFileFn = hooks.openFile || null;
    dbgState.isWorkbenchOpenFn = hooks.isWorkbenchOpen || null;
}

export function closeDebugWebSocket() {
    if (dbgState.ws) {
        try {
            dbgState.ws.onclose = null;
            dbgState.ws.onerror = null;
            dbgState.ws.onmessage = null;
            dbgState.ws.close();
        } catch {
            // ignore
        }
        dbgState.ws = null;
    }
}

function ensureDebugWebSocket() {
    if (state.unloading) return;
    if (dbgState.ws && (dbgState.ws.readyState === WebSocket.OPEN || dbgState.ws.readyState === WebSocket.CONNECTING)) {
        return;
    }
    if (typeof WebSocket === "undefined") return;
    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams();
    if (state.authToken) params.set("token", state.authToken);
    const url = `${proto}//${window.location.host}${dsUrl(`/api/v1/ws/code/debug${params.toString() ? "?" + params.toString() : ""}`)}`;
    try {
        const ws = new WebSocket(url);
        dbgState.ws = ws;
        ws.onmessage = (evt) => {
            if (typeof evt.data !== "string") return;
            try {
                handleDebugWsEvent(JSON.parse(evt.data));
            } catch {
                // ignore malformed frames
            }
        };
        ws.onclose = () => {
            if (dbgState.ws === ws) {
                dbgState.ws = null;
            }
        };
        ws.onerror = () => {
            if (dbgState.ws === ws) {
                dbgState.ws = null;
            }
        };
    } catch {
        // ignore ws errors
    }
}

function applyStatusSnapshot(st) {
    if (!st || typeof st !== "object") return;
    dbgState.supported = st.supported !== false;
    dbgState.unsupportedReason = st.unsupportedReason || null;
    dbgState.active = Boolean(st.active);
    dbgState.activeRuntimes = Array.isArray(st.activeRuntimes) ? st.activeRuntimes : [];
    dbgState.paused = Boolean(st.paused);
    dbgState.pausedState = st.pausedState || null;
    dbgState.breakpointsMuted = Boolean(st.breakpointsMuted);
    dbgState.breakOnUncaughtExceptions = Boolean(st.breakOnUncaughtExceptions);
    dbgState.breakpoints = Array.isArray(st.breakpoints) ? st.breakpoints : [];
    dbgState.runtimeErrors = (st.runtimeErrors && typeof st.runtimeErrors === "object") ? st.runtimeErrors : {};
    if (dbgState.paused && dbgState.pausedState) {
        dbgState.selectedFrameId = dbgState.pausedState.frames?.[0]?.frameId || null;
        dbgState.selectedFrameIndex = 0;
        dbgState.frameVariables = Array.isArray(dbgState.pausedState.variables) ? dbgState.pausedState.variables : [];
        dbgState.panelOpen = true;
    } else if (!dbgState.paused) {
        dbgState.selectedFrameId = null;
        dbgState.selectedFrameIndex = 0;
        dbgState.frameVariables = [];
        dbgState.varChildrenCache.clear();
        dbgState.expandedVarKeys.clear();
        dbgState.watchResults.clear();
    }
    if (dbgState.active) {
        ensureDebugWebSocket();
    }
    renderAllDebugUi();
    syncEditorDebugDecorations(getCurrentCm(), getCurrentPath());
}

export async function initCodeDebugger() {
    if (state.iamStatus?.authEnabled && !state.iamStatus?.authenticated && !state.authToken) {
        return;
    }
    const res = await apiJson("/api/v1/code/debug/status", {
        isMutation: false,
        skipDisconnectModal: true
    });
    if (res.ok && res.data) {
        applyStatusSnapshot(res.data);
    }
}

function handleDebugWsEvent(msg) {
    if (!msg || typeof msg !== "object") return;
    const type = String(msg.eventType || "");
    if (type === "CONNECTED" || type === "SESSION_STATUS" || type === "SESSION_STOPPED") {
        if (msg.status) {
            applyStatusSnapshot(msg.status);
        }
        if (type === "SESSION_STOPPED" && msg.stoppedRuntime && msg.reason && msg.reason !== "Stopped") {
            appendConsoleEntry({
                runtime: msg.stoppedRuntime,
                level: "warn",
                message: `Debug session stopped: ${msg.reason}`,
                timestampMs: Date.now()
            });
        }
        return;
    }
    if (type === "BREAKPOINTS_UPDATED") {
        if (Array.isArray(msg.breakpoints)) {
            dbgState.breakpoints = msg.breakpoints;
            renderBreakpointsList();
            renderDrawerHeaderCounts();
            syncEditorDebugDecorations(getCurrentCm(), getCurrentPath());
        }
        return;
    }
    if (type === "CONSOLE") {
        if (msg.entry) {
            appendConsoleEntry(msg.entry);
        }
        return;
    }
    if (type === "RESUMED") {
        dbgState.paused = false;
        dbgState.pausedState = null;
        dbgState.selectedFrameId = null;
        dbgState.selectedFrameIndex = 0;
        dbgState.frameVariables = [];
        dbgState.varChildrenCache.clear();
        dbgState.expandedVarKeys.clear();
        dbgState.watchResults.clear();
        getCurrentCm()?.clearDebugState?.();
        renderAllDebugUi();
        return;
    }
    if (type === "PAUSED" && msg.pausedState) {
        void handlePausedEvent(msg.pausedState);
    }
}

async function handlePausedEvent(ps) {
    dbgState.paused = true;
    dbgState.active = true;
    dbgState.pausedState = ps;
    dbgState.panelOpen = true;
    dbgState.selectedFrameId = ps.frames?.[0]?.frameId || null;
    dbgState.selectedFrameIndex = 0;
    dbgState.frameVariables = Array.isArray(ps.variables) ? ps.variables : [];
    dbgState.varChildrenCache.clear();
    dbgState.expandedVarKeys.clear();

    const wbOpen = dbgState.isWorkbenchOpenFn ? dbgState.isWorkbenchOpenFn() : false;
    if (!wbOpen && dbgState.autoOpenOnPause && dbgState.openFileFn) {
        dbgState.returnPanelEl = getWorkspacePanels().find(p => p && p !== els.codeWorkbenchPanel && !p.classList.contains("hidden")) || null;
        await appActions.openCodeWorkbench?.({
            filePath: ps.file,
            line: ps.line || 1,
            column: ps.column || 1,
            openDebug: true
        });
    } else if (wbOpen && dbgState.openFileFn) {
        const curPath = normalizeWsPath(getCurrentPath());
        if (ps.file && normalizeWsPath(ps.file).toLowerCase() !== curPath.toLowerCase()) {
            await dbgState.openFileFn(ps.file, { line: ps.line || 1, column: ps.column || 1 });
        } else {
            getCurrentCm()?.goToLine?.(ps.line || 1, ps.column || 1);
        }
    }

    syncEditorDebugDecorations(getCurrentCm(), getCurrentPath());
    renderAllDebugUi();
    void refreshWatchValues();
}

function appendConsoleEntry(entry) {
    dbgState.consoleEntries.push({
        runtime: entry.runtime || "debug",
        level: entry.level || "stdout",
        message: String(entry.message ?? ""),
        file: entry.file || null,
        line: entry.line || null,
        timestampMs: entry.timestampMs || Date.now()
    });
    if (dbgState.consoleEntries.length > MAX_CONSOLE_ENTRIES) {
        dbgState.consoleEntries.splice(0, dbgState.consoleEntries.length - MAX_CONSOLE_ENTRIES);
    }
    renderConsoleOutput();
    renderDrawerHeaderCounts();
}

export function openProblemsTabInDrawer() {
    dbgState.drawerTab = "problems";
    dbgState.drawerOpen = true;
    renderDrawerTabs();
}

export function openDebugPanel() {
    dbgState.panelOpen = true;
    renderDebugPanel();
}

export async function openCodeDebugger() {
    const wbOpen = dbgState.isWorkbenchOpenFn ? dbgState.isWorkbenchOpenFn() : false;
    if (!wbOpen) {
        dbgState.returnPanelEl = getWorkspacePanels().find(p => p && p !== els.codeWorkbenchPanel && !p.classList.contains("hidden")) || null;
    }
    dbgState.panelOpen = true;
    await appActions.openCodeWorkbench?.({
        openDebug: true,
        ...(dbgState.paused && dbgState.pausedState?.file ? {
            filePath: dbgState.pausedState.file,
            line: dbgState.pausedState.line || 1,
            column: dbgState.pausedState.column || 1
        } : {})
    });
    renderAllDebugUi();
}

function getDebugPanelMaxWidth() {
    return Math.max(DEBUG_PANEL_MIN_WIDTH, Math.min(DEBUG_PANEL_MAX_WIDTH, Math.round((window.innerWidth || 1280) * 0.45)));
}

function applyDebugPanelWidth(widthPx, { persist = false } = {}) {
    const maxW = getDebugPanelMaxWidth();
    const clamped = Math.max(DEBUG_PANEL_MIN_WIDTH, Math.min(maxW, Math.round(Number(widthPx) || DEBUG_PANEL_DEFAULT_WIDTH)));
    dbgState.panelWidth = clamped;
    if (els.codeWbBody) {
        els.codeWbBody.style.setProperty("--code-wb-debug-width", `${clamped}px`);
    }
    if (els.codeWbDebugResizer) {
        els.codeWbDebugResizer.setAttribute("aria-valuemax", String(maxW));
        els.codeWbDebugResizer.setAttribute("aria-valuenow", String(clamped));
    }
    if (persist) {
        writeStorage(DEBUG_PANEL_WIDTH_KEY, String(clamped));
    }
}

export function syncEditorDebugDecorations(cm, filePath) {
    if (!cm || typeof cm.setBreakpoints !== "function") return;
    const norm = normalizeWsPath(filePath);
    if (!norm || !isDebuggableFile(norm)) {
        cm.setBreakpoints([]);
        cm.clearDebugState?.();
        return;
    }
    const fileBps = dbgState.breakpoints.filter(bp => normalizeWsPath(bp.file).toLowerCase() === norm.toLowerCase());
    cm.setBreakpoints(fileBps);

    if (dbgState.paused && dbgState.pausedState) {
        const activeFrame = dbgState.pausedState.frames?.[dbgState.selectedFrameIndex] || dbgState.pausedState;
        const frameFile = normalizeWsPath(activeFrame.file || dbgState.pausedState.file);
        if (frameFile.toLowerCase() === norm.toLowerCase()) {
            cm.setExecutionLine(activeFrame.line || dbgState.pausedState.line, {
                isTopFrame: dbgState.selectedFrameIndex === 0
            });
            return;
        }
    }
    cm.clearDebugState?.();
}

export function syncRunnerAvailability(filePath, component) {
    if (els.codeWbDebugRunToCursorBtn) {
        els.codeWbDebugRunToCursorBtn.disabled = !canRunToCursor();
    }
    if (!els.codeWbRunnerToggleBtn) return;
    const canDebug = Boolean(filePath && isDebuggableFile(filePath));
    els.codeWbRunnerToggleBtn.classList.toggle("hidden", !canDebug);
    if (!canDebug && dbgState.runnerBarVisible) {
        dbgState.runnerBarVisible = false;
        els.codeWbRunnerBar?.classList.add("hidden");
    } else if (canDebug && dbgState.runnerBarVisible) {
        void loadRunnerPayloadForCurrentFile(component?.pluginName || null, filePath);
    }
}

async function loadRunnerPayloadForCurrentFile(pluginName = null, filePath = null) {
    const targetFile = filePath || getCurrentPath();
    if (!targetFile || !isDebuggableFile(targetFile)) return;
    const qs = new URLSearchParams();
    if (pluginName) qs.set("pluginName", pluginName);
    qs.set("filePath", targetFile);
    const res = await apiJson(`/api/v1/code/debug/sample-payload?${qs.toString()}`, {
        isMutation: false,
        skipDisconnectModal: true
    });
    if (!res.ok || !res.data) return;
    dbgState.runnerInfo = res.data;
    if (els.codeWbRunnerPlugin) {
        const label = res.data.pluginName || targetFile.split("/").pop() || "Plugin";
        els.codeWbRunnerPlugin.textContent = `${label} (${res.data.kind || "HOOK"})`;
    }
    if (els.codeWbRunnerLastLiveBtn) {
        els.codeWbRunnerLastLiveBtn.disabled = !res.data.lastLivePayload;
    }
    if (els.codeWbRunnerPayload) {
        const initial = res.data.lastLivePayload || res.data.samplePayload || {};
        els.codeWbRunnerPayload.value = JSON.stringify(initial, null, 2);
    }
    if (els.codeWbRunnerResult) {
        els.codeWbRunnerResult.textContent = "";
        els.codeWbRunnerResult.className = "code-wb-runner-result";
    }
}

async function runDebugInvoke({ startDebugFirst = false } = {}) {
    const filePath = getCurrentPath();
    if (!filePath) return;
    if (!dbgState.runnerInfo || normalizeWsPath(dbgState.runnerInfo.filePath) !== normalizeWsPath(filePath)) {
        await loadRunnerPayloadForCurrentFile(null, filePath);
    }
    const info = dbgState.runnerInfo || {};
    const pluginName = info.pluginName;
    if (!pluginName) {
        showBanner("warn", "No live component found in this file. Save & reload first.");
        return;
    }
    let payloadObj = {};
    const rawText = (els.codeWbRunnerPayload?.value || "").trim();
    if (rawText) {
        try {
            payloadObj = JSON.parse(rawText);
        } catch (err) {
            if (els.codeWbRunnerResult) {
                els.codeWbRunnerResult.textContent = `Invalid JSON: ${err.message}`;
                els.codeWbRunnerResult.className = "code-wb-runner-result is-error";
            }
            return;
        }
    }
    if (startDebugFirst) {
        const lang = inferLanguage(filePath) || info.language || "java";
        if (!dbgState.activeRuntimes.includes(lang)) {
            const started = await startDebugging([lang]);
            if (!started) return;
        }
    }
    if (els.codeWbRunnerResult) {
        els.codeWbRunnerResult.textContent = "Running…";
        els.codeWbRunnerResult.className = "code-wb-runner-result";
    }
    const res = await apiJson("/api/v1/code/debug/invoke", {
        method: "POST",
        body: JSON.stringify({
            pluginName,
            kind: info.kind || "HOOK",
            payload: payloadObj
        }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!els.codeWbRunnerResult) return;
    if (!res.ok) {
        els.codeWbRunnerResult.textContent = `Error: ${formatApiErrorMessage(res.data, res.status)}`;
        els.codeWbRunnerResult.className = "code-wb-runner-result is-error";
        return;
    }
    const data = res.data || {};
    if (data.ok) {
        const summary = typeof data.result === "object" ? JSON.stringify(data.result) : String(data.result ?? "OK");
        const clipped = summary.length > 180 ? `${summary.slice(0, 179)}…` : summary;
        els.codeWbRunnerResult.textContent = `OK (${data.durationMs ?? 0}ms): ${clipped}`;
        els.codeWbRunnerResult.className = "code-wb-runner-result is-ok";
    } else {
        els.codeWbRunnerResult.textContent = `Failed: ${data.error || "Unknown error"}`;
        els.codeWbRunnerResult.className = "code-wb-runner-result is-error";
    }
}

async function saveFileBreakpoints(filePath, fileBps) {
    const norm = normalizeWsPath(filePath);
    const res = await apiJson("/api/v1/code/debug/breakpoints", {
        method: "PUT",
        body: JSON.stringify({ file: norm, breakpoints: fileBps }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", `Failed updating breakpoints: ${formatApiErrorMessage(res.data, res.status)}`);
        return;
    }
    if (Array.isArray(res.data?.breakpoints)) {
        dbgState.breakpoints = res.data.breakpoints;
        renderBreakpointsList();
        renderDrawerHeaderCounts();
        syncEditorDebugDecorations(getCurrentCm(), getCurrentPath());
    }
}

export function onBreakpointGutterToggle(lineNum) {
    const filePath = normalizeWsPath(getCurrentPath());
    if (!filePath || !isDebuggableFile(filePath)) return;
    const ln = Math.floor(Number(lineNum) || 0);
    if (ln <= 0) return;
    const fileBps = dbgState.breakpoints.filter(bp => normalizeWsPath(bp.file).toLowerCase() === filePath.toLowerCase());
    const idx = fileBps.findIndex(bp => Number(bp.line) === ln);
    let nextFileBps;
    if (idx >= 0) {
        nextFileBps = fileBps.filter((_, i) => i !== idx);
    } else {
        nextFileBps = [...fileBps, {
            id: `${filePath}:${ln}`,
            file: filePath,
            line: ln,
            enabled: true,
            condition: null,
            logMessage: null,
            verified: false
        }];
    }
    const others = dbgState.breakpoints.filter(bp => normalizeWsPath(bp.file).toLowerCase() !== filePath.toLowerCase());
    dbgState.breakpoints = [...others, ...nextFileBps];
    syncEditorDebugDecorations(getCurrentCm(), filePath);
    renderBreakpointsList();
    renderDrawerHeaderCounts();
    void saveFileBreakpoints(filePath, nextFileBps);
}

export function onBreakpointGutterContextMenu(lineNum, event) {
    const filePath = normalizeWsPath(getCurrentPath());
    if (!filePath || !isDebuggableFile(filePath)) return;
    const ln = Math.floor(Number(lineNum) || 0);
    if (ln <= 0) return;
    const existing = dbgState.breakpoints.find(
        bp => normalizeWsPath(bp.file).toLowerCase() === filePath.toLowerCase() && Number(bp.line) === ln
    ) || null;
    openBreakpointPopover(filePath, ln, existing, event?.clientX || 260, event?.clientY || 200);
}

function openBreakpointPopover(filePath, lineNum, existing, x, y) {
    const pop = els.codeWbBpPopover;
    if (!pop) return;
    dbgState.popoverBpTarget = { file: filePath, line: lineNum, existing };
    if (els.codeWbBpPopoverTitle) {
        const base = filePath.split("/").pop() || filePath;
        els.codeWbBpPopoverTitle.textContent = `${base}:${lineNum}`;
    }
    if (els.codeWbBpEnabled) els.codeWbBpEnabled.checked = existing ? existing.enabled !== false : true;
    if (els.codeWbBpCondition) els.codeWbBpCondition.value = existing?.condition || "";
    if (els.codeWbBpLogMessage) els.codeWbBpLogMessage.value = existing?.logMessage || "";
    if (els.codeWbBpRemoveBtn) els.codeWbBpRemoveBtn.classList.toggle("hidden", !existing);
    pop.style.left = `${Math.max(12, Math.min(window.innerWidth - 320, x + 8))}px`;
    pop.style.top = `${Math.max(12, Math.min(window.innerHeight - 230, y + 8))}px`;
    pop.classList.remove("hidden");
    els.codeWbBpCondition?.focus();
}

function closeBreakpointPopover() {
    dbgState.popoverBpTarget = null;
    els.codeWbBpPopover?.classList.add("hidden");
}

function saveBreakpointFromPopover() {
    const target = dbgState.popoverBpTarget;
    if (!target) return;
    const filePath = normalizeWsPath(target.file);
    const ln = Number(target.line);
    const fileBps = dbgState.breakpoints.filter(
        bp => normalizeWsPath(bp.file).toLowerCase() === filePath.toLowerCase() && Number(bp.line) !== ln
    );
    const nextBp = {
        id: target.existing?.id || `${filePath}:${ln}`,
        file: filePath,
        line: ln,
        enabled: Boolean(els.codeWbBpEnabled?.checked),
        condition: (els.codeWbBpCondition?.value || "").trim() || null,
        logMessage: (els.codeWbBpLogMessage?.value || "").trim() || null,
        verified: false
    };
    fileBps.push(nextBp);
    closeBreakpointPopover();
    void saveFileBreakpoints(filePath, fileBps);
}

function removeBreakpointFromPopover() {
    const target = dbgState.popoverBpTarget;
    if (!target) return;
    const filePath = normalizeWsPath(target.file);
    const ln = Number(target.line);
    const fileBps = dbgState.breakpoints.filter(
        bp => normalizeWsPath(bp.file).toLowerCase() === filePath.toLowerCase() && Number(bp.line) !== ln
    );
    closeBreakpointPopover();
    void saveFileBreakpoints(filePath, fileBps);
}

export async function onHoverEvaluateExpression(expr) {
    if (!dbgState.paused || !dbgState.pausedState || !expr) return null;
    const res = await apiJson("/api/v1/code/debug/evaluate", {
        method: "POST",
        body: JSON.stringify({
            runtime: dbgState.pausedState.runtime,
            frameId: dbgState.selectedFrameId,
            expression: expr
        }),
        isMutation: false,
        skipDisconnectModal: true
    });
    if (!res.ok || !res.data || !res.data.ok) return null;
    return res.data;
}

function resolveSelectedRuntimes() {
    const choice = els.codeWbDebugRuntimeSelect?.value || "auto";
    if (choice === "all") return ["java", "python", "js"];
    if (choice === "java" || choice === "python" || choice === "js") return [choice];
    const currentLang = inferLanguage(getCurrentPath());
    if (currentLang) return [currentLang];
    const fromBps = Array.from(new Set(dbgState.breakpoints.map(bp => inferLanguage(bp.file)).filter(Boolean)));
    return fromBps.length > 0 ? fromBps : ["java", "python", "js"];
}

export async function startDebugging(explicitRuntimes = null) {
    ensureDebugWebSocket();
    const runtimes = explicitRuntimes || resolveSelectedRuntimes();
    const res = await apiJson("/api/v1/code/debug/start", {
        method: "POST",
        body: JSON.stringify({ runtimes }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", `Failed starting debugger: ${formatApiErrorMessage(res.data, res.status)}`);
        return false;
    }
    if (res.data?.active) {
        dbgState.panelOpen = true;
    }
    applyStatusSnapshot(res.data);
    const errs = Object.entries(res.data?.runtimeErrors || {});
    if (errs.length > 0) {
        showBanner("warn", `Debugger started with warnings: ${errs.map(([k, v]) => `${k}: ${v}`).join("; ")}`);
    } else {
        showBanner("ok", `Live debugger active (${(res.data?.activeRuntimes || []).join(", ")}).`);
    }
    return Boolean(res.data?.active);
}

export async function stopDebugging(runtime = "all") {
    const res = await apiJson("/api/v1/code/debug/stop", {
        method: "POST",
        body: JSON.stringify({ runtime }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (res.ok && res.data) {
        applyStatusSnapshot(res.data);
    }
    showBanner("ok", runtime && runtime !== "all" ? `Stopped ${runtime} debugger.` : "Live debugger stopped.");
}

export async function restartDebugging(runtime = "all") {
    ensureDebugWebSocket();
    const res = await apiJson("/api/v1/code/debug/restart", {
        method: "POST",
        body: JSON.stringify({ runtime }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", `Failed restarting debugger: ${formatApiErrorMessage(res.data, res.status)}`);
        return;
    }
    applyStatusSnapshot(res.data);
    const errs = Object.entries(res.data?.runtimeErrors || {});
    if (errs.length > 0) {
        showBanner("warn", `Restarted with warnings: ${errs.map(([k, v]) => `${k}: ${v}`).join("; ")}`);
    } else {
        showBanner("ok", runtime && runtime !== "all" ? `Restarted ${runtime} debugger.` : "Live debugger restarted.");
    }
}

async function updateDebugOptions(opts) {
    const res = await apiJson("/api/v1/code/debug/options", {
        method: "PUT",
        body: JSON.stringify(opts || {}),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", `Failed updating debug options: ${formatApiErrorMessage(res.data, res.status)}`);
        renderAllDebugUi();
        return;
    }
    applyStatusSnapshot(res.data);
}

function canRunToCursor() {
    if (!dbgState.paused || !dbgState.pausedState) return false;
    const filePath = normalizeWsPath(getCurrentPath());
    if (!filePath || !isDebuggableFile(filePath)) return false;
    return inferLanguage(filePath) === dbgState.pausedState.runtime;
}

async function runToCursor() {
    if (!canRunToCursor()) return;
    const filePath = normalizeWsPath(getCurrentPath());
    const cur = getCurrentCm()?.getCursor?.();
    const line = Math.floor(Number(cur?.line) || 0);
    if (line <= 0) return;
    const res = await apiJson("/api/v1/code/debug/command", {
        method: "POST",
        body: JSON.stringify({
            action: "runToCursor",
            runtime: dbgState.pausedState.runtime,
            threadId: dbgState.pausedState.threadId || null,
            file: filePath,
            line
        }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
    }
}

async function sendDebugCommand(action) {
    if (!dbgState.active) return;
    const rt = dbgState.pausedState?.runtime || dbgState.activeRuntimes[0] || null;
    const res = await apiJson("/api/v1/code/debug/command", {
        method: "POST",
        body: JSON.stringify({
            action,
            runtime: rt,
            threadId: dbgState.pausedState?.threadId || null
        }),
        isMutation: true,
        skipDisconnectModal: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
    }
}

async function selectCallFrame(frame, idx) {
    if (!dbgState.pausedState || !frame) return;
    dbgState.selectedFrameId = frame.frameId;
    dbgState.selectedFrameIndex = idx;
    if (frame.file && dbgState.openFileFn) {
        const curPath = normalizeWsPath(getCurrentPath());
        if (normalizeWsPath(frame.file).toLowerCase() !== curPath.toLowerCase()) {
            await dbgState.openFileFn(frame.file, { line: frame.line || 1, column: frame.column || 1 });
        } else {
            getCurrentCm()?.goToLine?.(frame.line || 1, frame.column || 1);
        }
    }
    const res = await apiJson("/api/v1/code/debug/variables", {
        method: "POST",
        body: JSON.stringify({
            runtime: dbgState.pausedState.runtime,
            frameId: frame.frameId,
            variablesReference: 0
        }),
        isMutation: false,
        skipDisconnectModal: true
    });
    if (res.ok && Array.isArray(res.data?.variables)) {
        dbgState.frameVariables = res.data.variables;
    }
    dbgState.varChildrenCache.clear();
    dbgState.expandedVarKeys.clear();
    syncEditorDebugDecorations(getCurrentCm(), getCurrentPath());
    renderCallStack();
    renderVariablesTree();
    void refreshWatchValues();
}

async function toggleExpandVariable(varRef) {
    if (!dbgState.pausedState || !varRef) return;
    const key = `${dbgState.pausedState.runtime}:${varRef}`;
    if (dbgState.expandedVarKeys.has(key)) {
        dbgState.expandedVarKeys.delete(key);
        renderVariablesTree();
        return;
    }
    dbgState.expandedVarKeys.add(key);
    if (!dbgState.varChildrenCache.has(key)) {
        const res = await apiJson("/api/v1/code/debug/variables", {
            method: "POST",
            body: JSON.stringify({
                runtime: dbgState.pausedState.runtime,
                frameId: dbgState.selectedFrameId,
                variablesReference: varRef
            }),
            isMutation: false,
            skipDisconnectModal: true
        });
        dbgState.varChildrenCache.set(key, (res.ok && Array.isArray(res.data?.variables)) ? res.data.variables : []);
    }
    renderVariablesTree();
}

async function refreshWatchValues() {
    if (!dbgState.paused || !dbgState.pausedState || dbgState.watches.length === 0) {
        renderWatchList();
        return;
    }
    await Promise.all(dbgState.watches.map(async (expr) => {
        const res = await apiJson("/api/v1/code/debug/evaluate", {
            method: "POST",
            body: JSON.stringify({
                runtime: dbgState.pausedState.runtime,
                frameId: dbgState.selectedFrameId,
                expression: expr
            }),
            isMutation: false,
            skipDisconnectModal: true
        });
        dbgState.watchResults.set(expr, res.ok && res.data ? res.data : { ok: false, error: "Eval error" });
    }));
    renderWatchList();
}

async function submitConsoleEval(exprRaw) {
    const expr = String(exprRaw || "").trim();
    if (!expr) return;
    dbgState.cmdHistory.push(expr);
    dbgState.cmdHistoryIdx = dbgState.cmdHistory.length;
    appendConsoleEntry({ runtime: dbgState.pausedState?.runtime || "eval", level: "input", message: `> ${expr}`, timestampMs: Date.now() });
    if (!dbgState.paused || !dbgState.pausedState) {
        appendConsoleEntry({ runtime: "eval", level: "warn", message: "Debugger is not paused at a breakpoint.", timestampMs: Date.now() });
        return;
    }
    const res = await apiJson("/api/v1/code/debug/evaluate", {
        method: "POST",
        body: JSON.stringify({
            runtime: dbgState.pausedState.runtime,
            frameId: dbgState.selectedFrameId,
            expression: expr
        }),
        isMutation: false,
        skipDisconnectModal: true
    });
    if (res.ok && res.data?.ok) {
        const suffix = res.data.type ? ` (${res.data.type})` : "";
        appendConsoleEntry({ runtime: dbgState.pausedState.runtime, level: "result", message: `← ${res.data.value}${suffix}`, timestampMs: Date.now() });
    } else {
        appendConsoleEntry({ runtime: dbgState.pausedState.runtime, level: "error", message: res.data?.error || "Evaluation failed", timestampMs: Date.now() });
    }
}

function renderSidebarDebugPill() {
    if (!els.codeDebugPill) return;
    if (!dbgState.active) {
        els.codeDebugPill.classList.add("hidden");
        return;
    }
    els.codeDebugPill.classList.remove("hidden");
    els.codeDebugPill.classList.toggle("is-paused", dbgState.paused);
    els.codeDebugPill.textContent = dbgState.paused ? "PAUSED" : "DBG";
    els.codeDebugPill.title = dbgState.paused
        ? `Paused in ${dbgState.pausedState?.file || ""}:${dbgState.pausedState?.line || ""} — click to open Debugging Panel`
        : `Debugging active (${dbgState.activeRuntimes.join(", ")}) — click to open Debugging Panel`;
}

export function syncDebugFloatingBar() {
    const bar = els.debugFloatingBar;
    if (!bar) return;
    const wbOpen = dbgState.isWorkbenchOpenFn ? dbgState.isWorkbenchOpenFn() : false;
    const show = dbgState.active && !wbOpen;
    bar.classList.toggle("hidden", !show);
    if (!show) return;
    bar.classList.toggle("is-paused", dbgState.paused);
    if (els.dbgMiniStatus) {
        if (dbgState.paused && dbgState.pausedState) {
            const base = (dbgState.pausedState.file || "").split("/").pop() || dbgState.pausedState.file;
            const prefix = dbgState.pausedState.reason === "exception" ? "EXC" : "PAUSED";
            els.dbgMiniStatus.textContent = `${prefix} · ${base}:${dbgState.pausedState.line}`;
            els.dbgMiniStatus.className = "dbg-mini-status is-paused";
        } else {
            els.dbgMiniStatus.textContent = `DBG · ${dbgState.activeRuntimes.join(", ")}`;
            els.dbgMiniStatus.className = "dbg-mini-status";
        }
    }
    els.dbgMiniContinueBtn?.classList.toggle("hidden", !dbgState.paused);
    els.dbgMiniStepOverBtn?.classList.toggle("hidden", !dbgState.paused);
    if (els.dbgMiniMuteBtn) {
        els.dbgMiniMuteBtn.textContent = dbgState.breakpointsMuted ? "Unmute BPs" : "Mute BPs";
        els.dbgMiniMuteBtn.classList.toggle("active", dbgState.breakpointsMuted);
        els.dbgMiniMuteBtn.setAttribute("aria-pressed", dbgState.breakpointsMuted ? "true" : "false");
    }
}

function renderRuntimesAndErrors() {
    const el = els.codeWbDebugRuntimes;
    if (!el) return;
    el.innerHTML = "";
    const active = dbgState.activeRuntimes || [];
    const errors = Object.entries(dbgState.runtimeErrors || {});
    if (active.length === 0 && errors.length === 0) {
        el.classList.add("hidden");
        return;
    }
    el.classList.remove("hidden");
    if (active.length > 0) {
        const chipsWrap = document.createElement("div");
        chipsWrap.className = "code-dbg-rt-chips";
        for (const rt of active) {
            const chip = document.createElement("span");
            const isPausedRt = dbgState.paused && dbgState.pausedState?.runtime === rt;
            chip.className = `code-dbg-rt-chip${isPausedRt ? " is-paused" : ""}`;
            const label = document.createElement("span");
            label.className = "code-dbg-rt-name";
            label.textContent = isPausedRt ? `${rt} ⏸` : `${rt} ●`;
            const restartBtn = document.createElement("button");
            restartBtn.type = "button";
            restartBtn.className = "code-dbg-rt-action";
            restartBtn.textContent = "↻";
            restartBtn.title = `Restart ${rt} debugger`;
            restartBtn.setAttribute("aria-label", `Restart ${rt} debugger`);
            restartBtn.addEventListener("click", () => void restartDebugging(rt));
            const stopBtn = document.createElement("button");
            stopBtn.type = "button";
            stopBtn.className = "code-dbg-rt-action is-stop";
            stopBtn.textContent = "×";
            stopBtn.title = `Stop ${rt} debugger`;
            stopBtn.setAttribute("aria-label", `Stop ${rt} debugger`);
            stopBtn.addEventListener("click", () => void stopDebugging(rt));
            chip.append(label, restartBtn, stopBtn);
            chipsWrap.appendChild(chip);
        }
        el.appendChild(chipsWrap);
    }
    for (const [rt, msg] of errors) {
        const errRow = document.createElement("div");
        errRow.className = "code-dbg-rt-error";
        const text = document.createElement("span");
        text.className = "code-dbg-rt-error-msg";
        text.textContent = `${rt}: ${msg}`;
        text.title = `${rt}: ${msg}`;
        const retryBtn = document.createElement("button");
        retryBtn.type = "button";
        retryBtn.className = "btn-mini";
        retryBtn.textContent = "Retry";
        retryBtn.title = `Retry starting ${rt} debugger`;
        retryBtn.addEventListener("click", () => void startDebugging([rt]));
        errRow.append(text, retryBtn);
        el.appendChild(errRow);
    }
}

function renderCollapsedSections() {
    const panel = els.codeWbDebugPanel;
    if (!panel) return;
    panel.querySelectorAll(".code-dbg-section[data-dbg-section]").forEach((sec) => {
        const key = sec.dataset.dbgSection;
        const collapsed = dbgState.collapsedSections.has(key);
        sec.classList.toggle("is-collapsed", collapsed);
        const btn = sec.querySelector(".code-dbg-section-toggle");
        if (btn) {
            btn.setAttribute("aria-expanded", collapsed ? "false" : "true");
            const caret = btn.querySelector(".tree-caret");
            if (caret) caret.textContent = collapsed ? "▸" : "▾";
        }
    });
}

function renderDebugPanel() {
    const panel = els.codeWbDebugPanel;
    if (!panel) return;
    const isOpen = dbgState.panelOpen;
    panel.classList.toggle("hidden", !isOpen);
    els.codeWbDebugResizer?.classList.toggle("hidden", !isOpen);
    els.codeWbBody?.classList.toggle("has-debug-panel", isOpen);
    if (isOpen) {
        applyDebugPanelWidth(dbgState.panelWidth, { persist: false });
    }
    if (els.codeWbDebugToggleBtn) {
        els.codeWbDebugToggleBtn.classList.toggle("is-debug-active", dbgState.active || isOpen);
        els.codeWbDebugToggleBtn.textContent = dbgState.paused ? "Debug ⏸" : (dbgState.active ? "Debug ●" : "Debug");
    }
    if (els.codeWbDebugStartStopBtn) {
        els.codeWbDebugStartStopBtn.textContent = dbgState.active ? "Stop" : "Start Debug";
        els.codeWbDebugStartStopBtn.className = dbgState.active ? "btn-danger-mini" : "btn btn-primary btn-compact";
    }
    if (els.codeWbDebugRestartBtn) els.codeWbDebugRestartBtn.disabled = !dbgState.active;
    if (els.codeWbDebugContinueBtn) els.codeWbDebugContinueBtn.disabled = !dbgState.paused;
    if (els.codeWbDebugStepOverBtn) els.codeWbDebugStepOverBtn.disabled = !dbgState.paused;
    if (els.codeWbDebugStepIntoBtn) els.codeWbDebugStepIntoBtn.disabled = !dbgState.paused;
    if (els.codeWbDebugStepOutBtn) els.codeWbDebugStepOutBtn.disabled = !dbgState.paused;
    if (els.codeWbDebugRunToCursorBtn) els.codeWbDebugRunToCursorBtn.disabled = !canRunToCursor();
    if (els.codeWbDebugPauseBtn) els.codeWbDebugPauseBtn.disabled = !dbgState.active || dbgState.paused;
    if (els.codeWbDebugAutoOpen) els.codeWbDebugAutoOpen.checked = dbgState.autoOpenOnPause;
    if (els.codeWbDebugBreakExceptions) els.codeWbDebugBreakExceptions.checked = dbgState.breakOnUncaughtExceptions;
    if (els.codeWbDebugMuteBpsBtn) {
        els.codeWbDebugMuteBpsBtn.textContent = dbgState.breakpointsMuted ? "Unmute All" : "Mute All";
        els.codeWbDebugMuteBpsBtn.classList.toggle("active", dbgState.breakpointsMuted);
        els.codeWbDebugMuteBpsBtn.setAttribute("aria-pressed", dbgState.breakpointsMuted ? "true" : "false");
    }
    els.codeWbDebugBpsMutedNotice?.classList.toggle("hidden", !dbgState.breakpointsMuted);
    els.codeWbEditorHost?.classList.toggle("is-bps-muted", dbgState.breakpointsMuted);
    if (els.codeWbDebugReturnBtn) {
        els.codeWbDebugReturnBtn.classList.toggle("hidden", !dbgState.returnPanelEl);
    }
    if (els.codeWbDebugStatus) {
        if (!dbgState.supported) {
            els.codeWbDebugStatus.textContent = dbgState.unsupportedReason || "Unavailable";
            els.codeWbDebugStatus.className = "code-wb-debug-status is-error";
        } else if (dbgState.paused && dbgState.pausedState) {
            const base = (dbgState.pausedState.file || "").split("/").pop() || dbgState.pausedState.file;
            const reasonPrefix = dbgState.pausedState.reason === "exception" ? "Paused on exception" : "Paused";
            els.codeWbDebugStatus.textContent = `${reasonPrefix} (${dbgState.pausedState.runtime}) · ${base}:${dbgState.pausedState.line}`;
            els.codeWbDebugStatus.className = "code-wb-debug-status is-paused";
        } else if (dbgState.active) {
            els.codeWbDebugStatus.textContent = `Active: ${dbgState.activeRuntimes.join(", ")}`;
            els.codeWbDebugStatus.className = "code-wb-debug-status is-active";
        } else {
            els.codeWbDebugStatus.textContent = "Stopped";
            els.codeWbDebugStatus.className = "code-wb-debug-status";
        }
    }
    renderRuntimesAndErrors();
    renderCollapsedSections();
}

function renderDrawerTabs() {
    const drawer = els.codeWbProblemsDrawer;
    if (!drawer) return;
    drawer.classList.toggle("is-collapsed", !dbgState.drawerOpen);
    els.codeWbProblemsToggle?.setAttribute("aria-expanded", dbgState.drawerOpen ? "true" : "false");
    els.codeWbDrawerTabProblems?.classList.toggle("active", dbgState.drawerTab === "problems");
    els.codeWbDrawerTabConsole?.classList.toggle("active", dbgState.drawerTab === "console");
    els.codeWbProblemsList?.classList.toggle("hidden", dbgState.drawerTab !== "problems");
    els.codeWbConsolePane?.classList.toggle("hidden", dbgState.drawerTab !== "console");
}

function renderDrawerHeaderCounts() {
    if (els.codeWbDebugBpCount) {
        els.codeWbDebugBpCount.textContent = String(dbgState.breakpoints.length);
    }
    if (els.codeWbConsoleCount) {
        els.codeWbConsoleCount.textContent = String(dbgState.consoleEntries.length);
    }
}

function renderVariableRows(container, vars, depth) {
    for (const v of vars) {
        const expandable = Number(v.variablesReference) > 0;
        const key = `${dbgState.pausedState?.runtime || ""}:${v.variablesReference}`;
        const expanded = expandable && dbgState.expandedVarKeys.has(key);

        const row = document.createElement("div");
        row.className = "code-dbg-var-row";
        row.style.paddingLeft = `${8 + depth * 14}px`;

        if (expandable) {
            const caret = document.createElement("button");
            caret.type = "button";
            caret.className = "code-dbg-caret";
            caret.textContent = expanded ? "▾" : "▸";
            caret.addEventListener("click", () => void toggleExpandVariable(v.variablesReference));
            row.appendChild(caret);
        } else {
            const spacer = document.createElement("span");
            spacer.className = "code-dbg-caret-spacer";
            row.appendChild(spacer);
        }

        const nameEl = document.createElement("span");
        nameEl.className = "code-dbg-var-name";
        nameEl.textContent = v.name || "";
        const valEl = document.createElement("span");
        valEl.className = "code-dbg-var-val";
        valEl.textContent = v.value ?? "";
        valEl.title = v.value ?? "";
        const typeEl = document.createElement("span");
        typeEl.className = "code-dbg-var-type";
        typeEl.textContent = v.type || "";
        row.append(nameEl, valEl, typeEl);
        container.appendChild(row);

        if (expanded) {
            const children = dbgState.varChildrenCache.get(key) || [];
            renderVariableRows(container, children, depth + 1);
        }
    }
}

function renderVariablesTree() {
    const el = els.codeWbDebugVariables;
    if (!el) return;
    el.innerHTML = "";
    if (!dbgState.paused) {
        el.innerHTML = `<div class="code-wb-problem-empty">Not paused. Set a breakpoint and run or trigger a plugin.</div>`;
        return;
    }
    if (dbgState.frameVariables.length === 0) {
        el.innerHTML = `<div class="code-wb-problem-empty">No local variables in scope.</div>`;
        return;
    }
    renderVariableRows(el, dbgState.frameVariables, 0);
}

function renderWatchList() {
    const el = els.codeWbDebugWatchList;
    if (!el) return;
    el.innerHTML = "";
    if (dbgState.watches.length === 0) {
        el.innerHTML = `<div class="code-dbg-muted">No watch expressions.</div>`;
        return;
    }
    dbgState.watches.forEach((expr, idx) => {
        const res = dbgState.watchResults.get(expr);
        const row = document.createElement("div");
        row.className = "code-dbg-watch-row";
        const nameEl = document.createElement("span");
        nameEl.className = "code-dbg-var-name";
        nameEl.textContent = expr;
        const valEl = document.createElement("span");
        if (!dbgState.paused) {
            valEl.className = "code-dbg-muted";
            valEl.textContent = "(paused only)";
        } else if (!res) {
            valEl.className = "code-dbg-muted";
            valEl.textContent = "…";
        } else if (res.ok) {
            valEl.className = "code-dbg-var-val";
            valEl.textContent = res.value ?? "";
        } else {
            valEl.className = "code-dbg-err";
            valEl.textContent = res.error || "error";
        }
        const rm = document.createElement("button");
        rm.type = "button";
        rm.className = "btn-mini code-dbg-rm-btn";
        rm.textContent = "×";
        rm.title = "Remove watch";
        rm.addEventListener("click", () => {
            dbgState.watches.splice(idx, 1);
            dbgState.watchResults.delete(expr);
            saveWatches();
            renderWatchList();
        });
        row.append(nameEl, valEl, rm);
        el.appendChild(row);
    });
}

function renderCallStack() {
    const el = els.codeWbDebugStack;
    if (!el) return;
    el.innerHTML = "";
    const frames = dbgState.pausedState?.frames || [];
    if (!dbgState.paused || frames.length === 0) {
        el.innerHTML = `<div class="code-dbg-muted">No active call stack.</div>`;
        return;
    }
    frames.forEach((frame, idx) => {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `code-dbg-frame-row${idx === dbgState.selectedFrameIndex ? " active" : ""}`;
        const base = (frame.file || "").split("/").pop() || frame.file;
        btn.innerHTML = `<span class="code-dbg-frame-name">${escapeHtml(frame.name || "frame")}</span><span class="code-dbg-frame-loc">${escapeHtml(base)}:${frame.line}</span>`;
        btn.addEventListener("click", () => void selectCallFrame(frame, idx));
        el.appendChild(btn);
    });
}

function renderBreakpointsList() {
    const el = els.codeWbDebugBreakpoints;
    if (!el) return;
    el.innerHTML = "";
    if (dbgState.breakpoints.length === 0) {
        el.innerHTML = `<div class="code-dbg-muted">Click the editor gutter to add breakpoints.</div>`;
        return;
    }
    for (const bp of dbgState.breakpoints) {
        const row = document.createElement("div");
        const isMuted = dbgState.breakpointsMuted;
        const isDisabled = bp.enabled === false;
        row.className = `code-dbg-bp-row${isMuted ? " is-muted" : ""}${isDisabled ? " is-disabled" : ""}`;
        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.checked = !isDisabled;
        cb.setAttribute("aria-label", `Enable breakpoint at ${bp.file}:${bp.line}`);
        cb.addEventListener("change", () => {
            const filePath = normalizeWsPath(bp.file);
            const fileBps = dbgState.breakpoints
                .filter(b => normalizeWsPath(b.file).toLowerCase() === filePath.toLowerCase())
                .map(b => b.id === bp.id ? { ...b, enabled: cb.checked } : b);
            void saveFileBreakpoints(filePath, fileBps);
        });
        const dot = document.createElement("span");
        const dotCls = ["code-dbg-bp-dot"];
        let dotTitle = "";
        if (isMuted) {
            dotCls.push("is-muted");
            dotTitle = "Muted (all breakpoints muted)";
        } else if (isDisabled) {
            dotCls.push("is-disabled");
            dotTitle = "Disabled breakpoint";
        } else if (bp.logMessage) {
            dotCls.push("is-logpoint");
            dotCls.push(bp.verified ? "is-verified" : "is-unverified");
            dotTitle = bp.verified ? "Verified logpoint" : "Unverified logpoint (not yet bound)";
        } else if (bp.condition) {
            dotCls.push("is-conditional");
            dotCls.push(bp.verified ? "is-verified" : "is-unverified");
            dotTitle = bp.verified ? "Verified conditional breakpoint" : "Unverified conditional breakpoint (not yet bound)";
        } else if (bp.verified) {
            dotCls.push("is-verified");
            dotTitle = "Verified breakpoint";
        } else {
            dotCls.push("is-unverified");
            dotTitle = "Unverified breakpoint (class/script not loaded or debugger stopped)";
        }
        dot.className = dotCls.join(" ");
        dot.title = dotTitle;
        const jump = document.createElement("button");
        jump.type = "button";
        jump.className = "code-dbg-bp-loc";
        const base = (bp.file || "").split("/").pop() || bp.file;
        const badge = bp.logMessage ? ` [log]` : (bp.condition ? ` [if]` : "");
        jump.textContent = `${base}:${bp.line}${badge}`;
        jump.title = `${bp.file}:${bp.line}${bp.condition ? ` if ${bp.condition}` : ""}${bp.logMessage ? ` log "${bp.logMessage}"` : ""} — ${dotTitle}`;
        jump.addEventListener("click", () => {
            void dbgState.openFileFn?.(bp.file, { line: bp.line, column: 1 });
        });
        const editBtn = document.createElement("button");
        editBtn.type = "button";
        editBtn.className = "btn-mini code-dbg-rm-btn";
        editBtn.textContent = "Edit";
        editBtn.addEventListener("click", (e) => {
            openBreakpointPopover(bp.file, bp.line, bp, e.clientX || 260, e.clientY || 200);
        });
        const rm = document.createElement("button");
        rm.type = "button";
        rm.className = "btn-mini code-dbg-rm-btn";
        rm.textContent = "×";
        rm.addEventListener("click", () => {
            const filePath = normalizeWsPath(bp.file);
            const fileBps = dbgState.breakpoints.filter(
                b => !(normalizeWsPath(b.file).toLowerCase() === filePath.toLowerCase() && Number(b.line) === Number(bp.line))
            );
            void saveFileBreakpoints(filePath, fileBps);
        });
        row.append(cb, dot, jump, editBtn, rm);
        el.appendChild(row);
    }
}

function renderConsoleOutput() {
    const el = els.codeWbConsoleOutput;
    if (!el) return;
    el.innerHTML = "";
    if (dbgState.consoleEntries.length === 0) {
        el.innerHTML = `<div class="code-wb-problem-empty">No debug console output yet.</div>`;
        return;
    }
    for (const entry of dbgState.consoleEntries) {
        const line = document.createElement("div");
        line.className = `code-dbg-console-line level-${entry.level}`;
        const tag = entry.level === "logpoint" ? "LOGPT" : entry.runtime.toUpperCase();
        line.innerHTML = `<span class="code-dbg-console-tag">${escapeHtml(tag)}</span><span class="code-dbg-console-msg">${escapeHtml(entry.message)}</span>`;
        el.appendChild(line);
    }
    el.scrollTop = el.scrollHeight;
}

function renderAllDebugUi() {
    renderSidebarDebugPill();
    renderDebugPanel();
    syncDebugFloatingBar();
    renderDrawerTabs();
    renderDrawerHeaderCounts();
    renderVariablesTree();
    renderWatchList();
    renderCallStack();
    renderBreakpointsList();
    renderConsoleOutput();
}

export function wireCodeDebuggerEvents() {
    if (dbgState.wired) return;
    dbgState.wired = true;

    els.codeWbDebugToggleBtn?.addEventListener("click", () => {
        dbgState.panelOpen = !dbgState.panelOpen;
        renderDebugPanel();
    });
    els.codeWbDebugPanelCloseBtn?.addEventListener("click", () => {
        dbgState.panelOpen = false;
        renderDebugPanel();
    });
    els.codeWbDebugStartStopBtn?.addEventListener("click", () => {
        if (dbgState.active) {
            void stopDebugging("all");
        } else {
            void startDebugging();
        }
    });
    els.codeWbDebugRestartBtn?.addEventListener("click", () => void restartDebugging("all"));
    els.codeWbDebugContinueBtn?.addEventListener("click", () => void sendDebugCommand("continue"));
    els.codeWbDebugStepOverBtn?.addEventListener("click", () => void sendDebugCommand("stepOver"));
    els.codeWbDebugStepIntoBtn?.addEventListener("click", () => void sendDebugCommand("stepInto"));
    els.codeWbDebugStepOutBtn?.addEventListener("click", () => void sendDebugCommand("stepOut"));
    els.codeWbDebugRunToCursorBtn?.addEventListener("click", () => void runToCursor());
    els.codeWbDebugPauseBtn?.addEventListener("click", () => void sendDebugCommand("pause"));
    els.codeWbDebugAutoOpen?.addEventListener("change", () => {
        dbgState.autoOpenOnPause = Boolean(els.codeWbDebugAutoOpen.checked);
        writeStorage(AUTO_OPEN_KEY, dbgState.autoOpenOnPause ? "true" : "false");
    });
    els.codeWbDebugBreakExceptions?.addEventListener("change", () => {
        void updateDebugOptions({ breakOnUncaughtExceptions: Boolean(els.codeWbDebugBreakExceptions.checked) });
    });
    els.codeWbDebugMuteBpsBtn?.addEventListener("click", () => {
        void updateDebugOptions({ breakpointsMuted: !dbgState.breakpointsMuted });
    });
    els.codeWbDebugReturnBtn?.addEventListener("click", () => {
        const prev = dbgState.returnPanelEl;
        dbgState.returnPanelEl = null;
        renderDebugPanel();
        if (prev) {
            els.codeWorkbenchPanel?.classList.add("hidden");
            prev.classList.remove("hidden");
            syncDebugFloatingBar();
        }
    });

    // Floating mini-bar outside Code Workbench
    els.dbgMiniContinueBtn?.addEventListener("click", () => void sendDebugCommand("continue"));
    els.dbgMiniStepOverBtn?.addEventListener("click", () => void sendDebugCommand("stepOver"));
    els.dbgMiniMuteBtn?.addEventListener("click", () => {
        void updateDebugOptions({ breakpointsMuted: !dbgState.breakpointsMuted });
    });
    els.dbgMiniOpenBtn?.addEventListener("click", () => void openCodeDebugger());
    els.dbgMiniStopBtn?.addEventListener("click", () => void stopDebugging("all"));

    // Collapsible sections in right-hand Debugging Panel
    els.codeWbDebugPanel?.querySelectorAll(".code-dbg-section-toggle").forEach((btn) => {
        btn.addEventListener("click", () => {
            const key = btn.dataset.dbgSection;
            if (!key) return;
            if (dbgState.collapsedSections.has(key)) {
                dbgState.collapsedSections.delete(key);
            } else {
                dbgState.collapsedSections.add(key);
            }
            renderCollapsedSections();
        });
    });

    // Right-hand Debugging Panel drag resizer
    if (els.codeWbDebugResizer) {
        els.codeWbDebugResizer.addEventListener("pointerdown", (e) => {
            if (e.button !== 0 || !dbgState.panelOpen) return;
            e.preventDefault();
            const startX = e.clientX;
            const measured = els.codeWbDebugPanel ? els.codeWbDebugPanel.getBoundingClientRect().width : 0;
            const startWidth = measured > 0 ? measured : dbgState.panelWidth;
            els.codeWbBody?.classList.add("is-resizing-debug");
            const onMove = (ev) => {
                applyDebugPanelWidth(startWidth + (startX - ev.clientX), { persist: false });
            };
            const onUp = () => {
                window.removeEventListener("pointermove", onMove);
                window.removeEventListener("pointerup", onUp);
                window.removeEventListener("pointercancel", onUp);
                els.codeWbBody?.classList.remove("is-resizing-debug");
                applyDebugPanelWidth(dbgState.panelWidth, { persist: true });
            };
            window.addEventListener("pointermove", onMove);
            window.addEventListener("pointerup", onUp);
            window.addEventListener("pointercancel", onUp);
        });
        els.codeWbDebugResizer.addEventListener("dblclick", () => {
            applyDebugPanelWidth(DEBUG_PANEL_DEFAULT_WIDTH, { persist: true });
        });
        els.codeWbDebugResizer.addEventListener("keydown", (e) => {
            if (!dbgState.panelOpen) return;
            const step = e.shiftKey ? 48 : 16;
            if (e.key === "ArrowLeft") {
                e.preventDefault();
                applyDebugPanelWidth(dbgState.panelWidth + step, { persist: true });
            } else if (e.key === "ArrowRight") {
                e.preventDefault();
                applyDebugPanelWidth(dbgState.panelWidth - step, { persist: true });
            } else if (e.key === "Home") {
                e.preventDefault();
                applyDebugPanelWidth(DEBUG_PANEL_MIN_WIDTH, { persist: true });
            } else if (e.key === "End") {
                e.preventDefault();
                applyDebugPanelWidth(getDebugPanelMaxWidth(), { persist: true });
            } else if (e.key === "Enter") {
                e.preventDefault();
                applyDebugPanelWidth(DEBUG_PANEL_DEFAULT_WIDTH, { persist: true });
            }
        });
    }
    window.addEventListener("resize", () => {
        if (dbgState.panelOpen) {
            applyDebugPanelWidth(dbgState.panelWidth, { persist: false });
        }
    });

    // Runner bar
    els.codeWbRunnerToggleBtn?.addEventListener("click", () => {
        const willOpen = !dbgState.runnerBarVisible;
        dbgState.runnerBarVisible = willOpen;
        els.codeWbRunnerBar?.classList.toggle("hidden", !willOpen);
        if (willOpen) {
            void loadRunnerPayloadForCurrentFile(null, getCurrentPath());
        }
    });
    els.codeWbRunnerSampleBtn?.addEventListener("click", () => {
        if (dbgState.runnerInfo?.samplePayload && els.codeWbRunnerPayload) {
            els.codeWbRunnerPayload.value = JSON.stringify(dbgState.runnerInfo.samplePayload, null, 2);
        }
    });
    els.codeWbRunnerLastLiveBtn?.addEventListener("click", () => {
        if (dbgState.runnerInfo?.lastLivePayload && els.codeWbRunnerPayload) {
            els.codeWbRunnerPayload.value = JSON.stringify(dbgState.runnerInfo.lastLivePayload, null, 2);
        }
    });
    els.codeWbRunnerRunBtn?.addEventListener("click", () => void runDebugInvoke({ startDebugFirst: false }));
    els.codeWbRunnerDebugRunBtn?.addEventListener("click", () => void runDebugInvoke({ startDebugFirst: true }));
    els.codeWbRunnerCloseBtn?.addEventListener("click", () => {
        dbgState.runnerBarVisible = false;
        els.codeWbRunnerBar?.classList.add("hidden");
    });

    // Drawer tabs
    els.codeWbDrawerTabProblems?.addEventListener("click", () => {
        dbgState.drawerTab = "problems";
        dbgState.drawerOpen = true;
        renderDrawerTabs();
    });
    els.codeWbDrawerTabConsole?.addEventListener("click", () => {
        dbgState.drawerTab = "console";
        dbgState.drawerOpen = true;
        renderDrawerTabs();
        els.codeWbConsoleInput?.focus();
    });
    els.codeWbProblemsToggle?.addEventListener("click", () => {
        dbgState.drawerOpen = !dbgState.drawerOpen;
        renderDrawerTabs();
    });

    // Watch input
    els.codeWbDebugWatchAddBtn?.addEventListener("click", () => {
        const expr = (els.codeWbDebugWatchInput?.value || "").trim();
        if (!expr) return;
        if (!dbgState.watches.includes(expr)) {
            dbgState.watches.push(expr);
            saveWatches();
        }
        if (els.codeWbDebugWatchInput) els.codeWbDebugWatchInput.value = "";
        void refreshWatchValues();
    });
    els.codeWbDebugWatchInput?.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            els.codeWbDebugWatchAddBtn?.click();
        }
    });

    // Breakpoint clear
    els.codeWbDebugClearBpsBtn?.addEventListener("click", () => {
        void saveFileBreakpoints("", []);
    });

    // Console clear & REPL
    els.codeWbConsoleClearBtn?.addEventListener("click", () => {
        dbgState.consoleEntries = [];
        renderConsoleOutput();
        renderDrawerHeaderCounts();
    });
    els.codeWbConsoleInput?.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            const val = els.codeWbConsoleInput.value;
            els.codeWbConsoleInput.value = "";
            void submitConsoleEval(val);
        } else if (e.key === "ArrowUp" && dbgState.cmdHistory.length > 0) {
            e.preventDefault();
            dbgState.cmdHistoryIdx = Math.max(0, dbgState.cmdHistoryIdx - 1);
            els.codeWbConsoleInput.value = dbgState.cmdHistory[dbgState.cmdHistoryIdx] || "";
        } else if (e.key === "ArrowDown" && dbgState.cmdHistory.length > 0) {
            e.preventDefault();
            dbgState.cmdHistoryIdx = Math.min(dbgState.cmdHistory.length, dbgState.cmdHistoryIdx + 1);
            els.codeWbConsoleInput.value = dbgState.cmdHistory[dbgState.cmdHistoryIdx] || "";
        }
    });

    // Breakpoint popover
    els.codeWbBpSaveBtn?.addEventListener("click", saveBreakpointFromPopover);
    els.codeWbBpRemoveBtn?.addEventListener("click", removeBreakpointFromPopover);
    els.codeWbBpCancelBtn?.addEventListener("click", closeBreakpointPopover);
    document.addEventListener("mousedown", (e) => {
        const pop = els.codeWbBpPopover;
        if (!pop || pop.classList.contains("hidden")) return;
        if (!pop.contains(e.target)) {
            closeBreakpointPopover();
        }
    });

    // Keyboard shortcuts inside Code Workbench
    document.addEventListener("keydown", (e) => {
        const wbOpen = dbgState.isWorkbenchOpenFn ? dbgState.isWorkbenchOpenFn() : false;
        if (!wbOpen) return;
        if (e.key === "F9" && e.altKey && dbgState.paused) {
            e.preventDefault();
            void runToCursor();
        } else if (e.key === "F9" && !e.altKey) {
            e.preventDefault();
            const cur = getCurrentCm()?.getCursor?.();
            if (cur?.line) onBreakpointGutterToggle(cur.line);
        } else if (dbgState.paused && (e.key === "F5" || e.key === "F8")) {
            e.preventDefault();
            void sendDebugCommand("continue");
        } else if (dbgState.paused && e.key === "F10") {
            e.preventDefault();
            void sendDebugCommand("stepOver");
        } else if (dbgState.paused && e.key === "F11" && !e.shiftKey) {
            e.preventDefault();
            void sendDebugCommand("stepInto");
        } else if (dbgState.paused && e.key === "F11" && e.shiftKey) {
            e.preventDefault();
            void sendDebugCommand("stepOut");
        }
    });
}
