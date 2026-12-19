"use strict";

/**
 * REST/HTTP-backed CellContext membrane client for JavaScript Cell Logic plugins (ds-runtime-js).
 */
class RestCellContext {
    constructor(cellId, cellApiBaseUrl, defaultDatasourceId = null, authToken = undefined) {
        this.cellId = cellId;
        this.cellApiBaseUrl = String(cellApiBaseUrl).replace(/\/+$/, "");
        this.defaultDatasourceId = defaultDatasourceId;
        this.authToken = authToken === undefined
            ? (process.env.DATASHEET_AUTH_TOKEN || null)
            : (authToken || null);
        this.activeTransactionId = null;
    }

    getCellId() {
        return this.cellId;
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
            throw new Error(`Cell API query failed (${status}): ${JSON.stringify(data)}`);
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
        const { status, data } = await this._request("GET", path);
        if (status >= 400) {
            throw new Error(`Cell API schema lookup failed (${status}): ${JSON.stringify(data)}`);
        }
        return data;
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

    async callRemoteCell(cellUri, functionName, payload = null) {
        const body = { cellUri, function: functionName, payload };
        if (this.activeTransactionId) {
            body.transactionId = this.activeTransactionId;
        }
        const { status, data } = await this._request("POST", "/api/v1/peers/call", body);
        return (data && typeof data === "object") ? data : { statusCode: status, success: status < 400, body: data };
    }

    async callEndpoint(method, cellUri, queryParams = null, payload = null) {
        const body = {
            method: (method || "GET").toUpperCase(),
            cellUri
        };
        if (queryParams && Object.keys(queryParams).length > 0) {
            body.queryParams = queryParams;
        }
        if (payload !== undefined && payload !== null) {
            body.payload = payload;
        }
        if (this.activeTransactionId) {
            body.transactionId = this.activeTransactionId;
        }
        const { status, data } = await this._request("POST", "/api/v1/peers/request", body);
        return (data && typeof data === "object") ? data : { statusCode: status, success: status < 400, body: data };
    }

    async _sendGuardedMutation(method, path, payload = null) {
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

    async _request(method, path, payload = null) {
        const headers = { Accept: "application/json" };
        if (this.activeTransactionId) {
            headers["X-Datasheet-Tx"] = this.activeTransactionId;
        }
        if (this.authToken) {
            headers.Authorization = `Bearer ${this.authToken}`;
        }
        const opts = { method, headers, signal: AbortSignal.timeout(15000) };
        if (payload !== null && payload !== undefined) {
            headers["Content-Type"] = "application/json";
            opts.body = JSON.stringify(payload);
        }
        const resp = await fetch(this.cellApiBaseUrl + path, opts);
        const raw = await resp.text();
        let data;
        try {
            data = raw ? JSON.parse(raw) : {};
        } catch {
            data = { raw };
        }
        return { status: resp.status, data };
    }
}

module.exports = { RestCellContext };
