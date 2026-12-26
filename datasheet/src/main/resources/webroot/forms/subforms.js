import {
    extractParentFieldsFromPredicate,
    normalizeDateInputValue,
    evaluateFormExpression,
    formatDisplayValue
} from "../form-expr.js";
import {
    escapeHtmlLocal,
    formatSubformRestrictionBadge,
    resolveDatasourceApiPaths,
    widgetTypeForColumn,
    findColumnSchema,
    isViewDatasource,
    isMultiLineText,
    formatMultiLinePreview,
    getEffectiveFieldLookup
} from "./helpers.js";

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormSubforms {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
    }

    scheduleSubformRefreshForField(ctx, field) {
        if (!ctx || !Array.isArray(ctx.subformBindings) || !field) return;
        const fieldLower = String(field).trim().toLowerCase();
        for (const binding of ctx.subformBindings) {
            const refs = binding.referencedParentFields || [];
            const matches = refs.some(rf => String(rf).trim().toLowerCase() === fieldLower);
            if (!matches) continue;
            if (binding.refreshTimer) clearTimeout(binding.refreshTimer);
            binding.refreshTimer = setTimeout(() => {
                if (ctx.isStale && ctx.isStale()) return;
                void binding.refresh();
            }, 180);
        }
    }

    renderSubformCell(subformRef, ctx) {
        const box = document.createElement("div");
        const isTabular = String(subformRef.displayMode || "SINGLE").toUpperCase() === "TABULAR";
        box.className = `form-subform-box${subformRef.scrollable !== false ? " is-scrollable" : ""}${isTabular ? " is-tabular" : ""}`;
        box.dataset.subformId = subformRef.formId;

        const forms = this.ctrl.deps.getSiteInfo()?.forms || [];
        const target = forms.find(f => String(f.id).toLowerCase() === String(subformRef.formId).toLowerCase());

        const header = document.createElement("div");
        header.className = "form-subform-header";
        const titleSpan = document.createElement("span");
        titleSpan.textContent = subformRef.title || target?.title || subformRef.formId;
        const headerRight = document.createElement("div");
        headerRight.className = "form-subform-header-right";
        const badgeSpan = document.createElement("span");
        badgeSpan.className = "form-subform-link-badge";
        badgeSpan.textContent = formatSubformRestrictionBadge(subformRef);
        if (subformRef.predicate) {
            badgeSpan.title = subformRef.predicate;
        }
        const typeSpan = document.createElement("span");
        typeSpan.className = "col-type";
        typeSpan.textContent = `SUBFORM: ${subformRef.formId}`;
        headerRight.appendChild(badgeSpan);
        headerRight.appendChild(typeSpan);
        header.appendChild(titleSpan);
        header.appendChild(headerRight);
        box.appendChild(header);

        if (!target) {
            const err = document.createElement("div");
            err.className = "form-hint";
            err.textContent = `Predefined form '${subformRef.formId}' not found.`;
            box.appendChild(err);
            return box;
        }

        const key = String(target.id).toLowerCase();
        if (ctx.visitedForms.has(key)) {
            const err = document.createElement("div");
            err.className = "form-hint";
            err.textContent = `Cyclic subform reference blocked: ${target.id}`;
            box.appendChild(err);
            return box;
        }

        const nextVisited = new Set(ctx.visitedForms);
        nextVisited.add(key);

        const subDsId = subformRef.datasourceId || target.datasourceId;
        const subTable = subformRef.tableName || target.tableName;
        const subReadOnly = Boolean(ctx.readOnly || subformRef.readOnly || target.readOnly);

        // Unbound subform -> share / propagate values with parent
        if (!subDsId || !subTable) {
            const reverseMap = new Map();
            const childValues = this.ctrl.runtime.collectDefaultValues(target);
            for (const [parentField, childField] of Object.entries(subformRef.fieldMappings || {})) {
                reverseMap.set(childField, parentField);
                if (ctx.values[parentField] !== undefined) {
                    childValues[childField] = ctx.values[parentField];
                }
            }
            for (const cell of target.cells || []) {
                const fn = cell.widget?.fieldName;
                if (fn && !reverseMap.has(fn) && ctx.values[fn] !== undefined) {
                    childValues[fn] = ctx.values[fn];
                }
            }
            if (ctx.subformData) {
                ctx.subformData[key] = [childValues];
            }
            const subGrid = this.ctrl.widgets.buildFormGridElement(target, {
                form: target,
                values: childValues,
                readOnly: subReadOnly,
                allowTrackResize: false,
                isNewRecord: ctx.isNewRecord,
                visitedForms: nextVisited,
                widgetBindings: [],
                subformBindings: [],
                onFieldChange: (f, v) => {
                    childValues[f] = v;
                    const mappedParent = reverseMap.get(f) || f;
                    ctx.onFieldChange(mappedParent, v);
                },
                onAction: ctx.onAction
            });
            box.appendChild(subGrid);
            return box;
        }

        // Data-bound Master-Detail subform
        const body = document.createElement("div");
        body.className = "form-subform-body";
        body.innerHTML = `<div class="form-hint" style="padding:8px;">Loading ${escapeHtmlLocal(subTable)}…</div>`;
        box.appendChild(body);

        const initialRefs = new Set(Object.keys(subformRef.fieldMappings || {}));
        if (subformRef.predicate) {
            for (const pf of extractParentFieldsFromPredicate(subformRef.predicate)) {
                initialRefs.add(pf);
            }
        }
        const binding = {
            subformRef,
            referencedParentFields: Array.from(initialRefs),
            refreshTimer: null,
            refreshSeq: 0,
            refresh: null
        };
        binding.refresh = () => this.loadAndRenderBoundSubform({
            box,
            headerRight,
            badgeSpan,
            body,
            target,
            subformRef,
            subDsId,
            subTable,
            subReadOnly,
            isTabular,
            nextVisited,
            ctx,
            binding
        });
        if (!Array.isArray(ctx.subformBindings)) {
            ctx.subformBindings = [];
        }
        ctx.subformBindings.push(binding);
        void binding.refresh();

        return box;
    }

    async loadAndRenderBoundSubform(opts) {
        const { headerRight, badgeSpan, body, target, subformRef, subDsId, subTable, subReadOnly, isTabular, nextVisited, ctx, binding } = opts;
        const mySeq = binding ? ++binding.refreshSeq : 0;

        const savedForms = this.ctrl.deps.getSiteInfo()?.forms || [];
        const hasSavedParent = Boolean(
            ctx.form?.id
            && !ctx.isPreview
            && savedForms.some(f => String(f.id).toLowerCase() === String(ctx.form.id).toLowerCase())
        );
        const queryUrl = hasSavedParent
            ? `/api/v1/forms/${encodeURIComponent(ctx.form.id)}/subforms/query`
            : "/api/v1/forms/subforms/query";

        const res = await this.ctrl.deps.apiJson(queryUrl, {
            method: "POST",
            body: JSON.stringify({
                parentFormId: ctx.form?.id || null,
                parentDatasourceId: ctx.form?.datasourceId || null,
                parentTableName: ctx.form?.tableName || null,
                subform: subformRef,
                parentValues: ctx.values || {},
                isNewParent: Boolean(ctx.isNewRecord),
                limit: 200,
                offset: 0
            }),
            skipDisconnectModal: true,
            isMutation: false
        });
        if ((ctx.isStale && ctx.isStale()) || (binding && mySeq !== binding.refreshSeq)) return;

        if (!res.ok) {
            headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
            body.innerHTML = `<div class="form-hint" style="padding:8px;">Failed to load ${escapeHtmlLocal(subTable)}: ${escapeHtmlLocal(res.data?.error || this.ctrl.deps.formatApiErrorMessage(res.data, res.status))}</div>`;
            return;
        }

        const data = res.data || {};
        if (binding && Array.isArray(data.referencedParentFields)) {
            binding.referencedParentFields = data.referencedParentFields;
        }
        if (badgeSpan) {
            badgeSpan.textContent = formatSubformRestrictionBadge(subformRef, data);
            if (data.predicate) badgeSpan.title = data.predicate;
        }

        const subKey = String(target.id).toLowerCase();
        if (data.waitingForParent) {
            headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
            if (!ctx.subformData) ctx.subformData = {};
            ctx.subformData[subKey] = [];
            if (ctx.subformData === this.ctrl.runtimeState.subformData) {
                this.ctrl.runtimeState.subformData[subKey] = [];
            }
            this.ctrl.widgets.updateDynamicFormState(ctx);
            body.innerHTML = `<div class="form-hint" style="padding:8px;">${escapeHtmlLocal(data.waitingReason || `Waiting for parent ${subTable} criteria.`)}</div>`;
            return;
        }

        const childSchema = data.schema || null;
        const matchedRows = Array.isArray(data.rows) ? data.rows : [];
        const matchedRowEtags = Array.isArray(data.rowEtags) ? data.rowEtags : [];
        const childColumnDefaults = data.childColumnDefaults || {};
        const resolvedViewParams = data.resolvedViewParams || {};

        if (!ctx.subformData) ctx.subformData = {};
        ctx.subformData[subKey] = matchedRows;
        if (ctx.subformData === this.ctrl.runtimeState.subformData) {
            this.ctrl.runtimeState.subformData[subKey] = matchedRows;
        }
        this.ctrl.widgets.updateDynamicFormState(ctx);

        const hasWriteTargets = Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false);
        const canWrite = !subReadOnly && (
            isViewDatasource(subDsId)
                ? (hasWriteTargets || (childSchema && (childSchema.columns || []).some(c => c.editable)))
                : (!childSchema || (childSchema.columns || []).some(c => c.editable))
        );
        const paths = resolveDatasourceApiPaths(subDsId, subTable);
        const reloadSelf = binding?.refresh || (() => this.loadAndRenderBoundSubform(opts));

        if (isTabular) {
            await this.renderTabularSubform({
                headerRight,
                body,
                target,
                subDsId,
                subTable,
                paths,
                childSchema,
                rows: matchedRows,
                rowEtags: matchedRowEtags,
                childColumnDefaults,
                resolvedViewParams,
                canWrite,
                ctx,
                reloadSelf
            });
        } else {
            this.renderSingleCardSubform({
                headerRight,
                body,
                target,
                subDsId,
                subTable,
                paths,
                childSchema,
                rows: matchedRows,
                rowEtags: matchedRowEtags,
                childColumnDefaults,
                resolvedViewParams,
                canWrite,
                nextVisited,
                ctx,
                reloadSelf
            });
        }
    }

    async saveSubformRow({ target, subDsId, subTable, paths, childSchema, pkCol, rowValues, originalValues, isNew, resolvedViewParams, rowEtag = null }) {
        const useFormWrite = isViewDatasource(subDsId)
            || (Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false))
            || this.ctrl.codeBehind.hasActiveCodeBehind(target);

        if (useFormWrite) {
            const isSubView = isViewDatasource(subDsId);
            const pkVal = (!isNew && rowValues?.[pkCol] != null) ? String(rowValues[pkCol]) : null;
            const res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(target.id)}/records/save`, {
                method: "POST",
                headers: (!isNew && !isSubView && rowEtag) ? { "If-Match": rowEtag } : {},
                body: JSON.stringify({
                    isNewRecord: Boolean(isNew),
                    values: rowValues || {},
                    originalValues: originalValues || {},
                    primaryKey: pkVal,
                    viewParams: resolvedViewParams || {},
                    ...(!isNew && !isSubView && rowEtag ? { ifMatch: rowEtag } : {}),
                    ...(!isNew && isSubView ? { optimisticLock: true } : {})
                }),
                actionLabel: `${isNew ? "Insert" : "Update"} ${subTable} row`,
                isMutation: true
            });
            if (res.status === 412) {
                return {
                    ok: false,
                    conflict: true,
                    error: `Conflict saving ${subTable}: this row was changed remotely. Reload to see the latest values.`
                };
            }
            if (!res.ok || res.data?.cancelled) {
                return {
                    ok: false,
                    error: res.data?.error || res.data?.reason || res.data?.message || this.ctrl.deps.formatApiErrorMessage(res.data, res.status)
                };
            }
            return { ok: true };
        }

        if (!paths) {
            return { ok: false, error: `Invalid subform datasource: ${subDsId}` };
        }
        const payload = this.buildSubformWritePayload(rowValues, childSchema, isNew);
        let res;
        if (isNew) {
            res = await this.ctrl.deps.apiJson(paths.insertUrl, {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: `Insert ${subTable} row`,
                isMutation: true
            });
        } else {
            const pk = rowValues?.[pkCol];
            if (pk == null) {
                return { ok: false, error: "Cannot update subform row without primary key." };
            }
            res = await this.ctrl.deps.apiJson(paths.rowUrl(pk), {
                method: "PATCH",
                headers: rowEtag ? { "If-Match": rowEtag } : {},
                body: JSON.stringify(payload),
                actionLabel: `Update ${subTable} row`,
                isMutation: true
            });
        }
        if (res.status === 412) {
            return {
                ok: false,
                conflict: true,
                error: `Conflict saving ${subTable}: this row was changed remotely. Reload to see the latest values.`
            };
        }
        if (!res.ok) {
            return { ok: false, error: res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status) };
        }
        return { ok: true };
    }

    async deleteSubformRow({ target, subDsId, subTable, paths, pkCol, rowValues, originalValues, resolvedViewParams, rowEtag = null }) {
        const pk = rowValues?.[pkCol];
        if (pk == null) {
            return { ok: false, error: "Cannot delete subform row without primary key." };
        }
        const ok = window.confirm(`Delete row ${pkCol}=${pk} from ${subTable}?`);
        if (!ok) {
            return { cancelled: true };
        }

        const useFormWrite = isViewDatasource(subDsId)
            || (Array.isArray(target.writeTargets) && target.writeTargets.some(wt => wt && wt.enabled !== false))
            || this.ctrl.codeBehind.hasActiveCodeBehind(target);

        let res;
        if (useFormWrite) {
            const isSubView = isViewDatasource(subDsId);
            res = await this.ctrl.deps.apiJson(`/api/v1/forms/${encodeURIComponent(target.id)}/records/delete`, {
                method: "POST",
                headers: (!isSubView && rowEtag) ? { "If-Match": rowEtag } : {},
                body: JSON.stringify({
                    values: rowValues || {},
                    originalValues: originalValues || {},
                    primaryKey: String(pk),
                    viewParams: resolvedViewParams || {},
                    ...(!isSubView && rowEtag ? { ifMatch: rowEtag } : {}),
                    ...(isSubView ? { optimisticLock: true } : {})
                }),
                actionLabel: `Delete ${subTable} row`,
                isMutation: true
            });
            if (res.status === 412) {
                return {
                    ok: false,
                    conflict: true,
                    error: `Conflict deleting ${subTable}: this row was changed remotely. Reload to see the latest values.`
                };
            }
            if (!res.ok || res.data?.cancelled) {
                return {
                    ok: false,
                    error: res.data?.error || res.data?.reason || res.data?.message || this.ctrl.deps.formatApiErrorMessage(res.data, res.status)
                };
            }
            return { ok: true };
        }

        if (!paths) {
            return { ok: false, error: `Invalid subform datasource: ${subDsId}` };
        }
        res = await this.ctrl.deps.apiJson(paths.rowUrl(pk), {
            method: "DELETE",
            headers: rowEtag ? { "If-Match": rowEtag } : {},
            actionLabel: `Delete ${subTable} row`,
            isMutation: true
        });
        if (res.status === 412) {
            return {
                ok: false,
                conflict: true,
                error: `Conflict deleting ${subTable}: this row was changed remotely. Reload to see the latest values.`
            };
        }
        if (!res.ok) {
            return { ok: false, error: res.data?.reason || this.ctrl.deps.formatApiErrorMessage(res.data, res.status) };
        }
        return { ok: true };
    }

    async renderTabularSubform(params) {
        const { headerRight, body, target, subDsId, subTable, paths, childSchema, rows, rowEtags = [], childColumnDefaults, resolvedViewParams, canWrite, ctx, reloadSelf } = params;
        headerRight.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());

        const mappedChildCols = new Set(Object.keys(childColumnDefaults || {}).map(c => String(c).toLowerCase()));
        const DISPLAY_ONLY_WIDGET_TYPES = new Set(["BADGE", "PROGRESS", "LABEL", "IMAGE", "DIVIDER", "BUTTON", "COMPUTED"]);
        const widgetCols = [];
        for (const cell of target.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget) continue;
            const wt = String(cell.widget.type || "TEXT_INPUT").toUpperCase();
            if (wt === "COMPUTED" && cell.widget.properties?.formula) {
                widgetCols.push(cell.widget);
            } else if (cell.widget.fieldName) {
                const fn = cell.widget.fieldName;
                const existingIdx = widgetCols.findIndex(w => w.fieldName && w.fieldName.toLowerCase() === fn.toLowerCase());
                if (existingIdx < 0) {
                    widgetCols.push(cell.widget);
                } else {
                    const existingType = String(widgetCols[existingIdx].type || "TEXT_INPUT").toUpperCase();
                    if (DISPLAY_ONLY_WIDGET_TYPES.has(existingType) && !DISPLAY_ONLY_WIDGET_TYPES.has(wt)) {
                        widgetCols[existingIdx] = cell.widget;
                    }
                }
            }
        }
        let displaySpecs = widgetCols.length > 0
            ? widgetCols
            : (childSchema?.columns || []).map(c => ({
                type: widgetTypeForColumn(c, childSchema),
                fieldName: c.name,
                label: c.name,
                readOnly: !c.editable,
                options: [],
                properties: {}
            }));
        if (mappedChildCols.size > 0) {
            const withoutFk = displaySpecs.filter(w => !w.fieldName || !mappedChildCols.has(String(w.fieldName).toLowerCase()));
            if (withoutFk.length > 0) displaySpecs = withoutFk;
        }

        // Preload lookup options for any LOOKUP columns (respecting custom FormFieldLookup or NONE)
        const lookupOptsMap = new Map();
        for (const spec of displaySpecs) {
            if (!spec.fieldName || String(spec.type || "").toUpperCase() === "COMPUTED") continue;
            const subCtx = { ...ctx, form: target, schema: childSchema, values: {} };
            if (getEffectiveFieldLookup(spec, subCtx, childSchema)) {
                const opts = await this.ctrl.widgets.resolveWidgetLookupOptions(spec, subCtx, childSchema);
                if (ctx.isStale && ctx.isStale()) return;
                lookupOptsMap.set(spec.fieldName.toLowerCase(), opts);
            }
        }

        const localRows = rows.map((r, i) => ({ data: { ...r }, originalData: { ...r }, etag: rowEtags[i] || null, isNew: false, dirty: false }));
        const pkCol = childSchema?.primaryKeyColumns?.[0] || "id";

        const renderTable = () => {
            body.innerHTML = "";
            if (localRows.length === 0) {
                const empty = document.createElement("div");
                empty.className = "form-hint";
                empty.style.padding = "8px";
                empty.textContent = `No ${subTable} rows.`;
                body.appendChild(empty);
                return;
            }

            const table = document.createElement("table");
            table.className = "form-subform-table";
            const thead = document.createElement("thead");
            const headRow = document.createElement("tr");
            for (const spec of displaySpecs) {
                const th = document.createElement("th");
                th.textContent = spec.label || spec.fieldName;
                headRow.appendChild(th);
            }
            if (canWrite) {
                const thAct = document.createElement("th");
                thAct.textContent = "Actions";
                headRow.appendChild(thAct);
            }
            thead.appendChild(headRow);
            table.appendChild(thead);

            const tbody = document.createElement("tbody");
            localRows.forEach((entry) => {
                const tr = document.createElement("tr");
                if (entry.dirty || entry.isNew) tr.classList.add("is-dirty");

                const rowComputedUpdaters = [];
                const syncRowComputedAndParent = () => {
                    for (const fn of rowComputedUpdaters) fn();
                    if (ctx.subformData) {
                        ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                        this.ctrl.widgets.updateDynamicFormState(ctx);
                    }
                };

                for (const spec of displaySpecs) {
                    const td = document.createElement("td");
                    const wt = String(spec.type || "TEXT_INPUT").toUpperCase();

                    if (wt === "COMPUTED") {
                        const span = document.createElement("span");
                        span.className = "form-subform-computed";
                        const updateComputed = () => {
                            const res = evaluateFormExpression(spec.properties?.formula || "", { values: entry.data });
                            span.textContent = res.ok ? formatDisplayValue(res.value, spec.properties || {}) : "#ERR";
                        };
                        updateComputed();
                        rowComputedUpdaters.push(updateComputed);
                        td.appendChild(span);
                        tr.appendChild(td);
                        continue;
                    }

                    const colMeta = findColumnSchema(childSchema, spec.fieldName);
                    const cellRo = !canWrite || Boolean(spec.readOnly) || (!entry.isNew && colMeta && !colMeta.editable);
                    const val = entry.data[spec.fieldName];
                    const lkpOpts = lookupOptsMap.get(spec.fieldName.toLowerCase());
                    const selectOpts = (lkpOpts && lkpOpts.length > 0)
                        ? lkpOpts
                        : ((wt === "SELECT" || wt === "RADIO_GROUP") && Array.isArray(spec.options) && spec.options.length > 0
                            ? spec.options
                            : null);

                    if (selectOpts) {
                        const sel = document.createElement("select");
                        sel.className = "form-subform-input";
                        sel.dataset.subformField = spec.fieldName;
                        sel.disabled = cellRo;
                        const blank = document.createElement("option");
                        blank.value = "";
                        blank.textContent = "—";
                        sel.appendChild(blank);
                        let matchedVal = false;
                        for (const o of selectOpts) {
                            const opt = document.createElement("option");
                            opt.value = String(o.value ?? "");
                            opt.textContent = o.label || String(o.value ?? "");
                            if (val != null && String(val) === opt.value) {
                                opt.selected = true;
                                matchedVal = true;
                            }
                            sel.appendChild(opt);
                        }
                        if (!matchedVal && val != null && String(val) !== "") {
                            const extra = document.createElement("option");
                            extra.value = String(val);
                            extra.textContent = String(val);
                            extra.selected = true;
                            sel.appendChild(extra);
                        }
                        sel.addEventListener("change", () => {
                            const dt = String(colMeta?.datasheetType || "").toUpperCase();
                            entry.data[spec.fieldName] = sel.value === ""
                                ? null
                                : ((dt === "INTEGER" || dt === "DECIMAL") && !Number.isNaN(Number(sel.value)) ? Number(sel.value) : sel.value);
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                            syncRowComputedAndParent();
                        });
                        td.appendChild(sel);
                    } else if (wt === "CHECKBOX" || wt === "TOGGLE") {
                        const chk = document.createElement("input");
                        chk.type = "checkbox";
                        chk.dataset.subformField = spec.fieldName;
                        chk.checked = val === true || String(val).toLowerCase() === "true" || val === 1;
                        chk.disabled = cellRo;
                        chk.addEventListener("change", () => {
                            entry.data[spec.fieldName] = chk.checked;
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                            syncRowComputedAndParent();
                        });
                        td.appendChild(chk);
                    } else {
                        const inp = document.createElement("input");
                        inp.className = "form-subform-input";
                        inp.dataset.subformField = spec.fieldName;
                        const isNum = wt === "NUMBER_INPUT" || ["INTEGER", "DECIMAL"].includes(String(colMeta?.datasheetType || "").toUpperCase());
                        const isDate = wt === "DATE_PICKER" || wt === "DATETIME_PICKER";
                        inp.type = isNum ? "number" : (wt === "DATE_PICKER" ? "date" : "text");
                        if (isNum && spec.validation?.step != null) inp.step = String(spec.validation.step);
                        else if (isNum) inp.step = "any";

                        const syncSubStrVal = (rawV) => {
                            const sV = rawV == null ? "" : String(rawV);
                            inp.dataset.rawValue = sV;
                            if (!isNum && !isDate && isMultiLineText(sV)) {
                                inp.classList.add("is-multiline");
                                inp.value = formatMultiLinePreview(sV);
                                inp.readOnly = true;
                            } else {
                                inp.classList.remove("is-multiline");
                                inp.value = wt === "DATE_PICKER" ? normalizeDateInputValue(rawV, false) : sV;
                                inp.readOnly = cellRo;
                            }
                        };
                        syncSubStrVal(val);

                        inp.addEventListener("input", () => {
                            if (inp.classList.contains("is-multiline")) return;
                            entry.data[spec.fieldName] = isNum ? (inp.value === "" ? null : Number(inp.value)) : inp.value;
                            inp.dataset.rawValue = inp.value;
                            entry.dirty = true;
                            tr.classList.add("is-dirty");
                            syncRowComputedAndParent();
                        });

                        if (!isNum && !isDate && typeof this.ctrl.deps.openTextCellModal === "function") {
                            const textWrap = document.createElement("div");
                            textWrap.className = "cell-text-wrap";
                            textWrap.appendChild(inp);
                            const openSubPopup = () => {
                                this.ctrl.deps.openTextCellModal({
                                    col: colMeta || { name: spec.label || spec.fieldName, datasheetType: "STRING" },
                                    value: inp.classList.contains("is-multiline") ? (inp.dataset.rawValue ?? "") : inp.value,
                                    readOnly: cellRo,
                                    input: inp,
                                    title: `${spec.label || spec.fieldName} (Subform Field${cellRo ? " · Read-Only" : ""})`,
                                    footerHint: cellRo
                                        ? "Read-only subform field inspection."
                                        : "Applies edited text back to the subform row (Cmd/Ctrl+S to apply).",
                                    onApply: (nextVal) => {
                                        syncSubStrVal(nextVal);
                                        entry.data[spec.fieldName] = nextVal;
                                        entry.dirty = true;
                                        tr.classList.add("is-dirty");
                                        syncRowComputedAndParent();
                                    }
                                });
                            };
                            const editBtn = document.createElement("button");
                            editBtn.type = "button";
                            editBtn.className = "cell-text-edit-btn form-text-edit-btn";
                            editBtn.title = "Open full text editor (F2)";
                            editBtn.innerHTML = typeof this.ctrl.deps.getTextPopupIconSvg === "function"
                                ? this.ctrl.deps.getTextPopupIconSvg()
                                : "⤢";
                            editBtn.addEventListener("click", (ev) => {
                                ev.preventDefault();
                                ev.stopPropagation();
                                openSubPopup();
                            });
                            inp.addEventListener("dblclick", () => {
                                if (inp.classList.contains("is-multiline")) openSubPopup();
                            });
                            inp.addEventListener("keydown", (ev) => {
                                if (ev.key === "F2" || (ev.altKey && ev.key === "Enter")) {
                                    ev.preventDefault();
                                    openSubPopup();
                                }
                            });
                            textWrap.appendChild(editBtn);
                            td.appendChild(textWrap);
                        } else {
                            td.appendChild(inp);
                        }
                    }
                    tr.appendChild(td);
                }

                if (canWrite) {
                    const tdAct = document.createElement("td");
                    tdAct.className = "form-subform-row-actions";
                    const saveBtn = document.createElement("button");
                    saveBtn.type = "button";
                    saveBtn.className = "btn-mini form-subform-save-row";
                    saveBtn.textContent = "✓";
                    saveBtn.title = entry.isNew ? "Insert row" : "Save row";
                    saveBtn.addEventListener("click", () => {
                        void (async () => {
                            const res = await this.saveSubformRow({
                                target, subDsId, subTable, paths, childSchema, pkCol,
                                rowValues: entry.data, originalValues: entry.originalData,
                                isNew: entry.isNew, resolvedViewParams, rowEtag: entry.etag || null
                            });
                            if (!res.ok) {
                                this.ctrl.actions.setRuntimeStatus("error", res.error);
                                return;
                            }
                            this.ctrl.actions.setRuntimeStatus("ok", `${subTable} row saved.`);
                            await reloadSelf();
                        })();
                    });

                    const delBtn = document.createElement("button");
                    delBtn.type = "button";
                    delBtn.className = "btn-danger-mini form-subform-del-row";
                    delBtn.textContent = "×";
                    delBtn.title = entry.isNew ? "Discard unsaved row" : "Delete row";
                    delBtn.addEventListener("click", () => {
                        void (async () => {
                            if (entry.isNew) {
                                const i = localRows.indexOf(entry);
                                if (i >= 0) localRows.splice(i, 1);
                                if (ctx.subformData) {
                                    ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                                    this.ctrl.widgets.updateDynamicFormState(ctx);
                                }
                                renderTable();
                                return;
                            }
                            const res = await this.deleteSubformRow({
                                target, subDsId, subTable, paths, pkCol,
                                rowValues: entry.data, originalValues: entry.originalData, resolvedViewParams,
                                rowEtag: entry.etag || null
                            });
                            if (res.cancelled) return;
                            if (!res.ok) {
                                this.ctrl.actions.setRuntimeStatus("error", res.error);
                                return;
                            }
                            this.ctrl.actions.setRuntimeStatus("ok", `${subTable} row deleted.`);
                            await reloadSelf();
                        })();
                    });

                    tdAct.appendChild(saveBtn);
                    tdAct.appendChild(delBtn);
                    tr.appendChild(tdAct);
                }
                tbody.appendChild(tr);
            });
            table.appendChild(tbody);
            body.appendChild(table);

            // Numeric summary footer
            const footer = document.createElement("div");
            footer.className = "form-subform-footer";
            const sums = [];
            for (const spec of displaySpecs) {
                const wt = String(spec.type || "").toUpperCase();
                if (!spec.fieldName || wt === "COMPUTED" || wt === "SELECT" || wt === "RADIO_GROUP") continue;
                const colMeta = findColumnSchema(childSchema, spec.fieldName);
                const dt = String(colMeta?.datasheetType || "").toUpperCase();
                const isPk = (childSchema?.primaryKeyColumns || []).some(p => p.toLowerCase() === spec.fieldName.toLowerCase());
                if (!isPk && (dt === "INTEGER" || dt === "DECIMAL" || wt === "NUMBER_INPUT") && !lookupOptsMap.has(spec.fieldName.toLowerCase())) {
                    let sum = 0;
                    let hasAny = false;
                    for (const lr of localRows) {
                        const n = Number(lr.data[spec.fieldName]);
                        if (lr.data[spec.fieldName] != null && lr.data[spec.fieldName] !== "" && Number.isFinite(n)) {
                            sum += n;
                            hasAny = true;
                        }
                    }
                    if (hasAny) {
                        sums.push(`Σ ${spec.label || spec.fieldName}: ${Number.isInteger(sum) ? sum : sum.toFixed(2)}`);
                    }
                }
            }
            footer.textContent = `${localRows.length} item${localRows.length === 1 ? "" : "s"}${sums.length > 0 ? " · " + sums.join(" · ") : ""}`;
            body.appendChild(footer);
        };

        if (canWrite) {
            const addBtn = document.createElement("button");
            addBtn.type = "button";
            addBtn.className = "btn-mini form-subform-add-btn";
            addBtn.textContent = "+ Add Row";
            addBtn.addEventListener("click", () => {
                const newData = this.ctrl.runtime.collectDefaultValues(target, { forNewRecord: true });
                for (const [childCol, parentVal] of Object.entries(childColumnDefaults || {})) {
                    newData[childCol] = parentVal;
                }
                localRows.push({ data: newData, originalData: {}, isNew: true, dirty: true });
                if (ctx.subformData) {
                    ctx.subformData[String(target.id).toLowerCase()] = localRows.map(lr => lr.data);
                    this.ctrl.widgets.updateDynamicFormState(ctx);
                }
                renderTable();
            });
            headerRight.prepend(addBtn);
        }

        renderTable();
    }

    renderSingleCardSubform(params) {
        const { headerRight, body, target, subDsId, subTable, paths, childSchema, rows, rowEtags = [], childColumnDefaults, resolvedViewParams, canWrite, nextVisited, ctx, reloadSelf } = params;
        headerRight?.querySelectorAll(".form-subform-add-btn").forEach(b => b.remove());
        let idx = 0;
        let isNew = rows.length === 0;
        const makeValuesFor = (newMode, index) => {
            const vals = newMode || !rows[index]
                ? this.ctrl.runtime.collectDefaultValues(target, { forNewRecord: true })
                : { ...this.ctrl.runtime.collectDefaultValues(target, { forNewRecord: false }), ...rows[index] };
            if (newMode || !rows[index]) {
                for (const [childCol, parentVal] of Object.entries(childColumnDefaults || {})) {
                    vals[childCol] = parentVal;
                }
            }
            return vals;
        };
        let childValues = makeValuesFor(isNew, 0);
        let originalValues = isNew ? {} : { ...(rows[0] || {}) };
        const pkCol = childSchema?.primaryKeyColumns?.[0] || "id";

        const renderChildCard = () => {
            body.innerHTML = "";
            const bar = document.createElement("div");
            bar.className = "form-subform-toolbar";

            const nav = document.createElement("div");
            nav.className = "form-runtime-nav-group";
            const prev = document.createElement("button");
            prev.type = "button";
            prev.className = "btn-mini";
            prev.textContent = "◀";
            prev.disabled = isNew || idx <= 0;
            prev.addEventListener("click", () => {
                idx = Math.max(0, idx - 1);
                isNew = false;
                childValues = makeValuesFor(false, idx);
                originalValues = { ...(rows[idx] || {}) };
                renderChildCard();
            });
            const ind = document.createElement("span");
            ind.className = "form-hint";
            ind.textContent = isNew ? `New (${rows.length})` : `${idx + 1} / ${rows.length}`;
            const next = document.createElement("button");
            next.type = "button";
            next.className = "btn-mini";
            next.textContent = "▶";
            next.disabled = isNew || idx >= rows.length - 1;
            next.addEventListener("click", () => {
                idx = Math.min(rows.length - 1, idx + 1);
                isNew = false;
                childValues = makeValuesFor(false, idx);
                originalValues = { ...(rows[idx] || {}) };
                renderChildCard();
            });
            nav.appendChild(prev);
            nav.appendChild(ind);
            nav.appendChild(next);

            const acts = document.createElement("div");
            acts.className = "form-runtime-nav-group";
            if (canWrite) {
                const newBtn = document.createElement("button");
                newBtn.type = "button";
                newBtn.className = "btn-mini";
                newBtn.textContent = "+ New";
                newBtn.addEventListener("click", () => {
                    isNew = true;
                    childValues = makeValuesFor(true, 0);
                    originalValues = {};
                    renderChildCard();
                });

                const saveBtn = document.createElement("button");
                saveBtn.type = "button";
                saveBtn.className = "btn-mini";
                saveBtn.textContent = isNew ? "Insert" : "Save";
                saveBtn.addEventListener("click", () => {
                    void (async () => {
                        const res = await this.saveSubformRow({
                            target, subDsId, subTable, paths, childSchema, pkCol,
                            rowValues: childValues, originalValues, isNew, resolvedViewParams,
                            rowEtag: isNew ? null : (rowEtags[idx] || null)
                        });
                        if (!res.ok) {
                            this.ctrl.actions.setRuntimeStatus("error", res.error);
                            return;
                        }
                        this.ctrl.actions.setRuntimeStatus("ok", `${subTable} saved.`);
                        await reloadSelf();
                    })();
                });

                const delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "btn-danger-mini";
                delBtn.textContent = "Delete";
                delBtn.disabled = isNew || rows.length === 0 || childValues[pkCol] == null;
                delBtn.addEventListener("click", () => {
                    void (async () => {
                        const res = await this.deleteSubformRow({
                            target, subDsId, subTable, paths, pkCol,
                            rowValues: childValues, originalValues, resolvedViewParams,
                            rowEtag: isNew ? null : (rowEtags[idx] || null)
                        });
                        if (res.cancelled) return;
                        if (!res.ok) {
                            this.ctrl.actions.setRuntimeStatus("error", res.error);
                            return;
                        }
                        this.ctrl.actions.setRuntimeStatus("ok", `${subTable} deleted.`);
                        await reloadSelf();
                    })();
                });

                acts.appendChild(newBtn);
                acts.appendChild(saveBtn);
                acts.appendChild(delBtn);
            }

            bar.appendChild(nav);
            bar.appendChild(acts);
            body.appendChild(bar);

            const childCtx = {
                form: target,
                values: childValues,
                schema: childSchema,
                readOnly: !canWrite,
                allowTrackResize: false,
                isNewRecord: isNew,
                subformData: ctx.subformData,
                lookupCache: ctx.lookupCache,
                visitedForms: nextVisited,
                widgetBindings: [],
                subformBindings: [],
                onFieldChange: (f, v) => {
                    childValues[f] = v;
                    if (!isNew && rows[idx]) {
                        rows[idx][f] = v;
                    }
                    if (ctx.subformData) {
                        const subKey = String(target.id).toLowerCase();
                        ctx.subformData[subKey] = isNew ? [childValues] : rows;
                    }
                    this.ctrl.widgets.updateDynamicFormState(childCtx);
                    this.ctrl.widgets.updateDynamicFormState(ctx);
                    this.scheduleSubformRefreshForField(childCtx, f);
                },
                onAction: ctx.onAction
            };
            body.appendChild(this.ctrl.widgets.buildFormGridElement(target, childCtx));
        };

        renderChildCard();
    }

    buildSubformWritePayload(rowValues, schema, isNew) {
        const payload = {};
        const editableSet = new Set(
            (schema?.columns || []).filter(c => c.editable).map(c => String(c.name).toLowerCase())
        );
        const pkSet = new Set((schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        for (const [k, v] of Object.entries(rowValues || {})) {
            const lower = k.toLowerCase();
            if (schema) {
                if (!isNew && pkSet.has(lower)) continue;
                if (isNew && pkSet.has(lower) && (v == null || v === "")) continue;
                if (editableSet.size > 0 && !editableSet.has(lower) && !(isNew && pkSet.has(lower))) continue;
            }
            payload[k] = v;
        }
        return payload;
    }
}
