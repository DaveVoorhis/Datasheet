"use strict";

/**
 * Datasheet JavaScript/Node.js Worker (ds-runtime-js).
 *
 * Implements the Uniform Site Worker HTTP contract:
 *   - GET  /health
 *   - POST /artifacts/load
 *   - POST /invoke/{plugin}
 *   - POST /endpoint/{plugin}
 *   - POST /datasource/{plugin}
 *   - POST /type/{plugin}
 *   - POST /form/{plugin}
 *   - POST /report/{plugin}
 */

const { AsyncLocalStorage } = require("node:async_hooks");
const crypto = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const Module = require("node:module");
const path = require("node:path");
const { RestSiteContext } = require("./site-context");

const SDK_JS_DIR = (process.env.DATASHEET_SDK_JS_DIR || "").trim();
if (SDK_JS_DIR) {
    const origResolveFilename = Module._resolveFilename;
    Module._resolveFilename = function (request, parent, isMain, options) {
        if (request === "datasheet-sdk") {
            const candidate = path.join(SDK_JS_DIR, "datasheet-sdk");
            if (fs.existsSync(candidate)) {
                return origResolveFilename.call(this, candidate, parent, isMain, options);
            }
            return origResolveFilename.call(this, path.join(__dirname, "site-context.js"), parent, isMain, options);
        }
        if (request === "./cell-context" || request === "./cell-context.js") {
            return origResolveFilename.call(this, path.join(__dirname, "site-context.js"), parent, isMain, options);
        }
        return origResolveFilename.call(this, request, parent, isMain, options);
    };
}

const MAX_BODY_BYTES = 25 * 1024 * 1024;
const WORKER_PROTOCOL_VERSION = 1;
const BASE64_PATTERN = /^[A-Za-z0-9+/\r\n]+=*$/;
const IDENT_PATTERN = /^[A-Za-z][A-Za-z0-9_]*$/;
const RESERVED_HANDLER_NAMES = new Set([
    "constructor", "__proto__", "prototype", "tostring", "valueof", "hasownproperty",
    "onattach", "on_attach", "ondetach", "on_detach", "getname", "get_name",
    "getdescription", "get_description", "isreadonly", "is_read_only",
    "supportsquery", "supports_query", "handletrigger", "handle_trigger",
    "handlerequest", "handle_request", "handledatasource", "handle_datasource",
    "handletype", "handle_type", "handleformevent", "handle_form_event",
    "handlereportevent", "handle_report_event",
    "providelookupoptions", "provide_lookup_options", "describe", "describeplugin"
]);

function isSafeHandlerName(name) {
    if (!name || typeof name !== "string") return false;
    if (name.startsWith("_")) return false;
    if (!IDENT_PATTERN.test(name)) return false;
    return !RESERVED_HANDLER_NAMES.has(name.toLowerCase());
}

