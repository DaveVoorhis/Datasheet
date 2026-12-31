"use strict";

/**
 * REST/HTTP-backed SiteContext membrane client for JavaScript Datasheet Logic plugins (ds-runtime-js).
 */
class RestSiteContext {
    constructor(siteId, siteApiBaseUrl, defaultDatasourceId = null, authToken = undefined, dryRun = false) {
        this.siteId = siteId;
        this.siteApiBaseUrl = String(siteApiBaseUrl).replace(/\/+$/, "");
        this.defaultDatasourceId = defaultDatasourceId;
        this.authToken = authToken === undefined
            ? (process.env.DATASHEET_AUTH_TOKEN || null)
            : (authToken || null);
        this.dryRun = Boolean(dryRun);
        this.activeTransactionId = null;
        this._etagCache = new Map();
        this._maxCacheEntries = 256;
    }

    setDryRun(dryRun) {
        this.dryRun = Boolean(dryRun);
    }

    isDryRun() {
        return this.dryRun;
    }

    getSiteId() {
        return this.siteId;
    }

    getCellId() {
        return this.getSiteId();
    }

    joinTransaction(txId) {
        this.activeTransactionId = txId || null;
    }

    getActiveTransactionId() {
        return this.activeTransactionId;
    }

    async executeQuery(sql, params = [], datasourceId = null) {
        const dsId = this._resolveDs(datasourceId);
        const body = {
            sql,
            params: Array.isArray(params) ? params : []
        };
        if (this.activeTransactionId) {
            body.transactionId = this.activeTransactionId;
        }
        let path;
        if (dsId.toLowerCase().startsWith("ds:")) {
            path = `/api/v1/ds/${encodeURIComponent(dsId.slice(3))}/query`;
        } else if (dsId.toLowerCase().startsWith("prog:")) {
            path = `/api/v1/programmatic/${encodeURIComponent(dsId.slice(5))}/query`;
        } else if (dsId.trim().toLowerCase() === "views") {
            path = "/api/v1/views/query";
        } else {
            path = `/api/v1/datasources/${encodeURIComponent(dsId)}/query`;
        }
        const { status, data } = await this._request("POST", path, body);
        if (status >= 400) {
            throw new Error(`Site API query failed (${status}): ${JSON.stringify(data)}`);
        }
        return data;
    }

    async getTableMetadata(tableName, datasourceId = null) {
        const dsId = this._resolveDs(datasourceId);
        let path;
        if (dsId.toLowerCase().startsWith("rest:")) {
            path = `/api/v1/rest/${encodeURIComponent(dsId.slice(5))}/resources/${encodeURIComponent(tableName)}/schema`;
        } else if (dsId.toLowerCase().startsWith("ds:")) {
            path = `/api/v1/ds/${encodeURIComponent(dsId.slice(3))}/tables/${encodeURIComponent(tableName)}/schema`;
        } else if (dsId.toLowerCase().startsWith("prog:")) {
            path = `/api/v1/programmatic/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
        } else if (dsId.toLowerCase().startsWith("file:")) {
            path = `/api/v1/files/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
        } else if (dsId.trim().toLowerCase() === "views") {
            path = `/api/v1/views/${encodeURIComponent(tableName)}/schema`;
        } else {
            path = `/api/v1/datasources/${encodeURIComponent(dsId)}/tables/${encodeURIComponent(tableName)}/schema`;
        }
        const cacheKey = `${path}|${this.authToken || "anon"}`;
        const cached = this._etagCache.get(cacheKey);
        const reqHeaders = cached ? { "If-None-Match": cached.etag } : {};
        let res = await this._request("GET", path, null, reqHeaders);
        if (res.status === 304) {
            if (cached) {
                if (res.etag && !this._isNoStore(res.headers)) {
                    this._storeCached(cacheKey, res.etag, cached.data, res.headers);
                }
                return cached.data;
            }
            res = await this._request("GET", path);
            if (res.status === 304) {
                throw new Error("Site API schema lookup returned 304 Not Modified without cached representation");
            }
        }
        if (res.status >= 400) {
            throw new Error(`Site API schema lookup failed (${res.status}): ${JSON.stringify(res.data)}`);
        }
        if (res.etag && !this._isNoStore(res.headers)) {
            this._storeCached(cacheKey, res.etag, res.data, res.headers);
        }
        return res.data;
    }

    async insertRow(tableName, values, datasourceId = null) {
        const dsId = this._resolveDs(datasourceId);
        return this._sendGuardedMutation("POST", this._rowCollectionPath(dsId, tableName), values || {});
    }

    async updateRow(tableName, rowKey, updates, datasourceId = null) {
        const dsId = this._resolveDs(datasourceId);
        const path = `${this._rowCollectionPath(dsId, tableName)}/${encodeURIComponent(String(rowKey))}`;
        return this._sendGuardedMutation("PATCH", path, updates || {});
    }

    async deleteRow(tableName, rowKey, datasourceId = null) {
        const dsId = this._resolveDs(datasourceId);
        const path = `${this._rowCollectionPath(dsId, tableName)}/${encodeURIComponent(String(rowKey))}`;
        return this._sendGuardedMutation("DELETE", path);
    }

    async callRemoteSite(siteUri, functionName, payload = null) {
        if (this.dryRun) {
            return { statusCode: 403, success: false, error: "Dry-run mode prohibits mutating remote calls" };
        }
        const body = { siteUri, function: functionName, payload };
        if (this.activeTransactionId) {
            body.transactionId = this.activeTransactionId;
        }
        const { status, data } = await this._request("POST", "/api/v1/peers/call", body);
        return (data && typeof data === "object") ? data : { statusCode: status, success: status < 400, body: data };
    }

