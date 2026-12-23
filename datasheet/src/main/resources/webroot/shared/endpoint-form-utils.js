/**
 * Pure ES helpers for auto-generated REST endpoint & external REST operation forms.
 * Shared across Try Endpoint, Form Runtime, and Form Designer.
 */

const UNSAFE_JSON_KEYS = new Set(["__proto__", "constructor", "prototype"]);
const COMMON_TABLE_KEYS = ["rows", "data", "items", "results", "records", "entries", "models", "endpoints"];
const MAX_FLATTEN_DEPTH = 2;
const MAX_BODY_LEAF_FIELDS = 8;

/**
 * Extracts ordered path parameter names from templates supporting both `:param` and `{param}`.
 * @param {string | null | undefined} pathTemplate
 * @returns {string[]}
 */
export function extractPathParamNames(pathTemplate) {
    if (!pathTemplate || typeof pathTemplate !== "string") return [];
    const names = [];
    const seen = new Set();
    const parts = pathTemplate.trim().split("/").filter(Boolean);
    for (const seg of parts) {
        let name = null;
        if (seg.startsWith(":") && seg.length > 1) {
            name = seg.slice(1);
        } else if (seg.startsWith("{") && seg.endsWith("}") && seg.length > 2) {
            name = seg.slice(1, -1);
        }
        if (name && !seen.has(name)) {
            seen.add(name);
            names.push(name);
        }
    }
    return names;
}

/**
 * Substitutes `:param` and `{param}` segments in a path template with URL-encoded values.
 * Leaves placeholder intact if no non-empty value is supplied.
 * @param {string | null | undefined} pathTemplate
 * @param {Record<string, any> | null | undefined} pathValues
 * @returns {string}
 */
export function substitutePathTemplate(pathTemplate, pathValues) {
    const raw = (pathTemplate && typeof pathTemplate === "string") ? pathTemplate.trim() : "/";
    const normalized = raw.startsWith("/") ? raw : `/${raw}`;
    const map = pathValues && typeof pathValues === "object" ? pathValues : {};
    const parts = normalized.split("/");
    return parts.map((seg, idx) => {
        if (idx === 0 && seg === "") return "";
        let name = null;
        if (seg.startsWith(":") && seg.length > 1) name = seg.slice(1);
        else if (seg.startsWith("{") && seg.endsWith("}") && seg.length > 2) name = seg.slice(1, -1);
        if (!name) return seg;
        const val = map[name];
        if (val === undefined || val === null || String(val) === "") return seg;
        return encodeURIComponent(String(val));
    }).join("/") || "/";
}

/**
 * Parses an edited URL string back into path parameter values and query parameter values.
 * @param {string} rawUrl
 * @param {string} pathTemplate
 * @param {boolean} isHosted
 * @returns {{ pathParams: Record<string, string>, queryParams: Record<string, string> }}
 */
export function parseUrlIntoParams(rawUrl, pathTemplate, isHosted) {
    const pathParams = {};
    const queryParams = {};
    const text = String(rawUrl || "").trim();
    if (!text) return { pathParams, queryParams };

    const qIdx = text.indexOf("?");
    let pathPart = qIdx >= 0 ? text.slice(0, qIdx) : text;
    const queryPart = qIdx >= 0 ? text.slice(qIdx + 1) : "";

    if (isHosted) {
        const scopedMatch = pathPart.match(/^\/datasheets\/[^/]+\/endpoints(?=\/|$)/i);
        if (scopedMatch) {
            pathPart = pathPart.slice(scopedMatch[0].length) || "/";
        } else if (pathPart.startsWith("/endpoints")) {
            pathPart = pathPart.slice("/endpoints".length) || "/";
        }
    }
    const tmplSegs = String(pathTemplate || "/").trim().split("/").filter(Boolean);
    const actualSegs = pathPart.trim().split("/").filter(Boolean);
    if (tmplSegs.length === actualSegs.length) {
        for (let i = 0; i < tmplSegs.length; i++) {
            const t = tmplSegs[i];
            let name = null;
            if (t.startsWith(":") && t.length > 1) name = t.slice(1);
            else if (t.startsWith("{") && t.endsWith("}") && t.length > 2) name = t.slice(1, -1);
            if (name) {
                const rawActual = actualSegs[i];
                if (rawActual !== t && rawActual !== `:${name}` && rawActual !== `{${name}}`) {
                    try {
                        pathParams[name] = decodeURIComponent(rawActual);
                    } catch {
                        pathParams[name] = rawActual;
                    }
                }
            }
        }
    }
    if (queryPart) {
        const sp = new URLSearchParams(queryPart);
        for (const [k, v] of sp.entries()) {
            queryParams[k] = v;
        }
    }
    return { pathParams, queryParams };
}

