import {
    evaluateFormCondition,
    interpolateFormTemplate
} from "../form-expr.js";
import { buildStructuredEndpointRequest } from "../shared/endpoint-form-utils.js";
import {
    cloneFormDef,
    resolveDatasourceApiPaths,
    generateUuidV4,
    findColumnSchema,
    isViewDatasource
} from "./helpers.js";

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
                && (action === "NEW" || action === "DUPLICATE" || action === "SUBMIT" || action === "SAVE" || action === "DELETE")) {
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
            if (!normalizedPath.startsWith("/endpoints/") || /(^|\/)\.\.(\/|$)/.test(normalizedPath.split("?", 1)[0])) {
                this.setRuntimeStatus("error", "Button CALL_ENDPOINT path must start with /endpoints/ without path traversal.");
                return;
            }
            const url = normalizedPath;
            const method = String(wProps.httpMethod || "GET").toUpperCase();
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
            if (action === "DELETE") {
                if (this.ctrl.runtimeState.isNewRecord || this.ctrl.runtimeState.rows.length === 0) return;
                const pkVal = this.ctrl.codeBehind.getCurrentRuntimePrimaryKey(form);
                const ok = window.confirm(`Delete record${pkVal != null ? " " + pkVal : ""} from ${form.title || form.id}?`);
                if (!ok) return;
                const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/delete`, {
                    method: "POST",
                    body: JSON.stringify({
                        values: this.ctrl.runtimeState.values || {},
                        originalValues: this.ctrl.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.ctrl.runtimeState.viewParams || {},
                        subforms: this.ctrl.runtimeState.subformData || {}
                    }),
                    actionLabel: `Delete ${form.id} record`,
                    isMutation: true
                });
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
                const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/records/save`, {
                    method: "POST",
                    body: JSON.stringify({
                        isNewRecord: wasNew,
                        values: this.ctrl.runtimeState.values || {},
                        originalValues: this.ctrl.runtimeState.baselineValues || {},
                        primaryKey: pkVal,
                        viewParams: this.ctrl.runtimeState.viewParams || {},
                        subforms: this.ctrl.runtimeState.subformData || {}
                    }),
                    actionLabel: `Save ${form.id} record`,
                    isMutation: true
                });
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
            const ok = window.confirm(`Delete record ${pkCol}=${currentRow[pkCol]} from ${form.datasourceId} / ${form.tableName}?`);
            if (!ok) return;
            const res = await this.ctrl.deps.apiJson(paths.rowUrl(currentRow[pkCol]), {
                method: "DELETE",
                actionLabel: `Delete ${form.tableName} record`,
                isMutation: true
            });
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
                res = await this.ctrl.deps.apiJson(paths.rowUrl(currentRow[pkCol]), {
                    method: "PATCH",
                    body: JSON.stringify(payload),
                    actionLabel: `Update ${form.tableName} record`,
                    isMutation: true
                });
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

    buildBoundWritePayload(form) {
        const schema = this.ctrl.runtimeState.schema;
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
                if (!this.ctrl.runtimeState.isNewRecord && pkSet.has(lower)) continue;
                if (this.ctrl.runtimeState.isNewRecord && pkSet.has(lower) && (this.ctrl.runtimeState.values[field] == null || this.ctrl.runtimeState.values[field] === "")) {
                    continue;
                }
                if (editableSet.size > 0 && !editableSet.has(lower) && !(this.ctrl.runtimeState.isNewRecord && pkSet.has(lower))) {
                    continue;
                }
            }
            if (this.ctrl.runtimeState.values[field] !== undefined) {
                payload[field] = this.ctrl.runtimeState.values[field];
            }
        }
        return payload;
    }
}
