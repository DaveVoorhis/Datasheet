import {
    interpolateFormTemplate,
    formatDisplayValue
} from "../form-expr.js";
import { extractTabularResponseRows } from "../shared/endpoint-form-utils.js";
import { buildEditingMapFromPayload, formatEditorsSummary } from "../shared/row-editing-utils.js";
import { renderUpdateOutcomesGridHtml } from "../shared/update-result-renderer.js";
import {
    setElementClass,
    escapeHtmlLocal,
    cloneFormDef,
    resolveDatasourceApiPaths,
    generateUuidV4,
    normalizeComparableValue,
    isViewDatasource,
    buildViewParamsQueryString,
    getBadgeColorVariant
} from "./helpers.js";

const ACTION_RESULT_ACRONYMS = new Map([
    ["sku", "SKU"],
    ["id", "ID"],
    ["usd", "USD"],
    ["eur", "EUR"],
    ["gbp", "GBP"],
    ["jpy", "JPY"],
    ["fx", "FX"],
    ["url", "URL"],
    ["uri", "URI"],
    ["http", "HTTP"],
    ["api", "API"],
    ["uuid", "UUID"],
    ["etag", "ETag"]
]);

function humanizeActionResultKey(key) {
    const raw = String(key ?? "").trim();
    if (!raw) return "";
    const spaced = raw
        .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
        .replace(/[_-]+/g, " ")
        .trim();
    return spaced.split(/\s+/).map(part => {
        const lower = part.toLowerCase();
        if (ACTION_RESULT_ACRONYMS.has(lower)) {
            return ACTION_RESULT_ACRONYMS.get(lower);
        }
        return part.charAt(0).toUpperCase() + part.slice(1);
    }).join(" ");
}

function formatPercentValue(num, scale = true) {
    if (!Number.isFinite(num)) return String(num);
    const pct = (scale && Math.abs(num) <= 1) ? num * 100 : num;
    return `${Number(pct.toFixed(2))}%`;
}

function lookupActionPayloadValue(payload, path) {
    if (!payload || typeof payload !== "object" || !path) return { found: false, value: undefined };
    const parts = String(path).split(".");
    let cur = payload;
    for (const part of parts) {
        if (cur == null || typeof cur !== "object" || !Object.prototype.hasOwnProperty.call(cur, part)) {
            return { found: false, value: undefined };
        }
        cur = cur[part];
    }
    return { found: true, value: cur };
}

function formatActionResultFieldHtml(key, value, spec = null) {
    if (value === null || value === undefined || value === "") {
        return `<span class="form-action-kv-empty">—</span>`;
    }
    const keyStr = String(key || "");
    const keyLower = keyStr.toLowerCase();
    if (typeof value === "boolean") {
        const trueLabel = spec?.trueLabel || (keyLower === "instock" ? "In Stock" : "Yes");
        const falseLabel = spec?.falseLabel || (keyLower === "instock" ? "Out of Stock" : "No");
        return `<span class="form-widget-badge ${value ? "is-green" : "is-red"}">${escapeHtmlLocal(value ? trueLabel : falseLabel)}</span>`;
    }
    const fmt = spec?.format ? String(spec.format).toLowerCase() : "";
    if (fmt === "currency") {
        return escapeHtmlLocal(formatDisplayValue(value, { format: "currency", currencySymbol: spec?.currencySymbol || "$" }));
    }
    if (fmt === "percent") {
        const n = Number(value);
        return escapeHtmlLocal(Number.isFinite(n) ? formatPercentValue(n, spec?.scale !== false) : String(value));
    }
    if (fmt === "integer") {
        const n = Number(value);
        return escapeHtmlLocal(Number.isFinite(n) ? Math.round(n).toLocaleString() : String(value));
    }
    if (fmt === "number") {
        const n = Number(value);
        return escapeHtmlLocal(Number.isFinite(n) ? n.toLocaleString() : String(value));
    }
    if (fmt === "badge") {
        const variant = getBadgeColorVariant(value, spec?.colorMap || null);
        return `<span class="form-widget-badge is-${escapeHtmlLocal(variant)}">${escapeHtmlLocal(String(value))}</span>`;
    }
    if (fmt === "date" || fmt === "datetime") {
        return escapeHtmlLocal(formatDisplayValue(value, { format: fmt }));
    }
    if (typeof value === "number" && Number.isFinite(value)) {
        if (/^(discount|discount_?rate|.*_?rate|.*_?pct|.*_?percent)$/i.test(keyStr) && value >= 0 && value <= 1) {
            return escapeHtmlLocal(formatPercentValue(value, true));
        }
        if (/(price|subtotal|total|amount|cost|spend|spent|allocated|budget|revenue|balance|_usd)$/i.test(keyStr)
                && !/(count|qty|quantity|stock|units|days|ms|id)$/i.test(keyStr)) {
            return escapeHtmlLocal(formatDisplayValue(value, { format: "currency" }));
        }
        return escapeHtmlLocal(value.toLocaleString());
    }
    if (typeof value === "string" && keyLower === "status" && value.length <= 24) {
        const variant = getBadgeColorVariant(value, null);
        return `<span class="form-widget-badge is-${escapeHtmlLocal(variant)}">${escapeHtmlLocal(value)}</span>`;
    }
    return escapeHtmlLocal(String(value));
}

function renderActionResultObjectSection(entries, highlightKeys = new Set()) {
    if (entries.length === 0) return "";
    const cards = entries.map(([k, v, spec]) => {
        const label = spec?.label || humanizeActionResultKey(k);
        const isHighlight = Boolean(spec?.highlight || highlightKeys.has(String(k).toLowerCase()));
        const valHtml = formatActionResultFieldHtml(k, v, spec);
        return `
            <div class="form-action-kv-card${isHighlight ? " is-highlight" : ""}">
                <span class="form-action-kv-label">${escapeHtmlLocal(label)}</span>
                <span class="form-action-kv-value">${valHtml}</span>
            </div>
        `;
    }).join("");
    return `<div class="form-action-kv-grid">${cards}</div>`;
}

function renderNestedActionArrayHtml(arr) {
    if (!Array.isArray(arr) || arr.length === 0) {
        return `<span class="form-action-kv-empty">—</span>`;
    }
    const allObjects = arr.every(item => item && typeof item === "object" && !Array.isArray(item));
    if (!allObjects) {
        return `<div class="form-action-kv-chips">${arr.map(item => `<span class="table-chip">${escapeHtmlLocal(item == null ? "" : (typeof item === "object" ? JSON.stringify(item) : String(item)))}</span>`).join("")}</div>`;
    }
    const colSet = new Set();
    for (const row of arr) {
        for (const k of Object.keys(row)) colSet.add(k);
    }
    const cols = Array.from(colSet);
    const thead = `<thead><tr>${cols.map(c => `<th>${escapeHtmlLocal(humanizeActionResultKey(c))}</th>`).join("")}</tr></thead>`;
    const tbody = `<tbody>${arr.map(row => `<tr>${cols.map(c => `<td>${formatActionResultFieldHtml(c, row[c])}</td>`).join("")}</tr>`).join("")}</tbody>`;
    return `<div class="update-result-table-wrap"><table class="try-resp-grid">${thead}${tbody}</table></div>`;
}

function buildObjectActionSummaryHtml(payload, resultFields = null) {
    if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
        return "";
    }
    if (Array.isArray(resultFields) && resultFields.length > 0) {
        const entries = [];
        for (const spec of resultFields) {
            if (!spec || spec.hide || !spec.key) continue;
            const found = lookupActionPayloadValue(payload, spec.key);
            if (found.found) {
                entries.push([spec.key, found.value, spec]);
            }
        }
        if (entries.length > 0) {
            return renderActionResultObjectSection(entries);
        }
    }

    const scalars = [];
    const nestedObjects = [];
    const nestedArrays = [];
    const lowerKeys = new Set(Object.keys(payload).map(k => k.toLowerCase()));
    const hasPricingContext = lowerKeys.has("unitprice") || lowerKeys.has("unit_price") || lowerKeys.has("subtotal");
    const highlightKeys = new Set();
    if (hasPricingContext) {
        highlightKeys.add("total");
        highlightKeys.add("nettotal");
        highlightKeys.add("net_total");
        highlightKeys.add("estimatedtotal");
        highlightKeys.add("estimated_total");
    }

    for (const [k, v] of Object.entries(payload)) {
        if (Array.isArray(v)) {
            nestedArrays.push([k, v]);
        } else if (v && typeof v === "object") {
            nestedObjects.push([k, v]);
        } else {
            scalars.push([k, v, null]);
        }
    }

    const parts = [];
    if (scalars.length > 0) {
        parts.push(renderActionResultObjectSection(scalars, highlightKeys));
    }
    for (const [k, obj] of nestedObjects) {
        const inner = Object.entries(obj).map(([ik, iv]) => [
            ik,
            (iv && typeof iv === "object") ? JSON.stringify(iv) : iv,
            null
        ]);
        parts.push(`
            <div class="form-action-kv-section">
                <div class="form-action-kv-section-title">${escapeHtmlLocal(humanizeActionResultKey(k))}</div>
                ${renderActionResultObjectSection(inner)}
            </div>
        `);
    }
    for (const [k, arr] of nestedArrays) {
        parts.push(`
            <div class="form-action-kv-section">
                <div class="form-action-kv-section-title">${escapeHtmlLocal(humanizeActionResultKey(k))}</div>
                ${renderNestedActionArrayHtml(arr)}
            </div>
        `);
    }
    return parts.join("");
}

/**
 * @typedef {import('../forms-ui.js').FormsController} FormsController
 */

export class FormRuntime {
    /**
     * @param {FormsController} ctrl
     */
    constructor(ctrl) {
        /** @type {FormsController} */
        this.ctrl = ctrl;
    }