/**
 * Safely sets a value at a dotted JSON path, rejecting prototype-pollution keys.
 * @param {Record<string, any>} target
 * @param {string} jsonPath
 * @param {any} value
 */
export function setNestedJsonPath(target, jsonPath, value) {
    if (!target || typeof target !== "object" || !jsonPath) return;
    const parts = String(jsonPath).split(".").filter(Boolean);
    if (parts.length === 0) return;
    for (const part of parts) {
        if (UNSAFE_JSON_KEYS.has(part)) return;
    }
    let cur = target;
    for (let i = 0; i < parts.length - 1; i++) {
        const key = parts[i];
        if (!cur[key] || typeof cur[key] !== "object" || Array.isArray(cur[key])) {
            cur[key] = {};
        }
        cur = cur[key];
    }
    cur[parts[parts.length - 1]] = value;
}

/**
 * Safely reads a value at a dotted JSON path.
 * @param {any} root
 * @param {string} jsonPath
 * @returns {any}
 */
export function getNestedJsonPath(root, jsonPath) {
    if (!root || typeof root !== "object" || !jsonPath) return undefined;
    const parts = String(jsonPath).split(".").filter(Boolean);
    let cur = root;
    for (const part of parts) {
        if (UNSAFE_JSON_KEYS.has(part)) return undefined;
        if (cur && typeof cur === "object" && Object.prototype.hasOwnProperty.call(cur, part)) {
            cur = cur[part];
        } else {
            return undefined;
        }
    }
    return cur;
}

/**
 * Coerces a form input value according to its JSON Schema type.
 * @param {any} rawValue
 * @param {string} fieldType
 * @returns {{ ok: boolean, value: any, error?: string }}
 */
export function coerceEndpointValue(rawValue, fieldType) {
    const t = String(fieldType || "string").toLowerCase();
    if (rawValue === undefined || rawValue === null) {
        return { ok: true, value: undefined };
    }
    if (t === "boolean") {
        if (typeof rawValue === "boolean") return { ok: true, value: rawValue };
        const s = String(rawValue).trim().toLowerCase();
        if (s === "") return { ok: true, value: undefined };
        if (["true", "1", "yes", "on"].includes(s)) return { ok: true, value: true };
        if (["false", "0", "no", "off"].includes(s)) return { ok: true, value: false };
        return { ok: false, value: undefined, error: "Must be true or false." };
    }
    if (t === "integer") {
        if (typeof rawValue === "number") {
            if (!Number.isFinite(rawValue) || !Number.isInteger(rawValue)) {
                return { ok: false, value: undefined, error: "Must be an integer." };
            }
            return { ok: true, value: rawValue };
        }
        const s = String(rawValue).trim();
        if (s === "") return { ok: true, value: undefined };
        if (!/^-?\d+$/.test(s)) {
            return { ok: false, value: undefined, error: "Must be an integer." };
        }
        return { ok: true, value: Number.parseInt(s, 10) };
    }
    if (t === "number") {
        if (typeof rawValue === "number") {
            if (!Number.isFinite(rawValue)) {
                return { ok: false, value: undefined, error: "Must be a valid number." };
            }
            return { ok: true, value: rawValue };
        }
        const s = String(rawValue).trim();
        if (s === "") return { ok: true, value: undefined };
        const n = Number(s);
        if (!Number.isFinite(n)) {
            return { ok: false, value: undefined, error: "Must be a valid number." };
        }
        return { ok: true, value: n };
    }
    if (t === "json" || t === "object" || t === "array") {
        if (typeof rawValue === "object") {
            return { ok: true, value: rawValue };
        }
        const s = String(rawValue).trim();
        if (s === "") return { ok: true, value: undefined };
        try {
            return { ok: true, value: JSON.parse(s) };
        } catch (err) {
            return { ok: false, value: undefined, error: `Invalid JSON: ${err?.message || "parse error"}` };
        }
    }
    const str = String(rawValue);
    if (str === "") return { ok: true, value: undefined };
    return { ok: true, value: str };
}

