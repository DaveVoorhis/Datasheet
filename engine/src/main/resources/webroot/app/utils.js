import { actions as appActions } from "./actions.js";
import { els } from "./dom.js";
import { connectionState, state } from "./state.js";

export function getActiveBindableTarget() {
    if (!state.activeView) return null;
    const { kind, id, table } = state.activeView;
    if (kind === "sql" && id && table) return { datasourceId: id, tableName: table };
    if (kind === "rest" && id && table) return { datasourceId: `rest:${id}`, tableName: table };
    if (kind === "ds" && id && table) return { datasourceId: `ds:${id}`, tableName: table };
    if (kind === "prog" && id && table) return { datasourceId: `prog:${id}`, tableName: table };
    if (kind === "file" && id && table) return { datasourceId: `file:${id}`, tableName: table };
    if (kind === "derived" && (table || id)) return { datasourceId: "views", tableName: table || id };
    return null;
}

export function isTextCellModalOpen() {
    return Boolean(els.textCellModal && !els.textCellModal.classList.contains("hidden"));
}

export function escapeHtml(text) {
    return String(text ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

export function formatClockTime(date = new Date()) {
    return date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

export function isConnectionModalOpen() {
    return Boolean(els.connectionModal && !els.connectionModal.classList.contains("hidden"));
}

export function showBanner(type, text) {
    els.banner.className = `banner ${type}`;
    els.banner.textContent = text;
}

export function showDisconnectedBanner(reason = null) {
    if (!els.banner) return;
    els.banner.className = "banner error banner-with-action";
    els.banner.innerHTML = "";
    const msg = document.createElement("span");
    const suffix = reason ? ` (${reason})` : "";
    msg.textContent = `Disconnected from Cell Engine${suffix}. Server interactions are unavailable until connection is restored.`;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "btn-mini banner-action-btn";
    btn.textContent = "Reconnect";
    btn.addEventListener("click", () => {
        appActions.renderConnectionModal();
        appActions.openConnectionModal();
        void appActions.retryConnection();
    });
    els.banner.append(msg, btn);
}

export function clearBanner() {
    if (connectionState.disconnected) {
        showDisconnectedBanner(connectionState.lastError?.reason || null);
        return;
    }
    els.banner.className = "banner hidden";
    els.banner.textContent = "";
}

export function confirmDestructiveAction(message) {
    return window.confirm(message);
}

export function generateUuidV4() {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
        return crypto.randomUUID().toLowerCase();
    }
    if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
        const bytes = new Uint8Array(16);
        crypto.getRandomValues(bytes);
        bytes[6] = (bytes[6] & 0x0f) | 0x40;
        bytes[8] = (bytes[8] & 0x3f) | 0x80;
        const hex = Array.from(bytes, b => b.toString(16).padStart(2, "0"));
        return `${hex.slice(0, 4).join("")}-${hex.slice(4, 6).join("")}-${hex.slice(6, 8).join("")}-${hex.slice(8, 10).join("")}-${hex.slice(10, 16).join("")}`;
    }
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, c => {
        const r = (Math.random() * 16) | 0;
        const v = c === "x" ? r : ((r & 0x3) | 0x8);
        return v.toString(16);
    });
}

export function formatApiErrorMessage(data, fallbackStatus = "") {
    if (!data || typeof data !== "object") {
        return fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed";
    }
    const base = data.error || (fallbackStatus ? `Request failed (${fallbackStatus})` : "Request failed");
    if (data.code === "DATASOURCE_RENAMED" && data.advice && !String(base).includes(data.advice)) {
        return `${base} — ${data.advice}`;
    }
    return base;
}

export function migrateDatasourceViewStateKeys(kinds, oldId, newId) {
    const wsId = state.cellInfo?.activeDatasheet?.id || "default";
    for (const k of kinds) {
        const prefix = `${wsId}::${k}:${oldId}:`;
        for (const key of Object.keys(state.viewStates || {})) {
            if (key.startsWith(prefix)) {
                const suffix = key.slice(prefix.length);
                const targetTable = (k === "derived" && suffix === oldId) ? newId : suffix;
                state.viewStates[`${wsId}::${k}:${newId}:${targetTable}`] = state.viewStates[key];
                delete state.viewStates[key];
            }
        }
    }
}

export async function copyText(text) {
    try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
            await navigator.clipboard.writeText(text);
            return true;
        }
    } catch {
        // Fall through
    }
    return false;
}

export function getActiveDatasourceId() {
    if (!state.activeView) return null;
    const { kind, id } = state.activeView;
    if (kind === "sql") return id;
    if (kind === "rest" || kind === "rest-ops") return `rest:${id}`;
    if (kind === "ds") return `ds:${id}`;
    if (kind === "prog") return `prog:${id}`;
    if (kind === "file") return `file:${id}`;
    if (kind === "derived") return "views";
    if (kind === "form") return `form:${id}`;
    if (kind === "form-ds") return id;
    if (kind === "app") return `app:${id}`;
    if (kind === "app-ds") return id;
    if (kind === "report") return `report:${id}`;
    if (kind === "report-ds") return id;
    if (kind === "git") return `git:${id}`;
    if (kind === "endpoints" || kind === "system") return "cell:system";
    return null;
}

export function findExposedForDatasource(datasourceId, tableName = null) {
    if (!datasourceId) return [];
    const target = datasourceId.toLowerCase();
    return (state.cellInfo?.exposedResources || []).filter(r => {
        if (String(r.datasourceId || "").toLowerCase() !== target) return false;
        if (!tableName) return true;
        const included = Array.isArray(r.includedTables) ? r.includedTables : [];
        return included.length === 0 || included.some(t => String(t).toLowerCase() === String(tableName).toLowerCase());
    });
}

export function getCustomTypeDef(typeName) {
    if (!typeName) return null;
    const upper = String(typeName).trim().toUpperCase();
    return (state.datasheetTypes || []).find(t => String(t.name || "").toUpperCase() === upper) || null;
}

export function populateDatasheetTypeSelect(selectEl, selectedValue = "STRING") {
    if (!selectEl) return;
    const builtins = ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID", "JSON"];
    const customs = (state.datasheetTypes || []).filter(t => !t.builtIn && t.name);
    selectEl.innerHTML = "";
    for (const t of builtins) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        selectEl.appendChild(opt);
    }
    if (customs.length > 0) {
        const grp = document.createElement("optgroup");
        grp.label = "Custom / Shared Types";
        for (const t of customs) {
            const opt = document.createElement("option");
            opt.value = t.name;
            opt.textContent = `${t.name} (${t.baseType})`;
            grp.appendChild(opt);
        }
        selectEl.appendChild(grp);
    }
    if (selectedValue) {
        selectEl.value = selectedValue;
    }
}

export function parseCommaList(text) {
    return String(text || "")
        .split(",")
        .map(s => s.trim())
        .filter(Boolean);
}
