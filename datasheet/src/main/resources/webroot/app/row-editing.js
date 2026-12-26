import { controllers } from "./controllers.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { apiJson } from "./api.js";
import { getFrontendClientId } from "./connection.js";
import { buildEditingMapFromPayload, formatEditorsSummary } from "../shared/row-editing-utils.js";
import { applyRecordViewRemoteEditingIndicators } from "./record-view.js";

let lastSentEditingSig = "";

/**
 * Resolves the canonical `(datasourceId, tableName)` for the active grid view,
 * or `null` when viewing a non-table panel (form, report, ERD, etc.).
 * @returns {{datasourceId: string, tableName: string}|null}
 */
export function resolveCanonicalActiveTableTarget(view = state.activeView) {
    if (!view || !view.kind) return null;
    const { kind, id, table, meta } = view;
    if (kind === "sql" && id && table) {
        return { datasourceId: id, tableName: table };
    }
    if (kind === "derived" && (table || id)) {
        return { datasourceId: "views", tableName: table || id };
    }
    if (kind === "rest" && id && (meta?.name || table)) {
        const bare = String(id).toLowerCase().startsWith("rest:") ? String(id) : `rest:${id}`;
        return { datasourceId: bare, tableName: meta?.name || table };
    }
    if (kind === "ds" && id && table) {
        const bare = String(id).toLowerCase().startsWith("ds:") ? String(id) : `ds:${id}`;
        return { datasourceId: bare, tableName: table };
    }
    if (kind === "prog" && id && table) {
        const bare = String(id).toLowerCase().startsWith("prog:") ? String(id) : `prog:${id}`;
        return { datasourceId: bare, tableName: table };
    }
    if (kind === "file" && id && table) {
        const bare = String(id).toLowerCase().startsWith("file:") ? String(id) : `file:${id}`;
        return { datasourceId: bare, tableName: table };
    }
    if (kind === "endpoints") {
        return { datasourceId: "site:system", tableName: "Endpoints" };
    }
    if (kind === "system" && table) {
        return { datasourceId: "site:system", tableName: table };
    }
    if (kind === "form-ds" && id && table) {
        return { datasourceId: id, tableName: table };
    }
    if (kind === "app-ds" && id && table) {
        return { datasourceId: id, tableName: table };
    }
    if (kind === "report-ds" && id && table) {
        return { datasourceId: id, tableName: table };
    }
    return null;
}

function sendEditingPayload(datasourceId, tableName, rowKeys, surface = "grid") {
    const clientId = getFrontendClientId();
    const payload = {
        type: "editing",
        clientId,
        datasourceId: datasourceId || null,
        tableName: tableName || null,
        rowKeys: Array.isArray(rowKeys) ? rowKeys : [],
        surface
    };
    if (state.wsConn && state.wsConn.readyState === WebSocket.OPEN) {
        try {
            state.wsConn.send(JSON.stringify(payload));
            return;
        } catch {
            // Fall through to HTTP fallback
        }
    }
    if (state.unloading) {
        return;
    }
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
        isMutation: false
    });
}

export function sendExternalEditingState(datasourceId, tableName, rowKeys, surface = "form") {
    sendEditingPayload(datasourceId, tableName, rowKeys, surface);
}

export function syncLocalGridEditingState({ force = false } = {}) {
    if (state.activeView?.kind === "form") {
        return;
    }
    controllers.formsController?.clearLocalFormEditingState?.();
    const target = resolveCanonicalActiveTableTarget();
    const keysSet = new Set();
    if (target) {
        for (const edit of state.dirtyEdits.values()) {
            if (edit && edit.pk != null) {
                keysSet.add(String(edit.pk));
            }
        }
    }
    const rowKeys = Array.from(keysSet).sort();
    const sig = rowKeys.length > 0 && target
        ? `${target.datasourceId.toLowerCase()}::${target.tableName.toLowerCase()}::${rowKeys.join("\u001f")}`
        : "";
    if (!force && sig === lastSentEditingSig) {
        return;
    }
    lastSentEditingSig = sig;
    if (!target || rowKeys.length === 0) {
        sendEditingPayload(null, null, [], "grid");
        return;
    }
    sendEditingPayload(target.datasourceId, target.tableName, rowKeys, "grid");
}

