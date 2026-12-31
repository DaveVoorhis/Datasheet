import { controllers } from "./controllers.js";
import { actions as appActions } from "./actions.js";
import { WS_CLOSE_PROBE_DELAY_MS } from "./constants.js";
import { writeStorage } from "./storage.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { connectionState, heartbeatState, state } from "./state.js";
import { confirmDestructiveAction, escapeHtml, formatApiErrorMessage, getActiveDatasourceId, showBanner } from "./utils.js";
import { apiJson, dsUrl } from "./api.js";
import {
    clearPendingWsPong,
    clearWsCloseProbeTimer,
    getFrontendClientId,
    onHeartbeatPong,
    startHeartbeatLoop,
    stopAuthKeepaliveLoop,
    updateSiteBadgeConnectionState,
    verifyHttpHeartbeatAndReport
} from "./connection.js";
import { getDirtyPendingInserts, isTxtEditorDirty } from "./view-state.js";
import { reloadActiveViewRows } from "./views-loader.js";
import { clearWorkspaceGrid, loadSiteInfo } from "./sidebar.js";
import { markRecordViewStaleIfMatching } from "./record-view.js";
import { refreshPendingChangesBadge } from "./pending-changes.js";

export function updateAuthUi(iam) {
    if (iam) state.iamStatus = iam;
    const s = state.iamStatus;
    if (!els.authStatusBtn) return;
    els.authStatusBtn.classList.remove("auth-protected", "auth-signed-in");
    if (!s || !s.authEnabled) {
        els.authStatusBtn.textContent = s?.subject && s.subject !== "anonymous"
            ? `IAM: ${s.subject}`
            : "IAM: Open";
        return;
    }
    if (s.authenticated) {
        els.authStatusBtn.textContent = `IAM: ${s.subject || "Signed In"}`;
        els.authStatusBtn.classList.add("auth-signed-in");
    } else {
        els.authStatusBtn.textContent = "IAM: Sign In";
        els.authStatusBtn.classList.add("auth-protected");
    }
}

export async function refreshIamStatus() {
    const res = await apiJson("/api/v1/iam/status", {
        skipDisconnectModal: true,
        isMutation: false
    });
    if (res.ok && res.data) {
        updateAuthUi(res.data);
    }
    return res.data || null;
}

export async function renderAuthProvidersBox(containerEl) {
    if (!containerEl) return;
    const res = await apiJson("/api/v1/auth/providers", {
        skipDisconnectModal: true,
        isMutation: false
    });
    const providers = (res.ok && Array.isArray(res.data?.providers)) ? res.data.providers : [];
    if (els.authTokenDetails) {
        els.authTokenDetails.open = providers.length === 0;
    }
    if (providers.length === 0) {
        containerEl.innerHTML = "";
        containerEl.classList.add("hidden");
        return;
    }
    const returnTo = encodeURIComponent(window.location.pathname + window.location.search);
    containerEl.innerHTML = `<div class="auth-providers-label">Single Sign-On Providers</div>` +
        providers.map(p =>
            `<a class="btn btn-primary auth-provider-btn" href="${escapeHtml(p.loginUrl || `/api/v1/auth/login/${encodeURIComponent(p.id)}`)}?returnTo=${returnTo}">Sign in with ${escapeHtml(p.displayName || p.id)}</a>`
        ).join("");
    containerEl.classList.remove("hidden");
}

