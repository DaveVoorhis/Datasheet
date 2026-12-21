import { actions as appActions } from "./actions.js";
import { connectionState, state } from "./state.js";
import { isSameOriginUrl } from "../shared/dom-utils.js";

const GET_ETAG_CACHE = new Map();
const MAX_ETAG_CACHE_ENTRIES = 128;

function extractResponseHeaders(res) {
    const out = {};
    if (res?.headers && typeof res.headers.forEach === "function") {
        res.headers.forEach((v, k) => {
            if (k && k.toLowerCase() !== "set-cookie") {
                out[k.toLowerCase() === "etag" ? "ETag" : k] = v;
            }
        });
    }
    return out;
}

function isNoStoreHeader(headers) {
    const cc = headers?.["cache-control"] || headers?.["Cache-Control"];
    if (!cc) return false;
    return String(cc).split(",").some(part => {
        const d = part.trim().toLowerCase();
        return d === "no-store" || d.startsWith("no-store=");
    });
}

function storeEtagCacheEntry(key, etag, data, headers) {
    if (!etag || isNoStoreHeader(headers)) return;
    if (GET_ETAG_CACHE.has(key)) {
        GET_ETAG_CACHE.delete(key);
    }
    GET_ETAG_CACHE.set(key, { etag, data });
    while (GET_ETAG_CACHE.size > MAX_ETAG_CACHE_ENTRIES) {
        const oldestKey = GET_ETAG_CACHE.keys().next().value;
        GET_ETAG_CACHE.delete(oldestKey);
    }
}

/**
 * @param {string} url
 * @param {RequestInit & {timeoutMs?: number, actionLabel?: string, retryFn?: (() => Promise<any>), isMutation?: boolean, skipDisconnectModal?: boolean, useEtagCache?: boolean}} [options]
 * @returns {Promise<{ok: boolean, status: number, notModified?: boolean, etag?: string | null, headers?: Record<string, string>, networkError?: boolean, data: any}>}
 */
export async function apiJson(url, options = {}) {
    const {
        timeoutMs = 0,
        actionLabel = null,
        retryFn = null,
        isMutation = null,
        skipDisconnectModal = false,
        useEtagCache = false,
        headers = {},
        ...fetchOptions
    } = options;

    const method = String(fetchOptions.method || "GET").toUpperCase();
    const effectiveIsMutation = isMutation !== null
        ? Boolean(isMutation)
        : (method !== "GET" && method !== "HEAD");

    let controller = null;
    let timerId = null;
    const effectiveSignal = fetchOptions.signal || (() => {
        if (timeoutMs > 0 && typeof AbortController !== "undefined") {
            controller = new AbortController();
            timerId = window.setTimeout(() => controller.abort(), timeoutMs);
            return controller.signal;
        }
        return undefined;
    })();

    let res;
    const reqHeaders = { "Content-Type": "application/json", ...headers };
    if (state.authToken && isSameOriginUrl(url) && !reqHeaders.Authorization && !reqHeaders.authorization) {
        reqHeaders.Authorization = `Bearer ${state.authToken}`;
    }
    const authKey = reqHeaders.Authorization || reqHeaders.authorization || "anon";
    const cacheKey = `${url}|${authKey}`;
    const hasCallerIfNoneMatch = Object.keys(reqHeaders).some(
        k => k.toLowerCase() === "if-none-match" && String(reqHeaders[k] || "").trim() !== ""
    );
    const cachedEntry = (method === "GET" && useEtagCache && !hasCallerIfNoneMatch)
        ? GET_ETAG_CACHE.get(cacheKey)
        : null;
    if (cachedEntry?.etag) {
        reqHeaders["If-None-Match"] = cachedEntry.etag;
    }

    try {
        res = await fetch(url, {
            headers: reqHeaders,
            ...fetchOptions,
            ...(effectiveSignal ? { signal: effectiveSignal } : {})
        });
    } catch (err) {
        if (timerId !== null) window.clearTimeout(timerId);
        const reason = err?.name === "AbortError"
            ? "Request timed out"
            : (err?.message || "Network connection failed");
        if (!skipDisconnectModal) {
            appActions.reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: 0,
            notModified: false,
            etag: null,
            headers: {},
            networkError: true,
            data: { error: `Unable to reach Cell Engine server (${reason})` }
        };
    }

    if (timerId !== null) {
        window.clearTimeout(timerId);
    }

    const respHeaders = extractResponseHeaders(res);
    const etag = res.headers?.get?.("ETag") || respHeaders.ETag || null;

    if (res.status === 304) {
        if (connectionState.disconnected && !skipDisconnectModal) {
            appActions.markConnectionRestored({ showOkBanner: false });
        }
        const entry = GET_ETAG_CACHE.get(cacheKey);
        if (entry && etag) {
            storeEtagCacheEntry(cacheKey, etag, entry.data, respHeaders);
        }
        return {
            ok: true,
            status: 304,
            notModified: true,
            etag: etag || entry?.etag || null,
            headers: respHeaders,
            networkError: false,
            data: entry ? entry.data : null
        };
    }

    let text = "";
    try {
        text = await res.text();
    } catch (err) {
        const reason = err?.message || "Connection interrupted while reading response";
        if (!skipDisconnectModal) {
            appActions.reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: 0,
            notModified: false,
            etag,
            headers: respHeaders,
            networkError: true,
            data: { error: `Unable to reach Cell Engine server (${reason})` }
        };
    }

    let data;
    let parsedJson = false;
    try {
        data = text ? JSON.parse(text) : {};
        parsedJson = Boolean(text);
    } catch {
        data = { raw: text };
    }

    if ((res.status === 502 || res.status === 503 || res.status === 504) && !parsedJson) {
        const reason = `HTTP ${res.status}${res.statusText ? " " + res.statusText : ""}`;
        if (!skipDisconnectModal) {
            appActions.reportConnectionFailure({
                url,
                method,
                actionLabel,
                reason,
                retryFn,
                isMutation: effectiveIsMutation
            });
        }
        return {
            ok: false,
            status: res.status,
            notModified: false,
            etag,
            headers: respHeaders,
            networkError: true,
            data: { error: `Cell Engine server unavailable (${reason})` }
        };
    }

    if (res.ok && connectionState.disconnected && !skipDisconnectModal) {
        appActions.markConnectionRestored({ showOkBanner: false });
    }

    if (res.status === 401 && !skipDisconnectModal) {
        appActions.openAuthModal(data.error || "Authentication required. Provide a Bearer JWT token.");
    }

    if (res.ok) {
        if (effectiveIsMutation) {
            GET_ETAG_CACHE.clear();
        } else if (method === "GET" && useEtagCache && etag) {
            storeEtagCacheEntry(cacheKey, etag, data, respHeaders);
        }
    }

    return {
        ok: res.ok,
        status: res.status,
        notModified: false,
        etag,
        headers: respHeaders,
        networkError: false,
        data
    };
}

