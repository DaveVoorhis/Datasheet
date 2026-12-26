import { actions as appActions } from "./actions.js";
import { connectionState, state } from "./state.js";
import { isSameOriginUrl } from "../shared/dom-utils.js";

const GET_ETAG_CACHE = new Map();
const SCHEMA_COLUMNS_CACHE = new Map();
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

export function getCurrentDatasheetId() {
    const id = state.currentDatasheetId
        || state.siteInfo?.datasheetId
        || state.siteInfo?.datasheet?.id
        || state.siteInfo?.defaultDatasheetId
        || "default";
    return String(id).trim() || "default";
}

export function dsUrl(path, dsId = getCurrentDatasheetId()) {
    const raw = String(path || "");
    if (!raw || /^https?:\/\//i.test(raw) || raw.startsWith("/datasheets/")) {
        return raw;
    }
    const normalizedPath = raw.startsWith("/") ? raw : `/${raw}`;
    return `/datasheets/${encodeURIComponent(String(dsId || "default").trim() || "default")}${normalizedPath}`;
}

export function clearApiCaches() {
    GET_ETAG_CACHE.clear();
    SCHEMA_COLUMNS_CACHE.clear();
}

function isPathOrPrefix(pathname, base) {
    return pathname === base || pathname.startsWith(`${base}/`);
}

function isSiteLevelApiPath(pathname) {
    if (pathname === "/api/v1/health"
            || pathname === "/api/v1/version"
            || pathname === "/api/v1/heartbeat"
            || pathname === "/api/v1/startup-status"
            || pathname === "/api/v1/startup-events"
            || pathname === "/api/v1/site/info"
            || pathname === "/api/v1/cell/info") {
        return true;
    }
    if (isPathOrPrefix(pathname, "/api/v1/frontend")
            || isPathOrPrefix(pathname, "/api/v1/auth")
            || isPathOrPrefix(pathname, "/api/v1/datasheets")
            || isPathOrPrefix(pathname, "/api/v1/transactions")
            || isPathOrPrefix(pathname, "/api/v1/logic/workers")) {
        return true;
    }
    if (isPathOrPrefix(pathname, "/api/v1/iam")) {
        return !(isPathOrPrefix(pathname, "/api/v1/iam/capabilities")
            || pathname.startsWith("/api/v1/iam/roles/generate-for-application/"));
    }
    return false;
}