export function openAuthModal(message = null) {
    if (!els.authModal) return;
    const s = state.iamStatus || {};
    if (els.authStatusSummary) {
        const algos = Array.isArray(s.algorithms) ? s.algorithms.join(", ") : "HS256/RS256/ES256";
        const roles = Array.isArray(s.roles) ? s.roles.join(", ") : "-";
        const method = s.authMethod ? ` (${s.authMethod})` : "";
        const authLabel = s.authEnabled
            ? (s.providersCount > 0 ? "Yes (Bearer JWT) · SSO enabled" : "Yes (Bearer JWT)")
            : "No (Local Open Mode)";
        els.authStatusSummary.innerHTML = `
            <div class="conn-detail-row"><span class="conn-detail-label">Auth Required</span><span class="conn-detail-val">${authLabel}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Subject</span><span class="conn-detail-val">${escapeHtml((s.subject || (s.authenticated ? "authenticated" : "anonymous")) + method)}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Roles</span><span class="conn-detail-val">${escapeHtml(roles || "-")}</span></div>
            <div class="conn-detail-row"><span class="conn-detail-label">Algorithms</span><span class="conn-detail-val">${escapeHtml(algos)}</span></div>
        `;
    }
    if (els.authTokenDetails) {
        els.authTokenDetails.open = !(s.providersCount > 0);
    }
    if (els.authAdminBtn) {
        const canAdmin = !s.authEnabled || Boolean(s.admin);
        els.authAdminBtn.classList.toggle("hidden", !canAdmin);
    }
    if (els.authTokenInput) {
        els.authTokenInput.value = state.authToken || "";
    }
    if (els.authProvidersBox) {
        void renderAuthProvidersBox(els.authProvidersBox);
    }
    if (els.authModalStatus) {
        if (message) {
            els.authModalStatus.className = "inline-status error";
            els.authModalStatus.textContent = message;
        } else {
            els.authModalStatus.className = "inline-status hidden";
            els.authModalStatus.textContent = "";
        }
    }
    els.authModal.classList.remove("hidden");
}

export function updateStreamPill() {
    if (!els.streamStatusPill) return;
    els.streamStatusPill.classList.remove("live", "paused");
    if (!state.liveStreamEnabled) {
        els.streamStatusPill.textContent = "Stream: Paused";
        els.streamStatusPill.classList.add("paused");
        return;
    }
    const label = state.streamTransport === "ws"
        ? "Live: WS"
        : (state.streamTransport === "sse" ? "Live: SSE" : "Live: Connecting…");
    const suffix = state.streamEventCount > 0 ? ` (${state.streamEventCount})` : "";
    els.streamStatusPill.textContent = `${label}${suffix}`;
    if (state.streamTransport === "ws" || state.streamTransport === "sse") {
        els.streamStatusPill.classList.add("live");
    }
}

export function closeLiveStream() {
    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
        state.streamRefreshTimer = null;
    }
    if (state.wsConn) {
        try {
            state.wsConn.onclose = null;
            state.wsConn.onerror = null;
            state.wsConn.onmessage = null;
            state.wsConn.close();
        } catch {
            // ignore
        }
        state.wsConn = null;
    }
    if (state.sseConn) {
        try {
            state.sseConn.close();
        } catch {
            // ignore
        }
        state.sseConn = null;
    }
}

export function cancelPendingStreamRefresh() {
    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
        state.streamRefreshTimer = null;
    }
}

function showStaleRowBanner(pkKey, deleted) {
    if (!els.banner) return;
    els.banner.className = "banner warn banner-with-action";
    els.banner.innerHTML = "";
    const msg = document.createElement("span");
    msg.textContent = deleted
        ? `Row ${pkKey} was deleted remotely while you have unsaved edits. Commit to resolve or discard and reload.`
        : `Row ${pkKey} was updated remotely while you have unsaved edits. Commit to resolve or reload.`;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "btn-mini banner-action-btn";
    btn.textContent = "Reload";
    btn.addEventListener("click", () => {
        if (!window.confirm("Discard your unsaved edits and reload the latest rows from the server?")) {
            return;
        }
        state.dirtyEdits.clear();
        state.staleRows.clear();
        appActions.updateCommitButton?.();
        void reloadActiveViewRows({ preserveSchema: true, preserveScroll: true });
    });
    els.banner.append(msg, btn);
}

export async function runWithRenameLiveGuard(task) {
    cancelPendingStreamRefresh();
    state.renameInFlight = true;
    try {
        return await task();
    } finally {
        cancelPendingStreamRefresh();
        state.renameInFlight = false;
    }
}

