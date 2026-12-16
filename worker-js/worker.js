"use strict";

/**
 * Datasheet JavaScript/Node.js Worker (ds-runtime-js).
 *
 * Implements the Uniform Cell Worker HTTP contract:
 *   - GET  /health
 *   - POST /artifacts/load
 *   - POST /invoke/{plugin}
 *   - POST /endpoint/{plugin}
 *   - POST /datasource/{plugin}
 *   - POST /type/{plugin}
 *   - POST /form/{plugin}
 */

const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { RestCellContext } = require("./cell-context");

function registerExportedPlugin(targetMap, fallbackName, candidate) {
    if (!candidate) {
        return;
    }
    let inst = candidate;
    if (typeof candidate === "function") {
        // Class constructor or factory
        if (candidate.prototype && (
            candidate.prototype.handleTrigger
            || candidate.prototype.handleRequest
            || candidate.prototype.handleDatasource
            || candidate.prototype.handle_datasource
            || candidate.prototype.handleType
            || candidate.prototype.handle_type
            || FORM_LIFECYCLE.some((n) => typeof candidate.prototype[n] === "function")
        )) {
            inst = new candidate();
        } else {
            return;
        }
    }
    if (typeof inst !== "object") {
        return;
    }
    const hasTrigger = typeof inst.handleTrigger === "function" || typeof inst.handle_trigger === "function";
    const hasRequest = typeof inst.handleRequest === "function" || typeof inst.handle_request === "function";
    const hasDatasource = typeof inst.handleDatasource === "function" || typeof inst.handle_datasource === "function";
    const hasType = typeof inst.handleType === "function" || typeof inst.handle_type === "function";
    const hasForm = isFormPlugin(inst);
    if (!hasTrigger && !hasRequest && !hasDatasource && !hasType && !hasForm) {
        return;
    }
    const name = typeof inst.getName === "function"
        ? inst.getName()
        : (inst.name || fallbackName || inst.constructor?.name || "UnnamedPlugin");
    targetMap.set(String(name), {
        name: String(name),
        target: inst,
        isEndpoint: hasRequest,
        isDatasource: hasDatasource,
        isType: hasType,
        isForm: hasForm
    });
}

function loadJsFile(filePath, targetMap) {
    const resolved = path.resolve(filePath);
    delete require.cache[resolved];
    const mod = require(resolved);
    const stem = path.basename(filePath, path.extname(filePath));
    if (mod && typeof mod === "object") {
        if (mod.plugins && typeof mod.plugins === "object") {
            for (const [k, v] of Object.entries(mod.plugins)) {
                registerExportedPlugin(targetMap, k, v);
            }
        }
        if (typeof mod.handleTrigger === "function" || typeof mod.handleRequest === "function" || typeof mod.handleDatasource === "function" || typeof mod.handleType === "function") {
            registerExportedPlugin(targetMap, mod.pluginName || stem, mod);
        }
        for (const [k, v] of Object.entries(mod)) {
            if (k !== "plugins") {
                registerExportedPlugin(targetMap, k, v);
            }
        }
    } else if (typeof mod === "function") {
        registerExportedPlugin(targetMap, stem, mod);
    }
}

function loadDirectory(dirPath) {
    const map = new Map();
    if (!dirPath || !fs.existsSync(dirPath) || !fs.statSync(dirPath).isDirectory()) {
        return map;
    }
    for (const entry of fs.readdirSync(dirPath).sort()) {
        if (entry.endsWith(".js") && !entry.startsWith("_")) {
            loadJsFile(path.join(dirPath, entry), map);
        }
    }
    return map;
}

function normalizeActionResponse(result) {
    if (!result) {
        return { status: "APPROVED" };
    }
    if (typeof result === "object") {
        let status = String(result.status || "APPROVED").toUpperCase();
        if (status === "APPROVE") status = "APPROVED";
        if (status === "REJECT") status = "REJECTED";
        if (status === "MODIFY") status = "MODIFIED";
        const out = { status };
        if (result.reason !== undefined && result.reason !== null) {
            out.reason = String(result.reason);
        }
        if (result.modifiedValue !== undefined) {
            out.modifiedValue = result.modifiedValue;
        }
        if (result.metadata !== undefined && result.metadata !== null) {
            out.metadata = result.metadata;
        }
        return out;
    }
    return { status: "APPROVED", metadata: { result } };
}

