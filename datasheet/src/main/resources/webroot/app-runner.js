import { FormsController } from "./forms-ui.js";
import { TxtEditorController } from "./txt-editor-tools.js";
import { TEXT_POPUP_ICON_SVG } from "./app/constants.js";
import { initThemeController } from "./app/theme.js";
import { initPwaController } from "./app/pwa.js";
import { isSameOriginUrl, sanitizeImageUrl } from "./shared/dom-utils.js";
import { createRuntimeFilterController } from "./shared/filter-expression-builder.js";
import { focusModal, restoreModalFocus, trapModalFocus } from "./shared/modal-a11y.js";
import {
    compareGridValues,
    isSimpleServerFilterExpr,
    matchesColumnFilter,
    valueToFilterString
} from "./app/filter-utils.js";
import {
    downloadReportExport,
    isDarkThemeActive,
    mountChartsIntoContainer,
    purgeMountedReportCharts,
    renderEvaluatedReportIntoElement,
    startReportChartThemeObserver
} from "./app/report-renderer.js";

const AUTH_STORAGE_KEY = "datasheet.authToken";

const els = {
    favicon: document.getElementById("app-runner-favicon"),
    appleTouchIcon: document.getElementById("app-runner-apple-touch-icon"),
    logoWrap: document.getElementById("app-runner-logo-wrap"),
    logo: document.getElementById("app-runner-logo"),
    title: document.getElementById("app-runner-title"),
    version: document.getElementById("app-runner-version"),
    readOnlyBadge: document.getElementById("app-readonly-badge"),
    subtitle: document.getElementById("app-runner-subtitle"),
    homeBtn: document.getElementById("app-home-btn"),
    backBtn: document.getElementById("app-back-btn"),
    formNav: document.getElementById("app-form-nav"),
    streamPill: document.getElementById("app-stream-pill"),
    installBtn: document.getElementById("app-install-btn"),
    authBtn: document.getElementById("app-auth-btn"),
    themeToggle: document.getElementById("theme-toggle"),
    banner: document.getElementById("app-runner-banner"),
    formRuntimeView: document.getElementById("form-runtime-view"),
    reportViewerView: document.getElementById("app-report-viewer-view"),
    reportFilterInput: document.getElementById("app-report-filter-input"),
    reportFilterModeExprBtn: document.getElementById("app-report-filter-mode-expr-btn"),
    reportFilterModeBuilderBtn: document.getElementById("app-report-filter-mode-builder-btn"),
    reportFilterBuilderSummary: document.getElementById("app-report-filter-builder-summary"),
    reportFilterBuilderPanel: document.getElementById("app-report-filter-builder-panel"),
    reportFilterApplyBtn: document.getElementById("app-report-filter-apply-btn"),
    reportFilterClearBtn: document.getElementById("app-report-filter-clear-btn"),
    reportParamsBtn: document.getElementById("app-report-params-btn"),
    reportRefreshBtn: document.getElementById("app-report-refresh-btn"),
    reportExportPdfBtn: document.getElementById("app-report-export-pdf-btn"),
    reportExportDocxBtn: document.getElementById("app-report-export-docx-btn"),
    reportExportDocBtn: document.getElementById("app-report-export-doc-btn"),
    reportExportHtmlBtn: document.getElementById("app-report-export-html-btn"),
    reportExportJsonBtn: document.getElementById("app-report-export-json-btn"),
    reportViewerMeta: document.getElementById("app-report-viewer-meta"),
    reportViewerBody: document.getElementById("app-report-viewer-body"),
    // Connection modal
    connectionModal: document.getElementById("connection-modal"),
    connErrorSummary: document.getElementById("conn-error-summary"),
    connDetailOrigin: document.getElementById("conn-detail-origin"),
    connDetailRequest: document.getElementById("conn-detail-request"),
    connDetailReason: document.getElementById("conn-detail-reason"),
    connRetryStatus: document.getElementById("conn-retry-status"),
    connDismissBtn: document.getElementById("conn-dismiss-btn"),
    connReloadBtn: document.getElementById("conn-reload-btn"),
    connRetryBtn: document.getElementById("conn-retry-btn"),
    // IAM auth modal
    authModal: document.getElementById("auth-modal"),
    authModalClose: document.getElementById("auth-modal-close"),
    authStatusSummary: document.getElementById("auth-status-summary"),
    authProvidersBox: document.getElementById("auth-providers-box"),
    authTokenInput: document.getElementById("auth-token-input"),
    authModalStatus: document.getElementById("auth-modal-status"),
    authSignoutBtn: document.getElementById("auth-signout-btn"),
    authSaveBtn: document.getElementById("auth-save-btn"),
    // Text cell popup modal
    textCellModal: document.getElementById("text-cell-modal"),
    textCellModalTitle: document.getElementById("text-cell-modal-title"),
    textCellStats: document.getElementById("text-cell-stats"),
    textCellCursor: document.getElementById("text-cell-cursor"),
    textCellClose: document.getElementById("text-cell-close"),
    textCellUndoBtn: document.getElementById("text-cell-undo-btn"),
    textCellRedoBtn: document.getElementById("text-cell-redo-btn"),
    textCellFindBtn: document.getElementById("text-cell-find-btn"),
    textCellReplaceBtn: document.getElementById("text-cell-replace-btn"),
    textCellGotoBtn: document.getElementById("text-cell-goto-btn"),
    textCellWrapBtn: document.getElementById("text-cell-wrap-btn"),
    textCellLinenumsBtn: document.getElementById("text-cell-linenums-btn"),
    textCellToolsBtn: document.getElementById("text-cell-tools-btn"),
    textCellToolsMenu: document.getElementById("text-cell-tools-menu"),
    textCellFindBar: document.getElementById("text-cell-find-bar"),
    textCellFindInput: document.getElementById("text-cell-find-input"),
    textCellFindCase: document.getElementById("text-cell-find-case"),
    textCellFindWord: document.getElementById("text-cell-find-word"),
    textCellFindRegex: document.getElementById("text-cell-find-regex"),
    textCellFindCount: document.getElementById("text-cell-find-count"),
    textCellFindPrevBtn: document.getElementById("text-cell-find-prev-btn"),
    textCellFindNextBtn: document.getElementById("text-cell-find-next-btn"),
    textCellFindToggleReplaceBtn: document.getElementById("text-cell-find-toggle-replace-btn"),
    textCellFindCloseBtn: document.getElementById("text-cell-find-close-btn"),
    textCellReplaceRow: document.getElementById("text-cell-replace-row"),
    textCellReplaceInput: document.getElementById("text-cell-replace-input"),
    textCellReplaceInSel: document.getElementById("text-cell-replace-in-sel"),
    textCellReplaceOneBtn: document.getElementById("text-cell-replace-one-btn"),
    textCellReplaceAllBtn: document.getElementById("text-cell-replace-all-btn"),
    textCellReplaceStatus: document.getElementById("text-cell-replace-status"),
    textCellGotoBar: document.getElementById("text-cell-goto-bar"),
    textCellGotoInput: document.getElementById("text-cell-goto-input"),
    textCellGotoSubmitBtn: document.getElementById("text-cell-goto-submit-btn"),
    textCellGotoCloseBtn: document.getElementById("text-cell-goto-close-btn"),
    textCellGotoHint: document.getElementById("text-cell-goto-hint"),
    textCellGutter: document.getElementById("text-cell-gutter"),
    textCellStage: document.getElementById("text-cell-stage"),
    textCellHighlights: document.getElementById("text-cell-highlights"),
    textCellTextarea: document.getElementById("text-cell-textarea"),
    textCellFooterHint: document.getElementById("text-cell-footer-hint"),
    textCellCancelBtn: document.getElementById("text-cell-cancel-btn"),
    textCellApplyBtn: document.getElementById("text-cell-apply-btn"),
    // View parameters modal
    viewParamsModal: document.getElementById("view-params-modal"),
    viewParamsTitle: document.getElementById("view-params-title"),
    viewParamsClose: document.getElementById("view-params-close"),
    viewParamsDesc: document.getElementById("view-params-desc"),
    viewParamsFields: document.getElementById("view-params-fields"),
    viewParamsError: document.getElementById("view-params-error"),
    viewParamsCancel: document.getElementById("view-params-cancel"),
    viewParamsSubmit: document.getElementById("view-params-submit")
};