export function handleIncomingStreamEvent(evt) {
    if (!evt || typeof evt !== "object") return;
    const eventType = String(evt.eventType || evt.type || "").toUpperCase();
    if (eventType === "PONG") {
        onHeartbeatPong();
        return;
    }
    if (eventType === "CONNECTED" || eventType === "SUBSCRIBED") {
        return;
    }
    if (eventType === "ROW_EDITING") {
        appActions.handleRowEditingEvent?.(evt);
        return;
    }
    state.streamEventCount += 1;
    updateStreamPill();

    if (connectionState.disconnected || state.unloading || state.renameInFlight) return;
    if (eventType === "CODE_RELOADED" || eventType === "CODE_BUILD_ERROR" || eventType === "CODE_FILE_CHANGED") {
        appActions.handleCodeStreamEvent?.(evt);
        return;
    }
    if (eventType === "PENDING_CHANGES_UPDATED") {
        void refreshPendingChangesBadge();
        return;
    }
    if (eventType === "ROW_UPDATED" || eventType === "ROW_DELETED") {
        controllers.formsController?.handleRemoteRowEvent?.(evt);
    }
    if (eventType === "DATASOURCE_RENAMED") {
        if (state.streamRefreshTimer !== null) {
            window.clearTimeout(state.streamRefreshTimer);
        }
        state.streamRefreshTimer = window.setTimeout(() => {
            state.streamRefreshTimer = null;
            if (!state.renameInFlight) {
                void loadSiteInfo({ autoOpenDefault: false });
            }
        }, 180);
        return;
    }
    const activeDs = getActiveDatasourceId();
    const matchesActiveDs = Boolean(
        activeDs && evt.datasourceId && String(evt.datasourceId).toLowerCase() === activeDs.toLowerCase()
    );
    const isAppEvent =
        eventType === "APP_SAVED" ||
        eventType === "APP_RENAMED" ||
        eventType === "APP_DELETED" ||
        eventType === "APP_DEPLOYED";
    const isReportEvent =
        eventType === "REPORT_SAVED" ||
        eventType === "REPORT_RENAMED" ||
        eventType === "REPORT_DELETED";
    const isUpdateEvent =
        eventType === "UPDATE_SAVED" ||
        eventType === "UPDATE_DELETED" ||
        eventType === "UPDATE_EXECUTED";
    const isSchemaEvent =
        eventType === "SCHEMA_CREATED" ||
        eventType === "SCHEMA_ALTERED" ||
        eventType === "SCHEMA_RENAMED" ||
        eventType === "SCHEMA_DROPPED" ||
        eventType === "SCHEMA_SYNCED" ||
        eventType === "DATASOURCE_REMOVED";
    const shouldRefreshGrid =
        matchesActiveDs ||
        eventType === "TX_COMMITTED" ||
        eventType === "DERIVED_REFRESHED" ||
        (isAppEvent && (state.activeView?.kind === "app-ds" || state.activeView?.kind === "app")) ||
        (isReportEvent && (state.activeView?.kind === "report-ds" || state.activeView?.kind === "report"));
    const shouldRefreshMeta =
        eventType === "ENDPOINTS_UPDATED" ||
        eventType === "GIT_COMMIT" ||
        isAppEvent ||
        isReportEvent ||
        isUpdateEvent ||
        isSchemaEvent;

    if (!shouldRefreshGrid && !shouldRefreshMeta) return;
    if ((eventType === "ROW_UPDATED" || eventType === "ROW_DELETED") && matchesActiveDs && state.dirtyEdits.size > 0 && evt.rowKey != null) {
        const activeTbl = state.activeView?.meta?.name || state.activeView?.table || state.activeView?.id;
        const matchesTable = !evt.tableName || !activeTbl
            || String(evt.tableName).toLowerCase() === String(activeTbl).toLowerCase();
        if (matchesTable) {
            const pkKey = String(evt.rowKey);
            let touchesDirty = false;
            for (const edit of state.dirtyEdits.values()) {
                if (edit && String(edit.pk) === pkKey) {
                    touchesDirty = true;
                    break;
                }
            }
            if (touchesDirty) {
                state.staleRows.set(pkKey, {
                    eventType,
                    serverRow: evt.row || null,
                    detectedAt: Date.now()
                });
                const tr = els.gridBody?.querySelector(`tr[data-pk-key="${CSS.escape(pkKey)}"]`);
                if (tr) {
                    tr.classList.add("row-stale");
                    tr.querySelectorAll("td.dirty").forEach(td => td.classList.add("cell-stale"));
                }
                markRecordViewStaleIfMatching(pkKey);
                showStaleRowBanner(pkKey, eventType === "ROW_DELETED");
            }
        }
    }
    if (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || state.activeLookupDropdown || isTxtEditorDirty() || controllers.formsController.isRuntimeDirty()) return;

    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
    }
    state.streamRefreshTimer = window.setTimeout(() => {
        state.streamRefreshTimer = null;
        void runDebouncedStreamRefresh(shouldRefreshMeta, shouldRefreshGrid);
    }, 180);
}