/**
 * Validates and builds a structured HTTP request from an `endpointCall` config and current form values.
 * @param {any} endpointCall
 * @param {Record<string, any>} values
 */
export function buildStructuredEndpointRequest(endpointCall, values) {
    const safeCall = endpointCall && typeof endpointCall === "object" ? endpointCall : {};
    const safeVals = values && typeof values === "object" ? values : {};
    const errors = {};
    let firstField = null;
    const recordErr = (fieldName, msg) => {
        if (!errors[fieldName]) {
            errors[fieldName] = msg;
            if (!firstField) firstField = fieldName;
        }
    };

    const pathParams = {};
    for (const p of safeCall.pathParams || []) {
        const key = p.fieldName || p.name;
        const raw = safeVals[key];
        if (raw === undefined || raw === null || String(raw).trim() === "") {
            recordErr(key, `Path parameter '${p.name}' is required.`);
            continue;
        }
        pathParams[p.name] = String(raw).trim();
    }

    const queryParams = {};
    const sp = new URLSearchParams();
    for (const q of safeCall.queryParams || []) {
        const key = q.fieldName || q.name;
        const raw = safeVals[key];
        const isBlank = raw === undefined || raw === null || (typeof raw === "string" && raw.trim() === "");
        if (isBlank) {
            if (q.required) {
                recordErr(key, `Query parameter '${q.name}' is required.`);
            }
            continue;
        }
        const coerced = coerceEndpointValue(raw, q.type || "string");
        if (!coerced.ok) {
            recordErr(key, `'${q.name}': ${coerced.error}`);
            continue;
        }
        if (coerced.value !== undefined) {
            const strVal = typeof coerced.value === "object" ? JSON.stringify(coerced.value) : String(coerced.value);
            queryParams[q.name] = strVal;
            sp.set(q.name, strVal);
        }
    }

    let body = undefined;
    let hasBody = false;
    const bodyMode = String(safeCall.bodyMode || "NONE").toUpperCase();
    const method = String(safeCall.method || "GET").toUpperCase();
    const canSendBody = method !== "GET" && method !== "HEAD";

    if (bodyMode === "RAW_JSON" && canSendBody) {
        const rawField = safeCall.rawBodyField || "body";
        const raw = safeVals[rawField];
        const isBlank = raw === undefined || raw === null || (typeof raw === "string" && raw.trim() === "");
        if (!isBlank) {
            const coerced = coerceEndpointValue(raw, "json");
            if (!coerced.ok) {
                recordErr(rawField, coerced.error || "Invalid JSON payload.");
            } else if (coerced.value !== undefined) {
                body = coerced.value;
                hasBody = true;
            }
        }
    } else if (bodyMode === "FIELDS" && canSendBody) {
        const payload = {};
        for (const f of safeCall.bodyFields || []) {
            const key = f.fieldName || f.name;
            const raw = safeVals[key];
            const isBlank = raw === undefined || raw === null || (typeof raw === "string" && raw.trim() === "");
            if (isBlank) {
                if (f.required) {
                    recordErr(key, `Field '${f.name}' is required.`);
                }
                continue;
            }
            const coerced = coerceEndpointValue(raw, f.type || "string");
            if (!coerced.ok) {
                recordErr(key, `'${f.name}': ${coerced.error}`);
                continue;
            }
            if (coerced.value !== undefined) {
                setNestedJsonPath(payload, f.jsonPath || f.name, coerced.value);
                hasBody = true;
            }
        }
        if (hasBody || (safeCall.bodyFields || []).length > 0) {
            body = payload;
            hasBody = true;
        }
    }

    const resolvedPath = substitutePathTemplate(safeCall.pathTemplate || "/", pathParams);
    const qs = sp.toString();
    const queryString = qs ? `?${qs}` : "";

    return {
        ok: Object.keys(errors).length === 0,
        errors,
        firstField,
        resolvedPath,
        pathParams,
        queryParams,
        queryString,
        body,
        hasBody
    };
}