function createClientId() {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
        return `app-${crypto.randomUUID().toLowerCase()}`;
    }
    return `app-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

function readToken() {
    try {
        return window.localStorage.getItem(AUTH_STORAGE_KEY) || "";
    } catch {
        return "";
    }
}

function writeToken(tok) {
    try {
        if (tok) {
            window.localStorage.setItem(AUTH_STORAGE_KEY, tok);
        } else {
            window.localStorage.removeItem(AUTH_STORAGE_KEY);
        }
    } catch {
        // ignore storage failures
    }
}

const clientId = createClientId();
let closeBeaconSent = false;
let unloading = false;
let heartbeatTimer = null;
let wsConn = null;
let sseConn = null;
let resolvedDatasheetId = null;
let resolvedAppId = null;

function appDsUrl(path, dsId = resolvedDatasheetId) {
    const raw = String(path || "");
    if (!raw || /^https?:\/\//i.test(raw) || raw.startsWith("/datasheets/")) {
        return raw;
    }
    const effectiveDs = String(dsId || document.documentElement?.dataset?.pwaDatasheetId || "default").trim() || "default";
    return `/datasheets/${encodeURIComponent(effectiveDs)}${raw.startsWith("/") ? raw : `/${raw}`}`;
}

function isSiteLevelAppApiPath(pathname) {
    if (pathname === "/api/v1/health"
            || pathname === "/api/v1/version"
            || pathname === "/api/v1/heartbeat"
            || pathname === "/api/v1/startup-status"
            || pathname === "/api/v1/startup-events"
            || pathname === "/api/v1/site/info"
            || pathname === "/api/v1/cell/info") {
        return true;
    }
    if (pathname === "/api/v1/frontend" || pathname.startsWith("/api/v1/frontend/")
            || pathname === "/api/v1/auth" || pathname.startsWith("/api/v1/auth/")
            || pathname === "/api/v1/datasheets" || pathname.startsWith("/api/v1/datasheets/")
            || pathname === "/api/v1/transactions" || pathname.startsWith("/api/v1/transactions/")
            || pathname === "/api/v1/logic/workers" || pathname.startsWith("/api/v1/logic/workers/")) {
        return true;
    }
    if (pathname === "/api/v1/iam" || pathname.startsWith("/api/v1/iam/")) {
        return !(pathname === "/api/v1/iam/capabilities"
            || pathname.startsWith("/api/v1/iam/capabilities/")
            || pathname.startsWith("/api/v1/iam/roles/generate-for-application/"));
    }
    return false;
}

function resolveAppApiUrl(url, dsId = resolvedDatasheetId) {
    const raw = String(url || "");
    if (!raw || /^https?:\/\//i.test(raw) || raw.startsWith("/datasheets/")) {
        return raw;
    }
    const qIdx = raw.search(/[?#]/);
    const pathname = qIdx >= 0 ? raw.slice(0, qIdx) : raw;
    const suffix = qIdx >= 0 ? raw.slice(qIdx) : "";
    if (pathname.startsWith("/api/v1/")) {
        return isSiteLevelAppApiPath(pathname) ? raw : appDsUrl(`${pathname}${suffix}`, dsId);
    }
    if (pathname === "/endpoints" || pathname.startsWith("/endpoints/")
            || pathname === "/stream" || pathname.startsWith("/stream/")
            || pathname === "/ws" || pathname.startsWith("/ws/")) {
        return appDsUrl(`${pathname}${suffix}`, dsId);
    }
    return raw;
}
let runtimeData = null;
/** @type {{ kind: "form"|"report", id: string }|null} */
let activeItem = null;
/** @type {Array<{ kind: "form"|"report", id: string }>} */
const navHistory = [];
let activeReportMeta = null;
let activeReportFilter = "";
let reportFilterController = null;
let activeReportViewParams = {};
let textCellContext = null;
let viewParamsCtx = null;
let pwaController = null;
let isHandlingPopState = false;

function showBanner(type, text) {
    if (!els.banner) return;
    if (!text) {
        els.banner.className = "banner hidden";
        els.banner.textContent = "";
        return;
    }
    els.banner.className = `banner ${type === "error" ? "error" : (type === "warn" ? "warn" : "ok")}`;
    els.banner.textContent = text;
}

function formatApiErrorMessage(data, fallbackStatus = "") {
    if (!data || typeof data !== "object") {
        return fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed";
    }
    const base = data.error || (fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed");
    if (data.code === "DATASOURCE_RENAMED" && data.advice && !String(base).includes(data.advice)) {
        return `${base} — ${data.advice}`;
    }
    return base;
}

function setStreamPill(text, okState = true) {
    if (!els.streamPill) return;
    els.streamPill.textContent = text;
    els.streamPill.classList.toggle("is-paused", !okState);
}

function openConnectionModal(requestLabel, reason) {
    if (!els.connectionModal) return;
    if (els.connDetailOrigin) els.connDetailOrigin.textContent = window.location.origin;
    if (els.connDetailRequest) els.connDetailRequest.textContent = requestLabel || "API Request";
    if (els.connDetailReason) els.connDetailReason.textContent = reason || "Network unreachable";
    if (els.connErrorSummary) {
        els.connErrorSummary.textContent = "Unable to communicate with the Site Engine hosting this application.";
    }
    if (els.connRetryStatus) {
        els.connRetryStatus.classList.add("hidden");
        els.connRetryStatus.textContent = "";
    }
    els.connectionModal.classList.remove("hidden");
    focusModal(els.connectionModal, els.connRetryBtn);
}

function closeConnectionModal() {
    if (!els.connectionModal) return;
    els.connectionModal.classList.add("hidden");
    restoreModalFocus(els.connectionModal);
}

async function apiJson(url, options = {}) {
    const resolvedUrl = resolveAppApiUrl(url);
    const {
        skipDisconnectModal = false,
        skipAuthPrompt = false,
        actionLabel = resolvedUrl,
        method = "GET",
        headers = {},
        body,
        cache
    } = options;
    const upperMethod = String(method || "GET").toUpperCase();
    const effectiveCache = cache ?? ((upperMethod === "GET" || upperMethod === "HEAD") ? "no-cache" : "no-store");
    const tok = readToken();
    const mergedHeaders = { ...headers };
    if (body !== undefined && !mergedHeaders["Content-Type"]) {
        mergedHeaders["Content-Type"] = "application/json";
    }
    if (tok && isSameOriginUrl(resolvedUrl) && !mergedHeaders.Authorization && !mergedHeaders.authorization) {
        mergedHeaders.Authorization = `Bearer ${tok}`;
    }
    if (upperMethod !== "GET" && upperMethod !== "HEAD" && isSameOriginUrl(resolvedUrl) && !mergedHeaders["X-Datasheet-Csrf"]) {
        mergedHeaders["X-Datasheet-Csrf"] = "1";
    }
    try {
        const res = await fetch(resolvedUrl, {
            method: upperMethod,
            headers: mergedHeaders,
            body,
            cache: effectiveCache
        });
        const respHeaders = {};
        if (res.headers && typeof res.headers.forEach === "function") {
            res.headers.forEach((v, k) => {
                if (k && k.toLowerCase() !== "set-cookie") {
                    respHeaders[k.toLowerCase() === "etag" ? "ETag" : k] = v;
                }
            });
        }
        const etag = res.headers?.get?.("ETag") || respHeaders.ETag || null;
        if (res.status === 304) {
            closeConnectionModal();
            return {
                ok: true,
                status: 304,
                notModified: true,
                etag,
                headers: respHeaders,
                data: null,
                networkError: false
            };
        }
        const text = await res.text();
        let data = null;
        if (text) {
            try {
                data = JSON.parse(text);
            } catch {
                data = { raw: text };
            }
        }
        if (res.status === 401 && !skipAuthPrompt) {
            openAuthModal("Authentication is required to access this application.");
        }
        if (res.ok) {
            closeConnectionModal();
        }
        return {
            ok: res.ok,
            status: res.status,
            notModified: false,
            etag,
            headers: respHeaders,
            data,
            networkError: false
        };
    } catch (err) {
        const reason = err?.message || "Network error";
        if (!skipDisconnectModal) {
            openConnectionModal(actionLabel, reason);
        }
        showBanner("error", `Connection error: ${reason}`);
        return {
            ok: false,
            status: 0,
            notModified: false,
            etag: null,
            headers: {},
            data: { error: reason },
            networkError: true
        };
    }
}

async function notifyFrontendOpened() {
    try {
        await fetch(`/api/v1/frontend/open?clientId=${encodeURIComponent(clientId)}`, {
            method: "POST",
            cache: "no-store"
        });
    } catch {
        // ignore startup race
    }
}

function notifyFrontendClosed() {
    if (closeBeaconSent) return;
    closeBeaconSent = true;
    const url = `/api/v1/frontend/close?clientId=${encodeURIComponent(clientId)}`;
    try {
        if (typeof navigator !== "undefined" && typeof navigator.sendBeacon === "function") {
            if (navigator.sendBeacon(url)) return;
        }
    } catch {
        // ignore
    }
    try {
        void fetch(url, { method: "POST", keepalive: true, cache: "no-store" });
    } catch {
        // ignore
    }
}

function startHeartbeat() {
    if (heartbeatTimer !== null) return;
    heartbeatTimer = window.setInterval(() => {
        if (unloading) return;
        void fetch(`/api/v1/heartbeat?clientId=${encodeURIComponent(clientId)}`, {
            method: "GET",
            cache: "no-store"
        }).catch(() => {});
    }, 15000);
}

let streamReconnectTimer = null;
let streamReconnectAttempts = 0;
let appStreamRefreshTimer = null;

function clearStreamReconnectTimer() {
    if (streamReconnectTimer !== null) {
        window.clearTimeout(streamReconnectTimer);
        streamReconnectTimer = null;
    }
}

function clearPendingAppStreamRefresh() {
    if (appStreamRefreshTimer !== null) {
        window.clearTimeout(appStreamRefreshTimer);
        appStreamRefreshTimer = null;
    }
}

function doesEventAffectActiveForm(evt, form) {
    if (!form || !evt?.datasourceId) return true;
    const evtDs = String(evt.datasourceId).trim().toLowerCase();
    const evtTbl = evt.tableName ? String(evt.tableName).trim().toLowerCase() : "";
    const pairs = [];
    const addPair = (ds, tbl) => {
        if (!ds) return;
        const d = String(ds).trim().toLowerCase();
        const t = tbl ? String(tbl).trim().toLowerCase() : "";
        pairs.push([d, t]);
    };
    if (String(form.datasourceId || "").trim().toLowerCase() === "views") {
        return true;
    }
    addPair(form.datasourceId, form.tableName);
    for (const wt of form.writeTargets || []) {
        if (!wt || wt.enabled === false) continue;
        addPair(wt.datasourceId, wt.tableName);
    }
    for (const cell of form.cells || []) {
        if (!cell) continue;
        if (cell.subform) {
            const subDs = String(cell.subform.datasourceId || "").trim().toLowerCase();
            if (subDs === "views") return true;
            addPair(cell.subform.datasourceId, cell.subform.tableName);
            const subForm = cell.subform.formId ? findRuntimeForm(cell.subform.formId) : null;
            if (subForm) {
                if (String(subForm.datasourceId || "").trim().toLowerCase() === "views") return true;
                addPair(subForm.datasourceId, subForm.tableName);
            }
        }
        const lkp = cell.widget?.lookup;
        if (lkp?.targetTable) {
            addPair(lkp.targetDatasourceId || form.datasourceId, lkp.targetTable);
        }
        const props = cell.widget?.properties;
        if (props?.lookupTableName) {
            addPair(props.lookupDatasourceId || form.datasourceId, props.lookupTableName);
        }
    }
    return pairs.some(([ds, tbl]) => ds === evtDs && (!evtTbl || !tbl || tbl === evtTbl));
}

function scheduleLiveStreamReconnect() {
    if (unloading || streamReconnectTimer !== null) return;
    const delayMs = Math.min(30000, 1000 * Math.pow(2, Math.min(streamReconnectAttempts, 5)));
    streamReconnectAttempts += 1;
    streamReconnectTimer = window.setTimeout(() => {
        streamReconnectTimer = null;
        if (!unloading) connectLiveStream();
    }, delayMs);
}

function handleIncomingAppStreamEvent(evt) {
    if (!evt || typeof evt !== "object") return;
    const et = String(evt.eventType || evt.type || "").toUpperCase();
    if (!et || et === "CONNECTED" || et === "SUBSCRIBED" || et === "PONG") return;
    if (et === "ROW_EDITING") {
        formsController.handleRowEditingEvent(evt);
        return;
    }
    if (et === "ROW_UPDATED" || et === "ROW_DELETED") {
        formsController.handleRemoteRowEvent(evt);
    }
    if (et === "REPORT_SAVED" || et === "REPORT_RENAMED") {
        if (activeItem?.kind === "report") {
            void executeActiveReport();
        }
    } else if (et === "ROW_INSERTED" || et === "ROW_UPDATED" || et === "ROW_DELETED" || et === "TX_COMMITTED" || et === "DERIVED_REFRESHED" || et === "UPDATE_EXECUTED") {
        if (activeItem?.kind === "form") {
            const activeForm = findRuntimeForm(activeItem.id);
            if (activeForm && !doesEventAffectActiveForm(evt, activeForm)) {
                return;
            }
        }
        clearPendingAppStreamRefresh();
        appStreamRefreshTimer = window.setTimeout(() => {
            appStreamRefreshTimer = null;
            if (activeItem?.kind === "report") {
                void executeActiveReport();
            } else if (activeItem?.kind === "form"
                    && !formsController.isRuntimeDirty()
                    && !formsController.runtimeState?.isNewRecord
                    && !els.formRuntimeView?.querySelector(".form-subform-table tr.is-dirty")) {
                void formsController.refreshRuntimeDataPreservingState();
            }
        }, 180);
    }
}

function closeLiveStream() {
    clearStreamReconnectTimer();
    clearPendingAppStreamRefresh();
    if (wsConn) {
        try {
            wsConn.onclose = null;
            wsConn.onerror = null;
            wsConn.onmessage = null;
            wsConn.close();
        } catch { /* ignore */ }
        wsConn = null;
    }
    if (sseConn) {
        try { sseConn.close(); } catch { /* ignore */ }
        sseConn = null;
    }
}

function connectSseFallback() {
    if (unloading || typeof EventSource === "undefined") return;
    closeLiveStream();
    const qs = new URLSearchParams();
    const tok = readToken();
    if (tok) qs.set("token", tok);
    qs.set("clientId", clientId);
    const es = new EventSource(appDsUrl(`/stream/events?${qs.toString()}`));
    sseConn = es;
    es.onopen = () => {
        streamReconnectAttempts = 0;
        setStreamPill("Live (SSE)", true);
    };
    const onMsg = (e) => {
        if (!e?.data) return;
        try {
            handleIncomingAppStreamEvent(JSON.parse(e.data));
        } catch { /* ignore keepalive/non-json frames */ }
    };
    es.onmessage = onMsg;
    for (const evtName of ["ROW_INSERTED", "ROW_UPDATED", "ROW_DELETED", "ROW_EDITING", "TX_COMMITTED", "DERIVED_REFRESHED", "UPDATE_EXECUTED", "DATASOURCE_RENAMED", "REPORT_SAVED", "REPORT_RENAMED", "APP_SAVED"]) {
        es.addEventListener(evtName, onMsg);
    }
    es.onerror = () => {
        if (unloading) {
            closeLiveStream();
        } else {
            setStreamPill("Reconnecting", false);
        }
    };
}

function connectLiveStream() {
    if (unloading) return;
    closeLiveStream();
    if (typeof WebSocket === "undefined") {
        connectSseFallback();
        return;
    }
    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const qs = new URLSearchParams();
    const tok = readToken();
    if (tok) qs.set("token", tok);
    qs.set("clientId", clientId);
    let openedOnce = false;
    try {
        const ws = new WebSocket(`${proto}//${window.location.host}${appDsUrl(`/ws/grid?${qs.toString()}`)}`);
        wsConn = ws;
        ws.onopen = () => {
            openedOnce = true;
            streamReconnectAttempts = 0;
            setStreamPill("Live", true);
            try {
                ws.send(JSON.stringify({ type: "subscribe", datasourceId: "*" }));
            } catch { /* ignore */ }
            formsController.syncLocalFormEditingState({ force: true });
            void formsController.runtime.refreshFormEditingSnapshot();
        };
        ws.onmessage = (e) => {
            if (typeof e.data !== "string") return;
            try {
                handleIncomingAppStreamEvent(JSON.parse(e.data));
            } catch { /* ignore non-json frames */ }
        };
        ws.onclose = () => {
            if (wsConn === ws) wsConn = null;
            if (!unloading && !openedOnce) {
                connectSseFallback();
            } else if (!unloading) {
                setStreamPill("Reconnecting", false);
                scheduleLiveStreamReconnect();
            }
        };
        ws.onerror = () => {
            if (!openedOnce && !unloading) {
                connectSseFallback();
            }
        };
    } catch {
        connectSseFallback();
    }
}