async function runDebouncedStreamRefresh(shouldRefreshMeta, shouldRefreshGrid) {
    if (state.renameInFlight || connectionState.disconnected || state.unloading) return;
    if (shouldRefreshMeta) {
        await loadSiteInfo({ autoOpenDefault: false });
        if (state.renameInFlight || connectionState.disconnected || state.unloading) return;
    }
    if (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || state.activeLookupDropdown || isTxtEditorDirty() || controllers.formsController.isRuntimeDirty()) {
        return;
    }
    if (shouldRefreshGrid && state.activeView) {
        if (state.activeView.kind === "erd") {
            if (!shouldRefreshMeta) {
                await appActions.refreshActiveErdView?.({ preserveView: true });
            }
        } else {
            await reloadActiveViewRows({ preserveSchema: true, skipIfEditing: true, preserveScroll: true });
        }
    }
}

export function connectSseFallback() {
    if (state.unloading || !state.liveStreamEnabled || connectionState.disconnected) return;
    closeLiveStream();
    if (typeof EventSource === "undefined") return;
    const params = new URLSearchParams();
    if (state.authToken) params.set("token", state.authToken);
    params.set("clientId", getFrontendClientId());
    const es = new EventSource(dsUrl(`/stream/events?${params.toString()}`));
    state.sseConn = es;
    es.onopen = () => {
        state.streamTransport = "sse";
        updateStreamPill();
    };
    const onMsg = (e) => {
        if (!e?.data) return;
        try {
            handleIncomingStreamEvent(JSON.parse(e.data));
        } catch {
            // ignore keepalive/non-json frames
        }
    };
    es.onmessage = onMsg;
    es.addEventListener("ROW_INSERTED", onMsg);
    es.addEventListener("ROW_UPDATED", onMsg);
    es.addEventListener("ROW_DELETED", onMsg);
    es.addEventListener("ROW_EDITING", onMsg);
    es.addEventListener("TX_COMMITTED", onMsg);
    es.addEventListener("DERIVED_REFRESHED", onMsg);
    es.addEventListener("UPDATE_SAVED", onMsg);
    es.addEventListener("UPDATE_DELETED", onMsg);
    es.addEventListener("UPDATE_EXECUTED", onMsg);
    es.addEventListener("DATASOURCE_RENAMED", onMsg);
    es.addEventListener("ENDPOINTS_UPDATED", onMsg);
    es.addEventListener("GIT_COMMIT", onMsg);
    es.addEventListener("APP_SAVED", onMsg);
    es.addEventListener("APP_RENAMED", onMsg);
    es.addEventListener("APP_DELETED", onMsg);
    es.addEventListener("APP_DEPLOYED", onMsg);
    es.addEventListener("REPORT_SAVED", onMsg);
    es.addEventListener("REPORT_RENAMED", onMsg);
    es.addEventListener("REPORT_DELETED", onMsg);
    es.addEventListener("SCHEMA_CREATED", onMsg);
    es.addEventListener("SCHEMA_ALTERED", onMsg);
    es.addEventListener("SCHEMA_RENAMED", onMsg);
    es.addEventListener("SCHEMA_DROPPED", onMsg);
    es.addEventListener("SCHEMA_SYNCED", onMsg);
    es.addEventListener("DATASOURCE_REMOVED", onMsg);
    es.addEventListener("CODE_RELOADED", onMsg);
    es.addEventListener("CODE_BUILD_ERROR", onMsg);
    es.addEventListener("CODE_FILE_CHANGED", onMsg);
    es.onerror = () => {
        if (state.unloading || connectionState.disconnected) {
            closeLiveStream();
        }
    };
}