function normalizeEndpointResponse(result) {
    if (result && typeof result === "object" && (result.statusCode !== undefined || result.status_code !== undefined)) {
        return {
            statusCode: Number(result.statusCode ?? result.status_code ?? 200),
            headers: result.headers || {},
            body: result.body ?? null
        };
    }
    return { statusCode: 200, headers: {}, body: result ?? null };
}

function readTargetBool(target, fnA, fnB, propName) {
    if (typeof target[fnA] === "function") return Boolean(target[fnA]());
    if (typeof target[fnB] === "function") return Boolean(target[fnB]());
    if (target[propName] !== undefined) return Boolean(target[propName]);
    return undefined;
}

function normalizeDatasourceResponse(result, target, operation) {
    if (!result || typeof result !== "object") {
        return { statusCode: 500, error: "DatasourcePlugin must return an object" };
    }
    const out = {
        statusCode: Number(result.statusCode ?? result.status_code ?? 200) || 200
    };
    if (result.error !== undefined && result.error !== null) {
        out.error = String(result.error);
    }
    let ro = result.readOnly !== undefined ? result.readOnly : result.read_only;
    if (ro === undefined && operation === "LIST_TABLES") {
        ro = readTargetBool(target, "isReadOnly", "is_read_only", "readOnly");
    }
    if (ro !== undefined) {
        out.readOnly = Boolean(ro);
    }
    let sq = result.supportsQuery !== undefined ? result.supportsQuery : result.supports_query;
    if (sq === undefined && operation === "LIST_TABLES") {
        sq = readTargetBool(target, "supportsQuery", "supports_query", "supportsQuery");
    }
    if (sq !== undefined) {
        out.supportsQuery = Boolean(sq);
    }
    if (Array.isArray(result.tables)) {
        out.tables = result.tables;
    }
    const meta = result.tableMetadata ?? result.table_metadata ?? result.schema;
    if (meta !== undefined && meta !== null) {
        out.tableMetadata = meta;
    }
    const qr = result.queryResult ?? result.query_result;
    if (qr !== undefined && qr !== null) {
        out.queryResult = qr;
    } else if (Array.isArray(result.rows)) {
        out.queryResult = {
            columns: Array.isArray(result.columns) ? result.columns : [],
            rows: result.rows,
            pageInfo: result.pageInfo || null
        };
    }
    if (result.row !== undefined && result.row !== null) {
        out.row = result.row;
    }
    if (result.affected !== undefined && result.affected !== null) {
        out.affected = Number(result.affected);
    }
    return out;
}

function normalizeTypeResponse(result) {
    if (!result || typeof result !== "object") {
        return { statusCode: 500, valid: false, error: "DatasheetTypePlugin must return an object" };
    }
    const statusCode = Number(result.statusCode ?? result.status_code ?? 200) || 200;
    const valid = result.valid !== undefined ? Boolean(result.valid) : statusCode < 400;
    const out = { statusCode, valid };
    if (result.error !== undefined && result.error !== null) {
        out.error = String(result.error);
    }
    if (result.normalizedValue !== undefined) {
        out.normalizedValue = result.normalizedValue;
    } else if (result.normalized_value !== undefined) {
        out.normalizedValue = result.normalized_value;
    }
    if (result.formattedValue !== undefined) {
        out.formattedValue = result.formattedValue;
    } else if (result.formatted_value !== undefined) {
        out.formattedValue = result.formatted_value;
    }
    if (result.definition !== undefined && result.definition !== null) {
        out.definition = result.definition;
    }
    if (Array.isArray(result.definitions)) {
        out.definitions = result.definitions;
    }
    return out;
}

const FORM_LIFECYCLE = [
    "handleFormEvent", "handle_form_event", "onOpen", "onLoad", "onCurrent", "onNewRecord", "onFieldChange",
    "onFieldBlur", "onWidgetClick", "onBeforeSave", "onAfterSave", "onBeforeDelete", "onAfterDelete",
    "onParamsChanged", "onCustomAction", "form_Open", "form_Load", "form_Current", "form_NewRecord",
    "form_BeforeUpdate", "form_AfterUpdate", "form_BeforeInsert", "form_AfterInsert", "form_BeforeDelete",
    "form_AfterDelete", "form_ParamsChanged"
];