function registerExportedPlugin(targetMap, fallbackName, candidate) {
    if (!candidate) {
        return;
    }
    let inst = candidate;
    if (typeof candidate === "function") {
        if (candidate.prototype && (
            candidate.prototype.handleTrigger
            || candidate.prototype.handleRequest
            || candidate.prototype.handleDatasource
            || candidate.prototype.handle_datasource
            || candidate.prototype.handleType
            || candidate.prototype.handle_type
            || FORM_LIFECYCLE.some((n) => typeof candidate.prototype[n] === "function")
            || REPORT_LIFECYCLE.some((n) => typeof candidate.prototype[n] === "function")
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
    const hasReport = isReportPlugin(inst);
    if (!hasTrigger && !hasRequest && !hasDatasource && !hasType && !hasForm && !hasReport) {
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
        isForm: hasForm,
        isReport: hasReport,
        ctxStore: new AsyncLocalStorage(),
        ctxProxy: null
    });
}

function attachScopedContext(entry, ctx, fn) {
    return entry.ctxStore.run(ctx, async () => {
        if (!entry.ctxProxy) {
            const store = entry.ctxStore;
            const proxy = new Proxy({}, {
                get(_target, prop) {
                    const active = store.getStore();
                    if (!active) {
                        throw new Error("No active SiteContext bound to this async execution");
                    }
                    const val = active[prop];
                    return typeof val === "function" ? val.bind(active) : val;
                },
                set(_target, prop, value) {
                    const active = store.getStore();
                    if (!active) {
                        throw new Error("No active SiteContext bound to this async execution");
                    }
                    active[prop] = value;
                    return true;
                }
            });
            const target = entry.target;
            if (typeof target.onAttach === "function") await target.onAttach(proxy);
            else if (typeof target.on_attach === "function") await target.on_attach(proxy);
            entry.ctxProxy = proxy;
        }
        return await fn(entry.ctxProxy);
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
        if (typeof mod.handleTrigger === "function" || typeof mod.handleRequest === "function"
            || typeof mod.handleDatasource === "function" || typeof mod.handleType === "function"
            || isFormPlugin(mod) || isReportPlugin(mod)) {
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
            const full = path.join(dirPath, entry);
            if (!fs.lstatSync(full).isSymbolicLink()) {
                loadJsFile(full, map);
            }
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
    const wanted = candidates.filter((c) => isSafeHandlerName(c)).map(normName);
    if (wanted.length === 0) return null;
    const names = new Set();
    let o = target;
    while (o && o !== Object.prototype) {
        Object.getOwnPropertyNames(o).forEach((n) => {
            if (typeof target[n] === "function" && isSafeHandlerName(n)) {
                names.add(n);
            }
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

const REPORT_LIFECYCLE = [
    "handleReportEvent", "handle_report_event",
    "onBeforeExecute", "onTransformRows", "onAfterEvaluate", "onCustomAction",
    "report_BeforeExecute", "report_Open", "report_TransformRows",
    "report_AfterEvaluate", "report_Render"
];

function isReportPlugin(inst) {
    if (!inst) return false;
    if (inst.REPORT_PLUGIN === true) return true;
    return REPORT_LIFECYCLE.some((n) => typeof inst[n] === "function");
}

async function dispatchReportEvent(target, request, ctx) {
    const ev = String(request.eventType || "CUSTOM").toUpperCase();
    if (ev === "DESCRIBE") {
        const typed = {
            onBeforeExecute: "BEFORE_EXECUTE",
            onTransformRows: "TRANSFORM_ROWS",
            onAfterEvaluate: "AFTER_EVALUATE",
            onCustomAction: "CUSTOM",
            report_BeforeExecute: "BEFORE_EXECUTE",
            report_Open: "BEFORE_EXECUTE",
            report_TransformRows: "TRANSFORM_ROWS",
            report_AfterEvaluate: "AFTER_EVALUATE",
            report_Render: "AFTER_EVALUATE"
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
                    if (n.startsWith("report_")) handlers.push(n);
                } else if (/^report_/i.test(n)) {
                    handlers.push(n);
                }
            }
            o = Object.getPrototypeOf(o);
        }
        const desc = typeof target.getDescription === "function" ? target.getDescription() : (target.description || "");
        return { description: desc, supportedEvents: events, handlers: handlers.sort() };
    }
    const table = {
        BEFORE_EXECUTE: ["report_BeforeExecute", "report_Open", "onBeforeExecute"],
        TRANSFORM_ROWS: ["report_TransformRows", "onTransformRows"],
        AFTER_EVALUATE: ["report_AfterEvaluate", "report_Render", "onAfterEvaluate"],
        CUSTOM: ["onCustomAction"]
    };
    const fn = findFormHandler(target, ...(table[ev] || []));
    return fn ? fn(request, ctx) : {};
}

function normalizeReportEventResponse(result) {
    if (result === undefined || result === null) return { statusCode: 200 };
    if (typeof result !== "object") return { statusCode: 200, output: result };
    const keymap = {
        status_code: "statusCode",
        set_view_params: "setViewParams",
        override_filter: "overrideFilter",
        title_override: "titleOverride",
        subtitle_override: "subtitleOverride",
        header_overrides: "headerOverrides",
        footer_overrides: "footerOverrides",
        summary_bar_label_override: "summaryBarLabelOverride",
        section_overrides: "sectionOverrides",
        extra_variables: "extraVariables",
        message_level: "messageLevel",
        supported_events: "supportedEvents"
    };
    const out = {};
    for (const [k, v] of Object.entries(result)) out[keymap[k] || k] = v;
    if (out.statusCode === undefined) out.statusCode = 200;
    return out;
}

function decodeBase64OrUtf8(encoded) {
    const str = String(encoded);
    const compact = str.replace(/\s+/g, "");
    if (compact.length > 0 && compact.length % 4 === 0 && BASE64_PATTERN.test(str)) {
        const buf = Buffer.from(compact, "base64");
        if (buf.toString("base64").replace(/=+$/, "") === compact.replace(/=+$/, "")) {
            return buf;
        }
    }
    return Buffer.from(str, "utf8");
}

function sanitizeKey(raw) {
    const cleaned = String(raw || "").trim().replace(/[^A-Za-z0-9._-]/g, "_");
    if (!cleaned || cleaned === "." || cleaned === ".." || cleaned.includes("..")) {
        throw new Error(`Invalid artifactKey: ${raw}`);
    }
    return cleaned;
}

function isTestOrInternalJs(relPath) {
    const unix = String(relPath || "").replace(/\\/g, "/");
    const parts = unix.split("/");
    const base = parts[parts.length - 1] || "";
    const lowerBase = base.toLowerCase();
    if (base.startsWith("_") || lowerBase.endsWith(".test.js") || lowerBase.endsWith(".spec.js")
        || lowerBase === "package.json" || lowerBase === "package-lock.json" || lowerBase === "jsconfig.json") {
        return true;
    }
    for (let i = 0; i < parts.length - 1; i++) {
        const seg = parts[i].toLowerCase();
        if (seg === "tests" || seg === "test" || seg === "node_modules" || seg === ".git") {
            return true;
        }
    }
    return false;
}

function resolveConfinedRelativeFile(rootDir, rawPath, allowedExts, fallback) {
    const text = String(rawPath || fallback || "").replace(/\\/g, "/").trim();
    if (!text || text.includes("\0") || text.startsWith("/") || /^[A-Za-z]:/.test(text)) {
        throw new Error(`Invalid relative file path: ${rawPath}`);
    }
    const rawParts = text.split("/").filter(Boolean);
    if (rawParts.length === 0) {
        throw new Error(`Invalid relative file path: ${rawPath}`);
    }
    const cleanParts = [];
    for (let i = 0; i < rawParts.length; i++) {
        const seg = rawParts[i];
        if (seg === "." || seg === ".." || seg.includes("..")) {
            throw new Error(`Invalid path traversal segment: ${rawPath}`);
        }
        if (seg.toLowerCase() === ".git" || seg.toLowerCase() === "node_modules") {
            throw new Error(`Invalid disallowed directory segment: ${rawPath}`);
        }
        let cleaned = seg.replace(/[^A-Za-z0-9._-]/g, "_");
        if (!cleaned) {
            throw new Error(`Invalid path segment: ${rawPath}`);
        }
        if (i === rawParts.length - 1 && !allowedExts.some((ext) => cleaned.endsWith(ext))) {
            cleaned = fallback;
        }
        cleanParts.push(cleaned);
    }
    const rootResolved = path.resolve(rootDir);
    const dest = path.resolve(rootResolved, ...cleanParts);
    if (!dest.startsWith(rootResolved + path.sep)) {
        throw new Error(`File path escapes artifact directory: ${rawPath}`);
    }
    let cursor = rootResolved;
    for (const seg of cleanParts) {
        cursor = path.join(cursor, seg);
        if (fs.existsSync(cursor) && fs.lstatSync(cursor).isSymbolicLink()) {
            throw new Error(`Refusing to traverse or overwrite symlink: ${rawPath}`);
        }
    }
    return dest;
}

function clearRequireCacheAndDir(targetDir) {
    const resolvedRoot = path.resolve(targetDir);
    const prefix = resolvedRoot + path.sep;
    for (const key of Object.keys(require.cache)) {
        if (key === resolvedRoot || key.startsWith(prefix)) {
            delete require.cache[key];
        }
    }
    if (!fs.existsSync(resolvedRoot)) {
        return;
    }
    for (const entry of fs.readdirSync(resolvedRoot, { withFileTypes: true })) {
        const full = path.join(resolvedRoot, entry.name);
        if (entry.isDirectory() && !entry.isSymbolicLink()) {
            fs.rmSync(full, { recursive: true, force: true });
        } else {
            fs.rmSync(full, { force: true });
        }
    }
}

function originOf(urlStr) {
    try {
        return new URL(String(urlStr).trim()).origin.toLowerCase();
    } catch {
        return null;
    }
}

function timingSafeSecretEquals(expected, supplied) {
    if (!supplied) return false;
    const a = Buffer.from(String(expected), "utf8");
    const b = Buffer.from(String(supplied), "utf8");
    if (a.length !== b.length) return false;
    return crypto.timingSafeEqual(a, b);
}

function readJsonBody(req) {
    return new Promise((resolve, reject) => {
        const contentLen = Number(req.headers["content-length"] || "0");
        if (Number.isFinite(contentLen) && contentLen > MAX_BODY_BYTES) {
            const err = new Error(`Request body exceeds ${MAX_BODY_BYTES} byte limit`);
            err.statusCode = 413;
            reject(err);
            return;
        }
        const chunks = [];
        let total = 0;
        let aborted = false;
        req.on("data", (chunk) => {
            if (aborted) return;
            total += chunk.length;
            if (total > MAX_BODY_BYTES) {
                aborted = true;
                const err = new Error(`Request body exceeds ${MAX_BODY_BYTES} byte limit`);
                err.statusCode = 413;
                reject(err);
                req.destroy();
                return;
            }
            chunks.push(chunk);
        });
        req.on("end", () => {
            if (aborted) return;
            const raw = Buffer.concat(chunks).toString("utf8").trim();
            if (!raw) {
                resolve({});
                return;
            }
            try {
                resolve(JSON.parse(raw));
            } catch (err) {
                err.statusCode = 400;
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

function decodePluginSegment(pathname, prefix) {
    const raw = pathname.slice(prefix.length);
    return decodeURIComponent(raw);
}

function startWorker() {
    const host = process.env.DATASHEET_WORKER_HOST || "127.0.0.1";
    const port = Number(process.env.DATASHEET_WORKER_PORT || "9092");
    const siteId = process.env.DATASHEET_SITE_ID || process.env.DATASHEET_CELL_ID || "local-site";
    const siteApiUrl = process.env.DATASHEET_SITE_API_URL || process.env.DATASHEET_CELL_API_URL || "http://host.docker.internal:8080";
    const configuredOrigin = originOf(siteApiUrl);
    const workerSecret = (process.env.DATASHEET_WORKER_SECRET || "").trim() || null;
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
        let auth = req.headers["x-site-auth"] || req.headers["x-cell-auth"] || req.headers.authorization || null;
        if (auth && /^bearer /i.test(auth)) {
            auth = auth.slice(7).trim();
        }
        const apiUrl = req.headers["x-site-api-url"] || req.headers["x-cell-api-url"] || siteApiUrl;
        if (!auth && configuredOrigin && originOf(apiUrl) === configuredOrigin) {
            auth = process.env.DATASHEET_AUTH_TOKEN || null;
        }
        const dryRun = String(req.headers["x-datasheet-dry-run"] || "").toLowerCase() === "true";
        const ctx = new RestSiteContext(siteId, apiUrl, datasourceId, auth || null, dryRun);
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
            const reportPlugins = new Set();
            for (const [k, v] of defaultPlugins) {
                if (v.isEndpoint) restEndpoints.add(k);
                if (v.isDatasource) datasources.add(k);
                if (v.isType) typePlugins.add(k);
                if (v.isForm) formPlugins.add(k);
                if (v.isReport) reportPlugins.add(k);
            }
            for (const scoped of artifactPlugins.values()) {
                for (const [k, v] of scoped) {
                    allPlugins.add(k);
                    if (v.isEndpoint) restEndpoints.add(k);
                    if (v.isDatasource) datasources.add(k);
                    if (v.isType) typePlugins.add(k);
                    if (v.isForm) formPlugins.add(k);
                    if (v.isReport) reportPlugins.add(k);
                }
            }
            sendJson(res, 200, {
                status: "UP",
                runtime: "js",
                workerProtocol: WORKER_PROTOCOL_VERSION,
                siteId,
                plugins: [...allPlugins].sort(),
                restEndpoints: [...restEndpoints].sort(),
                datasources: [...datasources].sort(),
                typePlugins: [...typePlugins].sort(),
                formPlugins: [...formPlugins].sort(),
                reportPlugins: [...reportPlugins].sort(),
                loadedArtifacts: [...artifactPlugins.keys()].sort()
            });
            return;
        }

        if (req.method !== "POST") {
            sendJson(res, 405, { error: "Method Not Allowed" });
            return;
        }

        if (workerSecret && !timingSafeSecretEquals(workerSecret, req.headers["x-worker-secret"])) {
            sendJson(res, 401, { error: "Unauthorized worker request" });
            return;
        }

        if (pathname === "/_debug/enable") {
            if (process.env.DATASHEET_WORKER_DEBUG_ALLOWED !== "true") {
                sendJson(res, 403, { error: "Local worker debugging is disabled" });
                return;
            }
            try {
                const inspector = require("node:inspector");
                if (!inspector.url()) {
                    inspector.open(0, "127.0.0.1", false);
                }
                sendJson(res, 200, {
                    enabled: true,
                    wsUrl: inspector.url(),
                    artifactsRoot: fs.existsSync(path.resolve(pluginDir, "artifacts"))
                        ? fs.realpathSync(path.resolve(pluginDir, "artifacts"))
                        : path.resolve(pluginDir, "artifacts")
                });
            } catch (err) {
                sendJson(res, 500, { error: `Failed enabling Node inspector: ${err.message}` });
            }
            return;
        }

        if (pathname === "/_debug/disable") {
            if (process.env.DATASHEET_WORKER_DEBUG_ALLOWED !== "true") {
                sendJson(res, 403, { error: "Local worker debugging is disabled" });
                return;
            }
            try {
                const inspector = require("node:inspector");
                if (inspector.url()) {
                    inspector.close();
                }
            } catch {
                // ignore inspector close errors
            }
            sendJson(res, 200, { enabled: false });
            return;
        }

        let body;
        try {
            body = await readJsonBody(req);
        } catch (err) {
            sendJson(res, err.statusCode || 400, { error: `Invalid request body: ${err.message}` });
            return;
        }

        if (pathname === "/artifacts/load") {
            const artifactKey = String(body.artifactKey || "").trim();
            if (!artifactKey) {
                sendJson(res, 400, { error: "Missing artifactKey" });
                return;
            }
            let safeKey;
            let targetDir;
            try {
                safeKey = sanitizeKey(artifactKey);
                const artifactsRoot = path.resolve(pluginDir, "artifacts");
                targetDir = path.resolve(artifactsRoot, safeKey);
                if (!targetDir.startsWith(artifactsRoot + path.sep)) {
                    sendJson(res, 400, { error: "Failed loading JS artifact: Invalid artifactKey path" });
                    return;
                }
                fs.mkdirSync(targetDir, { recursive: true });
                clearRequireCacheAndDir(targetDir);
                const written = [];

                if (body.files && typeof body.files === "object") {
                    for (const [relName, encoded] of Object.entries(body.files)) {
                        const normRel = String(relName).replace(/\\/g, "/").trim();
                        if (normRel.endsWith(".js") || normRel.endsWith(".cjs") || normRel.endsWith(".json")) {
                            const dest = resolveConfinedRelativeFile(targetDir, normRel, [".js", ".cjs", ".json"], `${safeKey}.js`);
                            fs.mkdirSync(path.dirname(dest), { recursive: true });
                            fs.writeFileSync(dest, decodeBase64OrUtf8(encoded));
                            if (dest.endsWith(".js") || dest.endsWith(".cjs")) {
                                written.push(dest);
                            }
                        }
                    }
                }
                if (body.contentBase64) {
                    const dest = resolveConfinedRelativeFile(targetDir, body.fileName, [".js", ".cjs"], `${safeKey}.js`);
                    fs.mkdirSync(path.dirname(dest), { recursive: true });
                    fs.writeFileSync(dest, Buffer.from(String(body.contentBase64), "base64"));
                    written.push(dest);
                } else if (body.source !== undefined) {
                    const dest = resolveConfinedRelativeFile(targetDir, body.fileName, [".js", ".cjs"], `${safeKey}.js`);
                    fs.mkdirSync(path.dirname(dest), { recursive: true });
                    fs.writeFileSync(dest, String(body.source), "utf8");
                    written.push(dest);
                }

                if (written.length === 0) {
                    sendJson(res, 400, { error: "No .js files provided in artifact payload" });
                    return;
                }

                const scoped = new Map();
                const fileMap = {};
                for (const f of written.sort()) {
                    const rel = path.relative(targetDir, f);
                    const normRel = rel.replace(/\\/g, "/");
                    try {
                        fileMap[normRel] = fs.realpathSync(f);
                    } catch {
                        fileMap[normRel] = path.resolve(f);
                    }
                    if (isTestOrInternalJs(rel)) {
                        continue;
                    }
                    loadJsFile(f, scoped);
                }
                artifactPlugins.set(artifactKey, scoped);
                const jsRevIdx = artifactKey.indexOf(":js:r");
                if (artifactKey.startsWith("workspace:") && jsRevIdx > "workspace:".length) {
                    const prefix = artifactKey.slice(0, jsRevIdx + ":js:r".length);
                    for (const existingKey of [...artifactPlugins.keys()]) {
                        if (existingKey !== artifactKey && existingKey.startsWith(prefix)) {
                            artifactPlugins.delete(existingKey);
                        }
                    }
                }
                sendJson(res, 200, {
                    status: "LOADED",
                    artifactKey,
                    plugins: [...scoped.keys()].sort(),
                    fileMap
                });
            } catch (err) {
                sendJson(res, err.message && err.message.startsWith("Invalid") ? 400 : 500, {
                    error: `Failed loading JS artifact: ${err.message}`
                });
            }
            return;
        }

        const artifactKey = req.headers["x-plugin-artifact"] || parsedUrl.searchParams.get("artifactKey") || null;

        let pluginName;
        try {
            if (pathname.startsWith("/invoke/")) {
                pluginName = decodePluginSegment(pathname, "/invoke/");
            } else if (pathname.startsWith("/endpoint/")) {
                pluginName = decodePluginSegment(pathname, "/endpoint/");
            } else if (pathname.startsWith("/datasource/")) {
                pluginName = decodePluginSegment(pathname, "/datasource/");
            } else if (pathname.startsWith("/type/")) {
                pluginName = decodePluginSegment(pathname, "/type/");
            } else if (pathname.startsWith("/form/")) {
                pluginName = decodePluginSegment(pathname, "/form/");
            } else if (pathname.startsWith("/report/")) {
                pluginName = decodePluginSegment(pathname, "/report/");
            }
        } catch (err) {
            sendJson(res, 400, { error: `Malformed plugin path: ${err.message}` });
            return;
        }

        if (pathname.startsWith("/invoke/")) {
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, { error: `Plugin not loaded in JS worker: ${pluginName}` });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                const fn = target.handleTrigger || target.handle_trigger;
                if (typeof fn !== "function") {
                    sendJson(res, 500, {
                        status: "REJECTED",
                        reason: `JS worker error: Plugin '${pluginName}' does not define handleTrigger`
                    });
                    return;
                }
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => fn.call(target, body, scopedCtx));
                sendJson(res, 200, normalizeActionResponse(raw));
            } catch (err) {
                sendJson(res, 500, { status: "REJECTED", reason: `JS worker error: ${err.message}` });
            }
            return;
        }

        if (pathname.startsWith("/endpoint/")) {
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
                const fn = target.handleRequest || target.handle_request;
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => fn.call(target, body, scopedCtx));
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
                const fn = target.handleDatasource || target.handle_datasource;
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => fn.call(target, body, scopedCtx));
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
                const fn = target.handleType || target.handle_type;
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => fn.call(target, body, scopedCtx));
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
                const explicit = target.handleFormEvent || target.handle_form_event;
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => {
                    if (typeof explicit === "function" && String(body.eventType || "").toUpperCase() !== "DESCRIBE") {
                        return explicit.call(target, body, scopedCtx);
                    }
                    return dispatchFormEvent(target, body, scopedCtx);
                });
                sendJson(res, 200, normalizeFormEventResponse(raw));
            } catch (err) {
                sendJson(res, 500, { statusCode: 500, cancel: true, error: `JS form error: ${err.message}` });
            }
            return;
        }

        if (pathname.startsWith("/report/")) {
            const entry = resolvePlugin(pluginName, artifactKey);
            if (!entry) {
                sendJson(res, 404, { statusCode: 404, cancel: true, error: `Plugin not loaded in JS worker: ${pluginName}` });
                return;
            }
            if (!entry.isReport) {
                sendJson(res, 400, { statusCode: 400, cancel: true, error: `Plugin is not a report code-behind plugin: ${pluginName}` });
                return;
            }
            try {
                const ctx = buildContext(req, body.datasourceId || null, body.transactionId || null);
                const target = entry.target;
                const explicit = target.handleReportEvent || target.handle_report_event;
                const raw = await attachScopedContext(entry, ctx, (scopedCtx) => {
                    if (typeof explicit === "function" && String(body.eventType || "").toUpperCase() !== "DESCRIBE") {
                        return explicit.call(target, body, scopedCtx);
                    }
                    return dispatchReportEvent(target, body, scopedCtx);
                });
                sendJson(res, 200, normalizeReportEventResponse(raw));
            } catch (err) {
                sendJson(res, 500, { statusCode: 500, cancel: true, error: `JS report error: ${err.message}` });
            }
            return;
        }

        sendJson(res, 404, { error: `Not found: ${pathname}` });
    });

    const shutdown = () => {
        server.close(() => process.exit(0));
        setTimeout(() => process.exit(0), 3000).unref();
    };
    process.on("SIGTERM", shutdown);
    process.on("SIGINT", shutdown);

    server.listen(port, host, () => {
        const addr = server.address();
        console.log(
            `Datasheet JS Worker listening on ${host}:${addr.port} (siteId=${siteId}, plugins=${JSON.stringify([...defaultPlugins.keys()])})`
        );
    });
}

startWorker();