export function connectLiveStream() {
    if (state.unloading || !state.liveStreamEnabled) {
        closeLiveStream();
        state.streamTransport = "paused";
        updateStreamPill();
        return;
    }
    if (state.iamStatus?.authEnabled && !state.iamStatus?.authenticated && !state.authToken) {
        closeLiveStream();
        state.streamTransport = "paused";
        updateStreamPill();
        return;
    }
    closeLiveStream();
    state.streamTransport = "connecting";
    updateStreamPill();

    if (typeof WebSocket === "undefined") {
        connectSseFallback();
        return;
    }

    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const params = new URLSearchParams();
    if (state.authToken) params.set("token", state.authToken);
    params.set("clientId", getFrontendClientId());
    const wsUrl = `${proto}//${window.location.host}${dsUrl(`/ws/grid?${params.toString()}`)}`;
    let openedOnce = false;
    try {
        const ws = new WebSocket(wsUrl);
        state.wsConn = ws;
        ws.onopen = () => {
            openedOnce = true;
            clearWsCloseProbeTimer();
            clearPendingWsPong();
            heartbeatState.lastOkAt = Date.now();
            heartbeatState.lastMode = "ws";
            state.streamTransport = "ws";
            updateStreamPill();
            updateSiteBadgeConnectionState();
            try {
                ws.send(JSON.stringify({ type: "subscribe", datasourceId: "*" }));
            } catch {
                // ignore
            }
            appActions.syncLocalGridEditingState?.({ force: true });
            void appActions.refreshActiveGridEditingSnapshot?.();
            controllers.formsController?.syncLocalFormEditingState?.({ force: true });
        };
        ws.onmessage = (e) => {
            if (typeof e.data !== "string") return;
            try {
                handleIncomingStreamEvent(JSON.parse(e.data));
            } catch {
                // ignore non-json frames
            }
        };
        ws.onclose = () => {
            if (state.wsConn === ws) state.wsConn = null;
            clearPendingWsPong();
            if (state.unloading || !state.liveStreamEnabled || connectionState.disconnected) return;
            if (!openedOnce) {
                connectSseFallback();
            } else {
                clearWsCloseProbeTimer();
                heartbeatState.wsCloseProbeTimerId = window.setTimeout(() => {
                    heartbeatState.wsCloseProbeTimerId = null;
                    void (async () => {
                        const ok = await verifyHttpHeartbeatAndReport("WebSocket connection closed and server did not respond");
                        if (ok && state.liveStreamEnabled && !connectionState.disconnected && !state.wsConn) {
                            connectLiveStream();
                        }
                    })();
                }, WS_CLOSE_PROBE_DELAY_MS);
            }
        };
        ws.onerror = () => {
            // handled cleanly via onclose fallback without noisy errors
        };
    } catch {
        connectSseFallback();
    }
}

export async function openLogicModal() {
    if (!els.logicModal) return;
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status hidden";
        els.logicModalStatus.textContent = "";
    }
    openWorkspacePanel(els.logicModal);
    await refreshLogicModalData();
}