function isTextCellModalOpen() {
    return Boolean(els.textCellModal && !els.textCellModal.classList.contains("hidden"));
}

function updateTextCellModalStats() {
    if (!els.textCellStats || !els.textCellTextarea) return;
    const val = els.textCellTextarea.value || "";
    const lines = val ? val.split(/\r\n|\r|\n/).length : 1;
    els.textCellStats.textContent = `${val.length} chars · ${lines} line${lines === 1 ? "" : "s"}`;
}

const textCellEditor = new TxtEditorController({
    els: {
        txtEditorCursor: els.textCellCursor,
        txtUndoBtn: els.textCellUndoBtn,
        txtRedoBtn: els.textCellRedoBtn,
        txtFindBtn: els.textCellFindBtn,
        txtReplaceBtn: els.textCellReplaceBtn,
        txtGotoBtn: els.textCellGotoBtn,
        txtWrapBtn: els.textCellWrapBtn,
        txtLinenumsBtn: els.textCellLinenumsBtn,
        txtToolsBtn: els.textCellToolsBtn,
        txtToolsMenu: els.textCellToolsMenu,
        txtFindBar: els.textCellFindBar,
        txtFindInput: els.textCellFindInput,
        txtFindCase: els.textCellFindCase,
        txtFindWord: els.textCellFindWord,
        txtFindRegex: els.textCellFindRegex,
        txtFindCount: els.textCellFindCount,
        txtFindPrevBtn: els.textCellFindPrevBtn,
        txtFindNextBtn: els.textCellFindNextBtn,
        txtFindToggleReplaceBtn: els.textCellFindToggleReplaceBtn,
        txtFindCloseBtn: els.textCellFindCloseBtn,
        txtReplaceRow: els.textCellReplaceRow,
        txtReplaceInput: els.textCellReplaceInput,
        txtReplaceInSel: els.textCellReplaceInSel,
        txtReplaceOneBtn: els.textCellReplaceOneBtn,
        txtReplaceAllBtn: els.textCellReplaceAllBtn,
        txtReplaceStatus: els.textCellReplaceStatus,
        txtGotoBar: els.textCellGotoBar,
        txtGotoInput: els.textCellGotoInput,
        txtGotoSubmitBtn: els.textCellGotoSubmitBtn,
        txtGotoCloseBtn: els.textCellGotoCloseBtn,
        txtGotoHint: els.textCellGotoHint,
        txtEditorGutter: els.textCellGutter,
        txtEditorStage: els.textCellStage,
        txtEditorHighlights: els.textCellHighlights,
        txtEditorTextarea: els.textCellTextarea
    },
    isActive: () => isTextCellModalOpen(),
    isReadOnly: () => Boolean(textCellContext?.readOnly),
    getFilename: () => `${textCellContext?.col?.name || "field"}.txt`,
    onChanged: () => updateTextCellModalStats(),
    onSave: () => {
        if (!textCellContext?.readOnly) {
            applyTextCellModalEdit();
        }
    },
    onShowBanner: (type, msg) => showBanner(type, msg),
    readStorage: (key, fallback) => {
        try {
            return window.localStorage.getItem(key) ?? fallback;
        } catch {
            return fallback;
        }
    },
    writeStorage: (key, val) => {
        try {
            window.localStorage.setItem(key, val);
        } catch {
            // ignore
        }
    },
    wrapStorageKey: "datasheet.textCellEditor.wordWrap",
    lineNumsStorageKey: "datasheet.textCellEditor.showLineNumbers"
});

