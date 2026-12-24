import { apiJson } from "./api.js";
import { state } from "./state.js";

const LAST_VIEW_STORAGE_KEY = "datasheet.lastDisplayedViews";
const MAX_STORED_SCOPES = 50;
const MAX_VIEW_PARAMS = 64;

export const ALLOWED_LAST_VIEW_KINDS = new Set([
    "sql", "sql-proc", "derived", "update", "rest", "rest-ops", "ds", "prog", "file", "git",
    "exposed", "endpoints", "system", "form", "form-ds", "app", "app-ds",
    "report", "report-ds", "hook", "erd"
]);

/** @type {Map<string, string>} */
const lastRecordedSignatureByScope = new Map();
let lastIssuedTimestamp = 0;

function nextTimestamp() {
    const now = Date.now();
    lastIssuedTimestamp = now > lastIssuedTimestamp ? now : lastIssuedTimestamp + 1;
    return lastIssuedTimestamp;
}

export function normalizeLastViewDescriptor(raw) {
    if (!raw || typeof raw !== "object") return null;
    const kind = typeof raw.kind === "string" ? raw.kind.trim().toLowerCase() : "";
    if (!ALLOWED_LAST_VIEW_KINDS.has(kind)) return null;

    let id = typeof raw.id === "string" ? raw.id.trim() : "";
    let table = typeof raw.table === "string" ? raw.table.trim() : "";
    if (kind === "endpoints") {
        id = id || "cell:system";
        table = table || "Endpoints";
    } else if (!id) {
        return null;
    }

    /** @type {any} */
    const out = { kind, id };
    if (table) {
        out.table = table;
    }
    if (kind === "file" && raw.txtViewMode) {
        const mode = String(raw.txtViewMode).trim().toUpperCase();
        if (mode === "ROWS" || mode === "TEXT") {
            out.txtViewMode = mode;
        }
    }
    if ((kind === "derived" || kind === "update") && raw.viewParams && typeof raw.viewParams === "object" && !Array.isArray(raw.viewParams)) {
        const keys = Object.keys(raw.viewParams)
            .map(k => String(k || "").trim())
            .filter(Boolean)
            .sort();
        /** @type {Record<string, string>} */
        const cleanParams = {};
        let count = 0;
        for (const k of keys) {
            const rawVal = raw.viewParams[k];
            const strVal = rawVal == null ? "" : String(rawVal).trim();
            if (!strVal) continue;
            cleanParams[k] = strVal;
            count += 1;
            if (count >= MAX_VIEW_PARAMS) break;
        }
        if (count > 0) {
            out.viewParams = cleanParams;
        }
    }
    return out;
}

export function buildLastViewDescriptor(activeView = state.activeView) {
    if (!activeView) return null;
    /** @type {any} */
    const raw = {
        kind: activeView.kind,
        id: activeView.id,
        table: activeView.table
    };
    if (activeView.kind === "file" && activeView.txtViewMode) {
        raw.txtViewMode = activeView.txtViewMode;
    }
    if (activeView.kind === "derived" && activeView.id && state.viewParamValues?.[activeView.id]) {
        raw.viewParams = state.viewParamValues[activeView.id];
    }
    if (activeView.kind === "update" && activeView.id && state.updateParamValues?.[activeView.id]) {
        raw.viewParams = state.updateParamValues[activeView.id];
    }
    return normalizeLastViewDescriptor(raw);
}

export function descriptorSignature(descriptor) {
    if (!descriptor) return "__NULL__";
    return JSON.stringify(descriptor);
}

export function lastViewScopeKey(cellInfo = state.cellInfo) {
    const cellKey = cellInfo?.cellDataDir || cellInfo?.cellId || "local";
    const wsId = cellInfo?.datasheet?.id || cellInfo?.datasheetId || state.currentDatasheetId || "default";
    const subject = cellInfo?.iam?.authEnabled
        ? (cellInfo?.iam?.subject || "anonymous")
        : "local-admin";
    return `${cellKey}::${wsId}::${subject}`;
}

export function readLastViewMap() {
    try {
        const raw = window.localStorage.getItem(LAST_VIEW_STORAGE_KEY);
        if (!raw) return {};
        const parsed = JSON.parse(raw);
        return (parsed && typeof parsed === "object" && !Array.isArray(parsed)) ? parsed : {};
    } catch {
        return {};
    }
}