export async function refreshLogicModalData() {
    const [pluginsRes, workersRes] = await Promise.all([
        apiJson("/api/v1/logic/plugins", { skipDisconnectModal: true, isMutation: false }),
        apiJson("/api/v1/logic/workers", { skipDisconnectModal: true, isMutation: false })
    ]);
    if (els.logicPluginsList) {
        els.logicPluginsList.innerHTML = "";
        const descriptors = pluginsRes.data?.pluginDescriptors
            || (pluginsRes.data?.plugins || []).map(p => ({ pluginName: p, runtime: "jvm-inprocess" }));
        if (descriptors.length === 0) {
            els.logicPluginsList.innerHTML = `<div class="nav-empty">No plugins loaded yet</div>`;
        } else {
            for (const d of descriptors) {
                const row = document.createElement("div");
                row.className = "ws-card";
                row.innerHTML = `
                    <div class="ws-card-info">
                        <div class="ws-card-title">${escapeHtml(d.pluginName)}</div>
                    </div>
                    <div class="ws-card-actions"><span class="ds-badge">${escapeHtml(d.runtime || "jvm")}</span></div>
                `;
                els.logicPluginsList.appendChild(row);
            }
        }
    }
    if (els.logicWorkersList) {
        els.logicWorkersList.innerHTML = "";
        const workers = workersRes.data?.workers || [];
        if (workers.length === 0) {
            els.logicWorkersList.innerHTML = `<div class="nav-empty">No external container/multi-language workers registered</div>`;
        } else {
            for (const w of workers) {
                const row = document.createElement("div");
                row.className = "ws-card";
                const loadedCount = Array.isArray(w.loadedArtifacts) ? w.loadedArtifacts.length : 0;
                row.innerHTML = `
                    <div class="ws-card-info">
                        <div class="ws-card-title">${escapeHtml(w.id)} <span class="ds-badge">${escapeHtml(w.runtime)}</span></div>
                        <div class="ws-card-meta">${escapeHtml(w.baseUrl)} · ${loadedCount} artifact(s) loaded</div>
                    </div>
                `;
                const delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "btn-icon danger";
                delBtn.textContent = "×";
                delBtn.title = `Remove worker ${w.id}`;
                delBtn.addEventListener("click", async () => {
                    if (!confirmDestructiveAction(`Remove worker '${w.id}' (${w.baseUrl})?`)) {
                        return;
                    }
                    await apiJson(`/api/v1/logic/workers/${encodeURIComponent(w.id)}`, { method: "DELETE" });
                    await refreshLogicModalData();
                    await loadSiteInfo();
                });
                const actions = document.createElement("div");
                actions.className = "ws-card-actions";
                actions.appendChild(delBtn);
                row.appendChild(actions);
                els.logicWorkersList.appendChild(row);
            }
        }
    }
    if (els.artifactGitRepo && (state.siteInfo?.gitRepos || []).length > 0 && !els.artifactGitRepo.value.trim()) {
        const firstRepo = state.siteInfo.gitRepos[0];
        els.artifactGitRepo.value = typeof firstRepo === "string" ? firstRepo : (firstRepo?.name || "");
    }
}

export async function registerWorkerFromUi() {
    const runtime = els.workerRegRuntime?.value || "jvm-container";
    const id = els.workerRegId?.value?.trim() || null;
    const baseUrl = els.workerRegUrl?.value?.trim();
    if (!baseUrl) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = "Worker Base URL is required";
        }
        return;
    }
    const res = await apiJson("/api/v1/logic/workers", {
        method: "POST",
        body: JSON.stringify({ id, runtime, baseUrl })
    });
    if (!res.ok) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = res.data?.error || `Failed (${res.status})`;
        }
        return;
    }
    if (els.workerRegId) els.workerRegId.value = "";
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status ok";
        els.logicModalStatus.textContent = `Registered ${res.data.runtime} worker ${res.data.id}`;
    }
    await refreshLogicModalData();
    await loadSiteInfo();
}

export async function buildArtifactFromUi() {
    const firstRepo = state.siteInfo?.gitRepos?.[0];
    const defaultRepo = typeof firstRepo === "string" ? firstRepo : (firstRepo?.name || "");
    const gitRepo = els.artifactGitRepo?.value?.trim() || defaultRepo;
    if (!gitRepo) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = "Git repository name is required.";
        }
        return;
    }
    const commitHash = els.artifactGitRef?.value?.trim() || "HEAD";
    const runtime = els.artifactRuntime?.value || "jvm-inprocess";
    const res = await apiJson("/api/v1/logic/artifacts/build", {
        method: "POST",
        body: JSON.stringify({ gitRepo, commitHash, runtime, loadWorkers: true })
    });
    if (!res.ok) {
        if (els.logicModalStatus) {
            els.logicModalStatus.className = "inline-status error";
            els.logicModalStatus.textContent = res.data?.error || `Build failed (${res.status})`;
        }
        return;
    }
    const built = res.data?.artifact || {};
    if (els.logicModalStatus) {
        els.logicModalStatus.className = "inline-status ok";
        els.logicModalStatus.textContent =
            `Built ${built.artifactKey || gitRepo} (${built.sourceKind || "artifact"}): plugins=[${(built.pluginNames || []).join(", ")}]`;
    }
    await refreshLogicModalData();
    await loadSiteInfo();
}