    async applyExternalGlobalFilter(filterText) {
        if (!this.ctrl.runtimeState.form) return;
        this.ctrl.runtimeState.globalFilter = String(filterText || "");
        this.ctrl.runtimeState.recordIndex = 0;
        const globalInput = /** @type {HTMLInputElement | null} */ (document.getElementById("form-filter-global"));
        if (globalInput) globalInput.value = this.ctrl.runtimeState.globalFilter;
        await this.applyQueryChange();
    }

    async renderRuntimeView(form, options = {}) {
        const container = this.ctrl.getEls().formRuntimeView;
        if (!container || !form) return;

        this.ctrl.widgets.closeLookupPopover();

        this.ctrl.runtimeState.renderSeq += 1;
        this.ctrl.runtimeState.form = cloneFormDef(form);
        this.ctrl.runtimeState.schema = null;
        this.ctrl.runtimeState.allRows = [];
        this.ctrl.runtimeState.rows = [];
        this.ctrl.runtimeState.pageInfo = null;
        this.ctrl.runtimeState.recordIndex = 0;
        this.ctrl.runtimeState.isNewRecord = false;
        this.ctrl.runtimeState.fieldErrors = {};
        this.ctrl.runtimeState.isDirty = false;
        this.ctrl.runtimeState.rowEtags = new Map();
        this.ctrl.runtimeState.currentRowEtag = null;
        this.ctrl.runtimeState.staleRecordEvent = null;
        this.ctrl.runtimeState.remoteRowEditors = new Map();
        this.ctrl.runtimeState.subformData = {};
        this.ctrl.runtimeState.lookupCache = {};
        this.ctrl.runtimeState.actionOutput = null;
        this.ctrl.runtimeState.widgetStatePatches = {};
        this.ctrl.runtimeState.globalFilter = "";
        this.ctrl.runtimeState.colFilters = {};
        this.ctrl.runtimeState.showColFilters = false;
        this.ctrl.runtimeState.sortSpecs = [];

        const viewDef = this.getActiveViewDef(form);
        const initParams = {};
        if (viewDef && Array.isArray(viewDef.parameters)) {
            for (const p of viewDef.parameters) {
                if (p.defaultValue != null && p.defaultValue !== "") {
                    initParams[p.name] = String(p.defaultValue);
                }
            }
        }
        if (form.viewParameters && typeof form.viewParameters === "object") {
            for (const [k, v] of Object.entries(form.viewParameters)) {
                if (v != null && String(v) !== "") initParams[k] = String(v);
            }
        }
        if (options?.viewParams && typeof options.viewParams === "object") {
            for (const [k, v] of Object.entries(options.viewParams)) {
                if (v != null && String(v) !== "") initParams[k] = String(v);
            }
        }
        this.ctrl.runtimeState.viewParams = initParams;

        const defaults = this.collectDefaultValues(form, { forNewRecord: true });
        this.ctrl.runtimeState.values = defaults;
        this.ctrl.runtimeState.baselineValues = cloneFormDef(defaults);
        this.ctrl.runtimeState.lastCommittedValues = cloneFormDef(defaults);

        const missingRequiredParams = Boolean(
            isViewDatasource(form.datasourceId)
            && viewDef
            && Array.isArray(viewDef.parameters)
            && viewDef.parameters.some(p =>
                p.required !== false && (initParams[p.name] == null || String(initParams[p.name]).trim() === "")
            )
        );

        if (form.datasourceId && form.tableName) {
            if (missingRequiredParams) {
                await this.loadResolvedFormSchema(form);
            } else {
                await this.loadBoundDatasourceRecords(form);
            }
        }

        this.drawRuntimeDom();

        if (missingRequiredParams) {
            this.ctrl.actions.setRuntimeStatus("info", "Enter required View parameters above and click Apply to load records.");
            const bar = document.getElementById("form-view-params-bar");
            const firstMissing = (viewDef?.parameters || []).find(p =>
                p.required !== false && (initParams[p.name] == null || String(initParams[p.name]).trim() === "")
            );
            if (bar && firstMissing) {
                const ctrl = bar.querySelector(`[data-param-name="${CSS.escape(firstMissing.name)}"]`);
                if (ctrl && typeof ctrl.focus === "function") {
                    ctrl.focus();
                }
            }
        }

        if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
            await this.ctrl.codeBehind.dispatchCodeBehindEvent("FORM_OPEN");
            await this.ctrl.codeBehind.dispatchCodeBehindEvent("FORM_LOAD");
            if (!missingRequiredParams) {
                await this.ctrl.codeBehind.dispatchCodeBehindEvent(this.ctrl.runtimeState.isNewRecord ? "RECORD_NEW" : "RECORD_CURRENT");
            }
        }
    }

    getActiveViewDef(form = this.ctrl.runtimeState.form) {
        if (!form || String(form.datasourceId || "").toLowerCase() !== "views" || !form.tableName) {
            return null;
        }
        const views = this.ctrl.deps.getSiteInfo()?.derivedDatasources || [];
        return views.find(v => String(v.id || "").toLowerCase() === String(form.tableName).toLowerCase()) || null;
    }

    getRuntimeColumns(form = this.ctrl.runtimeState.form) {
        if (Array.isArray(this.ctrl.runtimeState.schema?.columns) && this.ctrl.runtimeState.schema.columns.length > 0) {
            return this.ctrl.runtimeState.schema.columns;
        }
        const names = new Set();
        for (const cell of form?.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                names.add(cell.widget.fieldName);
            }
        }
        if (this.ctrl.runtimeState.allRows.length > 0) {
            for (const k of Object.keys(this.ctrl.runtimeState.allRows[0])) {
                names.add(k);
            }
        }
        return Array.from(names).map(name => ({ name, datasheetType: "STRING" }));
    }

    hasActiveRuntimeQuery() {
        const rs = this.ctrl.runtimeState;
        if (rs.globalFilter.trim() !== "") return true;
        if (rs.sortSpecs.length > 0) return true;
        return Object.values(rs.colFilters).some(v => String(v ?? "").trim() !== "");
    }

    hasActiveRuntimeFilters() {
        const rs = this.ctrl.runtimeState;
        if (rs.globalFilter.trim() !== "") return true;
        return Object.values(rs.colFilters).some(v => String(v ?? "").trim() !== "");
    }

    buildBoundRowsQueryParams(form, cursor = null) {
        const params = new URLSearchParams();
        params.set("limit", "200");
        if (cursor) {
            params.set("cursor", cursor);
        }
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;
        if (allowSort && this.ctrl.runtimeState.sortSpecs.length > 0) {
            params.set("sortBy", this.ctrl.runtimeState.sortSpecs.map(s => s.col).join(","));
            params.set("sortDir", this.ctrl.runtimeState.sortSpecs.map(s => s.dir.toUpperCase()).join(","));
        }
        if (allowFilter) {
            const g = this.ctrl.runtimeState.globalFilter.trim();
            if (g) {
                params.set("filter", g);
            } else {
                const activeCols = Object.entries(this.ctrl.runtimeState.colFilters)
                    .filter(([, v]) => String(v ?? "").trim() !== "");
                if (activeCols.length === 1 && this.ctrl.deps.isSimpleServerFilterExpr(activeCols[0][1])) {
                    params.set("filterColumn", activeCols[0][0]);
                    params.set("filter", String(activeCols[0][1]).trim());
                }
            }
        }
        for (const [k, v] of Object.entries(this.ctrl.runtimeState.viewParams || {})) {
            if (v !== undefined && v !== null && String(v).trim() !== "") {
                params.set(`param.${k}`, String(v));
            }
        }
        return `?${params.toString()}`;
    }

    async loadResolvedFormSchema(form) {
        if (!form?.id || !form?.datasourceId || !form?.tableName) return null;
        const pqs = buildViewParamsQueryString(this.ctrl.runtimeState.viewParams);
        const resolvedUrl = `/api/v1/forms/${encodeURIComponent(form.id)}/resolved-schema${pqs}`;
        const schemaRes = await this.ctrl.deps.apiJson(resolvedUrl, {
            actionLabel: `Load schema ${form.datasourceId}/${form.tableName}`,
            skipDisconnectModal: true,
            isMutation: false
        });
        if (schemaRes.ok && schemaRes.data && !schemaRes.data.unbound) {
            this.ctrl.runtimeState.schema = schemaRes.data;
            return schemaRes.data;
        }
        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (paths) {
            const fallbackRes = await this.ctrl.deps.apiJson(paths.schemaUrl, {
                actionLabel: `Load schema ${form.datasourceId}/${form.tableName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
            if (fallbackRes.ok) {
                this.ctrl.runtimeState.schema = fallbackRes.data;
                return fallbackRes.data;
            }
        }
        return null;
    }

    async loadBoundDatasourceRecords(form, { append = false } = {}) {
        const startForm = this.ctrl.runtimeState.form;
        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (!paths) return;

        const schemaPromise = this.ctrl.runtimeState.schema && append
            ? Promise.resolve(this.ctrl.runtimeState.schema)
            : this.loadResolvedFormSchema(form);

        let rowsPromise;
        if (isViewDatasource(form.datasourceId)) {
            const cursor = append ? (this.ctrl.runtimeState.pageInfo?.nextCursor || null) : null;
            const allowFilter = form.allowFilter !== false;
            const allowSort = form.allowSort !== false;
            const body = {
                paramValues: this.ctrl.runtimeState.viewParams || {},
                limit: 200,
                cursor,
                includeTotal: true
            };
            if (allowSort && this.ctrl.runtimeState.sortSpecs.length > 0) {
                body.sortBy = this.ctrl.runtimeState.sortSpecs.map(s => s.col).join(",");
                body.sortDir = this.ctrl.runtimeState.sortSpecs.map(s => s.dir.toUpperCase()).join(",");
            }
            if (allowFilter) {
                const g = this.ctrl.runtimeState.globalFilter.trim();
                if (g) {
                    body.filter = g;
                } else {
                    const activeCols = Object.entries(this.ctrl.runtimeState.colFilters)
                        .filter(([, v]) => String(v ?? "").trim() !== "");
                    if (activeCols.length === 1 && this.ctrl.deps.isSimpleServerFilterExpr(activeCols[0][1])) {
                        body.filterColumn = activeCols[0][0];
                        body.filter = String(activeCols[0][1]).trim();
                    }
                }
            }
            rowsPromise = this.ctrl.deps.apiJson(`/api/v1/views/${encodeURIComponent(form.tableName)}/invoke`, {
                method: "POST",
                body: JSON.stringify(body),
                actionLabel: `Invoke View ${form.tableName}`,
                skipDisconnectModal: true,
                isMutation: false
            });
        } else {
            const cursor = append ? (this.ctrl.runtimeState.pageInfo?.nextCursor || null) : null;
            const qs = this.buildBoundRowsQueryParams(form, cursor);
            rowsPromise = this.ctrl.deps.apiJson(`${paths.rowsUrl}${qs}`, {
                actionLabel: `Load rows ${form.datasourceId}/${form.tableName}`,
                isMutation: false
            });
        }

        const [, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (this.ctrl.runtimeState.form !== startForm) return;
        if (rowsRes.ok && Array.isArray(rowsRes.data?.rows)) {
            if (!this.ctrl.runtimeState.schema && rowsRes.data?.schema) {
                this.ctrl.runtimeState.schema = rowsRes.data.schema;
            }
            this.ctrl.runtimeState.allRows = append
                ? [...this.ctrl.runtimeState.allRows, ...rowsRes.data.rows]
                : rowsRes.data.rows;
            this.registerRuntimeRowEtags(rowsRes.data.rows, rowsRes.data.rowEtags, append);
            this.ctrl.runtimeState.staleRecordEvent = null;
            this.ctrl.runtimeState.pageInfo = rowsRes.data.pageInfo || null;
            this.applyRuntimeFiltersAndSort();
            if (!append) {
                void this.refreshFormEditingSnapshot(form);
            }
        } else if (!rowsRes.ok) {
            this.ctrl.actions.setRuntimeStatus("error", rowsRes.data?.error || this.ctrl.deps.formatApiErrorMessage(rowsRes.data, rowsRes.status));
        }
    }

    registerRuntimeRowEtags(rows, rowEtags, append = false) {
        if (!append || !(this.ctrl.runtimeState.rowEtags instanceof Map)) {
            this.ctrl.runtimeState.rowEtags = new Map();
        }
        if (!Array.isArray(rows) || !Array.isArray(rowEtags)) return;
        const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0] || null;
        if (!pkCol) return;
        for (let i = 0; i < rows.length; i++) {
            const etag = rowEtags[i];
            const pk = rows[i]?.[pkCol];
            if (etag && pk != null) {
                this.ctrl.runtimeState.rowEtags.set(String(pk), String(etag));
            }
        }
    }

    async refreshFormEditingSnapshot(form = this.ctrl.runtimeState.form) {
        const fetchSnap = this.ctrl.deps.fetchTableEditingSnapshot;
        if (typeof fetchSnap !== "function" || !form?.datasourceId || !form?.tableName) {
            this.ctrl.runtimeState.remoteRowEditors = new Map();
            this.updateConcurrencyPills();
            return;
        }
        const snap = await fetchSnap(form.datasourceId, form.tableName);
        if (this.ctrl.runtimeState.form !== form) return;
        const selfId = typeof this.ctrl.deps.getClientId === "function" ? this.ctrl.deps.getClientId() : "";
        this.ctrl.runtimeState.remoteRowEditors = buildEditingMapFromPayload(snap?.editingRows, selfId);
        this.updateConcurrencyPills();
    }

    updateConcurrencyPills() {
        const form = this.ctrl.runtimeState.form;
        const remotePill = document.getElementById("form-remote-editing-pill");
        const stalePill = document.getElementById("form-stale-pill");
        const pk = (!this.ctrl.runtimeState.isNewRecord && form)
            ? this.ctrl.codeBehind.getCurrentRuntimePrimaryKey(form)
            : null;

        if (remotePill) {
            const editorsMap = this.ctrl.runtimeState.remoteRowEditors instanceof Map
                ? this.ctrl.runtimeState.remoteRowEditors
                : new Map();
            const selfId = typeof this.ctrl.deps.getClientId === "function" ? this.ctrl.deps.getClientId() : "";
            const rowEditors = pk != null ? editorsMap.get(String(pk)) : null;
            const summary = rowEditors ? formatEditorsSummary(rowEditors, selfId) : "";
            if (summary) {
                remotePill.textContent = `Editing: ${summary}`;
                remotePill.title = `${summary} has unsaved edits on record ${pk}`;
                remotePill.classList.remove("hidden");
            } else {
                remotePill.textContent = "";
                remotePill.title = "";
                remotePill.classList.add("hidden");
            }
        }

        if (stalePill) {
            const stale = this.ctrl.runtimeState.staleRecordEvent;
            if (stale && this.ctrl.runtimeState.isDirty) {
                stalePill.textContent = stale.eventType === "ROW_DELETED"
                    ? "Deleted remotely"
                    : "Updated remotely";
                stalePill.classList.remove("hidden");
            } else {
                stalePill.textContent = "";
                stalePill.classList.add("hidden");
            }
        }
    }

    applyRuntimeFiltersAndSort() {
        const form = this.ctrl.runtimeState.form;
        if (!form) return;
        const columns = this.getRuntimeColumns(form);
        const colByName = new Map(columns.map(c => [c.name, c]));
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;

        let list = [...this.ctrl.runtimeState.allRows];
        if (allowFilter) {
            const gQuery = this.ctrl.runtimeState.globalFilter.trim().toLowerCase();
            list = list.filter(row => {
                if (gQuery) {
                    const anyMatch = columns.some(col =>
                        this.ctrl.deps.valueToFilterString(row[col.name]).toLowerCase().includes(gQuery)
                    );
                    if (!anyMatch) return false;
                }
                for (const col of columns) {
                    const expr = this.ctrl.runtimeState.colFilters[col.name];
                    if (expr && !this.ctrl.deps.matchesColumnFilter(row[col.name], expr, col)) {
                        return false;
                    }
                }
                return true;
            });
        }

        if (allowSort && this.ctrl.runtimeState.sortSpecs.length > 0) {
            list.sort((rowA, rowB) => {
                for (const spec of this.ctrl.runtimeState.sortSpecs) {
                    const col = colByName.get(spec.col) || { name: spec.col, datasheetType: "STRING" };
                    const cmp = this.ctrl.deps.compareGridValues(rowA[col.name], rowB[col.name], col, spec.dir);
                    if (cmp !== 0) return cmp;
                }
                return 0;
            });
        }

        this.ctrl.runtimeState.rows = list;
        if (list.length > 0) {
            if (this.ctrl.runtimeState.recordIndex >= list.length || this.ctrl.runtimeState.recordIndex < 0) {
                this.ctrl.runtimeState.recordIndex = 0;
            }
            this.setRuntimeRecord(form, this.ctrl.runtimeState.recordIndex, { isNew: false });
        } else {
            this.setRuntimeRecord(form, 0, { isNew: !this.hasActiveRuntimeFilters() });
        }
    }

    setRuntimeRecord(form, index, { isNew = false, valuesOverride = null } = {}) {
        const rows = this.ctrl.runtimeState.rows;
        this.ctrl.runtimeState.recordIndex = isNew ? 0 : Math.max(0, Math.min(index, Math.max(0, rows.length - 1)));
        this.ctrl.runtimeState.isNewRecord = Boolean(isNew);
        let nextValues;
        if (valuesOverride) {
            nextValues = { ...this.collectDefaultValues(form, { forNewRecord: isNew }), ...valuesOverride };
        } else if (isNew || !rows[this.ctrl.runtimeState.recordIndex]) {
            nextValues = this.collectDefaultValues(form, { forNewRecord: true });
        } else {
            nextValues = { ...this.collectDefaultValues(form, { forNewRecord: false }), ...rows[this.ctrl.runtimeState.recordIndex] };
        }
        this.ctrl.runtimeState.values = nextValues;
        this.ctrl.runtimeState.baselineValues = isNew ? {} : cloneFormDef(nextValues);
        this.ctrl.runtimeState.lastCommittedValues = cloneFormDef(nextValues);
        this.ctrl.runtimeState.isDirty = Boolean(valuesOverride && isNew);
        this.ctrl.runtimeState.staleRecordEvent = null;
        if (isNew) {
            this.ctrl.runtimeState.currentRowEtag = null;
        } else {
            const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0] || null;
            const pkVal = pkCol ? rows[this.ctrl.runtimeState.recordIndex]?.[pkCol] : null;
            this.ctrl.runtimeState.currentRowEtag = (pkVal != null && this.ctrl.runtimeState.rowEtags instanceof Map)
                ? (this.ctrl.runtimeState.rowEtags.get(String(pkVal)) || null)
                : null;
        }
        this.ctrl.runtimeState.fieldErrors = {};
        this.ctrl.runtimeState.subformData = {};
        this.ctrl.runtimeState.widgetStatePatches = {};
        this.ctrl.syncLocalFormEditingState?.();
        this.updateConcurrencyPills();
    }

    collectDefaultValues(form, { forNewRecord = false } = {}) {
        const vals = {};
        for (const cell of form.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                const w = cell.widget;
                if (w.defaultValue !== undefined && w.defaultValue !== null) {
                    vals[w.fieldName] = (typeof w.defaultValue === "object")
                        ? cloneFormDef(w.defaultValue)
                        : w.defaultValue;
                } else if (forNewRecord && String(w.type).toUpperCase() === "UUID_INPUT" && w.properties?.autoGenerate) {
                    vals[w.fieldName] = generateUuidV4();
                }
            }
        }
        return vals;
    }

    drawRuntimeDom() {
        const container = this.ctrl.getEls().formRuntimeView;
        const form = this.ctrl.runtimeState.form;
        if (!container || !form) return;

        container.innerHTML = "";
        container.tabIndex = -1;
        if (!container.dataset.keysWired) {
            container.dataset.keysWired = "true";
            container.addEventListener("keydown", (e) => {
                if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "s") {
                    e.preventDefault();
                    void this.ctrl.actions.handleFormAction("SUBMIT");
                } else if (e.altKey && e.key === "ArrowLeft") {
                    e.preventDefault();
                    this.navigateRecord(this.ctrl.runtimeState.recordIndex - 1);
                } else if (e.altKey && e.key === "ArrowRight") {
                    e.preventDefault();
                    this.navigateRecord(this.ctrl.runtimeState.recordIndex + 1);
                }
            });
        }

        if (form.datasourceId && form.tableName) {
            const toolbarWrap = document.createElement("div");
            toolbarWrap.id = "form-runtime-toolbar-wrap";
            toolbarWrap.appendChild(this.buildBoundRecordToolbar(form));
            container.appendChild(toolbarWrap);

            const viewDef = this.getActiveViewDef(form);
            if (viewDef && Array.isArray(viewDef.parameters) && viewDef.parameters.length > 0) {
                container.appendChild(this.buildViewParamsBar(form, viewDef));
            }

            if (form.allowFilter !== false || form.allowSort !== false) {
                container.appendChild(this.buildRuntimeQueryBar(form));
            }
        }

        const split = document.createElement("div");
        split.id = "form-runtime-split";
        split.className = "form-runtime-split";

        const listPane = document.createElement("div");
        listPane.id = "form-record-list-pane";
        listPane.className = "form-record-list-pane hidden";
        split.appendChild(listPane);

        const cardWrap = document.createElement("div");
        cardWrap.id = "form-runtime-card-wrap";
        cardWrap.className = "form-runtime-card-wrap";
        cardWrap.appendChild(this.buildRuntimeCard(form));
        split.appendChild(cardWrap);

        container.appendChild(split);

        const actionResult = document.createElement("div");
        actionResult.id = "form-action-result";
        actionResult.className = "form-action-result hidden";
        container.appendChild(actionResult);

        const statusEl = document.createElement("div");
        statusEl.id = "form-runtime-status";
        statusEl.className = "inline-status hidden";
        container.appendChild(statusEl);

        this.renderRecordListPaneIfVisible(form);
    }

    buildViewParamsBar(form, viewDef) {
        const bar = document.createElement("div");
        bar.id = "form-view-params-bar";
        bar.className = "form-view-params-bar";

        const title = document.createElement("span");
        title.className = "ds-section-label";
        title.textContent = "View Parameters";
        bar.appendChild(title);

        for (const p of viewDef.parameters || []) {
            const lbl = document.createElement("label");
            lbl.className = "form-view-param-item";
            const nameSpan = document.createElement("span");
            nameSpan.textContent = p.label || p.name;
            if (p.required !== false) {
                const star = document.createElement("span");
                star.className = "view-param-req-star";
                star.textContent = "*";
                nameSpan.appendChild(star);
            }
            const pt = String(p.type || "STRING").toUpperCase();
            let ctrl;
            if (pt === "BOOLEAN") {
                const sel = document.createElement("select");
                const emptyOpt = document.createElement("option");
                emptyOpt.value = "";
                emptyOpt.textContent = "—";
                const trueOpt = document.createElement("option");
                trueOpt.value = "true";
                trueOpt.textContent = "true";
                const falseOpt = document.createElement("option");
                falseOpt.value = "false";
                falseOpt.textContent = "false";
                sel.append(emptyOpt, trueOpt, falseOpt);
                const curVal = this.ctrl.runtimeState.viewParams[p.name] ?? "";
                sel.value = curVal === true ? "true" : (curVal === false ? "false" : String(curVal));
                ctrl = sel;
            } else {
                const inp = document.createElement("input");
                inp.type = "text";
                if (pt === "INTEGER") inp.inputMode = "numeric";
                else if (pt === "DECIMAL") inp.inputMode = "decimal";
                inp.value = this.ctrl.runtimeState.viewParams[p.name] ?? "";
                inp.placeholder = p.defaultValue ?? "";
                ctrl = inp;
            }
            ctrl.dataset.paramName = p.name;
            const syncVal = () => {
                this.ctrl.runtimeState.viewParams[p.name] = ctrl.value;
            };
            ctrl.addEventListener("input", syncVal);
            ctrl.addEventListener("change", syncVal);
            ctrl.addEventListener("keydown", (ev) => {
                if (ev.key === "Enter") {
                    ev.preventDefault();
                    applyBtn.click();
                }
            });
            lbl.appendChild(nameSpan);
            lbl.appendChild(ctrl);
            bar.appendChild(lbl);
        }

        const applyBtn = document.createElement("button");
        applyBtn.type = "button";
        applyBtn.id = "form-view-params-apply-btn";
        applyBtn.className = "btn-mini";
        applyBtn.textContent = "Apply";
        applyBtn.addEventListener("click", () => {
            void (async () => {
                const missing = (viewDef.parameters || []).filter(p =>
                    p.required !== false && (this.ctrl.runtimeState.viewParams[p.name] == null || String(this.ctrl.runtimeState.viewParams[p.name]).trim() === "")
                );
                if (missing.length > 0) {
                    const labels = missing.map(p => p.label || p.name).join(", ");
                    this.ctrl.actions.setRuntimeStatus("error", `Missing required View parameter(s): ${labels}.`);
                    const firstEl = bar.querySelector(`[data-param-name="${CSS.escape(missing[0].name)}"]`);
                    if (firstEl && typeof firstEl.focus === "function") firstEl.focus();
                    return;
                }
                this.ctrl.actions.setRuntimeStatus(null, "");
                await this.loadBoundDatasourceRecords(form);
                this.refreshRuntimeRecordsAndCard();
                if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                    await this.ctrl.codeBehind.dispatchCodeBehindEvent("PARAMS_CHANGED", { viewParams: { ...this.ctrl.runtimeState.viewParams } });
                }
            })();
        });
        bar.appendChild(applyBtn);

        if (typeof this.ctrl.deps.openViewParamsModal === "function") {
            const modalBtn = document.createElement("button");
            modalBtn.type = "button";
            modalBtn.id = "form-view-params-modal-btn";
            modalBtn.className = "btn-mini";
            modalBtn.textContent = "Parameters…";
            modalBtn.addEventListener("click", () => {
                this.ctrl.deps.openViewParamsModal(viewDef, {
                    title: `Parameters · Form ${form.title || form.id}`,
                    submitLabel: "Apply Parameters",
                    initialValues: { ...this.ctrl.runtimeState.viewParams },
                    onConfirm: async (vals) => {
                        this.ctrl.runtimeState.viewParams = { ...vals };
                        bar.querySelectorAll("[data-param-name]").forEach(el => {
                            const pn = el.getAttribute("data-param-name");
                            if (pn && vals[pn] !== undefined) el.value = String(vals[pn]);
                        });
                        this.ctrl.actions.setRuntimeStatus(null, "");
                        await this.loadBoundDatasourceRecords(form);
                        this.refreshRuntimeRecordsAndCard();
                        if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                            await this.ctrl.codeBehind.dispatchCodeBehindEvent("PARAMS_CHANGED", { viewParams: { ...vals } });
                        }
                    }
                });
            });
            bar.appendChild(modalBtn);
        }
        return bar;
    }

    async refreshRuntimeDataPreservingState() {
        const form = this.ctrl.runtimeState.form;
        if (!form) return;
        this.ctrl.runtimeState.lookupCache = {};
        if (form.datasourceId && form.tableName) {
            const prevIdx = Number(this.ctrl.runtimeState.recordIndex || 0);
            const wasNew = Boolean(this.ctrl.runtimeState.isNewRecord);
            const preservedUnbound = {};
            const schema = this.ctrl.runtimeState.schema;
            if (schema) {
                const boundFields = new Set();
                for (const col of schema.columns || []) {
                    if (col?.name) boundFields.add(String(col.name).toLowerCase());
                }
                for (const wt of form.writeTargets || []) {
                    if (!wt || wt.enabled === false) continue;
                    if (wt.primaryKeyField) boundFields.add(String(wt.primaryKeyField).toLowerCase());
                    for (const k of Object.keys(wt.fieldMappings || {})) {
                        boundFields.add(String(k).toLowerCase());
                    }
                }
                if (boundFields.size > 0) {
                    for (const [k, v] of Object.entries(this.ctrl.runtimeState.values || {})) {
                        if (!boundFields.has(String(k).toLowerCase())) {
                            preservedUnbound[k] = v;
                        }
                    }
                }
            }
            await this.loadBoundDatasourceRecords(form);
            if (this.ctrl.runtimeState.form !== form) {
                return;
            }
            if (!wasNew && this.ctrl.runtimeState.rows.length > 0) {
                this.setRuntimeRecord(form, Math.min(prevIdx, this.ctrl.runtimeState.rows.length - 1), { isNew: false });
                for (const [k, v] of Object.entries(preservedUnbound)) {
                    this.ctrl.runtimeState.values[k] = v;
                    this.ctrl.runtimeState.baselineValues[k] = v;
                }
            }
            this.refreshRuntimeRecordsAndCard();
        } else {
            this.refreshRuntimeRecordsAndCard();
        }
    }

    refreshRuntimeRecordsAndCard() {
        const form = this.ctrl.runtimeState.form;
        if (!form) return;
        const toolbarWrap = document.getElementById("form-runtime-toolbar-wrap");
        if (toolbarWrap && form.datasourceId && form.tableName) {
            toolbarWrap.innerHTML = "";
            toolbarWrap.appendChild(this.buildBoundRecordToolbar(form));
        }
        const cardWrap = document.getElementById("form-runtime-card-wrap");
        if (cardWrap) {
            cardWrap.innerHTML = "";
            cardWrap.appendChild(this.buildRuntimeCard(form));
        }
        this.renderRecordListPaneIfVisible(form);
        this.updateRuntimeQueryBarState();
        this.renderActionResultDrawer();
    }

    renderRecordListPaneIfVisible(form) {
        const listPane = document.getElementById("form-record-list-pane");
        const split = document.getElementById("form-runtime-split");
        if (!listPane || !split) return;
        const show = Boolean(form.datasourceId && form.tableName && this.ctrl.runtimeState.showRecordList);
        listPane.classList.toggle("hidden", !show);
        split.classList.toggle("has-list", show);
        if (!show) return;

        listPane.innerHTML = "";
        const rows = this.ctrl.runtimeState.rows;
        if (rows.length === 0) {
            listPane.innerHTML = `<div class="form-hint" style="padding:10px;">No records</div>`;
            return;
        }
        const cols = this.getRuntimeColumns(form);
        const pkSet = new Set((this.ctrl.runtimeState.schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        const orderedCols = [
            ...cols.filter(c => pkSet.has(String(c.name).toLowerCase())),
            ...cols.filter(c => !pkSet.has(String(c.name).toLowerCase()))
        ].slice(0, 4);

        const table = document.createElement("table");
        table.className = "form-record-list-table";
        const thead = document.createElement("thead");
        const headTr = document.createElement("tr");
        for (const col of orderedCols) {
            const th = document.createElement("th");
            th.textContent = col.name;
            headTr.appendChild(th);
        }
        thead.appendChild(headTr);
        table.appendChild(thead);

        const tbody = document.createElement("tbody");
        rows.forEach((row, idx) => {
            const tr = document.createElement("tr");
            if (!this.ctrl.runtimeState.isNewRecord && idx === this.ctrl.runtimeState.recordIndex) {
                tr.classList.add("is-active");
            }
            tr.dataset.recordIndex = String(idx);
            for (const col of orderedCols) {
                const td = document.createElement("td");
                const raw = row[col.name];
                td.textContent = raw == null ? "" : String(raw);
                tr.appendChild(td);
            }
            tr.addEventListener("click", () => this.navigateRecord(idx));
            tbody.appendChild(tr);
        });
        table.appendChild(tbody);
        listPane.appendChild(table);
    }

    renderActionResultDrawer() {
        const el = document.getElementById("form-action-result");
        if (!el) return;
        const out = this.ctrl.runtimeState.actionOutput;
        if (!out) {
            el.classList.add("hidden");
            el.innerHTML = "";
            return;
        }
        el.classList.remove("hidden");
        const formattedJson = typeof out.payload === "string"
            ? out.payload
            : JSON.stringify(out.payload, null, 2);

        if (out.kind === "UPDATE_RESULT" && out.payload && typeof out.payload.inputRowCount === "number") {
            const d = out.payload;
            const isDryRun = Boolean(d.dryRun);
            const failCount = (d.rejectedCount || 0) + (d.errorCount || 0);
            const appliedCount = (d.insertedCount || 0) + (d.updatedCount || 0) + (d.deletedCount || 0);
            let outcomeText = "OK";
            let outcomeCls = "ok";
            if (isDryRun) {
                outcomeText = "DRY RUN";
                outcomeCls = failCount > 0 ? "warn" : "ok";
            } else if (d.rolledBack) {
                outcomeText = "ROLLED BACK";
                outcomeCls = "err";
            } else if (failCount > 0) {
                outcomeText = appliedCount > 0 ? "PARTIAL" : "ERROR";
                outcomeCls = appliedCount > 0 ? "warn" : "err";
            }
            const statusHtml = out.statusCode != null
                ? `<span class="status-badge ${out.ok === false ? "err" : "ok"}">HTTP ${escapeHtmlLocal(String(out.statusCode))}</span>`
                : "";
            const canRunNow = Boolean(isDryRun && out.updateContext && !this.ctrl.isAppReadOnly?.());
            const runNowHtml = canRunNow
                ? `<button type="button" class="btn-mini btn-primary" id="form-action-result-run-update-now">Run Update Now</button>`
                : "";
            const metrics = [
                ["Input Rows", d.inputRowCount ?? 0],
                ["Inserted", d.insertedCount ?? 0],
                ["Updated", d.updatedCount ?? 0],
                ["Deleted", d.deletedCount ?? 0],
                ["Unchanged", d.unchangedCount ?? 0],
                ["Unmatched", d.unmatchedCount ?? 0],
                ["Rejected", d.rejectedCount ?? 0],
                ["Errors", d.errorCount ?? 0]
            ];
            const metricsHtml = metrics.map(([label, val]) => `
                <div class="update-metric-card">
                    <span class="update-metric-label">${escapeHtmlLocal(label)}</span>
                    <span class="update-metric-value">${escapeHtmlLocal(String(val))}</span>
                </div>
            `).join("");
            const metaParts = [
                (d.sourceDatasourceId && d.sourceTableName && d.targetDatasourceId && d.targetTableName)
                    ? `${d.sourceDatasourceId}/${d.sourceTableName} → ${d.targetDatasourceId}/${d.targetTableName}`
                    : "",
                (d.matchedColumns || []).length > 0 ? `Matched: ${d.matchedColumns.join(", ")}` : "",
                (d.ignoredColumns || []).length > 0 ? `Ignored: ${d.ignoredColumns.join(", ")}` : "",
                `Duration: ${d.durationMs ?? 0} ms`
            ].filter(Boolean).join(" · ");
            const resolvedEntries = Object.entries(d.resolvedParameters || d.resolvedParams || {});
            const paramsChipsHtml = resolvedEntries.length > 0
                ? `<div class="form-update-result-params">${resolvedEntries.map(([k, v]) => `<span class="table-chip">${escapeHtmlLocal(k)} = ${escapeHtmlLocal(v == null ? "" : String(v))}</span>`).join("")}</div>`
                : "";
            const warningsHtml = (d.warnings || []).length > 0
                ? `<div class="inline-status warn">${d.warnings.map(w => `<div>${escapeHtmlLocal(String(w))}</div>`).join("")}</div>`
                : "";
            const tableHtml = renderUpdateOutcomesGridHtml(d);

            el.innerHTML = `
                <div class="subpanel-header-row" style="margin-bottom:6px; gap:8px;">
                    <span class="ds-section-label">${escapeHtmlLocal(out.title || "Update Result")}</span>
                    <div class="form-grid-toolbar" style="gap:6px;">
                        <div class="mode-toggle form-action-result-toggle" role="group" aria-label="Result view mode">
                            <button type="button" class="mode-btn active" id="form-action-result-summary-btn">Summary</button>
                            <button type="button" class="mode-btn" id="form-action-result-json-btn">JSON</button>
                        </div>
                        <span class="status-badge ${outcomeCls}">${escapeHtmlLocal(outcomeText)}</span>
                        ${statusHtml}
                        ${runNowHtml}
                        <button type="button" class="btn-mini" id="form-action-result-copy">Copy</button>
                        <button type="button" class="btn-mini" id="form-action-result-close">Dismiss</button>
                    </div>
                </div>
                <div id="form-action-result-summary">
                    ${metaParts ? `<div class="form-update-result-meta form-hint">${escapeHtmlLocal(metaParts)}</div>` : ""}
                    ${paramsChipsHtml}
                    <div class="update-metrics-grid">${metricsHtml}</div>
                    ${warningsHtml}
                    ${tableHtml}
                </div>
                <pre class="form-action-result-pre hidden" id="form-action-result-pre">${escapeHtmlLocal(formattedJson)}</pre>
            `;
            document.getElementById("form-action-result-copy")?.addEventListener("click", async () => {
                try {
                    await navigator.clipboard.writeText(formattedJson);
                    this.ctrl.actions.setRuntimeStatus("ok", "Copied response to clipboard.");
                } catch {
                    // ignore clipboard failure
                }
            });
            document.getElementById("form-action-result-close")?.addEventListener("click", () => {
                this.ctrl.runtimeState.actionOutput = null;
                this.renderActionResultDrawer();
            });
            const summaryBtn = document.getElementById("form-action-result-summary-btn");
            const jsonBtn = document.getElementById("form-action-result-json-btn");
            const summaryEl = document.getElementById("form-action-result-summary");
            const preEl = document.getElementById("form-action-result-pre");
            summaryBtn?.addEventListener("click", () => {
                summaryBtn.classList.add("active");
                jsonBtn?.classList.remove("active");
                summaryEl?.classList.remove("hidden");
                preEl?.classList.add("hidden");
            });
            jsonBtn?.addEventListener("click", () => {
                jsonBtn.classList.add("active");
                summaryBtn?.classList.remove("active");
                summaryEl?.classList.add("hidden");
                preEl?.classList.remove("hidden");
            });
            document.getElementById("form-action-result-run-update-now")?.addEventListener("click", () => {
                if (this.ctrl.runtimeState.form && out.updateContext) {
                    void this.ctrl.actions.executeRunUpdateAction(
                        this.ctrl.runtimeState.form,
                        out.updateContext.widget,
                        {
                            dryRun: false,
                            paramValuesOverride: out.updateContext.resolvedParams,
                            skipValidation: true
                        }
                    );
                }
            });
            return;
        }

        const isPlainObject = Boolean(out.payload && typeof out.payload === "object" && !Array.isArray(out.payload));
        const tabular = extractTabularResponseRows(out.payload);
        const summaryHtml = isPlainObject ? buildObjectActionSummaryHtml(out.payload, out.resultFields) : "";
        const hasSummary = Boolean(isPlainObject && summaryHtml);
        const defaultMode = hasSummary ? "summary" : (tabular ? "table" : "json");
        const headerTitle = out.displayTitle || out.title || "Action Result";
        const showEndpointSub = Boolean(out.displayTitle && out.title && out.displayTitle !== out.title);
        const statusHtml = out.statusCode != null
            ? `<span class="status-badge ${out.ok === false ? "err" : "ok"}">HTTP ${escapeHtmlLocal(String(out.statusCode))}</span>`
            : "";
        const etagHtml = out.etag
            ? `<span class="status-badge etag-badge" title="Response ETag header">ETag ${escapeHtmlLocal(String(out.etag))}</span>`
            : "";
        const toggleButtons = [];
        if (hasSummary) {
            toggleButtons.push(`<button type="button" class="mode-btn${defaultMode === "summary" ? " active" : ""}" id="form-action-result-summary-btn">Summary</button>`);
        }
        if (tabular) {
            toggleButtons.push(`<button type="button" class="mode-btn${defaultMode === "table" ? " active" : ""}" id="form-action-result-table-btn">Table</button>`);
        }
        if (hasSummary || tabular) {
            toggleButtons.push(`<button type="button" class="mode-btn${defaultMode === "json" ? " active" : ""}" id="form-action-result-json-btn">JSON</button>`);
        }
        const toggleHtml = toggleButtons.length > 0
            ? `<div class="mode-toggle form-action-result-toggle" role="group" aria-label="Result view mode">${toggleButtons.join("")}</div>`
            : "";
        el.innerHTML = `
            <div class="subpanel-header-row" style="margin-bottom:${showEndpointSub ? "2px" : "6px"}; gap:8px;">
                <span class="ds-section-label">${escapeHtmlLocal(headerTitle)}</span>
                <div class="form-grid-toolbar" style="gap:6px;">
                    ${toggleHtml}
                    ${etagHtml}
                    ${statusHtml}
                    <button type="button" class="btn-mini" id="form-action-result-copy">Copy</button>
                    <button type="button" class="btn-mini" id="form-action-result-close">Dismiss</button>
                </div>
            </div>
            ${showEndpointSub ? `<div class="form-action-result-endpoint form-hint">${escapeHtmlLocal(out.title)}</div>` : ""}
            ${hasSummary ? `<div id="form-action-result-summary" class="form-action-result-summary${defaultMode === "summary" ? "" : " hidden"}">${summaryHtml}</div>` : ""}
            <pre class="form-action-result-pre${defaultMode === "json" ? "" : " hidden"}" id="form-action-result-pre">${escapeHtmlLocal(formattedJson)}</pre>
            <div class="form-action-result-table${defaultMode === "table" ? "" : " hidden"}" id="form-action-result-table"></div>
        `;
        document.getElementById("form-action-result-copy")?.addEventListener("click", async () => {
            try {
                await navigator.clipboard.writeText(formattedJson);
                this.ctrl.actions.setRuntimeStatus("ok", "Copied response to clipboard.");
            } catch {
                // ignore clipboard failure
            }
        });
        document.getElementById("form-action-result-close")?.addEventListener("click", () => {
            this.ctrl.runtimeState.actionOutput = null;
            this.renderActionResultDrawer();
        });
        const summaryBtn = document.getElementById("form-action-result-summary-btn");
        const tableBtn = document.getElementById("form-action-result-table-btn");
        const jsonBtn = document.getElementById("form-action-result-json-btn");
        const summaryEl = document.getElementById("form-action-result-summary");
        const preEl = document.getElementById("form-action-result-pre");
        const tableWrap = document.getElementById("form-action-result-table");
        if (tabular && tableWrap) {
            const table = document.createElement("table");
            table.className = "try-resp-grid";
            const thead = document.createElement("thead");
            const hr = document.createElement("tr");
            for (const col of tabular.columns) {
                const th = document.createElement("th");
                th.textContent = col;
                hr.appendChild(th);
            }
            thead.appendChild(hr);
            table.appendChild(thead);
            const tbody = document.createElement("tbody");
            for (const row of tabular.rows) {
                const tr = document.createElement("tr");
                for (const col of tabular.columns) {
                    const td = document.createElement("td");
                    const val = row[col];
                    td.textContent = val == null ? "" : (typeof val === "object" ? JSON.stringify(val) : String(val));
                    tr.appendChild(td);
                }
                tbody.appendChild(tr);
            }
            table.appendChild(tbody);
            tableWrap.appendChild(table);
        }
        const setMode = (mode) => {
            summaryBtn?.classList.toggle("active", mode === "summary");
            tableBtn?.classList.toggle("active", mode === "table");
            jsonBtn?.classList.toggle("active", mode === "json");
            summaryEl?.classList.toggle("hidden", mode !== "summary");
            tableWrap?.classList.toggle("hidden", mode !== "table");
            preEl?.classList.toggle("hidden", mode !== "json");
        };
        summaryBtn?.addEventListener("click", () => setMode("summary"));
        tableBtn?.addEventListener("click", () => setMode("table"));
        jsonBtn?.addEventListener("click", () => setMode("json"));
    }

    navigateRecord(nextIndex) {
        const form = this.ctrl.runtimeState.form;
        const rows = this.ctrl.runtimeState.rows;
        if (!form || !rows[nextIndex]) return;
        if (!this.ctrl.confirmDiscardDirtyIfNeeded()) return;
        this.setRuntimeRecord(form, nextIndex, { isNew: false });
        this.refreshRuntimeRecordsAndCard();
        if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
            void this.ctrl.codeBehind.dispatchCodeBehindEvent("RECORD_CURRENT");
        }
    }

    buildRuntimeCard(form) {
        const card = document.createElement("div");
        card.className = "form-runtime-card";
        const formProps = form.properties || {};
        if (formProps.paddingPx != null && formProps.paddingPx !== "") {
            card.style.padding = `${Number(formProps.paddingPx)}px`;
        }
        if (formProps.maxWidthPx != null && formProps.maxWidthPx !== "") {
            card.style.maxWidth = `${Number(formProps.maxWidthPx)}px`;
        }

        const seq = ++this.ctrl.runtimeState.renderSeq;
        const ctx = {
            form,
            values: this.ctrl.runtimeState.values,
            originalValues: this.ctrl.runtimeState.baselineValues,
            schema: this.ctrl.runtimeState.schema,
            readOnly: Boolean(form.readOnly || this.ctrl.isAppReadOnly?.()),
            allowTrackResize: !this.ctrl.isAppMode?.(),
            isNewRecord: this.ctrl.runtimeState.isNewRecord,
            recordIndex: this.ctrl.runtimeState.recordIndex,
            recordCount: this.ctrl.runtimeState.rows.length,
            fieldErrors: this.ctrl.runtimeState.fieldErrors,
            subformData: this.ctrl.runtimeState.subformData,
            lookupCache: this.ctrl.runtimeState.lookupCache,
            renderSeq: seq,
            isStale: () => seq !== this.ctrl.runtimeState.renderSeq,
            visitedForms: new Set([String(form.id).toLowerCase()]),
            widgetBindings: [],
            subformBindings: [],
            onFieldChange: (field, val) => {
                this.ctrl.runtimeState.values[field] = val;
                if (this.ctrl.runtimeState.fieldErrors[field]) {
                    delete this.ctrl.runtimeState.fieldErrors[field];
                    this.clearFieldErrorDom(card, field);
                }
                this.ctrl.recomputeDirtyFlag();
                this.ctrl.widgets.updateDynamicFormState(ctx);
                this.ctrl.subforms.scheduleSubformRefreshForField(ctx, field);
            },
            onFieldCommit: (field, val, widget = null) => {
                if (!field || this.ctrl._applyingCodeBehindPatch) return;
                const oldVal = this.ctrl.runtimeState.lastCommittedValues?.[field];
                if (normalizeComparableValue(oldVal) === normalizeComparableValue(val)) {
                    return;
                }
                this.ctrl.runtimeState.lastCommittedValues[field] = val;
                if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                    void this.ctrl.codeBehind.dispatchCodeBehindEvent("FIELD_CHANGE", {
                        fieldName: field,
                        widgetId: widget?.widgetId || null,
                        oldValue: oldVal ?? null,
                        newValue: val ?? null
                    });
                }
            },
            onAction: (actionPayload) => void this.ctrl.actions.handleFormAction(actionPayload)
        };
        this.ctrl.runtimeState.activeCtx = ctx;
        const grid = this.ctrl.widgets.buildFormGridElement(form, ctx);
        card.appendChild(grid);
        return card;
    }

    clearFieldErrorDom(scopeEl, fieldName) {
        scopeEl.querySelectorAll(`[data-error-field]`).forEach(errEl => {
            if (errEl.getAttribute("data-error-field") === fieldName) {
                errEl.textContent = "";
                errEl.classList.add("hidden");
                const cellEl = errEl.closest(".form-grid-cell");
                cellEl?.classList.remove("is-invalid");
                cellEl?.querySelectorAll(".is-invalid").forEach(ctrl => ctrl.classList.remove("is-invalid"));
            }
        });
    }

    buildRuntimeQueryBar(form) {
        const allowFilter = form.allowFilter !== false;
        const allowSort = form.allowSort !== false;
        const columns = this.getRuntimeColumns(form);

        const bar = document.createElement("div");
        bar.id = "form-runtime-query-bar";
        bar.className = "form-runtime-query-bar";

        const topRow = document.createElement("div");
        topRow.className = "form-runtime-query-row";

        const left = document.createElement("div");
        left.className = "form-runtime-query-left";

        if (allowFilter) {
            const searchWrap = document.createElement("div");
            searchWrap.className = "grid-search-wrap";

            const globalInput = document.createElement("input");
            globalInput.id = "form-filter-global";
            globalInput.type = "text";
            globalInput.className = "grid-search-input";
            globalInput.setAttribute("aria-label", "Filter all columns");
            globalInput.placeholder = "Filter all columns…";
            globalInput.value = this.ctrl.runtimeState.globalFilter;
            globalInput.addEventListener("input", () => {
                this.ctrl.runtimeState.globalFilter = globalInput.value;
                this.ctrl.runtimeState.recordIndex = 0;
                void this.applyQueryChange();
            });

            const globalClear = document.createElement("button");
            globalClear.id = "form-filter-global-clear";
            globalClear.type = "button";
            globalClear.className = "grid-search-clear";
            globalClear.title = "Clear global filter";
            globalClear.textContent = "×";
            setElementClass(globalClear, "hidden", this.ctrl.runtimeState.globalFilter === "");
            globalClear.addEventListener("click", () => {
                this.ctrl.runtimeState.globalFilter = "";
                globalInput.value = "";
                this.ctrl.runtimeState.recordIndex = 0;
                void this.applyQueryChange();
            });

            searchWrap.appendChild(globalInput);
            searchWrap.appendChild(globalClear);
            left.appendChild(searchWrap);

            const colToggleBtn = document.createElement("button");
            colToggleBtn.id = "form-toggle-filters-btn";
            colToggleBtn.type = "button";
            colToggleBtn.className = "btn-mini";
            colToggleBtn.title = "Toggle per-column filter expressions";
            colToggleBtn.textContent = "Filters";
            setElementClass(colToggleBtn, "active", this.ctrl.runtimeState.showColFilters);
            colToggleBtn.addEventListener("click", () => {
                this.ctrl.runtimeState.showColFilters = !this.ctrl.runtimeState.showColFilters;
                this.updateRuntimeQueryBarState();
            });
            left.appendChild(colToggleBtn);
        }

        if (allowSort) {
            const sortSelect = document.createElement("select");
            sortSelect.id = "form-sort-select";
            sortSelect.className = "form-sort-select";
            sortSelect.setAttribute("aria-label", "Sort by column");
            const placeholderOpt = document.createElement("option");
            placeholderOpt.value = "";
            placeholderOpt.textContent = "Sort by column…";
            sortSelect.appendChild(placeholderOpt);
            for (const col of columns) {
                const opt = document.createElement("option");
                opt.value = col.name;
                opt.textContent = col.name;
                sortSelect.appendChild(opt);
            }
            sortSelect.addEventListener("change", () => {
                const chosen = sortSelect.value;
                sortSelect.value = "";
                if (!chosen) return;
                this.toggleRuntimeSortColumn(chosen);
            });
            left.appendChild(sortSelect);

            const chipsWrap = document.createElement("div");
            chipsWrap.id = "form-sort-chips";
            chipsWrap.className = "form-sort-chips";
            left.appendChild(chipsWrap);
        }

        const clearBtn = document.createElement("button");
        clearBtn.id = "form-clear-filters-btn";
        clearBtn.type = "button";
        clearBtn.className = "btn-mini";
        clearBtn.title = "Clear active filters and sorting";
        clearBtn.textContent = "Clear";
        clearBtn.addEventListener("click", () => void this.clearRuntimeQuery());
        left.appendChild(clearBtn);

        const right = document.createElement("div");
        right.className = "form-runtime-query-right";
        const stats = document.createElement("span");
        stats.id = "form-query-stats";
        stats.className = "grid-stats";
        right.appendChild(stats);

        topRow.appendChild(left);
        topRow.appendChild(right);
        bar.appendChild(topRow);

        if (allowFilter) {
            const colPanel = document.createElement("div");
            colPanel.id = "form-col-filters-panel";
            colPanel.className = "form-col-filters-panel";
            setElementClass(colPanel, "hidden", !this.ctrl.runtimeState.showColFilters);

            for (const col of columns) {
                const item = document.createElement("label");
                item.className = "form-col-filter-item";
                const lbl = document.createElement("span");
                lbl.textContent = col.name;
                const input = document.createElement("input");
                input.type = "text";
                input.dataset.formColFilter = col.name;
                input.placeholder = "Filter… (= != < > .. !term)";
                input.value = this.ctrl.runtimeState.colFilters[col.name] || "";
                input.addEventListener("input", () => {
                    if (input.value.trim() === "") {
                        delete this.ctrl.runtimeState.colFilters[col.name];
                    } else {
                        this.ctrl.runtimeState.colFilters[col.name] = input.value;
                    }
                    this.ctrl.runtimeState.recordIndex = 0;
                    void this.applyQueryChange();
                });
                item.appendChild(lbl);
                item.appendChild(input);
                colPanel.appendChild(item);
            }
            bar.appendChild(colPanel);
        }

        setTimeout(() => this.updateRuntimeQueryBarState(), 0);
        return bar;
    }

    toggleRuntimeSortColumn(colName) {
        const specs = this.ctrl.runtimeState.sortSpecs;
        const idx = specs.findIndex(s => s.col === colName);
        if (idx === -1) {
            specs.push({ col: colName, dir: "asc" });
        } else if (specs[idx].dir === "asc") {
            specs[idx].dir = "desc";
        } else {
            specs.splice(idx, 1);
        }
        this.ctrl.runtimeState.recordIndex = 0;
        void this.applyQueryChange();
    }

    async clearRuntimeQuery() {
        this.ctrl.runtimeState.globalFilter = "";
        this.ctrl.runtimeState.colFilters = {};
        this.ctrl.runtimeState.sortSpecs = [];
        this.ctrl.runtimeState.recordIndex = 0;
        const globalInput = /** @type {HTMLInputElement | null} */ (document.getElementById("form-filter-global"));
        if (globalInput) globalInput.value = "";
        document.querySelectorAll("#form-col-filters-panel input").forEach(inp => {
            if ("value" in inp) inp.value = "";
        });
        await this.applyQueryChange();
    }

    async applyQueryChange() {
        const form = this.ctrl.runtimeState.form;
        if (!form) return;
        if (this.ctrl.runtimeState.pageInfo?.hasMore) {
            await this.loadBoundDatasourceRecords(form);
        } else {
            this.applyRuntimeFiltersAndSort();
        }
        this.refreshRuntimeRecordsAndCard();
    }

    updateRuntimeQueryBarState() {
        const rs = this.ctrl.runtimeState;
        setElementClass(document.getElementById("form-filter-global-clear"), "hidden", rs.globalFilter === "");
        setElementClass(document.getElementById("form-clear-filters-btn"), "hidden", !this.hasActiveRuntimeQuery());
        setElementClass(document.getElementById("form-toggle-filters-btn"), "active", rs.showColFilters);
        setElementClass(document.getElementById("form-col-filters-panel"), "hidden", !rs.showColFilters);

        const chipsWrap = document.getElementById("form-sort-chips");
        if (chipsWrap) {
            chipsWrap.innerHTML = "";
            rs.sortSpecs.forEach((spec, idx) => {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-sort-chip";
                chip.dataset.sortCol = spec.col;
                chip.title = "Click to toggle ascending / descending / clear";
                const prefix = rs.sortSpecs.length > 1 ? `${idx + 1}. ` : "";
                chip.textContent = `${prefix}${spec.col} ${spec.dir === "asc" ? "▲" : "▼"}`;
                chip.addEventListener("click", () => this.toggleRuntimeSortColumn(spec.col));
                chipsWrap.appendChild(chip);
            });
        }

        const statsEl = document.getElementById("form-query-stats");
        if (statsEl) {
            const shown = rs.rows.length;
            const totalLoaded = rs.allRows.length;
            const totalServer = rs.pageInfo?.totalCount;
            if (totalServer != null && totalServer > totalLoaded) {
                statsEl.textContent = `${shown} matching (${totalLoaded} of ${totalServer} loaded)`;
            } else if (shown !== totalLoaded) {
                statsEl.textContent = `${shown} of ${totalLoaded} matching`;
            } else {
                statsEl.textContent = `${totalLoaded} record${totalLoaded === 1 ? "" : "s"}`;
            }
        }
    }

    formatRecordSelectorLabel(form, row, index, pkCol) {
        const tmpl = form.properties?.recordLabelTemplate;
        if (tmpl) {
            const text = interpolateFormTemplate(tmpl, { values: row }).trim();
            if (text) return `#${index + 1}: ${text}`;
        }
        const pkVal = pkCol ? row[pkCol] : index + 1;
        const cols = this.getRuntimeColumns(form);
        const textCol = cols.find(c =>
            c.name !== pkCol
            && ["STRING", "TEXT"].includes(String(c.datasheetType || "").toUpperCase())
            && row[c.name] != null
            && String(row[c.name]).trim() !== ""
        );
        const extra = textCol ? ` — ${String(row[textCol.name]).slice(0, 32)}` : "";
        return `#${index + 1}: ${pkVal ?? "(blank)"}${extra}`;
    }

    buildBoundRecordToolbar(form) {
        const bar = document.createElement("div");
        bar.className = "form-runtime-toolbar";

        const navGroup = document.createElement("div");
        navGroup.className = "form-runtime-nav-group";

        const rows = this.ctrl.runtimeState.rows;
        const idx = this.ctrl.runtimeState.recordIndex;
        const isNew = this.ctrl.runtimeState.isNewRecord;

        const firstBtn = document.createElement("button");
        firstBtn.type = "button";
        firstBtn.className = "btn-mini";
        firstBtn.textContent = "⏮";
        firstBtn.title = "First record";
        firstBtn.disabled = isNew || idx <= 0;
        firstBtn.addEventListener("click", () => this.navigateRecord(0));

        const prevBtn = document.createElement("button");
        prevBtn.type = "button";
        prevBtn.className = "btn-mini";
        prevBtn.textContent = "◀ Prev";
        prevBtn.disabled = isNew || idx <= 0;
        prevBtn.addEventListener("click", () => this.navigateRecord(this.ctrl.runtimeState.recordIndex - 1));

        const indicator = document.createElement("span");
        indicator.className = "form-hint";
        indicator.textContent = isNew
            ? `New Record (${rows.length} existing)`
            : (rows.length === 0 ? "0 matching records" : `Record ${idx + 1} of ${rows.length}`);

        const nextBtn = document.createElement("button");
        nextBtn.type = "button";
        nextBtn.className = "btn-mini";
        nextBtn.textContent = "Next ▶";
        nextBtn.disabled = isNew || idx >= rows.length - 1;
        nextBtn.addEventListener("click", () => this.navigateRecord(this.ctrl.runtimeState.recordIndex + 1));

        const lastBtn = document.createElement("button");
        lastBtn.type = "button";
        lastBtn.className = "btn-mini";
        lastBtn.textContent = "⏭";
        lastBtn.title = "Last record";
        lastBtn.disabled = isNew || idx >= rows.length - 1;
        lastBtn.addEventListener("click", () => this.navigateRecord(rows.length - 1));

        navGroup.appendChild(firstBtn);
        navGroup.appendChild(prevBtn);
        navGroup.appendChild(indicator);
        navGroup.appendChild(nextBtn);
        navGroup.appendChild(lastBtn);

        if (rows.length > 0) {
            const pkCol = this.ctrl.runtimeState.schema?.primaryKeyColumns?.[0] || Object.keys(rows[0])[0];
            const select = document.createElement("select");
            select.setAttribute("aria-label", "Select record");
            rows.forEach((r, i) => {
                const opt = document.createElement("option");
                opt.value = String(i);
                opt.textContent = this.formatRecordSelectorLabel(form, r, i, pkCol);
                if (!isNew && i === idx) opt.selected = true;
                select.appendChild(opt);
            });
            select.addEventListener("change", () => {
                const nextIdx = Number(select.value);
                if (!Number.isNaN(nextIdx) && rows[nextIdx]) {
                    if (!this.ctrl.confirmDiscardDirtyIfNeeded()) {
                        select.value = isNew ? "" : String(idx);
                        return;
                    }
                    this.setRuntimeRecord(form, nextIdx, { isNew: false });
                    this.refreshRuntimeRecordsAndCard();
                    if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
                        void this.ctrl.codeBehind.dispatchCodeBehindEvent("RECORD_CURRENT");
                    }
                }
            });
            navGroup.appendChild(select);
        }

        const listToggleBtn = document.createElement("button");
        listToggleBtn.id = "form-toggle-list-btn";
        listToggleBtn.type = "button";
        listToggleBtn.className = "btn-mini";
        listToggleBtn.textContent = "List";
        listToggleBtn.title = "Toggle record list split view";
        setElementClass(listToggleBtn, "active", this.ctrl.runtimeState.showRecordList);
        listToggleBtn.addEventListener("click", () => {
            this.ctrl.runtimeState.showRecordList = !this.ctrl.runtimeState.showRecordList;
            setElementClass(listToggleBtn, "active", this.ctrl.runtimeState.showRecordList);
            this.renderRecordListPaneIfVisible(form);
        });
        navGroup.appendChild(listToggleBtn);

        if (this.ctrl.runtimeState.pageInfo?.hasMore && this.ctrl.runtimeState.pageInfo?.nextCursor) {
            const moreBtn = document.createElement("button");
            moreBtn.id = "form-load-more-btn";
            moreBtn.type = "button";
            moreBtn.className = "btn-mini";
            moreBtn.textContent = "Load More";
            moreBtn.addEventListener("click", () => {
                void (async () => {
                    await this.loadBoundDatasourceRecords(form, { append: true });
                    this.refreshRuntimeRecordsAndCard();
                })();
            });
            navGroup.appendChild(moreBtn);
        }

        const dirtyPill = document.createElement("span");
        dirtyPill.id = "form-dirty-pill";
        dirtyPill.className = `form-dirty-pill${this.ctrl.runtimeState.isDirty ? "" : " hidden"}`;
        dirtyPill.textContent = "Unsaved changes";
        navGroup.appendChild(dirtyPill);

        const remoteEditingPill = document.createElement("span");
        remoteEditingPill.id = "form-remote-editing-pill";
        remoteEditingPill.className = "form-remote-editing-pill hidden";
        remoteEditingPill.setAttribute("role", "status");
        navGroup.appendChild(remoteEditingPill);

        const stalePill = document.createElement("span");
        stalePill.id = "form-stale-pill";
        stalePill.className = "form-stale-pill hidden";
        stalePill.setAttribute("role", "status");
        stalePill.title = "This record changed on the server while you were editing";
        navGroup.appendChild(stalePill);

        queueMicrotask(() => this.updateConcurrencyPills());

        const actionsGroup = document.createElement("div");
        actionsGroup.className = "form-runtime-nav-group";

        const appReadOnly = Boolean(this.ctrl.isAppReadOnly?.());
        const caps = this.getBoundWriteCapabilities(form);

        if (!appReadOnly) {
            const newBtn = document.createElement("button");
            newBtn.type = "button";
            newBtn.className = "btn-mini";
            newBtn.textContent = "+ New Record";
            newBtn.disabled = !caps.canInsert;
            newBtn.addEventListener("click", () => void this.ctrl.actions.handleFormAction("NEW"));

            const dupBtn = document.createElement("button");
            dupBtn.id = "form-duplicate-record-btn";
            dupBtn.type = "button";
            dupBtn.className = "btn-mini";
            dupBtn.textContent = "Duplicate";
            dupBtn.title = "Clone current record into a new record";
            dupBtn.disabled = !caps.canInsert || isNew || rows.length === 0;
            dupBtn.addEventListener("click", () => void this.ctrl.actions.handleFormAction("DUPLICATE"));

            const saveBtn = document.createElement("button");
            saveBtn.type = "button";
            saveBtn.className = "btn btn-primary";
            saveBtn.textContent = isNew ? "Insert Record" : "Save Record";
            saveBtn.disabled = isNew ? !caps.canInsert : !caps.canUpdate;
            saveBtn.addEventListener("click", () => void this.ctrl.actions.handleFormAction("SUBMIT"));

            const resetBtn = document.createElement("button");
            resetBtn.type = "button";
            resetBtn.className = "btn-mini";
            resetBtn.textContent = "Reset";
            resetBtn.addEventListener("click", () => void this.ctrl.actions.handleFormAction("RESET"));

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini";
            delBtn.textContent = "Delete";
            delBtn.disabled = !caps.canDelete || isNew || rows.length === 0;
            delBtn.addEventListener("click", () => void this.ctrl.actions.handleFormAction("DELETE"));

            actionsGroup.appendChild(newBtn);
            actionsGroup.appendChild(dupBtn);
            actionsGroup.appendChild(resetBtn);
            actionsGroup.appendChild(delBtn);
            actionsGroup.appendChild(saveBtn);
        }

        bar.appendChild(navGroup);
        if (actionsGroup.childElementCount > 0) {
            bar.appendChild(actionsGroup);
        }
        return bar;
    }

    getBoundWriteCapabilities(form = this.ctrl.runtimeState.form) {
        if (this.ctrl.isAppReadOnly?.() || form?.readOnly || !this.isBoundSchemaWritable()) {
            return { canInsert: false, canUpdate: false, canDelete: false };
        }
        const enabledTargets = (form?.writeTargets || []).filter(t => t && t.enabled !== false);
        if (this.ctrl.codeBehind.hasActiveCodeBehind(form)) {
            if (enabledTargets.length > 0) {
                return {
                    canInsert: enabledTargets.some(t => t.allowInsert !== false),
                    canUpdate: enabledTargets.some(t => t.allowUpdate !== false),
                    canDelete: enabledTargets.some(t => t.allowDelete !== false)
                };
            }
            return { canInsert: true, canUpdate: true, canDelete: true };
        }
        if (enabledTargets.length > 0) {
            return {
                canInsert: enabledTargets.some(t => t.allowInsert !== false),
                canUpdate: enabledTargets.some(t => t.allowUpdate !== false),
                canDelete: enabledTargets.some(t => t.allowDelete !== false)
            };
        }
        const schema = this.ctrl.runtimeState.schema;
        if (schema && Array.isArray(form?.cells) && form.cells.length > 0) {
            const displayOnly = new Set(["LABEL", "DIVIDER", "IMAGE", "BUTTON", "COMPUTED", "BADGE", "PROGRESS"]);
            const editableCols = new Set((schema.columns || []).filter(c => c.editable).map(c => String(c.name).toLowerCase()));
            const hasEditableWidget = form.cells.some(cell => {
                if (!cell || cell.contentKind !== "WIDGET" || !cell.widget) return false;
                const wt = String(cell.widget.type || "TEXT_INPUT").toUpperCase();
                if (displayOnly.has(wt) || cell.widget.readOnly === true || !cell.widget.fieldName) return false;
                return editableCols.has(String(cell.widget.fieldName).toLowerCase());
            });
            if (!hasEditableWidget) {
                return { canInsert: false, canUpdate: false, canDelete: false };
            }
        }
        return { canInsert: true, canUpdate: true, canDelete: true };
    }

    isBoundSchemaWritable() {
        if (this.ctrl.isAppReadOnly?.()) return false;
        const form = this.ctrl.runtimeState.form;
        if (form?.readOnly) return false;
        const schema = this.ctrl.runtimeState.schema;
        if (!schema) return true;
        if (Array.isArray(schema.columns) && schema.columns.some(c => c.editable)) {
            return true;
        }
        if (Array.isArray(form?.writeTargets) && form.writeTargets.some(t => t && t.enabled !== false && (t.allowInsert || t.allowUpdate || t.allowDelete))) {
            return true;
        }
        return this.ctrl.codeBehind.hasActiveCodeBehind(form);
    }
}