export function resolveApiUrl(url, dsId = getCurrentDatasheetId()) {
    const raw = String(url || "");
    if (!raw || /^https?:\/\//i.test(raw) || raw.startsWith("/datasheets/")) {
        return raw;
    }
    const qIdx = raw.search(/[?#]/);
    const pathname = qIdx >= 0 ? raw.slice(0, qIdx) : raw;
    const suffix = qIdx >= 0 ? raw.slice(qIdx) : "";
    if (pathname.startsWith("/api/v1/")) {
        if (isSiteLevelApiPath(pathname)) {
            return raw;
        }
        return dsUrl(`${pathname}${suffix}`, dsId);
    }
    if (isPathOrPrefix(pathname, "/endpoints")
            || isPathOrPrefix(pathname, "/stream")
            || isPathOrPrefix(pathname, "/ws")) {
        return dsUrl(`${pathname}${suffix}`, dsId);
    }
    return raw;
}

/**
 * @param {string} url
 * @param {RequestInit & {timeoutMs?: number, actionLabel?: string, retryFn?: (() => Promise<any>), isMutation?: boolean, skipDisconnectModal?: boolean, useEtagCache?: boolean}} [options]
 * @returns {Promise<{ok: boolean, status: number, notModified?: boolean, etag?: string | null, headers?: Record<string, string>, networkError?: boolean, data: any}>}
 */
export async function apiJson(url, options = {}) {
    const resolvedUrl = resolveApiUrl(url);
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
    if (state.authToken && isSameOriginUrl(resolvedUrl) && !reqHeaders.Authorization && !reqHeaders.authorization) {
        reqHeaders.Authorization = `Bearer ${state.authToken}`;
    }
    if (effectiveIsMutation && isSameOriginUrl(resolvedUrl) && !reqHeaders["X-Datasheet-Csrf"]) {
        reqHeaders["X-Datasheet-Csrf"] = "1";
    }
    const authKey = reqHeaders.Authorization || reqHeaders.authorization || "anon";
    const cacheKey = `${resolvedUrl}|${authKey}`;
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
        res = await fetch(resolvedUrl, {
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
                url: resolvedUrl,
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
            data: { error: `Unable to reach Site Engine server (${reason})` }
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
                url: resolvedUrl,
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
            data: { error: `Unable to reach Site Engine server (${reason})` }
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
                url: resolvedUrl,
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
            data: { error: `Site Engine server unavailable (${reason})` }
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
            SCHEMA_COLUMNS_CACHE.clear();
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
    if (lower === "site:system" || lower === "cell:system") {
        return (state.siteInfo?.systemDatasource?.tables || []).map(t => t.name);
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
        return (state.siteInfo?.derivedDatasources || []).map(d => d.id);
    }
    if (lower.startsWith("rest:")) {
        const bare = datasourceId.slice(5);
        const rs = (state.siteInfo?.restDatasources || []).find(r => r.id.toLowerCase() === bare.toLowerCase());
        return (rs?.resources || []).map(r => r.name);
    }
    if (lower.startsWith("ds:")) {
        const bare = datasourceId.slice(3);
        const ds = (state.siteInfo?.dsDatasources || []).find(d => d.id.toLowerCase() === bare.toLowerCase());
        return ds?.tables || [];
    }
    if (lower.startsWith("prog:")) {
        const bare = datasourceId.slice(5);
        const prog = (state.siteInfo?.programmaticDatasources || []).find(p => p.id.toLowerCase() === bare.toLowerCase());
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
        const f = (state.siteInfo?.fileDatasources || []).find(x => x.id.toLowerCase() === bare.toLowerCase());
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

function resolveSchemaUrlForDatasourceTable(datasourceId, tableName) {
    const raw = String(datasourceId || "").trim();
    const tbl = encodeURIComponent(String(tableName || "").trim());
    if (!raw || !tableName) return null;
    const lower = raw.toLowerCase();
    if (lower === "site:system" || lower === "cell:system") {
        return `/api/v1/system/tables/${tbl}/schema`;
    }
    if (lower === "views") {
        return `/api/v1/views/${tbl}/schema`;
    }
    if (lower.startsWith("rest:")) {
        return `/api/v1/rest/${encodeURIComponent(raw.slice(5))}/resources/${tbl}/schema`;
    }
    if (lower.startsWith("ds:")) {
        return `/api/v1/ds/${encodeURIComponent(raw.slice(3))}/tables/${tbl}/schema`;
    }
    if (lower.startsWith("prog:")) {
        return `/api/v1/programmatic/${encodeURIComponent(raw.slice(5))}/tables/${tbl}/schema`;
    }
    if (lower.startsWith("file:")) {
        return `/api/v1/files/${encodeURIComponent(raw.slice(5))}/tables/${tbl}/schema`;
    }
    if (lower.startsWith("git:")) {
        return `/api/v1/logic/repos/${encodeURIComponent(raw.slice(4))}/tables/${tbl}/schema`;
    }
    if (lower === "forms") {
        return `/api/v1/forms/tables/${tbl}/schema`;
    }
    if (lower.startsWith("form:")) {
        return `/api/v1/forms/${encodeURIComponent(raw.slice(5))}/tables/${tbl}/schema`;
    }
    if (lower === "reports") {
        return `/api/v1/reports/tables/${tbl}/schema`;
    }
    if (lower.startsWith("report:")) {
        return `/api/v1/reports/${encodeURIComponent(raw.slice(7))}/tables/${tbl}/schema`;
    }
    if (lower === "applications") {
        return `/api/v1/applications/tables/${tbl}/schema`;
    }
    if (lower.startsWith("app:")) {
        return `/api/v1/applications/${encodeURIComponent(raw.slice(4))}/tables/${tbl}/schema`;
    }
    return `/api/v1/datasources/${encodeURIComponent(raw)}/tables/${tbl}/schema`;
}

/**
 * Fetches normalized column metadata for any Datasheet table/view/resource so
 * definition-time filter expression builders can offer typed fields and operators.
 * @param {string} datasourceId
 * @param {string} tableName
 * @returns {Promise<Array<{name: string, label: string, dataType: string, sampleValues: string[]}>>}
 */
export async function fetchSchemaColumnsForDatasourceTable(datasourceId, tableName) {
    const ds = String(datasourceId || "").trim();
    const tbl = String(tableName || "").trim();
    if (!ds || !tbl) return [];
    const key = `${getCurrentDatasheetId().toLowerCase()}::${ds.toLowerCase()}::${tbl.toLowerCase()}`;
    if (SCHEMA_COLUMNS_CACHE.has(key)) {
        return SCHEMA_COLUMNS_CACHE.get(key);
    }
    const url = resolveSchemaUrlForDatasourceTable(ds, tbl);
    if (!url) return [];
    const res = await apiJson(url, { skipDisconnectModal: true, isMutation: false });
    const cols = (res.ok && Array.isArray(res.data?.columns))
        ? res.data.columns
            .filter(c => c && c.name)
            .map(c => ({
                name: String(c.name),
                label: String(c.name),
                dataType: String(c.datasheetType || "STRING").toUpperCase(),
                sampleValues: []
            }))
        : [];
    if (cols.length > 0) {
        SCHEMA_COLUMNS_CACHE.set(key, cols);
    }
    return cols;
}
