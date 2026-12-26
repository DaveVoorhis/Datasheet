import { actions as appActions } from "./actions.js";
import { HEARTBEAT_INTERVAL_MS, HEARTBEAT_TIMEOUT_MS } from "./constants.js";
import { els } from "./dom.js";
import { connectionState, heartbeatState, state } from "./state.js";
import {
    clearBanner,
    formatClockTime,
    generateUuidV4,
    showBanner,
    showDisconnectedBanner
} from "./utils.js";
import { apiJson } from "./api.js";

export function createFrontendClientId() {
    return generateUuidV4();
}

let frontendClientId = createFrontendClientId();

let frontendCloseBeaconSent = false;

/** @type {number|null} */
let authKeepaliveTimerId = null;

export function stopAuthKeepaliveLoop() {
    if (authKeepaliveTimerId !== null) {
        window.clearInterval(authKeepaliveTimerId);
        authKeepaliveTimerId = null;
    }
}

export function startAuthKeepaliveLoop() {
    if (authKeepaliveTimerId !== null) return;
    authKeepaliveTimerId = window.setInterval(() => {
        if (state.unloading) return;
        void fetch(`/api/v1/heartbeat?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "GET",
            cache: "no-store"
        }).catch(() => {});
    }, 15000);
}

export async function notifyFrontendOpened() {
    if (state.unloading) return;
    try {
        await fetch(`/api/v1/frontend/open?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "POST",
            cache: "no-store"
        });
    } catch {
        // ignore; heartbeat or websocket will register once reachable
    }
}

export function notifyFrontendClosed() {
    if (frontendCloseBeaconSent) return;
    frontendCloseBeaconSent = true;
    const url = `/api/v1/frontend/close?clientId=${encodeURIComponent(frontendClientId)}`;
    try {
        if (typeof navigator !== "undefined" && typeof navigator.sendBeacon === "function") {
            if (navigator.sendBeacon(url)) {
                return;
            }
        }
    } catch {
        // fall back to keepalive fetch
    }
    try {
        void fetch(url, { method: "POST", keepalive: true, cache: "no-store" });
    } catch {
        // ignore during unload
    }
}

export function clearPendingWsPong() {
    if (heartbeatState.pendingWsPongTimerId !== null) {
        window.clearTimeout(heartbeatState.pendingWsPongTimerId);
        heartbeatState.pendingWsPongTimerId = null;
    }
}

export function clearWsCloseProbeTimer() {
    if (heartbeatState.wsCloseProbeTimerId !== null) {
        window.clearTimeout(heartbeatState.wsCloseProbeTimerId);
        heartbeatState.wsCloseProbeTimerId = null;
    }
}

export function onHeartbeatPong() {
    clearPendingWsPong();
    heartbeatState.lastOkAt = Date.now();
    heartbeatState.lastMode = "ws";
    updateSiteBadgeConnectionState();
}

export function stopHeartbeatLoop() {
    if (heartbeatState.timerId !== null) {
        window.clearInterval(heartbeatState.timerId);
        heartbeatState.timerId = null;
    }
    clearPendingWsPong();
    clearWsCloseProbeTimer();
}

export async function probeHeartbeatHttp() {
    let controller = null;
    let timerId = null;
    if (typeof AbortController !== "undefined") {
        const ac = new AbortController();
        controller = ac;
        timerId = window.setTimeout(() => ac.abort(), HEARTBEAT_TIMEOUT_MS);
    }
    try {
        const res = await fetch(`/api/v1/heartbeat?clientId=${encodeURIComponent(frontendClientId)}`, {
            method: "GET",
            cache: "no-store",
            ...(controller ? { signal: controller.signal } : {})
        });
        if (res.status === 502 || res.status === 503 || res.status === 504) {
            return { reachable: false, reason: `HTTP ${res.status}` };
        }
        return { reachable: true, reason: null };
    } catch (err) {
        const reason = err?.name === "AbortError"
            ? "Heartbeat request timed out"
            : (err?.message || "Heartbeat connection failed");
        return { reachable: false, reason };
    } finally {
        if (timerId !== null) window.clearTimeout(timerId);
    }
}

export async function verifyHttpHeartbeatAndReport(defaultReason = "Site Engine heartbeat did not respond") {
    if (state.unloading || connectionState.disconnected || heartbeatState.inFlight) {
        return false;
    }
    heartbeatState.inFlight = true;
    try {
        const { reachable, reason } = await probeHeartbeatHttp();
        if (reachable) {
            heartbeatState.lastOkAt = Date.now();
            heartbeatState.lastMode = state.wsConn?.readyState === WebSocket.OPEN ? "ws" : "http";
            updateSiteBadgeConnectionState();
            return true;
        }
        if (!state.unloading && !connectionState.disconnected) {
            reportConnectionFailure({
                url: "/api/v1/heartbeat",
                method: "GET",
                actionLabel: "Backend heartbeat",
                reason: reason || defaultReason,
                retryFn: null,
                isMutation: false
            });
        }
        return false;
    } finally {
        heartbeatState.inFlight = false;
    }
}

