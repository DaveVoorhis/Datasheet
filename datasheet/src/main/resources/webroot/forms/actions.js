import {
    evaluateFormCondition,
    evaluateFormExpression,
    interpolateFormTemplate
} from "../form-expr.js";
import { buildStructuredEndpointRequest } from "../shared/endpoint-form-utils.js";
import { showRowConflictModal } from "../shared/conflict-modal.js";
import {
    cloneFormDef,
    resolveDatasourceApiPaths,
    generateUuidV4,
    findColumnSchema,
    isViewDatasource,
    normalizeComparableValue
} from "./helpers.js";

/**
 * Strips whitespace and an optional leading `updates/` prefix (case-insensitive).
 * @param {any} raw
 * @returns {string}
 */
export function normalizeUpdateId(raw) {
    if (raw == null) return "";
    let s = String(raw).trim();
    if (/^updates\//i.test(s)) {
        s = s.slice("updates/".length).trim();
    }
    return s;
}

/**
 * Evaluates RUN_UPDATE `paramMappings` against a form expression context.
 * @param {any} paramMappings
 * @param {Record<string, any>} exprCtx
 * @returns {{ ok: boolean, params?: Record<string, any>, error?: string, paramName?: string }}
 */
export function resolveRunUpdateParams(paramMappings, exprCtx = {}) {
    /** @type {Record<string, any>} */
    const params = {};
    if (!paramMappings || typeof paramMappings !== "object" || Array.isArray(paramMappings)) {
        return { ok: true, params };
    }
    for (const [rawKey, rawSpec] of Object.entries(paramMappings)) {
        let key = String(rawKey || "").trim();
        if (/^param\./i.test(key)) {
            key = key.slice("param.".length).trim();
        }
        if (!key) continue;
        if (rawSpec === null || rawSpec === undefined) continue;
        if (typeof rawSpec !== "string") {
            params[key] = rawSpec;
            continue;
        }
        const trimmed = rawSpec.trim();
        if (!trimmed) continue;
        if (trimmed.startsWith("=")) {
            const evalRes = evaluateFormExpression(trimmed, exprCtx);
            if (!evalRes.ok) {
                return {
                    ok: false,
                    paramName: key,
                    error: `Invalid expression for parameter '${key}': ${evalRes.error}`
                };
            }
            if (evalRes.value !== null && evalRes.value !== undefined && String(evalRes.value).trim() !== "") {
                params[key] = evalRes.value;
            }
            continue;
        }
        const singleTemplateMatch = trimmed.match(/^\{\{([\s\S]*?)}}$/);
        if (singleTemplateMatch && !singleTemplateMatch[1].includes("{{") && !singleTemplateMatch[1].includes("}}")) {
            const evalRes = evaluateFormExpression(singleTemplateMatch[1], exprCtx);
            if (!evalRes.ok) {
                return {
                    ok: false,
                    paramName: key,
                    error: `Invalid expression for parameter '${key}': ${evalRes.error}`
                };
            }
            if (evalRes.value !== null && evalRes.value !== undefined && String(evalRes.value).trim() !== "") {
                params[key] = evalRes.value;
            }
            continue;
        }
        if (rawSpec.includes("{{")) {
            const interpolated = interpolateFormTemplate(rawSpec, exprCtx);
            if (interpolated.trim() !== "") {
                params[key] = interpolated;
            }
            continue;
        }
        params[key] = rawSpec;
    }
    return { ok: true, params };
}

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormActions {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
    }

    setRuntimeStatus(kind, msg) {
        const el = document.getElementById("form-runtime-status");
        if (!el) return;
        if (!msg) {
            el.classList.add("hidden");
            el.textContent = "";
            return;
        }
        const normalized = (kind === "error" || kind === "warn" || kind === "info") ? kind : "ok";
        el.className = `inline-status ${normalized}`;
        el.textContent = msg;
        el.classList.remove("hidden");
    }

    async validateRuntimeValues(form, values = this.ctrl.runtimeState.values, { isNewRecord = this.ctrl.runtimeState.isNewRecord, subforms = this.ctrl.runtimeState.subformData } = {}) {
        const errors = {};
        let firstField = null;
        const exprCtx = { values: values || {}, subforms: subforms || {}, isNewRecord };
        const customTypes = this.ctrl.deps.getCellInfo()?.datasheetTypes || this.ctrl.deps.getCellInfo()?.types || [];

        const recordErr = (field, msg) => {
            if (!errors[field]) {
                errors[field] = msg;
                if (!firstField) firstField = field;
            }
        };

        for (const cell of form.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget) continue;
            const w = cell.widget;
            if (!w.fieldName) continue;
            const props = w.properties || {};
            if (w.visible === false || (props.visibleWhen && !evaluateFormCondition(props.visibleWhen, exprCtx))) {
                continue;
            }

            const val = values[w.fieldName];
            const label = w.label || w.fieldName;
            const isReq = Boolean(w.required) || (props.requiredWhen ? evaluateFormCondition(props.requiredWhen, exprCtx) : false);
            if (isReq && (val == null || String(val).trim() === "")) {
                recordErr(w.fieldName, `Field '${label}' is required.`);
                continue;
            }
            if (val == null || String(val) === "") continue;

            if (String(w.type).toUpperCase() === "JSON_EDITOR" && typeof val === "string") {
                try {
                    JSON.parse(val);
                } catch {
                    recordErr(w.fieldName, `'${label}' must be valid JSON.`);
                    continue;
                }
            }

            if (w.validation) {
                const v = w.validation;
                const s = String(val);
                if (v.minLength != null && s.length < v.minLength) {
                    recordErr(w.fieldName, v.message || `'${label}' must be at least ${v.minLength} characters.`);
                    continue;
                }
                if (v.maxLength != null && s.length > v.maxLength) {
                    recordErr(w.fieldName, v.message || `'${label}' must be at most ${v.maxLength} characters.`);
                    continue;
                }
                if (v.min != null || v.max != null || v.step != null) {
                    const num = Number(val);
                    if (Number.isNaN(num)) {
                        recordErr(w.fieldName, v.message || `'${label}' must be a valid number.`);
                        continue;
                    }
                    if (v.min != null && num < v.min) {
                        recordErr(w.fieldName, v.message || `'${label}' must be >= ${v.min}.`);
                        continue;
                    }
                    if (v.max != null && num > v.max) {
                        recordErr(w.fieldName, v.message || `'${label}' must be <= ${v.max}.`);
                        continue;
                    }
                }
                if (v.pattern) {
                    try {
                        const re = new RegExp(v.pattern);
                        if (!re.test(s)) {
                            recordErr(w.fieldName, v.message || `'${label}' does not match required pattern.`);
                            continue;
                        }
                    } catch {
                        // ignore invalid pattern
                    }
                }
                if (v.customType) {
                    const typeDef = customTypes.find(t => String(t.name || "").toUpperCase() === String(v.customType).toUpperCase());
                    if (typeDef?.pattern) {
                        try {
                            const re = new RegExp(typeDef.pattern);
                            if (!re.test(s)) {
                                recordErr(w.fieldName, v.message || `'${label}' is not a valid ${v.customType}.`);
                            }
                        } catch {
                            // ignore
                        }
                    } else if (typeDef && typeDef.kind && String(typeDef.kind).toUpperCase() !== "BUILTIN") {
                        const res = await this.ctrl.deps.apiJson(`/api/v1/types/${encodeURIComponent(v.customType)}/validate`, {
                            method: "POST",
                            body: JSON.stringify({
                                value: val,
                                datasourceId: form.datasourceId,
                                tableName: form.tableName,
                                columnName: w.fieldName
                            }),
                            skipDisconnectModal: true,
                            isMutation: false
                        });
                        if (res.ok && res.data && res.data.valid === false) {
                            recordErr(w.fieldName, res.data.message || v.message || `'${label}' failed ${v.customType} validation.`);
                        }
                    }
                }
            }
        }
        return {
            valid: Object.keys(errors).length === 0,
            errors,
            firstField
        };
    }

    paintRuntimeValidationErrors(errors, firstField) {
        this.ctrl.runtimeState.fieldErrors = errors || {};
        const cardWrap = document.getElementById("form-runtime-card-wrap");
        if (!cardWrap) return;

        cardWrap.querySelectorAll(".form-grid-cell.is-invalid").forEach(el => el.classList.remove("is-invalid"));
        cardWrap.querySelectorAll(".is-invalid").forEach(el => el.classList.remove("is-invalid"));
        cardWrap.querySelectorAll(".form-field-error").forEach(el => {
            el.textContent = "";
            el.classList.add("hidden");
        });

        for (const [field, msg] of Object.entries(errors || {})) {
            cardWrap.querySelectorAll("[data-error-field]").forEach(errEl => {
                if (errEl.getAttribute("data-error-field") === field) {
                    errEl.textContent = msg;
                    errEl.classList.remove("hidden");
                    const cellEl = errEl.closest(".form-grid-cell");
                    cellEl?.classList.add("is-invalid");
                    cellEl?.querySelectorAll("input, select, textarea").forEach(ctrl => ctrl.classList.add("is-invalid"));
                }
            });
        }

        if (firstField) {
            const targetErr = Array.from(cardWrap.querySelectorAll("[data-error-field]"))
                .find(el => el.getAttribute("data-error-field") === firstField);
            const focusTarget = targetErr?.closest(".form-widget-wrap")?.querySelector("input, select, textarea");
            if (focusTarget && typeof focusTarget.focus === "function") {
                focusTarget.focus();
            }
        }
    }

    async handleFormAction(rawAction) {
        const isObj = rawAction && typeof rawAction === "object";
        const action = String(isObj ? (rawAction.action || "SUBMIT") : (rawAction || "SUBMIT")).toUpperCase();
        const widget = isObj ? rawAction.widget : null;
        const wProps = widget?.properties || {};
        const form = this.ctrl.runtimeState.form;
        if (!form) return;

        if (this.ctrl.isAppReadOnly?.()
                && (action === "NEW" || action === "DUPLICATE" || action === "SUBMIT" || action === "SAVE"
                    || action === "DELETE" || action === "CODE_BEHIND" || action === "SET_FIELDS" || action === "RESET")) {
            this.setRuntimeStatus("error", "This application is read-only.");
            return;
        }

        if (action === "NEW") {
            if (!this.ctrl.confirmDiscardDirtyIfNeeded()) return;
            this.ctrl.runtime.setRuntimeRecord(form, 0, { isNew: true });
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                await this.ctrl.codeBehind.dispatchCodeBehindEvent("RECORD_NEW");
            }
            return;
        }
        if (action === "DUPLICATE") {
            if (!this.ctrl.confirmDiscardDirtyIfNeeded()) return;
            const cloned = { ...this.ctrl.runtimeState.values };
            for (const pk of this.ctrl.runtimeState.schema?.primaryKeyColumns || []) {
                const colMeta = findColumnSchema(this.ctrl.runtimeState.schema, pk);
                if (String(colMeta?.datasheetType || "").toUpperCase() === "UUID") {
                    cloned[pk] = generateUuidV4();
                } else {
                    delete cloned[pk];
                }
            }
            this.ctrl.runtime.setRuntimeRecord(form, 0, { isNew: true, valuesOverride: cloned });
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Cloned record as new unsaved draft.");
            if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                await this.ctrl.codeBehind.dispatchCodeBehindEvent("RECORD_NEW");
            }
            return;
        }
        if (action === "RESET") {
            const wasNew = this.ctrl.runtimeState.isNewRecord || !this.ctrl.runtimeState.rows[this.ctrl.runtimeState.recordIndex];
            if (!wasNew) {
                this.ctrl.runtime.setRuntimeRecord(form, this.ctrl.runtimeState.recordIndex, { isNew: false });
            } else {
                this.ctrl.runtime.setRuntimeRecord(form, 0, { isNew: true });
            }
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Form values reset.");
            if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                await this.ctrl.codeBehind.dispatchCodeBehindEvent(wasNew ? "RECORD_NEW" : "RECORD_CURRENT");
            }
            return;
        }
        if (action === "CODE_BEHIND") {
            await this.ctrl.codeBehind.dispatchCodeBehindEvent("WIDGET_CLICK", {
                widgetId: widget?.widgetId || null,
                handlerName: wProps.handlerName || widget?.label || null
            });
            return;
        }
        if (action === "REFRESH") {
            if (!this.ctrl.confirmDiscardDirtyIfNeeded()) return;
            await this.ctrl.runtime.renderRuntimeView(form);
            return;
        }
        if (action === "PRINT") {
            window.print();
            return;
        }
        if (action === "SET_FIELDS") {
            const fieldsMap = wProps.setFields && typeof wProps.setFields === "object" ? wProps.setFields : {};
            const exprCtx = {
                values: this.ctrl.runtimeState.values,
                subforms: this.ctrl.runtimeState.subformData,
                isNewRecord: this.ctrl.runtimeState.isNewRecord
            };
            for (const [k, rawVal] of Object.entries(fieldsMap)) {
                this.ctrl.runtimeState.values[k] = typeof rawVal === "string"
                    ? interpolateFormTemplate(rawVal, exprCtx)
                    : rawVal;
            }
            this.ctrl.recomputeDirtyFlag();
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Fields updated.");
            if (wProps.autoSave) {
                await this.handleFormAction("SUBMIT");
            }
            return;
        }
        if (action === "CALL_ENDPOINT") {
            const rawDisplayTitle = wProps.resultTitle
                || (widget?.label ? String(widget.label).replace(/^Fetch\s+/i, "").trim() : "");
            const displayTitle = rawDisplayTitle && rawDisplayTitle.toLowerCase() !== "action"
                ? rawDisplayTitle
                : null;
            const resultFields = Array.isArray(wProps.resultFields) ? wProps.resultFields : null;
            if (wProps.endpointCall && typeof wProps.endpointCall === "object") {
                const callCfg = wProps.endpointCall;
                const method = String(callCfg.method || wProps.httpMethod || "GET").toUpperCase();
                if (this.ctrl.isAppReadOnly?.() && method !== "GET" && method !== "HEAD") {
                    this.setRuntimeStatus("error", "This application is read-only.");
                    return;
                }
                const vRes = await this.validateRuntimeValues(form);
                if (!vRes.valid) {
                    this.paintRuntimeValidationErrors(vRes.errors, vRes.firstField);
                    this.setRuntimeStatus("error", Object.values(vRes.errors)[0]);
                    return;
                }
                const built = buildStructuredEndpointRequest(callCfg, this.ctrl.runtimeState.values);
                if (!built.ok) {
                    this.paintRuntimeValidationErrors(built.errors, built.firstField);
                    this.setRuntimeStatus("error", Object.values(built.errors)[0]);
                    return;
                }
                this.paintRuntimeValidationErrors({}, null);

                const scope = String(callCfg.scope || "HOSTED").toUpperCase();
                if (scope === "REST_OPERATION") {
                    const restId = String(callCfg.restId || "").trim();
                    if (!restId) {
                        this.setRuntimeStatus("error", "REST_OPERATION endpointCall requires restId.");
                        return;
                    }
                    const opName = callCfg.operationName ? String(callCfg.operationName).trim() : "";
                    const apiPath = opName
                        ? `/api/v1/rest/${encodeURIComponent(restId)}/operations/${encodeURIComponent(opName)}/invoke`
                        : `/api/v1/rest/${encodeURIComponent(restId)}/proxy`;
                    const reqPayload = opName
                        ? {
                            pathParams: built.pathParams,
                            queryParams: built.queryParams,
                            body: built.hasBody ? built.body : null
                        }
                        : {
                            method,
                            path: built.resolvedPath,
                            queryParams: built.queryParams,
                            body: built.hasBody ? built.body : null
                        };
                    const res = await this.ctrl.deps.apiJson(apiPath, {
                        method: "POST",
                        body: JSON.stringify(reqPayload),
                        actionLabel: `Call ${method} rest:${restId}${built.resolvedPath}`,
                        isMutation: method !== "GET" && method !== "HEAD"
                    });
                    const upstreamStatus = res.data?.statusCode ?? res.status;
                    const ok = Boolean((res.ok && (res.data?.success !== false)) || upstreamStatus === 304);
                    const etagHeader = (() => {
                        const h = res.data?.headers;
                        if (h && typeof h === "object") {
                            for (const [k, v] of Object.entries(h)) {
                                if (k.toLowerCase() === "etag" && v) return String(v);
                            }
                        }
                        return res.etag || null;
                    })();
                    const payload = upstreamStatus === 304
                        ? (etagHeader ? `Not Modified (ETag ${etagHeader} matched).` : "Not Modified.")
                        : (res.data && Object.prototype.hasOwnProperty.call(res.data, "body")
                            ? res.data.body
                            : res.data);
                    const title = `${method} rest:${restId}${built.resolvedPath}${built.queryString}`;
                    this.ctrl.runtimeState.actionOutput = {
                        title,
                        displayTitle,
                        resultFields,
                        statusCode: upstreamStatus,
                        etag: etagHeader,
                        ok,
                        payload
                    };
                    if (ok && upstreamStatus !== 304 && wProps.responseMappings && typeof wProps.responseMappings === "object" && payload && typeof payload === "object") {
                        for (const [respKey, targetField] of Object.entries(wProps.responseMappings)) {
                            const val = respKey.split(".").reduce((acc, part) => (acc && typeof acc === "object" ? acc[part] : undefined), payload);
                            if (val !== undefined) {
                                this.ctrl.runtimeState.values[targetField] = val;
                            }
                        }
                        this.ctrl.recomputeDirtyFlag();
                        this.ctrl.runtime.refreshRuntimeRecordsAndCard();
                    }
                    this.ctrl.runtime.renderActionResultDrawer();
                    if (ok) {
                        this.setRuntimeStatus("ok", `${method} rest:${restId}${built.resolvedPath} succeeded (HTTP ${upstreamStatus}).`);
                    } else {
                        this.setRuntimeStatus("error", res.data?.error || payload?.reason || payload?.error || `HTTP ${upstreamStatus}`);
                    }
                    return;
                }

                // HOSTED structured call
                const rawPath = built.resolvedPath.startsWith("/") ? `/endpoints${built.resolvedPath}` : `/endpoints/${built.resolvedPath}`;
                if (/(^|\/)\.\.(\/|$)/.test(rawPath)) {
                    this.setRuntimeStatus("error", "Button CALL_ENDPOINT path must not contain path traversal.");
                    return;
                }
                const url = `${rawPath}${built.queryString}`;
                const res = await this.ctrl.deps.apiJson(url, {
                    method,
                    body: built.hasBody ? JSON.stringify(built.body) : undefined,
                    actionLabel: `Call ${method} ${url}`,
                    isMutation: method !== "GET" && method !== "HEAD"
                });
                const hostedOk = Boolean(res.ok || res.status === 304);
                const hostedEtag = res.etag || null;
                const hostedPayload = res.status === 304
                    ? (hostedEtag ? `Not Modified (ETag ${hostedEtag} matched).` : "Not Modified.")
                    : res.data;
                const title = `${method} ${url}`;
                this.ctrl.runtimeState.actionOutput = {
                    title,
                    displayTitle,
                    resultFields,
                    statusCode: res.status,
                    etag: hostedEtag,
                    ok: hostedOk,
                    payload: hostedPayload
                };
                if (hostedOk && res.status !== 304 && wProps.responseMappings && typeof wProps.responseMappings === "object" && res.data && typeof res.data === "object") {
                    for (const [respKey, targetField] of Object.entries(wProps.responseMappings)) {
                        const val = respKey.split(".").reduce((acc, part) => (acc && typeof acc === "object" ? acc[part] : undefined), res.data);
                        if (val !== undefined) {
                            this.ctrl.runtimeState.values[targetField] = val;
                        }
                    }
                    this.ctrl.recomputeDirtyFlag();
                    this.ctrl.runtime.refreshRuntimeRecordsAndCard();
                }
                this.ctrl.runtime.renderActionResultDrawer();
                if (hostedOk) {
                    this.setRuntimeStatus("ok", `Endpoint ${method} ${url} succeeded (HTTP ${res.status}).`);
                } else {
                    this.setRuntimeStatus("error", res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
                }
                return;
            }

            const exprCtx = {
                values: this.ctrl.runtimeState.values,
                subforms: this.ctrl.runtimeState.subformData,
                isNewRecord: this.ctrl.runtimeState.isNewRecord
            };
            const rawPath = String(wProps.endpointPath || "").trim();
            if (!rawPath) {
                this.setRuntimeStatus("error", "Button CALL_ENDPOINT requires properties.endpointPath");
                return;
            }
            const resolvedPath = interpolateFormTemplate(rawPath, exprCtx).trim();
            if (/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(resolvedPath) || resolvedPath.startsWith("//")) {
                this.setRuntimeStatus("error", "Button CALL_ENDPOINT only allows relative /endpoints/ paths.");
                return;
            }
            const normalizedPath = resolvedPath.startsWith("/") ? resolvedPath : `/endpoints/${resolvedPath}`;
            const isScopedEndpoint = /^\/datasheets\/[^/]+\/endpoints\//i.test(normalizedPath);
            if ((!normalizedPath.startsWith("/endpoints/") && !isScopedEndpoint)
                    || /(^|\/)\.\.(\/|$)/.test(normalizedPath.split("?", 1)[0])) {
                this.setRuntimeStatus("error", "Button CALL_ENDPOINT path must start with /endpoints/ or /datasheets/<id>/endpoints/ without path traversal.");
                return;
            }
            const url = normalizedPath;
            const method = String(wProps.httpMethod || "GET").toUpperCase();
            if (this.ctrl.isAppReadOnly?.() && method !== "GET" && method !== "HEAD") {
                this.setRuntimeStatus("error", "This application is read-only.");
                return;
            }
            let bodyStr;
            if (method !== "GET" && method !== "DELETE" && wProps.requestBody != null) {
                const bodyRaw = typeof wProps.requestBody === "string"
                    ? wProps.requestBody
                    : JSON.stringify(wProps.requestBody);
                bodyStr = interpolateFormTemplate(bodyRaw, exprCtx);
            }
            const res = await this.ctrl.deps.apiJson(url, {
                method,
                body: bodyStr,
                actionLabel: `Call ${method} ${url}`,
                isMutation: method !== "GET"
            });
            if (!res.ok && res.status !== 304) {
                this.setRuntimeStatus("error", res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            const rawEtag = res.etag || null;
            this.ctrl.runtimeState.actionOutput = {
                title: `${method} ${url}`,
                displayTitle,
                resultFields,
                statusCode: res.status,
                etag: rawEtag,
                ok: true,
                payload: res.status === 304
                    ? (rawEtag ? `Not Modified (ETag ${rawEtag} matched).` : "Not Modified.")
                    : res.data
            };
            if (res.status !== 304 && wProps.responseMappings && typeof wProps.responseMappings === "object" && res.data && typeof res.data === "object") {
                for (const [respKey, targetField] of Object.entries(wProps.responseMappings)) {
                    const val = respKey.split(".").reduce((acc, part) => (acc && typeof acc === "object" ? acc[part] : undefined), res.data);
                    if (val !== undefined) {
                        this.ctrl.runtimeState.values[targetField] = val;
                    }
                }
                this.ctrl.recomputeDirtyFlag();
                this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            } else {
                this.ctrl.runtime.renderActionResultDrawer();
            }
            this.setRuntimeStatus("ok", `Endpoint ${method} ${url} succeeded.`);
            return;
        }
        if (action === "RUN_UPDATE") {
            await this.executeRunUpdateAction(form, widget, {
                ctxValues: isObj ? rawAction.ctxValues : null,
                ctxParentValues: isObj ? rawAction.ctxParentValues : null
            });
            return;
        }
        if (action === "OPEN_FORM") {
            const targetId = String(wProps.targetFormId || "").trim();
            if (!targetId) {
                this.setRuntimeStatus("error", "Button OPEN_FORM requires properties.targetFormId");
                return;
            }
            const target = (this.ctrl.deps.getCellInfo()?.forms || [])
                .find(f => String(f.id).toLowerCase() === targetId.toLowerCase());
            if (!target) {
                this.setRuntimeStatus("error", `Target form '${targetId}' not found.`);
                return;
            }
            const exprCtx = { values: this.ctrl.runtimeState.values, subforms: this.ctrl.runtimeState.subformData };
            const filterText = wProps.filterTemplate ? interpolateFormTemplate(wProps.filterTemplate, exprCtx) : "";
            if (this.ctrl.deps.openFormWithFilter) {
                await this.ctrl.deps.openFormWithFilter(target, filterText);
            } else {
                await this.ctrl.deps.openFormView(target);
            }
            return;
        }
        if (action === "OPEN_URI") {
            const exprCtx = { values: this.ctrl.runtimeState.values, subforms: this.ctrl.runtimeState.subformData };
            const uri = interpolateFormTemplate(wProps.targetUri || "", exprCtx).trim();
            if (!uri) {
                this.setRuntimeStatus("error", "Button OPEN_URI requires properties.targetUri");
                return;
            }
            if (this.ctrl.deps.navigateToUri) {
                await this.ctrl.deps.navigateToUri(uri);
            }
            return;
        }

        if (action === "SUBMIT" || action === "SAVE") {
            const vRes = await this.validateRuntimeValues(form);
            if (!vRes.valid) {
                this.paintRuntimeValidationErrors(vRes.errors, vRes.firstField);
                this.setRuntimeStatus("error", Object.values(vRes.errors)[0]);
                return;
            }
            this.paintRuntimeValidationErrors({}, null);
        }

        const useFormWriteEndpoint = isViewDatasource(form.datasourceId)
            || (Array.isArray(form.writeTargets) && form.writeTargets.some(t => t && t.enabled !== false))
            || this.ctrl.codeBehind.hasActiveCodeBehind(form);

        if (useFormWriteEndpoint) {
            const isViewForm = isViewDatasource(form.datasourceId);
            const currentEtag = (!isViewForm && !this.ctrl.runtimeState.isNewRecord)
                ? (this.ctrl.runtimeState.currentRowEtag || null)
                : null;
            if (action === "DELETE") {
                if (this.ctrl.runtimeState.isNewRecord || this.ctrl.runtimeState.rows.length === 0) return;
                const pkVal = this.ctrl.codeBehind.getCurrentRuntimePrimaryKey(form);
                const ok = window.confirm(`Delete record${pkVal != null ? " " + pkVal : ""} from ${form.title || form.id}?`);
                if (!ok) return;
                const doFormDelete = (opts = {}) => this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/delete`, {
                    method: "POST",
                    headers: opts.ifMatch ? { "If-Match": opts.ifMatch } : {},
                    body: JSON.stringify({
                        values: this.ctrl.runtimeState.values || {},
                        originalValues: this.ctrl.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.ctrl.runtimeState.viewParams || {},
                        subforms: this.ctrl.runtimeState.subformData || {},
                        ...(opts.ifMatch ? { ifMatch: opts.ifMatch } : {}),
                        optimisticLock: Boolean(opts.optimisticLock)
                    }),
                    actionLabel: `Delete ${form.id} record`,
                    isMutation: true
                });
                let res = await doFormDelete({
                    ifMatch: currentEtag,
                    optimisticLock: isViewForm
                });
                if (res.status === 412) {
                    const rowDeleted = Boolean(res.data?.rowDeleted);
                    const decision = await showRowConflictModal({
                        title: `Conflict deleting ${form.title || form.id} (record ${pkVal ?? ""})`,
                        pkLabel: pkVal != null ? String(pkVal) : "",
                        rowDeleted,
                        mode: "delete",
                        baselineRow: this.ctrl.runtimeState.baselineValues || {},
                        serverRow: res.data?.currentRow || {},
                        columns: this.ctrl.runtimeState.schema?.columns || null
                    });
                    if (decision === "reload") {
                        await this.reloadFormPreservingPk(form, pkVal);
                        this.setRuntimeStatus("ok", "Reloaded latest record from server.");
                        return;
                    }
                    if (decision === "overwrite" && !rowDeleted) {
                        res = await doFormDelete({
                            ifMatch: !isViewForm ? (res.data?.currentEtag || null) : null,
                            optimisticLock: false
                        });
                    } else {
                        this.setRuntimeStatus("warn", "Delete cancelled due to concurrent change.");
                        return;
                    }
                }
                if (!res.ok || res.data?.cancelled) {
                    if (res.data?.codeBehind) {
                        await this.ctrl.codeBehind.applyCodeBehindResponse(res.data.codeBehind, form);
                    }
                    const errMsg = res.data?.error || res.data?.reason || res.data?.message || this.ctrl.deps.formatApiErrorMessage(res.data, res.status);
                    this.setRuntimeStatus("error", errMsg);
                    return;
                }
                if (form.datasourceId && form.tableName) {
                    await this.ctrl.runtime.loadBoundDatasourceRecords(form);
                } else {
                    this.ctrl.runtime.setRuntimeRecord(form, 0, { isNew: true });
                }
                this.ctrl.runtime.refreshRuntimeRecordsAndCard();
                if (res.data?.codeBehind) {
                    await this.ctrl.codeBehind.applyCodeBehindResponse(res.data.codeBehind, form);
                }
                if (!res.data?.codeBehind?.message && !res.data?.codeBehind?.error) {
                    this.setRuntimeStatus("ok", "Record deleted.");
                }
                return;
            }

            if (action === "SUBMIT" || action === "SAVE") {
                const pkVal = this.ctrl.codeBehind.getCurrentRuntimePrimaryKey(form);
                const wasNew = Boolean(this.ctrl.runtimeState.isNewRecord);
                const savedIdx = wasNew ? this.ctrl.runtimeState.rows.length : this.ctrl.runtimeState.recordIndex;
                const doFormSave = (opts = {}) => this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/save`, {
                    method: "POST",
                    headers: opts.ifMatch ? { "If-Match": opts.ifMatch } : {},
                    body: JSON.stringify({
                        isNewRecord: wasNew,
                        values: this.ctrl.runtimeState.values || {},
                        originalValues: this.ctrl.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.ctrl.runtimeState.viewParams || {},
                        subforms: this.ctrl.runtimeState.subformData || {},
                        ...(!wasNew && opts.ifMatch ? { ifMatch: opts.ifMatch } : {}),
                        ...(!wasNew ? { optimisticLock: Boolean(opts.optimisticLock) } : {})
                    }),
                    actionLabel: `Save ${form.id} record`,
                    isMutation: true
                });
                let res = await doFormSave({
                    ifMatch: wasNew ? null : currentEtag,
                    optimisticLock: !wasNew && isViewForm
                });
                if (res.status === 412) {
                    const rowDeleted = Boolean(res.data?.rowDeleted);
                    const decision = await showRowConflictModal({
                        title: `Conflict on ${form.title || form.id} (record ${pkVal ?? ""})`,
                        pkLabel: pkVal != null ? String(pkVal) : "",
                        rowDeleted,
                        mode: "update",
                        baselineRow: this.ctrl.runtimeState.baselineValues || {},
                        localEdits: this.ctrl.runtimeState.values || {},
                        serverRow: res.data?.currentRow || {},
                        columns: this.ctrl.runtimeState.schema?.columns || null
                    });
                    if (decision === "reload") {
                        await this.reloadFormPreservingPk(form, pkVal);
                        this.setRuntimeStatus("ok", "Reloaded latest record from server.");
                        return;
                    }
                    if (decision === "overwrite" && !rowDeleted) {
                        res = await doFormSave({
                            ifMatch: !isViewForm ? (res.data?.currentEtag || null) : null,
                            optimisticLock: false
                        });
                    } else {
                        this.setRuntimeStatus("warn", "Save cancelled; your unsaved edits were kept.");
                        return;
                    }
                }
                if (!res.ok || res.data?.cancelled) {
                    if (res.data?.codeBehind) {
                        await this.ctrl.codeBehind.applyCodeBehindResponse(res.data.codeBehind, form);
                    }
                    if (res.data?.fieldErrors && typeof res.data.fieldErrors === "object") {
                        this.ctrl.runtimeState.fieldErrors = { ...this.ctrl.runtimeState.fieldErrors, ...res.data.fieldErrors };
                        this.paintRuntimeValidationErrors(this.ctrl.runtimeState.fieldErrors, Object.keys(res.data.fieldErrors)[0]);
                    }
                    const errMsg = res.data?.error || res.data?.reason || res.data?.message || this.ctrl.deps.formatApiErrorMessage(res.data, res.status);
                    this.setRuntimeStatus("error", errMsg);
                    return;
                }
                if (res.data?.values && typeof res.data.values === "object") {
                    this.ctrl.runtimeState.values = { ...this.ctrl.runtimeState.values, ...res.data.values };
                }
                if (form.datasourceId && form.tableName) {
                    await this.ctrl.runtime.loadBoundDatasourceRecords(form);
                    if (this.ctrl.runtimeState.rows.length > 0) {
                        this.ctrl.runtime.setRuntimeRecord(form, Math.min(savedIdx, this.ctrl.runtimeState.rows.length - 1), { isNew: false });
                    }
                } else {
                    this.ctrl.runtimeState.baselineValues = cloneFormDef(this.ctrl.runtimeState.values);
                    this.ctrl.recomputeDirtyFlag();
                }
                this.ctrl.runtime.refreshRuntimeRecordsAndCard();
                if (res.data?.codeBehind) {
                    await this.ctrl.codeBehind.applyCodeBehindResponse(res.data.codeBehind, form);
                }
                if (!res.data?.codeBehind?.message && !res.data?.codeBehind?.error) {
                    this.setRuntimeStatus("ok", "Record saved.");
                }
                return;
            }
        }

        if (!form.datasourceId || !form.tableName) {
            this.ctrl.runtimeState.baselineValues = cloneFormDef(this.ctrl.runtimeState.values);
            this.ctrl.recomputeDirtyFlag();
            this.setRuntimeStatus("ok", `Form '${form.title}' submitted (${JSON.stringify(this.ctrl.runtimeState.values)})`);
            return;
        }

        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (!paths) return;

        if (action === "DELETE") {
            if (this.ctrl.runtimeState.isNewRecord || this.ctrl.runtimeState.rows.length === 0) return;
            const currentRow = this.ctrl.runtimeState.rows[this.ctrl.runtimeState.recordIndex];
            const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0];
            if (!pkCol || currentRow[pkCol] == null) {
                this.setRuntimeStatus("error", "Cannot delete: bound table has no primary key.");
                return;
            }
            const pkVal = currentRow[pkCol];
            const ok = window.confirm(`Delete record ${pkCol}=${pkVal} from ${form.datasourceId} / ${form.tableName}?`);
            if (!ok) return;
            const baseEtag = this.ctrl.runtimeState.currentRowEtag || null;
            let res = await this.ctrl.deps.apiJson(paths.rowUrl(pkVal), {
                method: "DELETE",
                headers: baseEtag ? { "If-Match": baseEtag } : {},
                actionLabel: `Delete ${form.tableName} record`,
                isMutation: true
            });
            if (res.status === 412) {
                const rowDeleted = Boolean(res.data?.rowDeleted);
                const decision = await showRowConflictModal({
                    title: `Conflict deleting ${form.tableName} (record ${pkVal})`,
                    pkLabel: String(pkVal),
                    rowDeleted,
                    mode: "delete",
                    baselineRow: this.ctrl.runtimeState.baselineValues || currentRow,
                    serverRow: res.data?.currentRow || {},
                    columns: this.ctrl.runtimeState.schema?.columns || null
                });
                if (decision === "reload") {
                    await this.reloadFormPreservingPk(form, pkVal);
                    this.setRuntimeStatus("ok", "Reloaded latest record from server.");
                    return;
                }
                if (decision === "overwrite" && !rowDeleted) {
                    res = await this.ctrl.deps.apiJson(paths.rowUrl(pkVal), {
                        method: "DELETE",
                        headers: res.data?.currentEtag ? { "If-Match": res.data.currentEtag } : {},
                        actionLabel: `Delete ${form.tableName} record`,
                        isMutation: true
                    });
                } else {
                    this.setRuntimeStatus("warn", "Delete cancelled due to concurrent change.");
                    return;
                }
            }
            if (!res.ok) {
                this.setRuntimeStatus("error", this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            await this.ctrl.runtime.loadBoundDatasourceRecords(form);
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Record deleted.");
            return;
        }

        if (action === "SUBMIT" || action === "SAVE") {
            const payload = this.buildBoundWritePayload(form);
            if (!this.ctrl.runtimeState.isNewRecord && Object.keys(payload).length === 0) {
                this.setRuntimeStatus("warn", "No changes to save.");
                return;
            }
            let res;
            if (this.ctrl.runtimeState.isNewRecord) {
                res = await this.ctrl.deps.apiJson(paths.insertUrl, {
                    method: "POST",
                    body: JSON.stringify(payload),
                    actionLabel: `Insert ${form.tableName} record`,
                    isMutation: true
                });
            } else {
                const currentRow = this.ctrl.runtimeState.rows[this.ctrl.runtimeState.recordIndex] || {};
                const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0];
                if (!pkCol || currentRow[pkCol] == null) {
                    this.setRuntimeStatus("error", "Cannot update: bound table has no primary key.");
                    return;
                }
                const pkVal = currentRow[pkCol];
                const baseEtag = this.ctrl.runtimeState.currentRowEtag || null;
                res = await this.ctrl.deps.apiJson(paths.rowUrl(pkVal), {
                    method: "PATCH",
                    headers: baseEtag ? { "If-Match": baseEtag } : {},
                    body: JSON.stringify(payload),
                    actionLabel: `Update ${form.tableName} record`,
                    isMutation: true
                });
                if (res.status === 412) {
                    const rowDeleted = Boolean(res.data?.rowDeleted);
                    const decision = await showRowConflictModal({
                        title: `Conflict on ${form.tableName} (record ${pkVal})`,
                        pkLabel: String(pkVal),
                        rowDeleted,
                        mode: "update",
                        baselineRow: this.ctrl.runtimeState.baselineValues || currentRow,
                        localEdits: payload,
                        serverRow: res.data?.currentRow || {},
                        columns: this.ctrl.runtimeState.schema?.columns || null
                    });
                    if (decision === "reload") {
                        await this.reloadFormPreservingPk(form, pkVal);
                        this.setRuntimeStatus("ok", "Reloaded latest record from server.");
                        return;
                    }
                    if (decision === "overwrite" && !rowDeleted) {
                        res = await this.ctrl.deps.apiJson(paths.rowUrl(pkVal), {
                            method: "PATCH",
                            headers: res.data?.currentEtag ? { "If-Match": res.data.currentEtag } : {},
                            body: JSON.stringify(payload),
                            actionLabel: `Overwrite ${form.tableName} record`,
                            isMutation: true
                        });
                    } else {
                        this.setRuntimeStatus("warn", "Save cancelled; your unsaved edits were kept.");
                        return;
                    }
                }
            }
            if (!res.ok) {
                this.setRuntimeStatus("error", res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            const savedIdx = this.ctrl.runtimeState.isNewRecord ? this.ctrl.runtimeState.rows.length : this.ctrl.runtimeState.recordIndex;
            await this.ctrl.runtime.loadBoundDatasourceRecords(form);
            if (this.ctrl.runtimeState.rows.length > 0) {
                this.ctrl.runtime.setRuntimeRecord(form, Math.min(savedIdx, this.ctrl.runtimeState.rows.length - 1), { isNew: false });
            }
            this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            this.setRuntimeStatus("ok", "Record saved.");
        }
    }

    async reloadFormPreservingPk(form, preferredPk) {
        if (!form?.datasourceId || !form?.tableName) return;
        await this.ctrl.runtime.loadBoundDatasourceRecords(form);
        const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0] || null;
        let nextIdx = 0;
        if (pkCol && preferredPk != null) {
            const found = this.ctrl.runtimeState.rows.findIndex(r => r && String(r[pkCol]) === String(preferredPk));
            if (found >= 0) nextIdx = found;
        }
        if (this.ctrl.runtimeState.rows.length > 0) {
            this.ctrl.runtime.setRuntimeRecord(form, nextIdx, { isNew: false });
        } else {
            this.ctrl.runtime.setRuntimeRecord(form, 0, { isNew: true });
        }
        this.ctrl.runtime.refreshRuntimeRecordsAndCard();
    }

    async executeRunUpdateAction(form, widget, overrides = {}) {
        const wProps = widget?.properties || {};
        const exprCtx = {
            values: overrides.ctxValues || this.ctrl.runtimeState.values || {},
            parentValues: overrides.ctxParentValues || null,
            subforms: this.ctrl.runtimeState.subformData || {},
            isNewRecord: Boolean(this.ctrl.runtimeState.isNewRecord),
            recordIndex: Number(this.ctrl.runtimeState.recordIndex ?? 0),
            recordCount: Number(this.ctrl.runtimeState.rows?.length ?? 0)
        };

        const rawUpdateId = overrides.updateId ?? wProps.updateId ?? "";
        const interpolatedId = typeof rawUpdateId === "string" && rawUpdateId.includes("{{")
            ? interpolateFormTemplate(rawUpdateId, exprCtx)
            : rawUpdateId;
        const updateId = normalizeUpdateId(interpolatedId);
        if (!updateId) {
            this.setRuntimeStatus("error", "Button RUN_UPDATE requires properties.updateId.");
            return;
        }

        const effectiveDryRun = overrides.dryRun !== undefined
            ? Boolean(overrides.dryRun)
            : Boolean(wProps.dryRun);

        if (!effectiveDryRun && this.ctrl.isAppReadOnly?.()) {
            this.setRuntimeStatus("error", "This application is read-only.");
            return;
        }

        const shouldValidate = !overrides.skipValidation && (
            wProps.validateForm === true || (!form.datasourceId && wProps.validateForm !== false)
        );
        if (shouldValidate) {
            const vRes = await this.validateRuntimeValues(form);
            if (!vRes.valid) {
                this.paintRuntimeValidationErrors(vRes.errors, vRes.firstField);
                this.setRuntimeStatus("error", Object.values(vRes.errors)[0]);
                return;
            }
            this.paintRuntimeValidationErrors({}, null);
        }

        let resolvedParams;
        if (overrides.paramValuesOverride && typeof overrides.paramValuesOverride === "object") {
            resolvedParams = { ...overrides.paramValuesOverride };
        } else {
            const pRes = resolveRunUpdateParams(wProps.paramMappings, exprCtx);
            if (!pRes.ok) {
                this.setRuntimeStatus("error", pRes.error || "Invalid RUN_UPDATE parameter expression.");
                return;
            }
            resolvedParams = pRes.params || {};
        }

        const updateMeta = (this.ctrl.deps.getCellInfo()?.updates || [])
            .find(u => normalizeUpdateId(u?.id).toLowerCase() === updateId.toLowerCase()) || null;

        const lookupParamCI = (obj, name) => {
            if (!obj || typeof obj !== "object" || !name) return undefined;
            if (Object.prototype.hasOwnProperty.call(obj, name)) return obj[name];
            const lower = String(name).toLowerCase();
            for (const [k, v] of Object.entries(obj)) {
                if (k.toLowerCase() === lower) return v;
            }
            return undefined;
        };

        const openMissingParamsPrompt = (metaForPrompt, initialMap) => {
            if (typeof this.ctrl.deps.openViewParamsModal !== "function") return false;
            const pList = Array.isArray(metaForPrompt?.parameters) ? metaForPrompt.parameters : [];
            if (pList.length === 0) return false;
            this.ctrl.deps.openViewParamsModal(metaForPrompt, {
                mode: effectiveDryRun ? "update-preview" : "update",
                paramStore: {},
                initialValues: initialMap,
                title: `${effectiveDryRun ? "Preview" : "Run"} Parameters · Update ${updateId}`,
                footerHint: `Enter parameter values to ${effectiveDryRun ? "preview" : "run"} Update '${updateId}'.`,
                submitLabel: effectiveDryRun ? "Run Dry-Run Preview" : "Run Update",
                onConfirm: async (entered) => {
                    const merged = { ...resolvedParams };
                    for (const [k, v] of Object.entries(entered || {})) {
                        if (v !== null && v !== undefined && String(v).trim() !== "") {
                            merged[k] = v;
                        }
                    }
                    await this.executeRunUpdateAction(form, widget, {
                        ...overrides,
                        updateId,
                        dryRun: effectiveDryRun,
                        paramValuesOverride: merged,
                        skipValidation: true
                    });
                }
            });
            return true;
        };

        if (!overrides.paramValuesOverride && updateMeta && Array.isArray(updateMeta.parameters) && updateMeta.parameters.length > 0) {
            const mergedInitial = {};
            for (const p of updateMeta.parameters) {
                const val = lookupParamCI(resolvedParams, p.name);
                if (val !== undefined && val !== null && String(val).trim() !== "") {
                    mergedInitial[p.name] = String(val);
                } else if (p.defaultValue !== undefined && p.defaultValue !== null && String(p.defaultValue).trim() !== "") {
                    mergedInitial[p.name] = String(p.defaultValue);
                } else {
                    mergedInitial[p.name] = "";
                }
            }
            const missingRequired = updateMeta.parameters.some(
                p => p.required !== false && (mergedInitial[p.name] == null || String(mergedInitial[p.name]).trim() === "")
            );
            if (missingRequired && openMissingParamsPrompt(updateMeta, mergedInitial)) {
                return;
            }
        }

        if (!effectiveDryRun && Boolean(wProps.confirm) && !overrides.skipConfirm) {
            let msg;
            if (typeof wProps.confirmMessage === "string" && wProps.confirmMessage.trim() !== "") {
                msg = interpolateFormTemplate(wProps.confirmMessage, exprCtx);
            } else {
                const opLabel = updateMeta?.operation ? `${updateMeta.operation} ` : "";
                const flowLabel = (updateMeta?.sourceDatasourceId && updateMeta?.sourceTableName
                    && updateMeta?.targetDatasourceId && updateMeta?.targetTableName)
                    ? ` (${updateMeta.sourceDatasourceId}/${updateMeta.sourceTableName} → ${updateMeta.targetDatasourceId}/${updateMeta.targetTableName})`
                    : "";
                const paramEntries = Object.entries(resolvedParams);
                const paramNote = paramEntries.length > 0
                    ? `\nParameters: ${paramEntries.map(([k, v]) => `${k}=${v}`).join(", ")}`
                    : "";
                msg = `Run ${opLabel}Update '${updateId}'${flowLabel}?${paramNote}`;
            }
            if (!window.confirm(msg)) {
                return;
            }
        }

        const bodyObj = { paramValues: resolvedParams, dryRun: effectiveDryRun };
        if (typeof wProps.continueOnError === "boolean") {
            bodyObj.continueOnError = wProps.continueOnError;
        }
        const endpoint = `/api/v1/updates/${encodeURIComponent(updateId)}/${effectiveDryRun ? "preview" : "execute"}`;
        const res = await this.ctrl.deps.apiJson(endpoint, {
            method: "POST",
            body: JSON.stringify(bodyObj),
            actionLabel: `${effectiveDryRun ? "Preview" : "Execute"} update ${updateId}`,
            isMutation: !effectiveDryRun
        });

        if (res.status === 400 && res.data?.code === "MISSING_UPDATE_PARAMETERS") {
            const promptMeta = updateMeta || {
                id: updateId,
                parameters: Array.isArray(res.data?.parameters) ? res.data.parameters : []
            };
            const initialMap = {};
            for (const p of promptMeta.parameters || []) {
                const val = lookupParamCI(resolvedParams, p.name);
                initialMap[p.name] = val != null ? String(val) : (p.defaultValue != null ? String(p.defaultValue) : "");
            }
            if (openMissingParamsPrompt(promptMeta, initialMap)) {
                return;
            }
            this.setRuntimeStatus("error", res.data?.error || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }

        if (res.data && typeof res.data.inputRowCount === "number") {
            const d = res.data;
            const failCount = (d.rejectedCount || 0) + (d.errorCount || 0);
            const appliedCount = (d.insertedCount || 0) + (d.updatedCount || 0) + (d.deletedCount || 0);
            let statusKind = "ok";
            let statusMsg;
            if (d.rolledBack) {
                statusKind = "error";
                statusMsg = `Update '${updateId}' rolled back due to row rejection/error.`;
            } else if (effectiveDryRun) {
                statusKind = failCount > 0 ? "warn" : "ok";
                statusMsg = `Preview for '${updateId}': ${d.inputRowCount} input row(s) (+${d.insertedCount || 0} / ~${d.updatedCount || 0} / -${d.deletedCount || 0}${failCount > 0 ? `, ${failCount} rejected/failed` : ""}).`;
            } else if (failCount > 0) {
                if (!res.ok || appliedCount === 0) {
                    statusKind = "error";
                    statusMsg = `Update '${updateId}' failed: ${failCount} rejected/failed.`;
                } else {
                    statusKind = "warn";
                    statusMsg = `Update '${updateId}' partially applied: +${d.insertedCount || 0} / ~${d.updatedCount || 0} / -${d.deletedCount || 0} (${failCount} rejected/failed).`;
                }
            } else {
                statusMsg = `Update '${updateId}' executed: +${d.insertedCount || 0} / ~${d.updatedCount || 0} / -${d.deletedCount || 0}.`;
            }

            if (wProps.showResult !== false) {
                this.ctrl.runtimeState.actionOutput = {
                    kind: "UPDATE_RESULT",
                    title: `${effectiveDryRun ? "Dry-Run Preview" : "Update"}: ${updateId}`,
                    statusCode: res.status,
                    ok: Boolean(res.ok && !d.rolledBack && failCount === 0),
                    payload: d,
                    updateContext: effectiveDryRun
                        ? { updateId, widget, resolvedParams: { ...resolvedParams } }
                        : null
                };
            }
            this.setRuntimeStatus(statusKind, statusMsg);
            if (!effectiveDryRun && wProps.refreshForm !== false && !d.rolledBack) {
                await this.ctrl.runtime.refreshRuntimeDataPreservingState();
                if (!this.ctrl.isAppMode?.()) {
                    void this.ctrl.deps.loadCellInfo?.({ autoOpenDefault: false });
                }
            } else {
                this.ctrl.runtime.renderActionResultDrawer();
            }
            return;
        }

        this.setRuntimeStatus("error", res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
    }

    buildBoundWritePayload(form) {
        const schema = this.ctrl.runtimeState.schema;
        const isNew = Boolean(this.ctrl.runtimeState.isNewRecord);
        const baseline = this.ctrl.runtimeState.baselineValues || {};
        const payload = {};
        const editableSet = new Set(
            (schema?.columns || []).filter(c => c.editable).map(c => String(c.name).toLowerCase())
        );
        const pkSet = new Set((schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        for (const cell of form.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget?.fieldName) continue;
            const field = cell.widget.fieldName;
            const lower = field.toLowerCase();
            if (schema) {
                if (!isNew && pkSet.has(lower)) continue;
                if (isNew && pkSet.has(lower) && (this.ctrl.runtimeState.values[field] == null || this.ctrl.runtimeState.values[field] === "")) {
                    continue;
                }
                if (editableSet.size > 0 && !editableSet.has(lower) && !(isNew && pkSet.has(lower))) {
                    continue;
                }
            }
            const nextVal = this.ctrl.runtimeState.values[field];
            if (nextVal !== undefined) {
                if (!isNew && normalizeComparableValue(nextVal) === normalizeComparableValue(baseline[field])) {
                    continue;
                }
                payload[field] = nextVal;
            }
        }
        return payload;
    }
}