function openTextCellModal({ col, value = "", readOnly = false, title = null, footerHint = null, onApply = null }) {
    if (!els.textCellModal || !els.textCellTextarea) return;
    const effectiveRo = Boolean(readOnly);
    textCellContext = { col, readOnly: effectiveRo, onApply: typeof onApply === "function" ? onApply : null };
    if (els.textCellModalTitle) {
        els.textCellModalTitle.textContent = title || `${col?.name || "Text"}${effectiveRo ? " (Read-Only)" : ""}`;
    }
    els.textCellApplyBtn?.classList.toggle("hidden", effectiveRo);
    if (els.textCellCancelBtn) {
        els.textCellCancelBtn.textContent = effectiveRo ? "Close" : "Cancel";
    }
    if (els.textCellFooterHint) {
        els.textCellFooterHint.textContent = footerHint || (effectiveRo
            ? "Read-only text view."
            : "Apply changes back to the form field (Cmd/Ctrl+S).");
    }
    els.textCellModal.classList.remove("hidden");
    textCellEditor.load(value == null ? "" : String(value));
    updateTextCellModalStats();
    window.requestAnimationFrame(() => {
        if (isTextCellModalOpen()) {
            textCellEditor.syncControls();
            els.textCellTextarea.focus();
        }
    });
}

function closeTextCellModal() {
    if (!els.textCellModal) return;
    els.textCellModal.classList.add("hidden");
    textCellEditor.clear();
    textCellContext = null;
}

function applyTextCellModalEdit() {
    if (!textCellContext || textCellContext.readOnly || !els.textCellTextarea) return;
    if (typeof textCellContext.onApply === "function") {
        textCellContext.onApply(els.textCellTextarea.value);
    }
    closeTextCellModal();
}

function openViewParamsModal(viewSummary, options = {}) {
    if (!els.viewParamsModal || !viewSummary) return;
    const params = Array.isArray(viewSummary.parameters) ? viewSummary.parameters : [];
    const initialVals = options.initialValues || {};
    viewParamsCtx = { params, onConfirm: options.onConfirm || null };

    if (els.viewParamsTitle) {
        els.viewParamsTitle.textContent = options.title || `Parameters · ${viewSummary.id}`;
    }
    if (els.viewParamsDesc) {
        els.viewParamsDesc.textContent = viewSummary.description || "";
        els.viewParamsDesc.classList.toggle("hidden", !viewSummary.description);
    }
    if (els.viewParamsSubmit) {
        els.viewParamsSubmit.textContent = options.submitLabel || "Apply";
    }
    if (els.viewParamsError) {
        els.viewParamsError.textContent = "";
        els.viewParamsError.classList.add("hidden");
    }
    els.viewParamsFields.innerHTML = "";
    let firstCtrl = null;
    for (const p of params) {
        const field = document.createElement("div");
        field.className = "view-param-prompt-field";
        const header = document.createElement("div");
        header.className = "view-param-header";
        const lbl = document.createElement("label");
        lbl.className = "view-param-label-text";
        lbl.htmlFor = `app-vp-${p.name}`;
        lbl.textContent = p.label || p.name;
        const badge = document.createElement("span");
        badge.className = "ds-badge";
        badge.textContent = p.type || "STRING";
        header.append(lbl, badge);
        field.appendChild(header);

        let ctrl;
        const pt = String(p.type || "STRING").toUpperCase();
        if (pt === "BOOLEAN") {
            ctrl = document.createElement("select");
            for (const [val, txt] of [["", "-- Select --"], ["true", "true"], ["false", "false"]]) {
                const o = document.createElement("option");
                o.value = val;
                o.textContent = txt;
                ctrl.appendChild(o);
            }
            ctrl.value = initialVals[p.name] ?? p.defaultValue ?? "";
        } else {
            ctrl = document.createElement("input");
            ctrl.type = "text";
            if (pt === "INTEGER") ctrl.inputMode = "numeric";
            else if (pt === "DECIMAL") ctrl.inputMode = "decimal";
            else if (pt === "UUID") ctrl.spellcheck = false;
            ctrl.value = initialVals[p.name] ?? p.defaultValue ?? "";
            ctrl.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : "";
            ctrl.addEventListener("keydown", (e) => {
                if (e.key === "Enter") {
                    e.preventDefault();
                    void submitViewParamsModal();
                }
            });
        }
        ctrl.id = `app-vp-${p.name}`;
        ctrl.dataset.paramName = p.name;
        if (!firstCtrl) firstCtrl = ctrl;
        field.appendChild(ctrl);
        els.viewParamsFields.appendChild(field);
    }
    els.viewParamsModal.classList.remove("hidden");
    focusModal(els.viewParamsModal, firstCtrl);
}

function closeViewParamsModal() {
    if (!els.viewParamsModal) return;
    els.viewParamsModal.classList.add("hidden");
    viewParamsCtx = null;
    restoreModalFocus(els.viewParamsModal);
}

async function submitViewParamsModal() {
    if (!viewParamsCtx) return;
    const values = {};
    for (const p of viewParamsCtx.params) {
        const el = els.viewParamsFields.querySelector(`[data-param-name="${CSS.escape(p.name)}"]`);
        const raw = el ? String(el.value ?? "").trim() : "";
        const label = p.label || p.name;
        const pt = String(p.type || "STRING").toUpperCase();
        let err = null;
        if (!raw) {
            if (p.required !== false) err = `Parameter '${label}' is required.`;
        } else if (pt === "INTEGER" && !/^-?\d+$/.test(raw)) {
            err = `Parameter '${label}' must be an integer.`;
        } else if (pt === "DECIMAL" && !Number.isFinite(Number(raw))) {
            err = `Parameter '${label}' must be a decimal number.`;
        } else if (pt === "BOOLEAN" && !["true", "false", "1", "0", "yes", "no"].includes(raw.toLowerCase())) {
            err = `Parameter '${label}' must be true or false.`;
        } else if (pt === "UUID" && !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(raw)) {
            err = `Parameter '${label}' must be a valid UUID.`;
        }
        if (err) {
            if (els.viewParamsError) {
                els.viewParamsError.textContent = err;
                els.viewParamsError.classList.remove("hidden");
            }
            el?.focus();
            return;
        }
        if (raw) values[p.name] = raw;
    }
    const cb = viewParamsCtx.onConfirm;
    closeViewParamsModal();
    if (typeof cb === "function") {
        await cb(values);
    }
}