export function runHeartbeatCheck() {
    if (state.unloading || connectionState.disconnected || heartbeatState.inFlight) {
        return;
    }
    if (state.wsConn && state.wsConn.readyState === WebSocket.OPEN) {
        try {
            state.wsConn.send(JSON.stringify({ type: "ping" }));
            if (heartbeatState.pendingWsPongTimerId === null) {
                heartbeatState.pendingWsPongTimerId = window.setTimeout(() => {
                    heartbeatState.pendingWsPongTimerId = null;
                    void verifyHttpHeartbeatAndReport("WebSocket heartbeat timed out");
                }, HEARTBEAT_TIMEOUT_MS);
            }
            return;
        } catch {
            clearPendingWsPong();
        }
    }
    void verifyHttpHeartbeatAndReport("Site Engine heartbeat did not respond");
}

export function startHeartbeatLoop() {
    if (heartbeatState.timerId !== null) return;
    heartbeatState.timerId = window.setInterval(runHeartbeatCheck, HEARTBEAT_INTERVAL_MS);
}

export function updateSiteBadgeConnectionState() {
    if (!els.siteBadge) return;
    if (connectionState.disconnected) {
        els.siteBadge.textContent = state.siteInfo?.siteId
            ? `${state.siteInfo.siteId} · Offline`
            : "Server Unreachable";
        els.siteBadge.classList.add("badge-error", "badge-clickable");
        els.siteBadge.title = "Connection to Site Engine lost — click to open retry dialog";
        return;
    }
    els.siteBadge.classList.remove("badge-error", "badge-clickable");
    if (state.siteInfo) {
        els.siteBadge.textContent = `${state.siteInfo.siteId} · ${state.siteInfo.runtimeMode}`;
        els.siteBadge.title = heartbeatState.lastOkAt > 0
            ? `Connected (heartbeat active via ${heartbeatState.lastMode === "ws" ? "WebSocket" : "HTTP"})`
            : "Connected to Site Engine";
    } else {
        els.siteBadge.textContent = "Connecting…";
        els.siteBadge.title = "";
    }
}

export function stopAutoRetryTimer() {
    if (connectionState.autoRetryTimer !== null) {
        window.clearInterval(connectionState.autoRetryTimer);
        connectionState.autoRetryTimer = null;
    }
}

export function startAutoRetryTimer() {
    stopAutoRetryTimer();
    if (!els.connAutoRetry?.checked) return;
    connectionState.autoRetryTimer = window.setInterval(() => {
        void runBackgroundHealthCheck();
    }, 5000);
}

export function renderConnectionModal() {
    if (!els.connectionModal) return;
    const err = connectionState.lastError || {};
    const hasConnectedBefore = Boolean(state.siteInfo);

    els.connModalTitle.textContent = hasConnectedBefore
        ? "Connection to Site Engine Lost"
        : "Unable to Reach Site Engine";
    els.connModalSubtitle.textContent = hasConnectedBefore
        ? `Site '${state.siteInfo.siteId}' is not responding.`
        : "Could not establish a connection to the Site Engine server.";

    const actionText = err.actionLabel ? `"${err.actionLabel}"` : "the requested action";
    els.connErrorSummary.textContent =
        `Could not complete ${actionText} because the Site Engine server did not respond. ` +
        `Check that the server process is running and reachable, then retry.`;

    const pendingGridCount = state.dirtyEdits.size + appActions.getDirtyPendingInserts().length;
    const hasOpenEditorEdits = Boolean(
        els.codeWorkbenchPanel && !els.codeWorkbenchPanel.classList.contains("hidden")
        && els.codeWbDirtyDot && !els.codeWbDirtyDot.classList.contains("hidden")
    );
    if (pendingGridCount > 0 || hasOpenEditorEdits) {
        const parts = [];
        if (pendingGridCount > 0) parts.push(`${pendingGridCount} unsaved grid change(s)`);
        if (hasOpenEditorEdits) parts.push("unsaved editor content");
        els.connPendingWarning.textContent =
            `You have ${parts.join(" and ")}. They are preserved in your browser — click Retry once the server is back instead of reloading the page.`;
        els.connPendingWarning.className = "inline-status warn";
    } else {
        els.connPendingWarning.className = "inline-status warn hidden";
        els.connPendingWarning.textContent = "";
    }

    els.connDetailOrigin.textContent = window.location.origin;
    els.connDetailRequest.textContent = `${err.method || "GET"} ${err.url || "/api/v1/health"}`;
    els.connDetailReason.textContent = err.reason || "Connection failed";
    els.connDetailTime.textContent = `${err.timestamp || formatClockTime()} (attempt #${Math.max(1, connectionState.attemptCount)})`;

    if (connectionState.retrying) {
        els.connRetryStatus.className = "inline-status info";
        els.connRetryStatus.textContent = "Checking server availability…";
    } else if (connectionState.serverOnline) {
        els.connRetryStatus.className = "inline-status ok";
        els.connRetryStatus.textContent = "Server is back online! Click Retry to re-run your action or Dismiss to continue.";
    } else if (connectionState.attemptCount > 1) {
        els.connRetryStatus.className = "inline-status error";
        els.connRetryStatus.textContent = `Server is still unreachable at ${window.location.origin} (attempt #${connectionState.attemptCount}).`;
    } else {
        els.connRetryStatus.className = "inline-status error hidden";
        els.connRetryStatus.textContent = "";
    }

    if (els.connRetryBtn) {
        els.connRetryBtn.disabled = connectionState.retrying;
        if (connectionState.retrying) {
            els.connRetryBtn.textContent = "Checking…";
        } else if (connectionState.serverOnline && connectionState.pendingRetryFn) {
            els.connRetryBtn.textContent = "Retry Action";
        } else if (connectionState.pendingRetryFn) {
            els.connRetryBtn.textContent = "Retry";
        } else {
            els.connRetryBtn.textContent = "Reconnect";
        }
    }
}