function isFormPlugin(inst) {
    if (!inst) return false;
    if (inst.FORM_PLUGIN === true) return true;
    return FORM_LIFECYCLE.some((n) => typeof inst[n] === "function");
}

function normName(n) {
    return String(n).toLowerCase().replace(/[^a-z0-9]/g, "");
}

function findFormHandler(target, ...candidates) {
    const wanted = candidates.filter(Boolean).map(normName);
    if (wanted.length === 0) return null;
    const names = new Set();
    let o = target;
    while (o && o !== Object.prototype) {
        Object.getOwnPropertyNames(o).forEach((n) => {
            if (n !== "constructor" && typeof target[n] === "function") names.add(n);
        });
        o = Object.getPrototypeOf(o);
    }
    for (const w of wanted) {
        for (const n of names) {
            if (normName(n) === w) return target[n].bind(target);
        }
    }
    return null;
}

async function dispatchFormEvent(target, request, ctx) {
    const ev = String(request.eventType || "CUSTOM").toUpperCase();
    const widget = request.widgetId;
    const field = request.fieldName;
    const handler = request.handlerName;
    const isNew = Boolean(request.isNewRecord);
    if (ev === "DESCRIBE") {
        const typed = {
            onOpen: "FORM_OPEN", onLoad: "FORM_LOAD", onCurrent: "RECORD_CURRENT", onNewRecord: "RECORD_NEW",
            onFieldChange: "FIELD_CHANGE", onFieldBlur: "FIELD_BLUR", onWidgetClick: "WIDGET_CLICK",
            onBeforeSave: "BEFORE_SAVE", onAfterSave: "AFTER_SAVE", onBeforeDelete: "BEFORE_DELETE",
            onAfterDelete: "AFTER_DELETE", onParamsChanged: "PARAMS_CHANGED", onCustomAction: "CUSTOM",
            form_Open: "FORM_OPEN", form_Load: "FORM_LOAD", form_Current: "RECORD_CURRENT",
            form_NewRecord: "RECORD_NEW", form_BeforeUpdate: "BEFORE_SAVE", form_BeforeInsert: "BEFORE_SAVE",
            form_AfterUpdate: "AFTER_SAVE", form_AfterInsert: "AFTER_SAVE", form_BeforeDelete: "BEFORE_DELETE",
            form_AfterDelete: "AFTER_DELETE", form_ParamsChanged: "PARAMS_CHANGED"
        };
        const events = [];
        const handlers = [];
        let o = target;
        const seen = new Set();
        while (o && o !== Object.prototype) {
            for (const n of Object.getOwnPropertyNames(o)) {
                if (n === "constructor" || seen.has(n) || typeof target[n] !== "function") continue;
                seen.add(n);
                if (typed[n]) {
                    if (!events.includes(typed[n])) events.push(typed[n]);
                } else if (/_(click|change|afterupdate|exit|blur)$/i.test(n)) {
                    handlers.push(n);
                }
            }
            o = Object.getPrototypeOf(o);
        }
        const desc = typeof target.getDescription === "function" ? target.getDescription() : (target.description || "");
        return { description: desc, supportedEvents: events, handlers: handlers.sort() };
    }
    if (handler) {
        const fn = findFormHandler(target, handler, ev === "WIDGET_CLICK" ? `${handler}_click` : null);
        if (fn) return fn(request, ctx);
    }
    const table = {
        WIDGET_CLICK: [widget && `${widget}_click`, field && `${field}_click`, "onWidgetClick"],
        FIELD_CHANGE: [widget && `${widget}_change`, widget && `${widget}_afterupdate`, field && `${field}_change`,
            field && `${field}_afterupdate`, "onFieldChange"],
        FIELD_BLUR: [widget && `${widget}_exit`, widget && `${widget}_blur`, field && `${field}_exit`,
            field && `${field}_blur`, "onFieldBlur"],
        FORM_OPEN: ["form_Open", "onOpen"],
        FORM_LOAD: ["form_Load", "onLoad"],
        RECORD_CURRENT: ["form_Current", "onCurrent"],
        RECORD_NEW: ["form_NewRecord", "onNewRecord"],
        BEFORE_SAVE: [isNew && "form_BeforeInsert", "form_BeforeUpdate", "onBeforeSave"],
        AFTER_SAVE: [isNew && "form_AfterInsert", "form_AfterUpdate", "onAfterSave"],
        BEFORE_DELETE: ["form_BeforeDelete", "onBeforeDelete"],
        AFTER_DELETE: ["form_AfterDelete", "onAfterDelete"],
        PARAMS_CHANGED: ["form_ParamsChanged", "onParamsChanged"],
        CUSTOM: ["onCustomAction"]
    };
    const fn = findFormHandler(target, ...(table[ev] || []));
    return fn ? fn(request, ctx) : {};
}