export async function fetchTablesForDatasource(datasourceId, retryFn = null) {
    if (!datasourceId) return [];
    const lower = datasourceId.toLowerCase();
    if (lower === "cell:system") {
        return (state.cellInfo?.systemDatasource?.tables || []).map(t => t.name);
    }
    if (lower === "forms") {
        return ["Forms", "Form_Columns", "Form_Rows", "Form_Cells"];
    }
    if (lower.startsWith("form:")) {
        return ["Form", "Columns", "Rows", "Cells"];
    }
    if (lower === "reports") {
        return ["Reports", "Report_Columns", "Report_Breakpoints", "Report_Sections", "Report_Charts"];
    }
    if (lower.startsWith("report:")) {
        return ["Report", "Columns", "Breakpoints", "Sections", "Charts"];
    }
    if (lower === "applications") {
        return ["Applications", "Application_Forms", "Application_Reports", "Application_Releases"];
    }
    if (lower.startsWith("app:")) {
        return ["Application", "Forms", "Reports", "Releases"];
    }
    if (lower === "views") {
        return (state.cellInfo?.derivedDatasources || []).map(d => d.id);
    }
    if (lower.startsWith("rest:")) {
        const bare = datasourceId.slice(5);
        const rs = (state.cellInfo?.restDatasources || []).find(r => r.id.toLowerCase() === bare.toLowerCase());
        return (rs?.resources || []).map(r => r.name);
    }
    if (lower.startsWith("ds:")) {
        const bare = datasourceId.slice(3);
        const ds = (state.cellInfo?.dsDatasources || []).find(d => d.id.toLowerCase() === bare.toLowerCase());
        return ds?.tables || [];
    }
    if (lower.startsWith("prog:")) {
        const bare = datasourceId.slice(5);
        const prog = (state.cellInfo?.programmaticDatasources || []).find(p => p.id.toLowerCase() === bare.toLowerCase());
        if (prog && Array.isArray(prog.tables)) {
            return prog.tables;
        }
        const res = await apiJson(`/api/v1/programmatic/${encodeURIComponent(bare)}/tables`, {
            actionLabel: `Load tables for 'prog:${bare}'`,
            isMutation: false
        });
        return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
    }
    if (lower.startsWith("file:")) {
        const bare = datasourceId.slice(5);
        const f = (state.cellInfo?.fileDatasources || []).find(x => x.id.toLowerCase() === bare.toLowerCase());
        if (f && Array.isArray(f.tables)) {
            return f.tables;
        }
        const res = await apiJson(`/api/v1/files/${encodeURIComponent(bare)}/tables`, {
            actionLabel: `Load tables for 'file:${bare}'`,
            isMutation: false
        });
        return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
    }
    if (lower.startsWith("git:")) {
        return ["Commits", "Branches", "Source_Files"];
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables`, {
        actionLabel: `Load tables for '${datasourceId}'`,
        retryFn: typeof retryFn === "function" ? retryFn : undefined,
        isMutation: false
    });
    return (res.ok && Array.isArray(res.data?.tables)) ? res.data.tables : [];
}