export function openConnectionModal() {
    if (!els.connectionModal) return;
    connectionState.modalOpen = true;
    connectionState.dismissed = false;
    els.connectionModal.classList.remove("hidden");
    if (els.connRetryBtn && !els.connRetryBtn.disabled) {
        els.connRetryBtn.focus();
    }
}

export function dismissConnectionModal() {
    if (!els.connectionModal) return;
    if (connectionState.serverOnline) {
        markConnectionRestored({ showOkBanner: true });
        return;
    }
    connectionState.modalOpen = false;
    connectionState.dismissed = true;
    els.connectionModal.classList.add("hidden");
    showDisconnectedBanner(connectionState.lastError?.reason || null);
}

export function markConnectionRestored({ showOkBanner = false } = {}) {
    stopAutoRetryTimer();
    clearWsCloseProbeTimer();
    clearPendingWsPong();
    heartbeatState.lastOkAt = Date.now();
    connectionState.disconnected = false;
    connectionState.modalOpen = false;
    connectionState.dismissed = false;
    connectionState.retrying = false;
    connectionState.serverOnline = false;
    connectionState.attemptCount = 0;
    connectionState.lastError = null;
    connectionState.pendingRetryFn = null;
    if (els.connectionModal) {
        els.connectionModal.classList.add("hidden");
    }
    updateSiteBadgeConnectionState();
    clearBanner();
    if (showOkBanner) {
        showBanner("ok", "Reconnected to Site Engine.");
    }
    void notifyFrontendOpened();
    if (state.liveStreamEnabled && !state.wsConn && !state.sseConn) {
        appActions.connectLiveStream();
    }
}

export function reportConnectionFailure({ url, method = "GET", actionLabel = null, reason = "Unable to connect", retryFn = null, isMutation = false }) {
    const now = Date.now();
    // Deduplicate parallel requests (e.g. schema + rows) failing simultaneously
    if (connectionState.disconnected && connectionState.modalOpen && (now - connectionState.lastFailureAt) < 500) {
        if (!connectionState.pendingRetryFn && retryFn) {
            connectionState.pendingRetryFn = retryFn;
            renderConnectionModal();
        }
        return;
    }

    const wasDisconnected = connectionState.disconnected;
    connectionState.disconnected = true;
    connectionState.serverOnline = false;
    connectionState.lastFailureAt = now;
    if (!wasDisconnected) {
        connectionState.attemptCount = 1;
    } else if (!connectionState.modalOpen) {
        connectionState.attemptCount += 1;
    }
    connectionState.lastError = {
        url,
        method: String(method || "GET").toUpperCase(),
        actionLabel: actionLabel || `${String(method || "GET").toUpperCase()} ${url}`,
        reason,
        timestamp: formatClockTime(),
        isMutation: Boolean(isMutation)
    };
    if (retryFn) {
        connectionState.pendingRetryFn = retryFn;
    }

    updateSiteBadgeConnectionState();
    showDisconnectedBanner(reason);
    renderConnectionModal();
    openConnectionModal();
    startAutoRetryTimer();
}

export async function probeServerHealth() {
    const res = await apiJson("/api/v1/health", {
        method: "GET",
        timeoutMs: 3500,
        skipDisconnectModal: true
    });
    return { reachable: Boolean(res.ok && !res.networkError), res };
}