function isPlainObject(v) {
    return Boolean(v) && typeof v === "object" && !Array.isArray(v);
}

/**
 * Extracts tabular `{ columns, rows }` from a JSON response payload when possible, or returns `null`.
 * @param {any} payload
 * @returns {{ columns: string[], rows: Record<string, any>[] } | null}
 */
export function extractTabularResponseRows(payload) {
    if (!payload) return null;
    /** @type {any[] | null} */
    let arr = null;
    if (Array.isArray(payload)) {
        arr = payload;
    } else if (isPlainObject(payload)) {
        for (const key of COMMON_TABLE_KEYS) {
            if (Array.isArray(payload[key]) && payload[key].length > 0 && payload[key].every(isPlainObject)) {
                arr = payload[key];
                break;
            }
        }
        if (!arr) {
            const candidates = Object.keys(payload).filter(k =>
                Array.isArray(payload[k]) && payload[k].length > 0 && payload[k].every(isPlainObject)
            );
            if (candidates.length === 1) {
                arr = payload[candidates[0]];
            }
        }
    }
    if (!arr || arr.length === 0 || !arr.every(isPlainObject)) {
        return null;
    }
    const cols = [];
    const seen = new Set();
    for (const row of arr) {
        for (const k of Object.keys(row)) {
            if (!seen.has(k)) {
                seen.add(k);
                cols.push(k);
            }
        }
    }
    if (cols.length === 0) return null;
    return { columns: cols, rows: arr };
}

function humanizeLabel(raw) {
    if (!raw) return "";
    return String(raw)
        .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
        .replace(/[_-]+/g, " ")
        .trim()
        .split(/\s+/)
        .map(part => {
            const lower = part.toLowerCase();
            if (["id", "sku", "uuid", "url", "api"].includes(lower)) return lower.toUpperCase();
            return lower.charAt(0).toUpperCase() + lower.slice(1);
        })
        .join(" ");
}

function sanitizeFieldNameClient(raw) {
    const cleaned = String(raw || "").trim().replace(/[^A-Za-z0-9_]+/g, "_").replace(/^_+|_+$/g, "");
    if (!cleaned) return "field";
    return /^\d/.test(cleaned) ? `p_${cleaned}` : cleaned;
}

function allocateFieldNameClient(raw, sectionPrefix, used) {
    const base = sanitizeFieldNameClient(raw);
    if (!used.has(base.toLowerCase())) {
        used.add(base.toLowerCase());
        return base;
    }
    const prefixed = `${sectionPrefix}_${base}`;
    if (!used.has(prefixed.toLowerCase())) {
        used.add(prefixed.toLowerCase());
        return prefixed;
    }
    let i = 2;
    while (used.has(`${prefixed}_${i}`.toLowerCase())) i++;
    const next = `${prefixed}_${i}`;
    used.add(next.toLowerCase());
    return next;
}