export async function fetchTableEditingSnapshot(datasourceId, tableName) {
    if (!datasourceId || !tableName) {
        return null;
    }
    const qs = new URLSearchParams({
        datasourceId: String(datasourceId),
        tableName: String(tableName)
    });
    const res = await apiJson(`/stream/editing?${qs.toString()}`, {
        skipDisconnectModal: true,
        isMutation: false
    });
    if (!res.ok || !res.data) {
        return null;
    }
    return res.data;
}

export async function refreshActiveGridEditingSnapshot() {
    const target = resolveCanonicalActiveTableTarget();
    if (!target) {
        state.remoteRowEditors = new Map();
        applyRemoteEditingIndicatorsToDom();
        return;
    }
    const snap = await fetchTableEditingSnapshot(target.datasourceId, target.tableName);
    const current = resolveCanonicalActiveTableTarget();
    if (!current
            || current.datasourceId.toLowerCase() !== target.datasourceId.toLowerCase()
            || current.tableName.toLowerCase() !== target.tableName.toLowerCase()) {
        return;
    }
    state.remoteRowEditors = buildEditingMapFromPayload(snap?.editingRows, getFrontendClientId());
    applyRemoteEditingIndicatorsToDom();
}

export function handleRowEditingEvent(evt) {
    if (!evt || typeof evt !== "object") {
        return;
    }
    const activeDsId = state.currentDatasheetId || state.siteInfo?.datasheet?.id || state.siteInfo?.datasheetId || "default";
    const evtDatasheetId = evt.row?.datasheetId;
    if (evtDatasheetId && String(evtDatasheetId).toLowerCase() !== String(activeDsId).toLowerCase()) {
        return;
    }
    controllers.formsController?.handleRowEditingEvent?.(evt);

    const target = resolveCanonicalActiveTableTarget();
    if (!target) {
        return;
    }
    if (!evt.datasourceId || !evt.tableName) {
        return;
    }
    if (String(evt.datasourceId).toLowerCase() !== target.datasourceId.toLowerCase()
            || String(evt.tableName).toLowerCase() !== target.tableName.toLowerCase()) {
        return;
    }
    state.remoteRowEditors = buildEditingMapFromPayload(evt.row?.editingRows, getFrontendClientId());
    applyRemoteEditingIndicatorsToDom();
}

export function applyRemoteEditingIndicatorsToDom() {
    const editorsMap = state.remoteRowEditors instanceof Map ? state.remoteRowEditors : new Map();
    const selfId = getFrontendClientId();

    if (els.gridBody) {
        els.gridBody.querySelectorAll("tr[data-pk-key]").forEach(tr => {
            const pkKey = tr.dataset.pkKey;
            const editors = pkKey != null ? editorsMap.get(String(pkKey)) : null;
            const summary = editors ? formatEditorsSummary(editors, selfId) : "";
            const gutterTd = tr.querySelector("td.row-gutter-td");
            const existingDot = gutterTd ? gutterTd.querySelector(".row-editing-dot") : null;
            if (summary) {
                tr.classList.add("row-remote-editing");
                tr.dataset.remoteEditors = summary;
                if (gutterTd) {
                    const label = `Unsaved edits by ${summary}`;
                    if (!existingDot) {
                        const dot = document.createElement("span");
                        dot.className = "row-editing-dot";
                        dot.title = label;
                        dot.setAttribute("aria-label", label);
                        gutterTd.appendChild(dot);
                    } else {
                        existingDot.title = label;
                        existingDot.setAttribute("aria-label", label);
                    }
                }
            } else {
                tr.classList.remove("row-remote-editing");
                delete tr.dataset.remoteEditors;
                if (existingDot) {
                    existingDot.remove();
                }
            }
        });
    }

    applyRecordViewRemoteEditingIndicators(editorsMap, selfId);

    if (els.gridEditingPill) {
        if (editorsMap.size === 0) {
            els.gridEditingPill.classList.add("hidden");
            els.gridEditingPill.textContent = "";
            els.gridEditingPill.title = "";
        } else {
            const allEditors = [];
            for (const list of editorsMap.values()) {
                for (const e of list) {
                    allEditors.push(e);
                }
            }
            const summary = formatEditorsSummary(allEditors, selfId);
            const rowCount = editorsMap.size;
            const rowWord = rowCount === 1 ? "1 row" : `${rowCount} rows`;
            els.gridEditingPill.textContent = `Editing: ${summary} (${rowWord})`;
            els.gridEditingPill.title = `Active unsaved edits on rows: ${Array.from(editorsMap.keys()).join(", ")}`;
            els.gridEditingPill.classList.remove("hidden");
        }
    }
}