async function renderAppAuthProviders() {
    if (!els.authProvidersBox) return;
    const res = await apiJson("/api/v1/auth/providers", {
        skipDisconnectModal: true,
        skipAuthPrompt: true
    });
    const providers = (res.ok && Array.isArray(res.data?.providers)) ? res.data.providers : [];
    if (providers.length === 0) {
        els.authProvidersBox.innerHTML = "";
        els.authProvidersBox.classList.add("hidden");
        return;
    }
    const returnTo = encodeURIComponent(window.location.pathname + window.location.search);
    els.authProvidersBox.innerHTML = "";
    const lbl = document.createElement("div");
    lbl.className = "auth-providers-label";
    lbl.textContent = "Single Sign-On Providers";
    els.authProvidersBox.appendChild(lbl);
    for (const p of providers) {
        const a = document.createElement("a");
        a.className = "btn btn-primary auth-provider-btn";
        a.href = `${p.loginUrl || `/api/v1/auth/login/${encodeURIComponent(p.id)}`}?returnTo=${returnTo}`;
        a.textContent = `Sign in with ${p.displayName || p.id}`;
        els.authProvidersBox.appendChild(a);
    }
    els.authProvidersBox.classList.remove("hidden");
}

function openAuthModal(statusMsg = "") {
    if (!els.authModal) return;
    if (els.authTokenInput) {
        els.authTokenInput.value = readToken();
    }
    if (els.authStatusSummary) {
        const iam = runtimeData?.iam || {};
        els.authStatusSummary.textContent = iam.authEnabled
            ? `Authentication required (${iam.subject || "unauthenticated"}).`
            : "IAM Sign-In & Token settings.";
    }
    void renderAppAuthProviders();
    if (els.authModalStatus) {
        els.authModalStatus.textContent = statusMsg || "";
        els.authModalStatus.classList.toggle("hidden", !statusMsg);
        els.authModalStatus.className = `inline-status${statusMsg ? " error" : " hidden"}`;
    }
    els.authModal.classList.remove("hidden");
    focusModal(els.authModal, els.authModalClose);
}

function closeAuthModal() {
    if (!els.authModal) return;
    els.authModal.classList.add("hidden");
    restoreModalFocus(els.authModal);
}

function isFormAllowed(formId) {
    if (!runtimeData || !formId) return false;
    const target = String(formId).trim().toLowerCase();
    return (runtimeData.allowedFormIds || []).some(id => String(id).toLowerCase() === target);
}

function findRuntimeForm(formId) {
    if (!runtimeData || !formId) return null;
    const target = String(formId).trim().toLowerCase();
    return (runtimeData.forms || []).find(f => String(f.id).toLowerCase() === target) || null;
}

function isReportAllowed(reportId) {
    if (!runtimeData || !reportId) return false;
    const target = String(reportId).trim().toLowerCase();
    return (runtimeData.allowedReportIds || []).some(id => String(id).toLowerCase() === target);
}

function findRuntimeReport(reportId) {
    if (!runtimeData || !reportId) return null;
    const target = String(reportId).trim().toLowerCase();
    return (runtimeData.reports || []).find(r => String(r.id).toLowerCase() === target) || null;
}