function inferTypeClient(val) {
    if (val === null || val === undefined) return "string";
    if (typeof val === "boolean") return "boolean";
    if (typeof val === "number") return Number.isInteger(val) ? "integer" : "number";
    if (Array.isArray(val)) return "array";
    if (typeof val === "object") return "object";
    return "string";
}

function widgetTypeClient(type, format, enumValues, name) {
    if (Array.isArray(enumValues) && enumValues.length > 0) return "SELECT";
    const t = String(type || "string").toLowerCase();
    const f = String(format || "").toLowerCase();
    if (t === "boolean") return "CHECKBOX";
    if (t === "integer" || t === "number") return "NUMBER_INPUT";
    if (t === "object" || t === "array" || t === "json") return "JSON_EDITOR";
    if (f === "date") return "DATE_PICKER";
    if (f === "date-time" || f === "datetime") return "DATETIME_PICKER";
    if (f === "uuid") return "UUID_INPUT";
    if (["prompt", "input", "notes", "message", "description", "body", "content"].includes(String(name || "").toLowerCase())) {
        return "TEXT_AREA";
    }
    return "TEXT_INPUT";
}

function flattenSchemaClient(schema, prefix, sampleHint, depth, out, used) {
    const props = schema?.properties;
    if (!isPlainObject(props) || Object.keys(props).length === 0) return true;
    const reqSet = new Set(Array.isArray(schema.required) ? schema.required.map(String) : []);
    for (const [propName, rawProp] of Object.entries(props)) {
        if (out.length >= MAX_BODY_LEAF_FIELDS) return true;
        const prop = isPlainObject(rawProp) ? rawProp : {};
        const jsonPath = prefix ? `${prefix}.${propName}` : propName;
        const propType = prop.type
            ? String(Array.isArray(prop.type) ? (prop.type.find(x => x !== "null") || "string") : prop.type).toLowerCase()
            : (isPlainObject(prop.properties) ? "object" : (prop.items ? "array" : "string"));
        const isNestedObj = (propType === "object" || isPlainObject(prop.properties))
            && isPlainObject(prop.properties) && Object.keys(prop.properties).length > 0;
        if (isNestedObj && depth < MAX_FLATTEN_DEPTH) {
            if (flattenSchemaClient(prop, jsonPath, sampleHint, depth + 1, out, used)) {
                if (out.length >= MAX_BODY_LEAF_FIELDS) return true;
                out.push({
                    name: propName,
                    fieldName: allocateFieldNameClient(jsonPath.replace(/\./g, "_"), "body", used),
                    jsonPath,
                    section: "BODY",
                    label: prop.title || humanizeLabel(jsonPath.replace(/\./g, " ")),
                    type: "object",
                    format: null,
                    widgetType: "JSON_EDITOR",
                    required: reqSet.has(propName),
                    defaultValue: getNestedJsonPath(sampleHint, jsonPath) ?? {},
                    description: prop.description || null,
                    enumValues: null
                });
            }
            continue;
        }
        const enumValues = Array.isArray(prop.enum) && prop.enum.length > 0 ? prop.enum.map(String) : null;
        let defVal = prop.default !== undefined ? prop.default : (prop.example !== undefined ? prop.example : getNestedJsonPath(sampleHint, jsonPath));
        if (defVal === undefined) defVal = null;
        out.push({
            name: propName,
            fieldName: allocateFieldNameClient(jsonPath.replace(/\./g, "_"), "body", used),
            jsonPath,
            section: "BODY",
            label: prop.title || humanizeLabel(jsonPath.replace(/\./g, " ")),
            type: propType,
            format: prop.format || null,
            widgetType: widgetTypeClient(propType, prop.format, enumValues, propName),
            required: reqSet.has(propName),
            defaultValue: defVal,
            description: prop.description || null,
            enumValues,
            min: typeof prop.minimum === "number" ? prop.minimum : null,
            max: typeof prop.maximum === "number" ? prop.maximum : null,
            minLength: typeof prop.minLength === "number" ? prop.minLength : null,
            maxLength: typeof prop.maxLength === "number" ? prop.maxLength : null,
            pattern: prop.pattern || null
        });
    }
    return false;
}

