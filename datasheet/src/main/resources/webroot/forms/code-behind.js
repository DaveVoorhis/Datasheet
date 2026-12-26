import {
    normalizeDateInputValue
} from "../form-expr.js";
import {
    isMultiLineText,
    formatMultiLinePreview
} from "./helpers.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormCodeBehind {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
    }

    hasActiveCodeBehind(form = this.ctrl.runtimeState.form) {
        return Boolean(form?.codeBehind?.enabled !== false && form?.codeBehind?.pluginName);
    }

    shouldDispatchCodeBehindEvent(form, eventType, fieldName = null) {
        if (!this.hasActiveCodeBehind(form)) return false;
        const cb = form.codeBehind;
        const evUpper = String(eventType || "CUSTOM").toUpperCase();
        if (Array.isArray(cb.subscribedEvents) && cb.subscribedEvents.length > 0) {
            const allowed = cb.subscribedEvents.some(e => String(e || "").trim().toUpperCase() === evUpper);
            if (!allowed) return false;
        }
        if (evUpper === "FIELD_CHANGE" && Array.isArray(cb.fieldChangeFields) && cb.fieldChangeFields.length > 0 && fieldName) {
            const fLower = String(fieldName).trim().toLowerCase();
            return cb.fieldChangeFields.some(f => String(f || "").trim().toLowerCase() === fLower);
        }
        return true;
    }

    getCurrentRuntimePrimaryKey(form = this.ctrl.runtimeState.form) {
        if (this.ctrl.runtimeState.isNewRecord) return null;
        const row = this.ctrl.runtimeState.rows[this.ctrl.runtimeState.recordIndex] || {};
        const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0];
        if (pkCol && row[pkCol] != null) return String(row[pkCol]);
        for (const wt of form?.writeTargets || []) {
            if (!wt || wt.enabled === false) continue;
            const f = wt.primaryKeyField || wt.primaryKeyColumn;
            if (f && this.ctrl.runtimeState.baselineValues?.[f] != null) {
                return String(this.ctrl.runtimeState.baselineValues[f]);
            }
        }
        return null;
    }

    async dispatchCodeBehindEvent(eventType, extra = {}) {
        const form = this.ctrl.runtimeState.form;
        if (!form || !this.shouldDispatchCodeBehindEvent(form, eventType, extra.fieldName)) {
            return null;
        }
        if (this.ctrl._applyingCodeBehindPatch && String(eventType).toUpperCase() === "FIELD_CHANGE") {
            return null;
        }
        const rs = this.ctrl.runtimeState;
        const payload = {
            eventType: String(eventType || "CUSTOM").toUpperCase(),
            formId: form.id,
            datasourceId: form.datasourceId || null,
            tableName: form.tableName || null,
            widgetId: extra.widgetId || null,
            fieldName: extra.fieldName || null,
            handlerName: extra.handlerName || null,
            oldValue: extra.oldValue ?? null,
            newValue: extra.newValue ?? null,
            values: rs.values || {},
            originalValues: rs.baselineValues || {},
            viewParams: extra.viewParams || rs.viewParams || {},
            subforms: rs.subformData || {},
            newRecord: Boolean(rs.isNewRecord),
            dirty: Boolean(rs.isDirty),
            recordIndex: Number(rs.recordIndex || 0),
            recordCount: Number(rs.rows.length || 0),
            primaryKey: this.getCurrentRuntimePrimaryKey(form),
            payload: extra.payload || {}
        };
        const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}/events`, {
            method: "POST",
            body: JSON.stringify(payload),
            actionLabel: `Form event ${payload.eventType}`,
            skipDisconnectModal: true,
            isMutation: true
        });
        if (!res.data) {
            if (!res.ok) {
                this.ctrl.actions.setRuntimeStatus("error", this.ctrl.deps.formatApiErrorMessage(res.data, res.status));
            }
            return null;
        }
        await this.applyCodeBehindResponse(res.data, form);
        return res.data;
    }

    syncValueToDomControls(ctx, fieldName, nextVal) {
        if (!ctx || !Array.isArray(ctx.widgetBindings)) return;
        const fLower = String(fieldName).toLowerCase();
        for (const binding of ctx.widgetBindings) {
            const w = binding.widget;
            if (!w || !w.fieldName || String(w.fieldName).toLowerCase() !== fLower) continue;
            const wType = String(w.type || "").toUpperCase();
            for (const ctrl of binding.controlEls || []) {
                if (!ctrl) continue;
                if (ctrl.type === "checkbox") {
                    ctrl.checked = nextVal === true || String(nextVal).toLowerCase() === "true" || nextVal === 1 || nextVal === "1";
                } else if (ctrl.type === "radio") {
                    ctrl.checked = nextVal != null && String(nextVal) === String(ctrl.value);
                } else if (ctrl.tagName === "SELECT") {
                    ctrl.value = nextVal == null ? "" : String(nextVal);
                } else if (wType === "DATE_PICKER") {
                    ctrl.value = normalizeDateInputValue(nextVal, false);
                } else if (wType === "DATETIME_PICKER") {
                    ctrl.value = normalizeDateInputValue(nextVal, true);
                } else if (ctrl.tagName === "INPUT" && ctrl.type !== "number" && ctrl.type !== "range" && ctrl.type !== "file") {
                    const strVal = nextVal == null ? "" : String(nextVal);
                    ctrl.dataset.rawValue = strVal;
                    if (isMultiLineText(strVal)) {
                        ctrl.classList.add("is-multiline");
                        ctrl.value = formatMultiLinePreview(strVal);
                        ctrl.readOnly = true;
                    } else {
                        ctrl.classList.remove("is-multiline");
                        ctrl.value = strVal;
                    }
                } else {
                    ctrl.value = nextVal == null ? "" : String(nextVal);
                }
            }
            if (typeof binding.refreshLookupHint === "function") {
                binding.refreshLookupHint(nextVal);
            }
        }
    }

    async applyCodeBehindResponse(resp, form = this.ctrl.runtimeState.form) {
        if (!resp || typeof resp !== "object") return;
        const ctx = this.ctrl.runtimeState.activeCtx;
        const card = document.querySelector("#form-runtime-card-wrap .form-runtime-card");

        this.ctrl._applyingCodeBehindPatch = true;
        try {
            if (Array.isArray(resp.clearFieldErrors)) {
                for (const fn of resp.clearFieldErrors) {
                    if (!fn) continue;
                    delete this.ctrl.runtimeState.fieldErrors[fn];
                    if (card) this.ctrl.runtime.clearFieldErrorDom(card, fn);
                }
            }
            if (resp.fieldErrors && typeof resp.fieldErrors === "object") {
                for (const [fn, msg] of Object.entries(resp.fieldErrors)) {
                    if (msg) this.ctrl.runtimeState.fieldErrors[fn] = String(msg);
                    else delete this.ctrl.runtimeState.fieldErrors[fn];
                }
                if (Object.keys(resp.fieldErrors).length > 0) {
                    this.ctrl.actions.paintRuntimeValidationErrors(this.ctrl.runtimeState.fieldErrors, Object.keys(resp.fieldErrors)[0]);
                }
            }

            if (resp.setValues && typeof resp.setValues === "object") {
                for (const [k, v] of Object.entries(resp.setValues)) {
                    this.ctrl.runtimeState.values[k] = v;
                    if (ctx?.values) ctx.values[k] = v;
                    this.ctrl.runtimeState.lastCommittedValues[k] = v;
                    this.syncValueToDomControls(ctx, k, v);
                }
                this.ctrl.recomputeDirtyFlag();
            }

            if (resp.widgetStates && typeof resp.widgetStates === "object") {
                for (const [targetKey, patch] of Object.entries(resp.widgetStates)) {
                    if (!targetKey || !patch) continue;
                    this.ctrl.runtimeState.widgetStatePatches[String(targetKey).toLowerCase()] = {
                        ...(this.ctrl.runtimeState.widgetStatePatches[String(targetKey).toLowerCase()] || {}),
                        ...patch
                    };
                }
            }

            if (ctx) {
                this.ctrl.widgets.updateDynamicFormState(ctx);
            }

            if (resp.output !== undefined && resp.output !== null) {
                this.ctrl.runtimeState.actionOutput = {
                    title: form?.codeBehind?.pluginName || "Code-Behind Output",
                    payload: resp.output
                };
                this.ctrl.runtime.renderActionResultDrawer();
            }

            if (resp.error) {
                this.ctrl.actions.setRuntimeStatus("error", String(resp.error));
            } else if (resp.message) {
                const lvlRaw = String(resp.messageLevel || "ok").toLowerCase();
                const lvl = lvlRaw === "error" ? "error" : ((lvlRaw === "warn" || lvlRaw === "warning") ? "warn" : "ok");
                this.ctrl.actions.setRuntimeStatus(lvl, String(resp.message));
            }

            if (resp.focusTarget) {
                const tgtKey = String(resp.focusTarget);
                const esc = CSS.escape(tgtKey);
                const focusHost = card?.querySelector(`[data-widget-id="${esc}"], [data-field-name="${esc}"]`);
                const focusEl = focusHost?.querySelector("input, select, textarea, button") || focusHost;
                if (focusEl && typeof focusEl.focus === "function") {
                    focusEl.focus();
                }
            }
        } finally {
            this.ctrl._applyingCodeBehindPatch = false;
        }

        if (resp.setViewParams && typeof resp.setViewParams === "object" && Object.keys(resp.setViewParams).length > 0) {
            this.ctrl.runtimeState.viewParams = {
                ...this.ctrl.runtimeState.viewParams,
                ...resp.setViewParams
            };
            const bar = document.getElementById("form-view-params-bar");
            if (bar) {
                bar.querySelectorAll("[data-param-name]").forEach(el => {
                    const pn = el.getAttribute("data-param-name");
                    if (pn && this.ctrl.runtimeState.viewParams[pn] !== undefined) {
                        el.value = String(this.ctrl.runtimeState.viewParams[pn]);
                    }
                });
            }
            if (form) {
                await this.ctrl.runtime.loadBoundDatasourceRecords(form);
                this.ctrl.runtime.refreshRuntimeRecordsAndCard();
            }
        }

        if (Array.isArray(resp.commands)) {
            for (const cmd of resp.commands) {
                await this.executeCodeBehindCommand(cmd, resp);
            }
        }
    }

    async executeCodeBehindCommand(cmd, sourceResp = null) {
        if (!cmd || !cmd.type) return;
        const type = String(cmd.type).trim().toUpperCase();
        const args = cmd.args && typeof cmd.args === "object" ? cmd.args : {};
        switch (type) {
            case "REFRESH":
            case "RELOAD": {
                const curForm = this.ctrl.runtimeState.form;
                const preservedMsg = sourceResp?.message ? String(sourceResp.message) : null;
                const preservedLvlRaw = String(sourceResp?.messageLevel || "ok").toLowerCase();
                const preservedLvl = preservedLvlRaw === "error" ? "error" : ((preservedLvlRaw === "warn" || preservedLvlRaw === "warning") ? "warn" : "ok");
                await this.ctrl.runtime.refreshRuntimeDataPreservingState();
                if (curForm && this.hasActiveCodeBehind(curForm) && !this.ctrl.runtimeState.isNewRecord) {
                    const curResp = await this.dispatchCodeBehindEvent("RECORD_CURRENT");
                    if (preservedMsg && !curResp?.error) {
                        this.ctrl.actions.setRuntimeStatus(preservedLvl, preservedMsg);
                    }
                } else if (preservedMsg) {
                    this.ctrl.actions.setRuntimeStatus(preservedLvl, preservedMsg);
                }
                break;
            }
            case "NEW":
            case "NEW_RECORD":
                await this.ctrl.actions.handleFormAction("NEW");
                break;
            case "SAVE":
            case "SUBMIT":
                await this.ctrl.actions.handleFormAction("SUBMIT");
                break;
            case "DELETE":
                await this.ctrl.actions.handleFormAction("DELETE");
                break;
            case "NEXT":
            case "NEXT_RECORD":
                this.ctrl.runtime.navigateRecord(this.ctrl.runtimeState.recordIndex + 1);
                break;
            case "PREV":
            case "PREVIOUS":
            case "PREV_RECORD":
                this.ctrl.runtime.navigateRecord(this.ctrl.runtimeState.recordIndex - 1);
                break;
            case "FIRST":
            case "FIRST_RECORD":
                this.ctrl.runtime.navigateRecord(0);
                break;
            case "LAST":
            case "LAST_RECORD":
                this.ctrl.runtime.navigateRecord(this.ctrl.runtimeState.rows.length - 1);
                break;
            case "PRINT":
                window.print();
                break;
            case "OPEN_FORM":
                if (args.formId) {
                    const target = (this.ctrl.deps.getSiteInfo()?.forms || [])
                        .find(f => String(f.id).toLowerCase() === String(args.formId).toLowerCase());
                    if (target) {
                        if (args.filter && this.ctrl.deps.openFormWithFilter) {
                            await this.ctrl.deps.openFormWithFilter(target, String(args.filter));
                        } else {
                            await this.ctrl.deps.openFormView(target, args.viewParams ? { viewParams: args.viewParams } : {});
                        }
                    }
                }
                break;
            case "OPEN_URI":
                if (args.uri && this.ctrl.deps.navigateToUri) {
                    await this.ctrl.deps.navigateToUri(String(args.uri));
                }
                break;
            case "APPLY_FILTER":
                await this.ctrl.runtime.applyExternalGlobalFilter(args.filter || "");
                break;
            case "CLEAR_FILTERS":
                await this.ctrl.runtime.clearRuntimeQuery();
                break;
            default:
                break;
        }
    }
}