const formsController = new FormsController({
    appMode: true,
    isAppReadOnly: () => Boolean(runtimeData?.effectiveReadOnly ?? runtimeData?.application?.readOnly),
    els: {
        formRuntimeView: els.formRuntimeView
    },
    apiJson,
    formatApiErrorMessage,
    getSiteInfo: () => ({
        siteId: runtimeData?.siteId || runtimeData?.cellId || "",
        forms: runtimeData?.forms || [],
        derivedDatasources: runtimeData?.views || [],
        updates: runtimeData?.updates || [],
        types: runtimeData?.types || [],
        datasheetTypes: runtimeData?.datasheetTypes || runtimeData?.types || []
    }),
    getActiveBindableTarget: () => null,
    openWorkspacePanel: () => {},
    closeWorkspacePanel: () => {},
    loadSiteInfo: async () => true,
    openFormView: (form, opts) => openAppForm(form?.id, { ...(opts || {}), pushHistory: true }),
    openFormWithFilter: async (form, filterText) => {
        const opened = await openAppForm(form?.id, { pushHistory: true });
        if (opened && filterText) {
            await formsController.applyExternalGlobalFilter(filterText);
        }
    },
    openFormDatasource: () => {},
    navigateToUri: async (uri) => {
        const parsed = String(uri || "").trim();
        const formMatch = parsed.match(/^ds:\/\/([^/]+)(?:\/datasheets\/[^/]+)?\/forms\/([^/?#]+)/i);
        if (formMatch) {
            const targetFormId = decodeURIComponent(formMatch[2]);
            if (!isFormAllowed(targetFormId)) {
                showBanner("error", `Form '${targetFormId}' is not part of this application.`);
                return false;
            }
            return openAppForm(targetFormId, { pushHistory: true });
        }
        const reportMatch = parsed.match(/^ds:\/\/([^/]+)(?:\/datasheets\/[^/]+)?\/reports\/([^/?#]+)/i);
        if (reportMatch) {
            const targetReportId = decodeURIComponent(reportMatch[2]);
            if (!isReportAllowed(targetReportId)) {
                showBanner("error", `Report '${targetReportId}' is not part of this application.`);
                return false;
            }
            return openAppReport(targetReportId, { pushHistory: true });
        }
        showBanner("error", "Navigation outside application forms and reports is not permitted.");
        return false;
    },
    showBanner,
    matchesColumnFilter,
    compareGridValues,
    valueToFilterString,
    isSimpleServerFilterExpr,
    clearWorkspaceGridIfActiveForm: () => {},
    openTextCellModal,
    openViewParamsModal,
    openGitFileEditorByPath: async () => {},
    getTextPopupIconSvg: () => TEXT_POPUP_ICON_SVG,
    getClientId: () => clientId,
    reportRowEditing: (dsId, tableName, rowKeys, surface = "app") => {
        const payload = {
            type: "editing",
            clientId,
            datasourceId: dsId || null,
            tableName: tableName || null,
            rowKeys: Array.isArray(rowKeys) ? rowKeys : [],
            surface
        };
        if (wsConn && wsConn.readyState === WebSocket.OPEN) {
            try {
                wsConn.send(JSON.stringify(payload));
                return;
            } catch { /* fall through */ }
        }
        if (unloading) return;
        void apiJson("/stream/editing", {
            method: "POST",
            body: JSON.stringify({
                clientId,
                datasourceId: payload.datasourceId,
                tableName: payload.tableName,
                rowKeys: payload.rowKeys,
                surface
            }),
            skipDisconnectModal: true,
            skipAuthPrompt: true
        });
    },
    fetchTableEditingSnapshot: async (dsId, tableName) => {
        if (!dsId || !tableName) return null;
        const qs = new URLSearchParams({
            datasourceId: String(dsId),
            tableName: String(tableName)
        });
        const res = await apiJson(`/stream/editing?${qs.toString()}`, {
            skipDisconnectModal: true,
            skipAuthPrompt: true
        });
        return res.ok ? res.data : null;
    }
});

function renderNavBar() {
    if (!els.formNav || !runtimeData) return;
    const app = runtimeData.application;
    const navFormIds = runtimeData.navigableFormIds || [];
    const navReportIds = runtimeData.navigableReportIds || [];
    els.formNav.innerHTML = "";

    const showNav = app?.showNavigation !== false && (navFormIds.length + navReportIds.length) > 1;
    els.formNav.classList.toggle("hidden", !showNav);
    if (!showNav) return;

    let renderedForms = 0;
    for (const formId of navFormIds) {
        const form = findRuntimeForm(formId);
        if (!form) continue;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "app-form-nav-btn";
        btn.dataset.appFormId = form.id;
        btn.textContent = form.title || form.id;
        if (activeItem?.kind === "form" && form.id.toLowerCase() === activeItem.id.toLowerCase()) {
            btn.classList.add("active");
        }
        btn.addEventListener("click", () => {
            void openAppForm(form.id, { pushHistory: true });
        });
        els.formNav.appendChild(btn);
        renderedForms++;
    }

    const reportButtons = [];
    for (const reportId of navReportIds) {
        const report = findRuntimeReport(reportId);
        if (!report) continue;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "app-form-nav-btn app-report-nav-btn";
        btn.dataset.appReportId = report.id;
        btn.textContent = report.title || report.id;
        if (activeItem?.kind === "report" && report.id.toLowerCase() === activeItem.id.toLowerCase()) {
            btn.classList.add("active");
        }
        btn.addEventListener("click", () => {
            void openAppReport(report.id, { pushHistory: true });
        });
        reportButtons.push(btn);
    }

    if (renderedForms > 0 && reportButtons.length > 0) {
        const sep = document.createElement("span");
        sep.className = "app-nav-sep";
        sep.setAttribute("aria-hidden", "true");
        els.formNav.appendChild(sep);
    }
    for (const btn of reportButtons) {
        els.formNav.appendChild(btn);
    }
}

function updateNavControls() {
    if (els.homeBtn) {
        const homeId = runtimeData?.homeFormId || "";
        const isOnHome = activeItem?.kind === "form" && homeId && activeItem.id.toLowerCase() === homeId.toLowerCase();
        els.homeBtn.disabled = !homeId || Boolean(isOnHome);
    }
    if (els.backBtn) {
        els.backBtn.disabled = navHistory.length <= 1;
    }
    if (els.formNav) {
        els.formNav.querySelectorAll("[data-app-form-id]").forEach(btn => {
            const fid = btn.dataset.appFormId || "";
            const isActive = activeItem?.kind === "form" && fid.toLowerCase() === activeItem.id.toLowerCase();
            btn.classList.toggle("active", Boolean(isActive));
        });
        els.formNav.querySelectorAll("[data-app-report-id]").forEach(btn => {
            const rid = btn.dataset.appReportId || "";
            const isActive = activeItem?.kind === "report" && rid.toLowerCase() === activeItem.id.toLowerCase();
            btn.classList.toggle("active", Boolean(isActive));
        });
    }
}

function pushNavEntry(kind, id) {
    const top = navHistory[navHistory.length - 1];
    if (!top || top.kind !== kind || top.id.toLowerCase() !== id.toLowerCase()) {
        navHistory.push({ kind, id });
    }
}

function isRootScopeMode() {
    const p = window.location.pathname || "/";
    return Boolean(runtimeData?.standaloneMode)
        && !/^\/datasheets\/[^/]+\/apps\//i.test(p)
        && !/^\/apps\//i.test(p);
}

function isDirectAppHtmlMode() {
    return /^\/app\.html$/i.test(window.location.pathname || "/");
}

function parseRouteTargetFromLocation() {
    const path = window.location.pathname || "/";
    const scopedMatch = path.match(/^\/datasheets\/[^/]+\/apps\/[^/]+\/(forms|reports)\/([^/?#]+)\/?$/i);
    if (scopedMatch) {
        return {
            kind: scopedMatch[1].toLowerCase() === "reports" ? "report" : "form",
            id: decodeURIComponent(scopedMatch[2])
        };
    }
    const hostedMatch = path.match(/^\/apps\/[^/]+\/(forms|reports)\/([^/?#]+)\/?$/i);
    if (hostedMatch) {
        return {
            kind: hostedMatch[1].toLowerCase() === "reports" ? "report" : "form",
            id: decodeURIComponent(hostedMatch[2])
        };
    }
    const rootMatch = path.match(/^\/(forms|reports)\/([^/?#]+)\/?$/i);
    if (rootMatch) {
        return {
            kind: rootMatch[1].toLowerCase() === "reports" ? "report" : "form",
            id: decodeURIComponent(rootMatch[2])
        };
    }
    const search = new URLSearchParams(window.location.search);
    const requestedReport = search.get("report");
    if (requestedReport && requestedReport.trim()) {
        return { kind: "report", id: requestedReport.trim() };
    }
    const requestedForm = search.get("form");
    if (requestedForm && requestedForm.trim()) {
        return { kind: "form", id: requestedForm.trim() };
    }
    return null;
}

function buildSpaUrl(kind, id) {
    if (!resolvedAppId || !id) return null;
    if (isDirectAppHtmlMode()) {
        const qs = new URLSearchParams();
        if (resolvedDatasheetId) qs.set("datasheet", resolvedDatasheetId);
        qs.set("app", resolvedAppId);
        const homeId = runtimeData?.homeFormId || "";
        if (!(kind === "form" && homeId && id.toLowerCase() === String(homeId).toLowerCase())) {
            qs.set(kind === "report" ? "report" : "form", id);
        }
        return `/app.html?${qs.toString()}`;
    }
    const basePath = isRootScopeMode() ? "" : appDsUrl(`/apps/${encodeURIComponent(resolvedAppId)}`);
    const homeId = runtimeData?.homeFormId || "";
    if (kind === "form" && homeId && id.toLowerCase() === String(homeId).toLowerCase()) {
        return basePath || "/";
    }
    const segment = kind === "report" ? "reports" : "forms";
    return `${basePath}/${segment}/${encodeURIComponent(id)}`;
}

function syncSpaHistory(kind, id, { mode = "push" } = {}) {
    if (isHandlingPopState || mode === "none" || !window.history) return;
    const nextUrl = buildSpaUrl(kind, id);
    if (!nextUrl) return;
    const currentUrl = `${window.location.pathname}${window.location.search}`;
    const stateObj = { datasheetAppId: resolvedAppId, kind, id };
    if (mode === "replace") {
        if (currentUrl !== nextUrl || !window.history.state || window.history.state.id !== id || window.history.state.kind !== kind) {
            window.history.replaceState(stateObj, "", nextUrl);
        }
    } else if (mode === "push") {
        if (currentUrl !== nextUrl) {
            window.history.pushState(stateObj, "", nextUrl);
        }
    }
}

async function openAppForm(formId, { pushHistory = true, updateUrl = true, replaceUrl = false, viewParams = null } = {}) {
    if (!runtimeData || !formId) return false;
    if (!isFormAllowed(formId)) {
        showBanner("error", `Form '${formId}' is not accessible in this application.`);
        return false;
    }
    const targetForm = findRuntimeForm(formId);
    if (!targetForm) {
        showBanner("error", `Form '${formId}' was not found in the application runtime bundle.`);
        return false;
    }
    if (activeItem?.kind === "form" && activeItem.id.toLowerCase() !== targetForm.id.toLowerCase()) {
        if (!formsController.confirmDiscardDirtyIfNeeded()) {
            return false;
        }
    }
    clearPendingAppStreamRefresh();
    showBanner(null, "");
    if (els.reportViewerBody) {
        purgeMountedReportCharts(els.reportViewerBody);
    }
    els.reportViewerView?.classList.add("hidden");
    els.formRuntimeView?.classList.remove("hidden");
    activeItem = { kind: "form", id: targetForm.id };
    if (pushHistory) {
        pushNavEntry("form", targetForm.id);
    }
    updateNavControls();
    if (updateUrl) {
        syncSpaHistory("form", targetForm.id, {
            mode: replaceUrl ? "replace" : (pushHistory ? "push" : "none")
        });
    }
    await formsController.renderRuntimeView(targetForm, viewParams ? { viewParams } : {});
    return true;
}

function findRuntimeViewForReport(report) {
    if (!report || String(report.datasourceId || "").toLowerCase() !== "views") {
        return null;
    }
    const targetView = String(report.tableName || "").trim().toLowerCase();
    return (runtimeData?.views || []).find(v => String(v.id || "").toLowerCase() === targetView) || null;
}

async function executeActiveReport() {
    if (!activeReportMeta || !els.reportViewerBody) return false;
    startReportChartThemeObserver();
    purgeMountedReportCharts(els.reportViewerBody);
    els.reportViewerBody.innerHTML = `<div class="form-hint" style="padding:12px;">Executing report…</div>`;
    if (els.reportViewerMeta) {
        els.reportViewerMeta.textContent = "Executing report…";
    }
    const res = await apiJson(`/api/v1/reports/${encodeURIComponent(activeReportMeta.id)}/preview`, {
        method: "POST",
        body: JSON.stringify({
            filter: activeReportFilter.trim() || null,
            viewParams: activeReportViewParams,
            darkThemeCharts: isDarkThemeActive()
        }),
        actionLabel: `Execute report '${activeReportMeta.id}'`
    });
    if (!res.ok) {
        if (res.data?.code === "MISSING_VIEW_PARAMETERS") {
            const viewMeta = findRuntimeViewForReport(activeReportMeta) || res.data?.view;
            if (viewMeta) {
                openViewParamsModal(viewMeta, {
                    title: `Parameters · ${activeReportMeta.title || activeReportMeta.id}`,
                    initialValues: activeReportViewParams,
                    onConfirm: async (vals) => {
                        activeReportViewParams = vals;
                        await executeActiveReport();
                    }
                });
                return false;
            }
        }
        if (!res.networkError) {
            const msg = formatApiErrorMessage(res.data, res.status);
            els.reportViewerBody.innerHTML = `<div class="inline-status error">${escapeHtml(msg)}</div>`;
            if (els.reportViewerMeta) {
                els.reportViewerMeta.textContent = "Execution failed";
            }
            showBanner("error", msg);
        }
        return false;
    }

    const evaluated = res.data;
    reportFilterController?.setFields(evaluated.filterFields, {
        reportId: activeReportMeta.id,
        fallbackColumns: evaluated.columns
    });
    if (els.reportViewerMeta) {
        const src = evaluated.report?.datasourceId
            ? `${evaluated.report.datasourceId}.${evaluated.report.tableName}`
            : "Unbound";
        els.reportViewerMeta.textContent = `${evaluated.totalRowCount ?? 0} rows · ${(evaluated.charts ? Object.keys(evaluated.charts).length : 0)} charts · ${src}`;
    }
    const chartCollector = [];
    renderEvaluatedReportIntoElement(els.reportViewerBody, evaluated, chartCollector);
    await mountChartsIntoContainer(els.reportViewerBody, chartCollector, activeReportMeta.id, { authToken: readToken() });
    return true;
}

function escapeHtml(raw) {
    return String(raw ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

async function openAppReport(reportId, { pushHistory = true, updateUrl = true, replaceUrl = false, filter = null, viewParams = null } = {}) {
    if (!runtimeData || !reportId) return false;
    if (!isReportAllowed(reportId)) {
        showBanner("error", `Report '${reportId}' is not accessible in this application.`);
        return false;
    }
    const targetReport = findRuntimeReport(reportId);
    if (!targetReport) {
        showBanner("error", `Report '${reportId}' was not found in the application runtime bundle.`);
        return false;
    }
    if (activeItem?.kind === "form") {
        if (!formsController.confirmDiscardDirtyIfNeeded()) {
            return false;
        }
    }
    clearPendingAppStreamRefresh();
    formsController.clearLocalFormEditingState();
    showBanner(null, "");
    els.formRuntimeView?.classList.add("hidden");
    els.reportViewerView?.classList.remove("hidden");

    activeItem = { kind: "report", id: targetReport.id };
    activeReportMeta = targetReport;
    activeReportViewParams = viewParams && typeof viewParams === "object"
        ? { ...viewParams }
        : { ...(targetReport.viewParameters || {}) };
    activeReportFilter = filter != null ? String(filter) : "";
    if (reportFilterController) {
        reportFilterController.resetForReport(targetReport.id, activeReportFilter);
    } else {
        if (els.reportFilterInput) {
            els.reportFilterInput.value = activeReportFilter;
        }
        els.reportFilterClearBtn?.classList.toggle("hidden", !activeReportFilter.trim());
    }

    const viewMeta = findRuntimeViewForReport(targetReport);
    const hasParams = Boolean(viewMeta && Array.isArray(viewMeta.parameters) && viewMeta.parameters.length > 0);
    els.reportParamsBtn?.classList.toggle("hidden", !hasParams);

    if (pushHistory) {
        pushNavEntry("report", targetReport.id);
    }
    updateNavControls();
    if (updateUrl) {
        syncSpaHistory("report", targetReport.id, {
            mode: replaceUrl ? "replace" : (pushHistory ? "push" : "none")
        });
    }
    return executeActiveReport();
}

async function resolveTargetAppLocation() {
    const path = window.location.pathname || "/";
    const scopedMatch = path.match(/^\/datasheets\/([^/]+)\/apps\/([^/]+)(?:\/|$)/i);
    if (scopedMatch && scopedMatch[1] && scopedMatch[2]) {
        return {
            datasheetId: decodeURIComponent(scopedMatch[1]),
            appId: decodeURIComponent(scopedMatch[2])
        };
    }
    const rootDataset = document.documentElement?.dataset || {};
    const search = new URLSearchParams(window.location.search);
    const qDs = search.get("datasheet")?.trim() || rootDataset.pwaDatasheetId?.trim() || null;
    const qApp = search.get("app")?.trim() || rootDataset.pwaAppId?.trim() || null;
    if (qApp) {
        let dsId = qDs;
        if (!dsId) {
            const cellRes = await apiJson("/api/v1/site/info", {
                actionLabel: "Load Site Engine info",
                skipAuthPrompt: true,
                skipDisconnectModal: true
            });
            dsId = (cellRes.ok && cellRes.data?.defaultDatasheetId) ? cellRes.data.defaultDatasheetId : "default";
        }
        return { datasheetId: dsId, appId: qApp };
    }
    const cellRes = await apiJson("/api/v1/site/info", {
        actionLabel: "Check standalone application",
        skipAuthPrompt: true
    });
    if (cellRes.ok && cellRes.data?.standaloneAppId) {
        return {
            datasheetId: cellRes.data.standaloneDatasheetId || cellRes.data.defaultDatasheetId || "default",
            appId: cellRes.data.standaloneAppId
        };
    }
    return { datasheetId: qDs, appId: null };
}

function applyAppIconBranding(app) {
    const rawIconSrc = app?.icon || app?.iconUrl || "";
    const iconSrc = rawIconSrc ? sanitizeImageUrl(rawIconSrc, "") : "";
    const hasCustom = Boolean(iconSrc);
    if (els.logo) {
        els.logo.src = hasCustom ? iconSrc : "/logo.svg";
        els.logo.alt = hasCustom ? `${app?.name || app?.id || "Application"} icon` : "Datasheet logo";
    }
    if (els.logoWrap) {
        els.logoWrap.classList.toggle("has-custom-icon", hasCustom);
        els.logoWrap.title = app?.name || app?.id || "The Datasheet Application";
    }
    if (els.favicon) {
        if (hasCustom) {
            const mimeMatch = String(iconSrc).match(/^data:([^;]+);base64,/i);
            if (mimeMatch && mimeMatch[1]) {
                els.favicon.type = mimeMatch[1];
            } else {
                els.favicon.removeAttribute("type");
            }
            els.favicon.href = iconSrc;
        } else {
            els.favicon.removeAttribute("type");
            els.favicon.href = "/favicon.ico";
        }
    }
    if (els.appleTouchIcon && app?.id) {
        const iconHref = appDsUrl(`/apps/${encodeURIComponent(app.id)}/icons/icon-180.png`);
        const curHref = els.appleTouchIcon.getAttribute("href") || "";
        if (!curHref.includes(iconHref)) {
            els.appleTouchIcon.href = iconHref;
        }
    }
}

let appBootSplashDismissed = false;

function updateAppBootSplash(text) {
    const el = document.getElementById("app-boot-splash-subtitle");
    if (el && text) {
        el.textContent = text;
    }
}

function dismissAppBootSplash() {
    if (appBootSplashDismissed) return;
    appBootSplashDismissed = true;
    const splash = document.getElementById("app-boot-splash");
    if (!splash) return;
    splash.style.pointerEvents = "none";
    splash.dataset.fading = "true";
    splash.setAttribute("aria-hidden", "true");
    window.setTimeout(() => {
        splash.classList.add("hidden");
    }, 170);
}

window.addEventListener("error", () => dismissAppBootSplash(), { once: true });
window.addEventListener("unhandledrejection", () => dismissAppBootSplash(), { once: true });

async function loadAndBootApplication() {
    try {
        updateAppBootSplash("Connecting to application server…");
        const iamRes = await apiJson("/api/v1/iam/status", {
            actionLabel: "Check IAM status",
            skipDisconnectModal: true,
            skipAuthPrompt: true
        });
        if (iamRes.ok && iamRes.data) {
            if (els.authBtn) {
                els.authBtn.classList.toggle("hidden", !iamRes.data.authEnabled);
                els.authBtn.textContent = iamRes.data.authenticated ? iamRes.data.subject || "Signed In" : "Sign In";
            }
            if (iamRes.data.authEnabled && !iamRes.data.authenticated) {
                const errParams = new URLSearchParams(window.location.search);
                const authErr = errParams.get("authError");
                dismissAppBootSplash();
                openAuthModal(authErr || "Please sign in or provide a valid token to open this application.");
                return;
            }
        }

        const target = await resolveTargetAppLocation();
        resolvedDatasheetId = target.datasheetId;
        resolvedAppId = target.appId;
        if (resolvedDatasheetId && document.documentElement?.dataset) {
            document.documentElement.dataset.pwaDatasheetId = resolvedDatasheetId;
        }
        if (!resolvedAppId) {
            if (els.title) els.title.textContent = "Application Not Specified";
            showBanner("error", "No application ID was provided in the URL (/datasheets/<dsId>/apps/<appId>) and standalone mode is not active.");
            return;
        }

        updateAppBootSplash("Loading application definition…");
        const res = await apiJson(appDsUrl(`/api/v1/applications/${encodeURIComponent(resolvedAppId)}/runtime`), {
            actionLabel: `Load application ${resolvedAppId}`
        });
        if (!res.ok) {
            if (!res.networkError) {
                if (els.title) els.title.textContent = "Failed to Load Application";
                showBanner("error", formatApiErrorMessage(res.data, res.status));
            }
            return;
        }

        runtimeData = res.data;
        const app = runtimeData.application;
        document.title = app?.name || app?.id || "Datasheet Application";
        applyAppIconBranding(app);
        pwaController?.setAppName(app?.name || app?.id || resolvedAppId);
        if (pwaController && !(document.documentElement?.dataset?.pwaSwUrl)) {
            const useRootScope = isRootScopeMode();
            const encodedId = encodeURIComponent(app?.id || resolvedAppId);
            const swUrl = useRootScope ? "/sw.js" : appDsUrl(`/apps/${encodedId}/sw.js`);
            const swScope = useRootScope ? "/" : appDsUrl(`/apps/${encodedId}`);
            void pwaController.registerServiceWorker(swUrl, swScope);
        }
        if (els.title) els.title.textContent = app?.name || app?.id || resolvedAppId;
        if (els.version) {
            els.version.textContent = app?.version ? `v${app.version}` : "";
            els.version.classList.toggle("hidden", !app?.version);
        }
        if (els.readOnlyBadge) {
            els.readOnlyBadge.classList.toggle("hidden", !(runtimeData?.effectiveReadOnly ?? app?.readOnly));
        }
        if (els.subtitle) {
            els.subtitle.textContent = app?.description || "";
            els.subtitle.classList.toggle("hidden", !app?.description);
        }

        renderNavBar();
        updateAppBootSplash("Opening initial view…");

        const initialTarget = parseRouteTargetFromLocation();
        navHistory.length = 0;
        if (initialTarget?.kind === "report" && isReportAllowed(initialTarget.id)) {
            await openAppReport(initialTarget.id, { pushHistory: true, replaceUrl: true });
        } else if (initialTarget?.kind === "form" && isFormAllowed(initialTarget.id)) {
            await openAppForm(initialTarget.id, { pushHistory: true, replaceUrl: true });
        } else {
            await openAppForm(runtimeData.homeFormId, { pushHistory: true, replaceUrl: true });
        }
    } finally {
        dismissAppBootSplash();
    }
}

function wireEvents() {
    initThemeController(els.themeToggle);
    els.homeBtn?.addEventListener("click", () => {
        if (runtimeData?.homeFormId) {
            void openAppForm(runtimeData.homeFormId, { pushHistory: true });
        }
    });
    els.backBtn?.addEventListener("click", async () => {
        if (navHistory.length <= 1) return;
        const current = navHistory.pop();
        const prev = navHistory[navHistory.length - 1];
        if (!prev) {
            if (current) navHistory.push(current);
            updateNavControls();
            return;
        }
        const ok = prev.kind === "report"
            ? await openAppReport(prev.id, { pushHistory: false, updateUrl: true, replaceUrl: true })
            : await openAppForm(prev.id, { pushHistory: false, updateUrl: true, replaceUrl: true });
        if (!ok && current) {
            navHistory.push(current);
            updateNavControls();
        }
    });

    window.addEventListener("popstate", (event) => {
        if (!runtimeData) return;
        const target = (event.state && event.state.kind && event.state.id)
            ? { kind: event.state.kind, id: event.state.id }
            : (parseRouteTargetFromLocation() || { kind: "form", id: runtimeData.homeFormId });
        const prevInHistory = navHistory.length >= 2 ? navHistory[navHistory.length - 2] : null;
        const matchesBack = Boolean(
            prevInHistory
            && prevInHistory.kind === target.kind
            && prevInHistory.id.toLowerCase() === String(target.id || "").toLowerCase()
        );
        isHandlingPopState = true;
        void (async () => {
            try {
                if (matchesBack) {
                    const popped = navHistory.pop();
                    const ok = target.kind === "report"
                        ? await openAppReport(target.id, { pushHistory: false, updateUrl: false })
                        : await openAppForm(target.id, { pushHistory: false, updateUrl: false });
                    if (!ok && popped) {
                        navHistory.push(popped);
                        updateNavControls();
                    }
                } else {
                    const ok = target.kind === "report"
                        ? await openAppReport(target.id, { pushHistory: true, updateUrl: false })
                        : await openAppForm(target.id, { pushHistory: true, updateUrl: false });
                    if (!ok && activeItem) {
                        syncSpaHistory(activeItem.kind, activeItem.id, { mode: "replace" });
                    }
                }
            } finally {
                isHandlingPopState = false;
            }
        })();
    });

    reportFilterController = createRuntimeFilterController({
        idPrefix: "app-report-filter",
        inputEl: els.reportFilterInput,
        applyBtn: els.reportFilterApplyBtn,
        clearBtn: els.reportFilterClearBtn,
        modeExprBtn: els.reportFilterModeExprBtn,
        modeBuilderBtn: els.reportFilterModeBuilderBtn,
        builderSummaryEl: els.reportFilterBuilderSummary,
        builderPanelEl: els.reportFilterBuilderPanel,
        onApply: (expr) => {
            if (activeItem?.kind !== "report") return;
            activeReportFilter = expr;
            void executeActiveReport();
        }
    });
    els.reportRefreshBtn?.addEventListener("click", () => {
        if (activeItem?.kind === "report") {
            void executeActiveReport();
        }
    });
    els.reportParamsBtn?.addEventListener("click", () => {
        if (activeItem?.kind !== "report" || !activeReportMeta) return;
        const viewMeta = findRuntimeViewForReport(activeReportMeta);
        if (!viewMeta) return;
        openViewParamsModal(viewMeta, {
            title: `Parameters · ${activeReportMeta.title || activeReportMeta.id}`,
            initialValues: activeReportViewParams,
            onConfirm: async (vals) => {
                activeReportViewParams = vals;
                await executeActiveReport();
            }
        });
    });
    for (const [btnEl, fmt] of [
        [els.reportExportPdfBtn, "pdf"],
        [els.reportExportDocxBtn, "docx"],
        [els.reportExportDocBtn, "doc"],
        [els.reportExportHtmlBtn, "html"],
        [els.reportExportJsonBtn, "json"]
    ]) {
        btnEl?.addEventListener("click", () => {
            if (activeItem?.kind !== "report" || !activeReportMeta) return;
            void downloadReportExport({
                reportId: activeReportMeta.id,
                format: fmt,
                filter: reportFilterController ? reportFilterController.getValue() : (els.reportFilterInput?.value || "").trim(),
                viewParams: activeReportViewParams,
                authToken: readToken(),
                formatApiErrorMessage,
                showBanner
            });
        });
    }

    els.authBtn?.addEventListener("click", () => openAuthModal(""));
    els.authModalClose?.addEventListener("click", closeAuthModal);
    els.authSaveBtn?.addEventListener("click", () => {
        const tok = (els.authTokenInput?.value || "").trim();
        writeToken(tok);
        closeAuthModal();
        connectLiveStream();
        void loadAndBootApplication();
    });
    els.authSignoutBtn?.addEventListener("click", async () => {
        const res = await apiJson("/api/v1/auth/logout", {
            method: "POST",
            skipDisconnectModal: true,
            skipAuthPrompt: true
        });
        writeToken("");
        if (els.authTokenInput) els.authTokenInput.value = "";
        closeAuthModal();
        if (res.ok && res.data?.endSessionUrl) {
            window.location.assign(res.data.endSessionUrl);
            return;
        }
        connectLiveStream();
        void loadAndBootApplication();
    });

    els.connDismissBtn?.addEventListener("click", closeConnectionModal);
    els.connReloadBtn?.addEventListener("click", () => window.location.reload());
    els.connRetryBtn?.addEventListener("click", () => {
        closeConnectionModal();
        void loadAndBootApplication();
    });

    els.textCellClose?.addEventListener("click", closeTextCellModal);
    els.textCellCancelBtn?.addEventListener("click", closeTextCellModal);
    els.textCellApplyBtn?.addEventListener("click", applyTextCellModalEdit);

    els.viewParamsClose?.addEventListener("click", closeViewParamsModal);
    els.viewParamsCancel?.addEventListener("click", closeViewParamsModal);
    els.viewParamsSubmit?.addEventListener("click", () => void submitViewParamsModal());

    window.addEventListener("keydown", (e) => {
        if (e.key === "Tab") {
            const activeOverlay = [
                els.connectionModal, els.textCellModal, els.viewParamsModal, els.authModal
            ].find(m => m && !m.classList.contains("hidden"));
            if (activeOverlay && trapModalFocus(e, activeOverlay)) {
                return;
            }
        }
        if (isTextCellModalOpen()) {
            if (textCellEditor.handleGlobalKeyDown(e)) {
                return;
            }
            if (e.key === "Escape") {
                e.preventDefault();
                closeTextCellModal();
            }
            return;
        }
        if (e.key === "Escape") {
            if (els.viewParamsModal && !els.viewParamsModal.classList.contains("hidden")) closeViewParamsModal();
            else if (els.authModal && !els.authModal.classList.contains("hidden")) closeAuthModal();
            else if (els.connectionModal && !els.connectionModal.classList.contains("hidden")) closeConnectionModal();
        }
    });

    window.addEventListener("pagehide", () => {
        unloading = true;
        formsController.clearLocalFormEditingState();
        notifyFrontendClosed();
        closeLiveStream();
    });
    window.addEventListener("beforeunload", () => {
        unloading = true;
        formsController.clearLocalFormEditingState();
        notifyFrontendClosed();
        closeLiveStream();
    });
    window.addEventListener("pageshow", (event) => {
        if (event.persisted) {
            unloading = false;
            closeBeaconSent = false;
            void notifyFrontendOpened();
            startHeartbeat();
            connectLiveStream();
        }
    });
}

async function bootstrap() {
    wireEvents();
    const rootDataset = document.documentElement?.dataset || {};
    pwaController = initPwaController({
        swUrl: rootDataset.pwaSwUrl || null,
        swScope: rootDataset.pwaSwScope || "/",
        installBtn: els.installBtn,
        appName: document.title || "Datasheet Application",
        onInstalled: (installedName) => showBanner("ok", `${installedName || "Application"} has been installed as a browser app.`)
    });
    await notifyFrontendOpened();
    startHeartbeat();
    connectLiveStream();
    await loadAndBootApplication();
}

void bootstrap();