function normalizeFormEventResponse(result) {
    if (result === undefined || result === null) return { statusCode: 200 };
    if (typeof result !== "object") return { statusCode: 200, output: result };
    const keymap = {
        status_code: "statusCode", set_values: "setValues", set_view_params: "setViewParams",
        field_errors: "fieldErrors", clear_field_errors: "clearFieldErrors", widget_states: "widgetStates",
        message_level: "messageLevel", focus_target: "focusTarget", supported_events: "supportedEvents"
    };
    const out = {};
    for (const [k, v] of Object.entries(result)) out[keymap[k] || k] = v;
    if (out.statusCode === undefined) out.statusCode = 200;
    return out;
}

function readJsonBody(req) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        req.on("data", (chunk) => chunks.push(chunk));
        req.on("end", () => {
            const raw = Buffer.concat(chunks).toString("utf8").trim();
            if (!raw) {
                resolve({});
                return;
            }
            try {
                resolve(JSON.parse(raw));
            } catch (err) {
                reject(err);
            }
        });
        req.on("error", reject);
    });
}

function sendJson(res, status, payload) {
    const body = Buffer.from(JSON.stringify(payload), "utf8");
    res.writeHead(status, {
        "Content-Type": "application/json; charset=utf-8",
        "Content-Length": String(body.length)
    });
    res.end(body);
}