    async callRemoteCell(cellUri, functionName, payload = null) {
        return this.callRemoteSite(cellUri, functionName, payload);
    }

    async callEndpoint(method, siteUri, queryParams = null, payload = null, headers = null) {
        const normMethod = (method || "GET").toUpperCase();
        if (this.dryRun && normMethod !== "GET" && normMethod !== "HEAD") {
            return { statusCode: 403, success: false, error: "Dry-run mode prohibits non-GET remote endpoint calls" };
        }
        const body = {
            method: normMethod,
            siteUri
        };
        if (queryParams && Object.keys(queryParams).length > 0) {
            body.queryParams = queryParams;
        }
        if (headers && Object.keys(headers).length > 0) {
            body.headers = headers;
        }
        if (payload !== undefined && payload !== null) {
            body.payload = payload;
        }
        if (this.activeTransactionId) {
            body.transactionId = this.activeTransactionId;
        }
        const { status, data, headers: respHeaders } = await this._request("POST", "/api/v1/peers/request", body);
        if (data && typeof data === "object" && Object.keys(data).length > 0) {
            return data.headers || !respHeaders ? data : { ...data, headers: respHeaders };
        }
        return { statusCode: status, success: status < 400, body: status === 304 ? null : data, headers: respHeaders };
    }

    async _sendGuardedMutation(method, path, payload = null) {
        if (this.dryRun) {
            return {
                status: "REJECTED",
                reason: "Dry-run mode prohibits side-effect mutations inside hooks"
            };
        }
        const { status, data } = await this._request(method, path, payload);
        const parsed = (data && typeof data === "object") ? data : { raw: data };
        if (status === 422 || String(parsed.status || "").toUpperCase() === "REJECTED") {
            return {
                status: "REJECTED",
                reason: parsed.reason || JSON.stringify(parsed)
            };
        }
        if (status >= 400) {
            return {
                status: "REJECTED",
                reason: parsed.error || `Mutation failed (${status})`
            };
        }
        return {
            status: "APPROVED",
            modifiedValue: parsed.row,
            metadata: parsed
        };
    }

    _rowCollectionPath(dsId, tableName) {
        if (dsId.toLowerCase().startsWith("rest:")) {
            return `/api/v1/rest/${encodeURIComponent(dsId.slice(5))}/resources/${encodeURIComponent(tableName)}/rows`;
        }
        if (dsId.toLowerCase().startsWith("ds:")) {
            return `/api/v1/ds/${encodeURIComponent(dsId.slice(3))}/tables/${encodeURIComponent(tableName)}/rows`;
        }
        if (dsId.toLowerCase().startsWith("prog:")) {
            return `/api/v1/programmatic/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/rows`;
        }
        if (dsId.toLowerCase().startsWith("file:")) {
            return `/api/v1/files/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/rows`;
        }
        if (dsId.trim().toLowerCase() === "views") {
            return `/api/v1/views/${encodeURIComponent(tableName)}/rows`;
        }
        return `/api/v1/datasources/${encodeURIComponent(dsId)}/tables/${encodeURIComponent(tableName)}/rows`;
    }

    _resolveDs(datasourceId) {
        const resolved = datasourceId || this.defaultDatasourceId;
        if (!resolved) {
            throw new Error("No default datasource configured for this execution context");
        }
        return resolved;
    }

    _storeCached(key, etag, data, headers) {
        if (!etag) return;
        if (this._etagCache.has(key)) {
            this._etagCache.delete(key);
        }
        this._etagCache.set(key, { etag, data, headers: headers || {} });
        while (this._etagCache.size > this._maxCacheEntries) {
            const oldestKey = this._etagCache.keys().next().value;
            this._etagCache.delete(oldestKey);
        }
    }

    _isNoStore(headers) {
        const cc = headers && (headers["cache-control"] || headers["Cache-Control"]);
        if (!cc) return false;
        return String(cc).split(",").some(p => {
            const d = p.trim().toLowerCase();
            return d === "no-store" || d.startsWith("no-store=");
        });
    }

    async _request(method, path, payload = null, extraHeaders = null) {
        const headers = { Accept: "application/json" };
        if (this.activeTransactionId) {
            headers["X-Datasheet-Tx"] = this.activeTransactionId;
        }
        if (this.authToken) {
            headers.Authorization = `Bearer ${this.authToken}`;
        }
        if (this.dryRun) {
            headers["X-Datasheet-Dry-Run"] = "true";
        }
        if (extraHeaders && typeof extraHeaders === "object") {
            for (const [k, v] of Object.entries(extraHeaders)) {
                if (k && v !== undefined && v !== null) {
                    headers[k] = String(v);
                }
            }
        }
        const opts = { method, headers, signal: AbortSignal.timeout(15000) };
        if (payload !== null && payload !== undefined) {
            headers["Content-Type"] = "application/json";
            opts.body = JSON.stringify(payload);
        }
        const resp = await fetch(this.siteApiBaseUrl + path, opts);
        const respHeaders = {};
        if (resp.headers && typeof resp.headers.forEach === "function") {
            resp.headers.forEach((v, k) => {
                if (k && k.toLowerCase() !== "set-cookie") {
                    respHeaders[k.toLowerCase() === "etag" ? "ETag" : k] = v;
                }
            });
        }
        const etag = resp.headers?.get?.("ETag") || respHeaders.ETag || null;
        if (resp.status === 304) {
            return { status: 304, data: null, headers: respHeaders, etag };
        }
        const raw = await resp.text();
        let data;
        try {
            data = raw ? JSON.parse(raw) : {};
        } catch {
            data = { raw };
        }
        return { status: resp.status, data, headers: respHeaders, etag };
    }
}

module.exports = { RestSiteContext, RestCellContext: RestSiteContext };