export function writeLastViewMap(map) {
    try {
        const entries = Object.entries(map || {});
        if (entries.length > MAX_STORED_SCOPES) {
            entries.sort((a, b) => (Number(b[1]?.updatedAt) || 0) - (Number(a[1]?.updatedAt) || 0));
            const pruned = Object.fromEntries(entries.slice(0, MAX_STORED_SCOPES));
            window.localStorage.setItem(LAST_VIEW_STORAGE_KEY, JSON.stringify(pruned));
            return;
        }
        window.localStorage.setItem(LAST_VIEW_STORAGE_KEY, JSON.stringify(map || {}));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

function writeLocalLastViewEntry(scopeKey, descriptor, updatedAt) {
    const map = readLastViewMap();
    map[scopeKey] = {
        view: descriptor || null,
        updatedAt: Number(updatedAt) || nextTimestamp()
    };
    writeLastViewMap(map);
}

function parseEntry(rawEntry) {
    if (!rawEntry || typeof rawEntry !== "object") {
        return { valid: false, descriptor: null, updatedAt: 0 };
    }
    const updatedAt = Number(rawEntry.updatedAt) || 0;
    if (rawEntry.view === null || (rawEntry.view === undefined && updatedAt > 0)) {
        return { valid: true, descriptor: null, updatedAt };
    }
    const descriptor = normalizeLastViewDescriptor(rawEntry.view);
    if (!descriptor) {
        return { valid: false, descriptor: null, updatedAt: 0 };
    }
    return { valid: true, descriptor, updatedAt };
}

export function resolveLastViewCandidate(cellInfo = state.cellInfo) {
    const scopeKey = lastViewScopeKey(cellInfo);
    const localMap = readLastViewMap();
    const localParsed = parseEntry(localMap[scopeKey]);
    const serverParsed = parseEntry(cellInfo?.datasheet?.lastDisplayedView);

    let chosen = null;
    let fromServer = false;
    if (localParsed.valid && serverParsed.valid) {
        if (localParsed.updatedAt >= serverParsed.updatedAt) {
            chosen = localParsed;
            fromServer = false;
        } else {
            chosen = serverParsed;
            fromServer = true;
        }
    } else if (localParsed.valid) {
        chosen = localParsed;
        fromServer = false;
    } else if (serverParsed.valid) {
        chosen = serverParsed;
        fromServer = true;
    }

    if (!chosen) {
        return {
            descriptor: null,
            updatedAt: 0,
            fromServer: false,
            serverMatches: true
        };
    }

    const serverMatches = Boolean(
        serverParsed.valid
        && descriptorSignature(chosen.descriptor) === descriptorSignature(serverParsed.descriptor)
    );
    return {
        descriptor: chosen.descriptor,
        updatedAt: chosen.updatedAt,
        fromServer,
        serverMatches
    };
}

export function warmLocalLastView(cellInfo, descriptor, updatedAt) {
    if (!cellInfo) return;
    const scopeKey = lastViewScopeKey(cellInfo);
    writeLocalLastViewEntry(scopeKey, descriptor, updatedAt);
}

export function markLastViewAsSynced(cellInfo, descriptor) {
    if (!cellInfo) return;
    const scopeKey = lastViewScopeKey(cellInfo);
    lastRecordedSignatureByScope.set(scopeKey, descriptorSignature(descriptor));
}

export function resetLastViewSyncCache(cellInfo = state.cellInfo) {
    if (!cellInfo) return;
    lastRecordedSignatureByScope.delete(lastViewScopeKey(cellInfo));
}

export function recordLastDisplayedView(activeView = state.activeView, { syncServer = true } = {}) {
    if (!state.cellInfo) return;
    const descriptor = buildLastViewDescriptor(activeView);
    if (!descriptor) return;

    const scopeKey = lastViewScopeKey(state.cellInfo);
    const sig = descriptorSignature(descriptor);
    if (lastRecordedSignatureByScope.get(scopeKey) === sig) {
        return;
    }
    lastRecordedSignatureByScope.set(scopeKey, sig);

    const updatedAt = nextTimestamp();
    writeLocalLastViewEntry(scopeKey, descriptor, updatedAt);

    if (syncServer && !state.unloading) {
        const dsId = state.cellInfo.datasheet?.id || state.cellInfo.datasheetId || state.currentDatasheetId || "default";
        void apiJson(`/api/v1/datasheets/${encodeURIComponent(dsId)}/last-view`, {
            method: "PUT",
            body: JSON.stringify({ view: descriptor, updatedAt }),
            keepalive: true,
            skipDisconnectModal: true,
            isMutation: false
        });
    }
}

export function clearLastDisplayedView({ syncServer = true } = {}) {
    if (!state.cellInfo) return;
    const scopeKey = lastViewScopeKey(state.cellInfo);
    lastRecordedSignatureByScope.set(scopeKey, "__NULL__");

    const updatedAt = nextTimestamp();
    writeLocalLastViewEntry(scopeKey, null, updatedAt);

    if (syncServer && !state.unloading) {
        const dsId = state.cellInfo.datasheet?.id || state.cellInfo.datasheetId || state.currentDatasheetId || "default";
        void apiJson(`/api/v1/datasheets/${encodeURIComponent(dsId)}/last-view`, {
            method: "PUT",
            body: JSON.stringify({ clear: true, updatedAt }),
            keepalive: true,
            skipDisconnectModal: true,
            isMutation: false
        });
    }
}