export async function retryConnection() {
    if (connectionState.retrying) return false;
    connectionState.retrying = true;
    renderConnectionModal();

    const { reachable } = await probeServerHealth();
    connectionState.retrying = false;

    if (!reachable) {
        connectionState.serverOnline = false;
        connectionState.attemptCount += 1;
        if (connectionState.lastError) {
            connectionState.lastError.timestamp = formatClockTime();
        }
        renderConnectionModal();
        startAutoRetryTimer();
        return false;
    }

    const retryFn = connectionState.pendingRetryFn;
    markConnectionRestored({ showOkBanner: true });
    if (retryFn) {
        await retryFn();
        if (!connectionState.disconnected && !state.siteInfo) {
            await appActions.loadSiteInfo();
        }
    } else {
        await appActions.loadSiteInfo();
        if (!connectionState.disconnected && state.activeView) {
            await appActions.reloadActiveViewRows();
        }
    }
    return true;
}

export async function runBackgroundHealthCheck() {
    if (!connectionState.disconnected || connectionState.retrying || !els.connAutoRetry?.checked) {
        return;
    }
    const { reachable } = await probeServerHealth();
    if (!connectionState.disconnected) return;

    if (!reachable) {
        connectionState.serverOnline = false;
        if (connectionState.lastError) {
            connectionState.lastError.timestamp = formatClockTime();
        }
        if (connectionState.modalOpen) {
            els.connDetailTime.textContent = `${connectionState.lastError?.timestamp || formatClockTime()} (attempt #${Math.max(1, connectionState.attemptCount)})`;
            els.connRetryStatus.className = "inline-status error";
            els.connRetryStatus.textContent = `Auto-checked at ${formatClockTime()} — server is still unreachable.`;
        }
        return;
    }

    stopAutoRetryTimer();
    if (connectionState.modalOpen && connectionState.lastError?.isMutation) {
        connectionState.serverOnline = true;
        renderConnectionModal();
        return;
    }

    const retryFn = connectionState.pendingRetryFn;
    markConnectionRestored({ showOkBanner: true });
    if (retryFn) {
        await retryFn();
        if (!connectionState.disconnected && !state.siteInfo) {
            await appActions.loadSiteInfo();
        }
    } else if (!state.siteInfo) {
        await appActions.loadSiteInfo();
    }
}

export function getFrontendClientId() {
    return frontendClientId;
}

export function wireConnectionEvents() {
    // Connection recovery modal & offline indicators
    if (els.connRetryBtn) {
        els.connRetryBtn.addEventListener("click", () => void retryConnection());
    }
    if (els.connDismissBtn) {
        els.connDismissBtn.addEventListener("click", dismissConnectionModal);
    }
    if (els.connReloadBtn) {
        els.connReloadBtn.addEventListener("click", () => window.location.reload());
    }
    if (els.connAutoRetry) {
        els.connAutoRetry.addEventListener("change", () => {
            if (els.connAutoRetry.checked && connectionState.disconnected) {
                startAutoRetryTimer();
            } else {
                stopAutoRetryTimer();
            }
        });
    }
    if (els.siteBadge) {
        els.siteBadge.addEventListener("click", () => {
            if (!connectionState.disconnected) return;
            renderConnectionModal();
            openConnectionModal();
        });
    }
    window.addEventListener("offline", async () => {
        const { reachable } = await probeServerHealth();
        if (!reachable) {
            reportConnectionFailure({
                url: "/api/v1/health",
                method: "GET",
                actionLabel: "Network connection",
                reason: "Browser reported offline",
                retryFn: null,
                isMutation: false
            });
        }
    });
    window.addEventListener("online", () => {
        if (connectionState.disconnected) {
            void runBackgroundHealthCheck();
        }
    });
    // Page lifecycle cleanup / bfcache restore
    window.addEventListener("beforeunload", () => {
        state.unloading = true;
        notifyFrontendClosed();
        stopAuthKeepaliveLoop();
        stopHeartbeatLoop();
        appActions.closeLiveStream();
        appActions.closeDebugWebSocket?.();
    });
    window.addEventListener("pagehide", () => {
        state.unloading = true;
        notifyFrontendClosed();
        stopAuthKeepaliveLoop();
        stopHeartbeatLoop();
        appActions.closeLiveStream();
        appActions.closeDebugWebSocket?.();
    });
    window.addEventListener("pageshow", (event) => {
        if (event.persisted) {
            state.unloading = false;
            frontendClientId = createFrontendClientId();
            frontendCloseBeaconSent = false;
            void notifyFrontendOpened();
            if (state.siteInfo) {
                appActions.connectLiveStream();
                startHeartbeatLoop();
            }
        }
    });
}