function startWorker() {
    const port = Number(process.env.DATASHEET_WORKER_PORT || "9092");
    const cellId = process.env.DATASHEET_CELL_ID || "local-cell";
    const cellApiUrl = process.env.DATASHEET_CELL_API_URL || "http://host.docker.internal:8080";
    const pluginDir = path.resolve(process.env.DATASHEET_PLUGIN_DIR || path.join(__dirname, "plugins"));
    const builtinDir = process.env.DATASHEET_BUILTIN_PLUGIN_DIR
        ? path.resolve(process.env.DATASHEET_BUILTIN_PLUGIN_DIR)
        : path.join(__dirname, "plugins");

    const defaultPlugins = new Map();
    for (const [k, v] of loadDirectory(builtinDir)) {
        defaultPlugins.set(k, v);
    }
    for (const [k, v] of loadDirectory(pluginDir)) {
        defaultPlugins.set(k, v);
    }
    const artifactPlugins = new Map();

    function resolvePlugin(pluginName, artifactKey) {
        if (artifactKey && artifactPlugins.has(artifactKey)) {
            const scoped = artifactPlugins.get(artifactKey);
            if (scoped.has(pluginName)) {
                return scoped.get(pluginName);
            }
        }
        return defaultPlugins.get(pluginName) || null;
    }

    function buildContext(req, datasourceId, txId) {
        let auth = req.headers["x-cell-auth"] || req.headers.authorization || null;
        if (auth && /^bearer /i.test(auth)) {
            auth = auth.slice(7).trim();
        }
        const apiUrl = req.headers["x-cell-api-url"] || cellApiUrl;
        const ctx = new RestCellContext(cellId, apiUrl, datasourceId, auth);
        if (txId) {
            ctx.joinTransaction(txId);
        }
        return ctx;
    }

    const server = http.createServer(async (req, res) => {
        const parsedUrl = new URL(req.url, "http://localhost");
        const pathname = parsedUrl.pathname;

        if (req.method === "GET" && pathname === "/health") {
            const allPlugins = new Set(defaultPlugins.keys());
            const restEndpoints = new Set();
            const datasources = new Set();
            const typePlugins = new Set();
            const formPlugins = new Set();
            for (const [k, v] of defaultPlugins) {
                if (v.isEndpoint) restEndpoints.add(k);
                if (v.isDatasource) datasources.add(k);
                if (v.isType) typePlugins.add(k);
                if (v.isForm) formPlugins.add(k);
            }
            for (const scoped of artifactPlugins.values()) {
                for (const [k, v] of scoped) {
                    allPlugins.add(k);
                    if (v.isEndpoint) restEndpoints.add(k);
                    if (v.isDatasource) datasources.add(k);
                    if (v.isType) typePlugins.add(k);
                    if (v.isForm) formPlugins.add(k);
                }
            }
            sendJson(res, 200, {
                status: "UP",
                runtime: "js",
                cellId,
                plugins: [...allPlugins].sort(),
                restEndpoints: [...restEndpoints].sort(),
                datasources: [...datasources].sort(),
                typePlugins: [...typePlugins].sort(),
                formPlugins: [...formPlugins].sort(),
                loadedArtifacts: [...artifactPlugins.keys()].sort()
            });
            return;
        }

        if (req.method !== "POST") {
            sendJson(res, 405, { error: "Method Not Allowed" });
            return;
        }

        let body;
        try {
            body = await readJsonBody(req);
        } catch (err) {
            sendJson(res, 400, { error: `Invalid JSON body: ${err.message}` });
            return;
        }

        if (pathname === "/artifacts/load") {
            const artifactKey = String(body.artifactKey || "").trim();
            if (!artifactKey) {
                sendJson(res, 400, { error: "Missing artifactKey" });
                return;
            }
            const safeKey = artifactKey.replace(/[^A-Za-z0-9._-]/g, "_");
            const targetDir = path.join(pluginDir, "artifacts", safeKey);
            fs.mkdirSync(targetDir, { recursive: true });
            const written = [];

            if (body.files && typeof body.files === "object") {
                for (const [relName, encoded] of Object.entries(body.files)) {
                    const base = path.basename(relName);
                    if (base.endsWith(".js") || base.endsWith(".cjs")) {
                        const dest = path.join(targetDir, base);
                        let buf;
                        try {
                            buf = Buffer.from(String(encoded), "base64");
                            // If not valid base64 text or looks like plain JS, keep raw if decode mangled
                            if (buf.length === 0 && String(encoded).length > 0) {
                                buf = Buffer.from(String(encoded), "utf8");
                            }
                        } catch {
                            buf = Buffer.from(String(encoded), "utf8");
                        }
                        fs.writeFileSync(dest, buf);
                        written.push(dest);
                    }
                }
            }
            if (body.contentBase64) {
                const fileName = path.basename(body.fileName || `${safeKey}.js`);
                const dest = path.join(targetDir, fileName);
                fs.writeFileSync(dest, Buffer.from(String(body.contentBase64), "base64"));
                written.push(dest);
            } else if (body.source !== undefined) {
                const fileName = path.basename(body.fileName || `${safeKey}.js`);
                const dest = path.join(targetDir, fileName);
                fs.writeFileSync(dest, String(body.source), "utf8");
                written.push(dest);
            }

            if (written.length === 0) {
                sendJson(res, 400, { error: "No .js files provided in artifact payload" });
                return;
            }

            const scoped = new Map();
            try {
                for (const f of written) {
                    loadJsFile(f, scoped);
                }
            } catch (err) {
                sendJson(res, 500, { error: `Failed loading JS artifact: ${err.message}` });
                return;
            }
            artifactPlugins.set(artifactKey, scoped);
            sendJson(res, 200, {
                status: "LOADED",
                artifactKey,
                plugins: [...scoped.keys()].sort()
            });
            return;
        }

        const artifactKey = req.headers["x-plugin-artifact"] || parsedUrl.searchParams.get("artifactKey") || null;

        if (pathname.startsWith("/invoke/")) {
            const pluginName = decodeURIComponent(pathname.slice("/invoke/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, { error: `Plugin not loaded in JS worker: ${pluginName}` });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleTrigger || target.handle_trigger;
                if (typeof fn !== "function") {
                    sendJson(res, 500, {
                        status: "REJECTED",
                        reason: `JS worker error: Plugin '${pluginName}' does not define handleTrigger`
                    });
                    return;
                }
                const raw = await fn.call(target, body, ctx);
                sendJson(res, 200, normalizeActionResponse(raw));
            } catch (err) {
                sendJson(res, 500, { status: "REJECTED", reason: `JS worker error: ${err.message}` });
            }
            return;
        }

        if (pathname.startsWith("/endpoint/")) {
            const pluginName = decodeURIComponent(pathname.slice("/endpoint/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, {
                    statusCode: 404,
                    headers: {},
                    body: { error: `Plugin not loaded in JS worker: ${pluginName}` }
                });
                return;
            }
            if (!entry.isEndpoint) {
                sendJson(res, 400, {
                    statusCode: 400,
                    headers: {},
                    body: { error: `Plugin does not implement handleRequest: ${pluginName}` }
                });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleRequest || target.handle_request;
                const raw = await fn.call(target, body, ctx);
                sendJson(res, 200, normalizeEndpointResponse(raw));
            } catch (err) {
                sendJson(res, 500, {
                    statusCode: 500,
                    headers: {},
                    body: { error: `JS endpoint error: ${err.message}` }
                });
            }
            return;
        }

        if (pathname.startsWith("/datasource/")) {
            const pluginName = decodeURIComponent(pathname.slice("/datasource/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, {
                    statusCode: 404,
                    error: `Plugin not loaded in JS worker: ${pluginName}`
                });
                return;
            }
            if (!entry.isDatasource) {
                sendJson(res, 400, {
                    statusCode: 400,
                    error: `Plugin does not implement handleDatasource: ${pluginName}`
                });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleDatasource || target.handle_datasource;
                const raw = await fn.call(target, body, ctx);
                const op = String(body.operation || "LIST_TABLES").toUpperCase();
                sendJson(res, 200, normalizeDatasourceResponse(raw, target, op));
            } catch (err) {
                sendJson(res, 500, {
                    statusCode: 500,
                    error: `JS datasource error: ${err.message}`
                });
            }
            return;
        }

        if (pathname.startsWith("/type/")) {
            const pluginName = decodeURIComponent(pathname.slice("/type/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, {
                    statusCode: 404,
                    valid: false,
                    error: `Plugin not loaded in JS worker: ${pluginName}`
                });
                return;
            }
            if (!entry.isType) {
                sendJson(res, 400, {
                    statusCode: 400,
                    valid: false,
                    error: `Plugin does not implement handleType: ${pluginName}`
                });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);

                const fn = target.handleType || target.handle_type;
                const raw = await fn.call(target, body, ctx);
                sendJson(res, 200, normalizeTypeResponse(raw));
            } catch (err) {
                sendJson(res, 500, {
                    statusCode: 500,
                    valid: false,
                    error: `JS type error: ${err.message}`
                });
            }
            return;
        }

        if (pathname.startsWith("/form/")) {
            const pluginName = decodeURIComponent(pathname.slice("/form/".length));
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, { statusCode: 404, cancel: true, error: `Plugin not loaded in JS worker: ${pluginName}` });
                return;
            }
            if (!entry.isForm) {
                sendJson(res, 400, { statusCode: 400, cancel: true, error: `Plugin is not a form code-behind plugin: ${pluginName}` });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                if (typeof target.onAttach === "function") await target.onAttach(ctx);
                else if (typeof target.on_attach === "function") await target.on_attach(ctx);
                const explicit = target.handleFormEvent || target.handle_form_event;
                let raw;
                if (typeof explicit === "function" && String(body.eventType || "").toUpperCase() !== "DESCRIBE") {
                    raw = await explicit.call(target, body, ctx);
                } else {
                    raw = await dispatchFormEvent(target, body, ctx);
                }
                sendJson(res, 200, normalizeFormEventResponse(raw));
            } catch (err) {
                sendJson(res, 500, { statusCode: 500, cancel: true, error: `JS form error: ${err.message}` });
            }
            return;
        }

        sendJson(res, 404, { error: `Not found: ${pathname}` });
    });

    server.listen(port, "0.0.0.0", () => {
        const addr = server.address();
        console.log(
            `Datasheet JS Worker listening on port ${addr.port} (cellId=${cellId}, plugins=${JSON.stringify([...defaultPlugins.keys()])})`
        );
    });
}

startWorker();