function flattenSampleClient(obj, prefix, depth, out, used) {
    for (const [key, val] of Object.entries(obj)) {
        if (out.length >= MAX_BODY_LEAF_FIELDS) return true;
        const jsonPath = prefix ? `${prefix}.${key}` : key;
        if (isPlainObject(val) && Object.keys(val).length > 0 && depth < MAX_FLATTEN_DEPTH) {
            if (flattenSampleClient(val, jsonPath, depth + 1, out, used)) return true;
            continue;
        }
        const type = inferTypeClient(val);
        out.push({
            name: key,
            fieldName: allocateFieldNameClient(jsonPath.replace(/\./g, "_"), "body", used),
            jsonPath,
            section: "BODY",
            label: humanizeLabel(jsonPath.replace(/\./g, " ")),
            type,
            format: null,
            widgetType: widgetTypeClient(type, null, null, key),
            required: false,
            defaultValue: val,
            description: null,
            enumValues: null
        });
    }
    return false;
}

function parseMaybeJson(val) {
    if (typeof val !== "string") return val;
    const trimmed = val.trim();
    if (!trimmed) return null;
    try {
        return JSON.parse(trimmed);
    } catch {
        return null;
    }
}

/**
 * Builds an immediate client-side endpoint descriptor from an Endpoints row or RestActionMapping
 * so Try Endpoint renders structured fields instantly before `/form-spec` resolves.
 * @param {"hosted"|"rest-proxy"} mode
 * @param {any} sourceObj
 * @param {string | null} restId
 */