export async function removeLogicHook(hookId) {
    if (!hookId) return false;
    const hook = (state.siteInfo?.hooks || []).find(
        h => String(h.hookId || "").toLowerCase() === String(hookId).toLowerCase()
    ) || (state.activeView?.kind === "hook" && String(state.activeView.id || "").toLowerCase() === String(hookId).toLowerCase()
        ? state.activeView.meta
        : null);
    const label = hook?.pluginName || hookId;
    const target = hook
        ? `${hook.datasourceId || ""}.${hook.tableName || ""}${hook.columnName ? "." + hook.columnName : ""}`
        : "";
    const prompt = target
        ? `Remove hook '${label}' (${hookId}) from ${target}?`
        : `Remove hook '${label}' (${hookId})?`;
    if (!confirmDestructiveAction(prompt)) {
        return false;
    }
    const res = await apiJson(`/api/v1/logic/hooks/${encodeURIComponent(hookId)}`, {
        method: "DELETE",
        actionLabel: `Remove hook ${label}`,
        isMutation: true
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return false;
    }
    if (state.activeView?.kind === "hook" && String(state.activeView.id || "").toLowerCase() === String(hookId).toLowerCase()) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Removed hook '${label}' (${hookId}).`);
    return true;
}

export function wireIamStreamLogicEvents() {
    // IAM auth, live stream toggle & logic modal events
    if (els.authStatusBtn) {
        els.authStatusBtn.addEventListener("click", async () => {
            await refreshIamStatus();
            openAuthModal();
        });
    }
    if (els.authModalClose) {
        els.authModalClose.addEventListener("click", () => els.authModal.classList.add("hidden"));
    }
    if (els.authSaveBtn) {
        els.authSaveBtn.addEventListener("click", async () => {
            const tok = (els.authTokenInput?.value || "").trim();
            state.authToken = tok;
            writeStorage("datasheet.authToken", tok);
            const status = await refreshIamStatus();
            if (status?.authEnabled && !status?.authenticated) {
                if (els.authModalStatus) {
                    els.authModalStatus.className = "inline-status error";
                    els.authModalStatus.textContent = "Token was rejected or missing.";
                }
                return;
            }
            els.authModal.classList.add("hidden");
            stopAuthKeepaliveLoop();
            await loadSiteInfo();
            connectLiveStream();
            startHeartbeatLoop();
        });
    }
    if (els.authAdminBtn) {
        els.authAdminBtn.addEventListener("click", () => {
            els.authModal?.classList.add("hidden");
            appActions.openIamAdminModal?.("providers");
        });
    }
    if (els.authSignoutBtn) {
        els.authSignoutBtn.addEventListener("click", async () => {
            const logoutRes = await apiJson("/api/v1/auth/logout", {
                method: "POST",
                skipDisconnectModal: true
            });
            state.authToken = "";
            writeStorage("datasheet.authToken", "");
            if (els.authTokenInput) els.authTokenInput.value = "";
            closeLiveStream();
            state.streamTransport = "paused";
            updateStreamPill();
            els.authModal.classList.add("hidden");
            if (logoutRes.ok && logoutRes.data?.endSessionUrl) {
                window.location.assign(logoutRes.data.endSessionUrl);
                return;
            }
            await refreshIamStatus();
            await loadSiteInfo();
        });
    }
    if (els.streamStatusPill) {
        els.streamStatusPill.addEventListener("click", () => {
            state.liveStreamEnabled = !state.liveStreamEnabled;
            writeStorage("datasheet.liveStream", String(state.liveStreamEnabled));
            connectLiveStream();
        });
    }
    if (els.logicRuntimeBtn) {
        els.logicRuntimeBtn.addEventListener("click", () => void openLogicModal());
    }
    if (els.logicModalClose) {
        els.logicModalClose.addEventListener("click", () => closeWorkspacePanel(els.logicModal));
    }
    if (els.logicRefreshBtn) {
        els.logicRefreshBtn.addEventListener("click", () => void refreshLogicModalData());
    }
    if (els.workerRegSubmit) {
        els.workerRegSubmit.addEventListener("click", () => void registerWorkerFromUi());
    }
    if (els.artifactBuildSubmit) {
        els.artifactBuildSubmit.addEventListener("click", () => void buildArtifactFromUi());
    }
}