export function buildClientEndpointDescriptor(mode, sourceObj, restId = null) {
    const isHosted = mode === "hosted";
    const method = String(sourceObj?.method || (isHosted ? "GET" : "POST")).toUpperCase();
    const pathTemplate = sourceObj?.pathTemplate || "/";
    const used = new Set();

    const defaultParamsObj = parseMaybeJson(sourceObj?.defaultParams);
    const defaultParams = isPlainObject(defaultParamsObj) ? defaultParamsObj : {};
    const requestSchemaObj = parseMaybeJson(sourceObj?.requestSchema);
    const requestSchema = isPlainObject(requestSchemaObj) ? requestSchemaObj : null;
    const sampleBody = parseMaybeJson(sourceObj?.sampleBody);

    // Path params
    const declaredPathMap = new Map();
    if (Array.isArray(sourceObj?.pathParams)) {
        for (const p of sourceObj.pathParams) {
            if (p?.name) declaredPathMap.set(p.name, p);
        }
    }
    const pathParams = [];
    const pathNameSet = new Set();
    for (const pName of extractPathParamNames(pathTemplate)) {
        pathNameSet.add(pName);
        const spec = declaredPathMap.get(pName);
        let defVal = spec?.defaultValue ?? defaultParams[pName] ?? null;
        if (defVal === null || defVal === undefined) {
            if (pName.toLowerCase() === "sku") defVal = "SKU-1001";
            else if (pName.toLowerCase() === "id") defVal = "1";
        }
        const type = spec?.type ? String(spec.type).toLowerCase() : inferTypeClient(defVal);
        const enumValues = Array.isArray(spec?.enum) && spec.enum.length > 0 ? spec.enum.map(String) : null;
        pathParams.push({
            name: pName,
            fieldName: allocateFieldNameClient(pName, "path", used),
            jsonPath: null,
            section: "PATH",
            label: humanizeLabel(pName),
            type,
            format: spec?.format || null,
            widgetType: widgetTypeClient(type, spec?.format, enumValues, pName),
            required: true,
            defaultValue: defVal,
            description: spec?.description || null,
            enumValues
        });
    }

    // Query params
    const queryParams = [];
    if (isHosted) {
        for (const [k, v] of Object.entries(defaultParams)) {
            if (pathNameSet.has(k) || k.startsWith("body.")) continue;
            const type = inferTypeClient(v);
            queryParams.push({
                name: k,
                fieldName: allocateFieldNameClient(k, "query", used),
                jsonPath: null,
                section: "QUERY",
                label: humanizeLabel(k),
                type,
                format: null,
                widgetType: widgetTypeClient(type, null, null, k),
                required: false,
                defaultValue: v,
                description: null,
                enumValues: null
            });
        }
    } else if (Array.isArray(sourceObj?.queryParams)) {
        for (const qp of sourceObj.queryParams) {
            if (!qp?.name) continue;
            const type = qp.type ? String(qp.type).toLowerCase() : inferTypeClient(qp.defaultValue);
            const enumValues = Array.isArray(qp.enum) && qp.enum.length > 0 ? qp.enum.map(String) : null;
            queryParams.push({
                name: qp.name,
                fieldName: allocateFieldNameClient(qp.name, "query", used),
                jsonPath: null,
                section: "QUERY",
                label: humanizeLabel(qp.name),
                type,
                format: qp.format || null,
                widgetType: widgetTypeClient(type, qp.format, enumValues, qp.name),
                required: Boolean(qp.required),
                defaultValue: qp.defaultValue ?? null,
                description: qp.description || null,
                enumValues
            });
        }
    }

    // Body fields
    const acceptsBody = method === "POST" || method === "PUT" || method === "PATCH" || method === "*"
        || Boolean(requestSchema) || (sampleBody !== null && sampleBody !== undefined);
    let bodyMode = "NONE";
    let bodyFields = [];
    if (acceptsBody) {
        if (requestSchema && isPlainObject(requestSchema.properties) && Object.keys(requestSchema.properties).length > 0) {
            const tempUsed = new Set(used);
            const collected = [];
            const overflow = flattenSchemaClient(requestSchema, "", sampleBody, 0, collected, tempUsed);
            if (!overflow && collected.length > 0) {
                collected.forEach(f => used.add(f.fieldName.toLowerCase()));
                bodyMode = "FIELDS";
                bodyFields = collected;
            }
        } else if (isPlainObject(sampleBody) && Object.keys(sampleBody).length > 0) {
            const tempUsed = new Set(used);
            const collected = [];
            const overflow = flattenSampleClient(sampleBody, "", 0, collected, tempUsed);
            if (!overflow && collected.length > 0) {
                collected.forEach(f => used.add(f.fieldName.toLowerCase()));
                bodyMode = "FIELDS";
                bodyFields = collected;
            }
        }
        if (bodyMode === "NONE") {
            bodyMode = "RAW_JSON";
            bodyFields = [{
                name: "body",
                fieldName: allocateFieldNameClient("body", "body", used),
                jsonPath: null,
                section: "RAW_BODY",
                label: "JSON Payload",
                type: "json",
                format: null,
                widgetType: "JSON_EDITOR",
                required: false,
                defaultValue: sampleBody ?? {},
                description: "Raw JSON request body",
                enumValues: null
            }];
        }
    }

    return {
        scope: isHosted ? "HOSTED" : "REST_OPERATION",
        endpointId: isHosted ? (sourceObj?.endpointId || null) : null,
        restId: isHosted ? null : restId,
        operationName: isHosted ? null : (sourceObj?.name || null),
        method,
        pathTemplate,
        baseUrl: isHosted ? "/endpoints" : null,
        title: isHosted ? `${method} ${pathTemplate}` : `${sourceObj?.name || method} (${method} ${pathTemplate})`,
        description: sourceObj?.description || null,
        handlerKind: isHosted ? (sourceObj?.handlerKind || "PLUGIN") : "REST_OPERATION",
        bodyMode,
        pathParams,
        queryParams,
        bodyFields,
        sampleBody: sampleBody ?? (acceptsBody ? {} : null),
        requestSchema
    };
}
