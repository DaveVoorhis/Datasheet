import { actions as appActions } from "./actions.js";
import { controllers } from "./controllers.js";
import { writeStorage } from "./storage.js";
import { closeAllWorkspacePanels, els } from "./dom.js";
import { connectionState, state } from "./state.js";
import { clearBanner, formatApiErrorMessage, isConnectionModalOpen, showBanner } from "./utils.js";
import { apiJson, getCurrentDatasheetId } from "./api.js";
import {
    applyRestoredScroll,
    buildServerRowsQuery,
    getDirtyPendingInserts,
    isServerPaginatedView,
    isTxtEditorActive,
    isTxtEditorDirty,
    isTxtFileMeta,
    isTxtTextMode,
    resetPaginationState,
    resetPendingChanges,
    resetViewGridState,
    restoreViewStateOrDefault,
    saveCurrentViewState,
    updateActiveSubtitle,
    updateContextualControls,
    updatePaginationBar,
    updateTxtEditorControls
} from "./view-state.js";
import { computeVirtualWindow, findColumnLookup, getProcessedRows, registerFileRowKeys, registerRowEtags } from "./grid-model.js";
import { attachDatalistForLookup, cleanupLookupDatalists, closeLookupDropdown } from "./grid-lookups.js";
import { renderGrid, renderGridBody } from "./grid-render.js";

export async function openSqlTable(datasourceId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "sql",
        id: datasourceId,
        table: tableName,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export function extractSqlParamNamesClient(sql) {
    if (!sql || typeof sql !== "string") return [];
    const names = [];
    const seen = new Set();
    const n = sql.length;
    let i = 0;
    while (i < n) {
        const ch = sql[i];
        if (ch === "-" && i + 1 < n && sql[i + 1] === "-") {
            const nl = sql.indexOf("\n", i + 2);
            i = nl < 0 ? n : nl + 1;
            continue;
        }
        if (ch === "/" && i + 1 < n && sql[i + 1] === "*") {
            const end = sql.indexOf("*/", i + 2);
            i = end < 0 ? n : end + 2;
            continue;
        }
        if (ch === "'") {
            i++;
            while (i < n) {
                if (sql[i] === "'") {
                    if (i + 1 < n && sql[i + 1] === "'") { i += 2; }
                    else { i++; break; }
                } else { i++; }
            }
            continue;
        }
        if (ch === '"' || ch === "`" || ch === "[") {
            const close = ch === "[" ? "]" : ch;
            i++;
            while (i < n) {
                if (sql[i] === close) {
                    if (close === '"' && i + 1 < n && sql[i + 1] === '"') { i += 2; }
                    else { i++; break; }
                } else { i++; }
            }
            continue;
        }
        if (ch === ":" && i + 1 < n && sql[i + 1] === ":") {
            i += 2;
            continue;
        }
        if (ch === ":" && i + 1 < n && /[A-Za-z_]/.test(sql[i + 1])) {
            let j = i + 2;
            while (j < n && /[A-Za-z0-9_]/.test(sql[j])) j++;
            const name = sql.slice(i + 1, j);
            const lower = name.toLowerCase();
            if (!seen.has(lower)) {
                seen.add(lower);
                names.push(name);
            }
            i = j;
            continue;
        }
        i++;
    }
    return names;
}

export function getEffectiveViewParameters(derivedSummary) {
    if (!derivedSummary) return [];
    const declared = Array.isArray(derivedSummary.parameters) ? derivedSummary.parameters : [];
    const seen = new Set(declared.map(p => String(p.name || "").toLowerCase()));
    const merged = [...declared];
    for (const name of extractSqlParamNamesClient(derivedSummary.sql || "")) {
        if (!seen.has(name.toLowerCase())) {
            seen.add(name.toLowerCase());
            merged.push({ name, type: "STRING", required: true });
        }
    }
    return merged;
}

export function getEffectiveViewParamValues(viewId, params) {
    const stored = (viewId && state.viewParamValues[viewId]) ? state.viewParamValues[viewId] : {};
    const out = {};
    for (const p of params) {
        const key = p.name;
        if (stored[key] !== undefined && stored[key] !== null && String(stored[key]) !== "") {
            out[key] = String(stored[key]);
        } else if (p.defaultValue !== undefined && p.defaultValue !== null && String(p.defaultValue) !== "") {
            out[key] = String(p.defaultValue);
        } else {
            out[key] = "";
        }
    }
    return out;
}

export function hasAllRequiredViewParams(params, values) {
    for (const p of params) {
        if (p.required === false) continue;
        const val = values ? values[p.name] : null;
        if (val == null || String(val).trim() === "") {
            return false;
        }
    }
    return true;
}

export function buildViewParamQuerySuffix(viewId, params, hasExistingQuery = true) {
    if (!params || params.length === 0) return "";
    const vals = getEffectiveViewParamValues(viewId, params);
    const parts = [];
    for (const p of params) {
        const v = vals[p.name];
        if (v != null && String(v) !== "") {
            parts.push(`${encodeURIComponent(`param.${p.name}`)}=${encodeURIComponent(String(v))}`);
        }
    }
    if (parts.length === 0) return "";
    return (hasExistingQuery ? "&" : "?") + parts.join("&");
}

export function renderViewParamsBar(derivedSummary) {
    const params = getEffectiveViewParameters(derivedSummary);
    if (params.length === 0) {
        els.paramsBar.classList.add("hidden");
        return;
    }
    const viewId = derivedSummary.id;
    const vals = getEffectiveViewParamValues(viewId, params);
    if (!state.viewParamValues[viewId]) {
        state.viewParamValues[viewId] = { ...vals };
    }
    els.paramsBar.classList.remove("hidden");
    els.paramsBar.innerHTML = "";

    const barLabel = document.createElement("span");
    barLabel.className = "params-bar-label";
    barLabel.textContent = "View Params:";
    els.paramsBar.appendChild(barLabel);

    for (const p of params) {
        const wrap = document.createElement("div");
        wrap.className = "param-field";
        const label = document.createElement("label");
        label.textContent = `${p.label || p.name}:`;
        const input = document.createElement("input");
        input.dataset.viewParam = p.name;
        input.value = vals[p.name] ?? "";
        input.placeholder = p.description || p.type || p.name;
        input.addEventListener("input", () => {
            if (!state.viewParamValues[viewId]) state.viewParamValues[viewId] = {};
            state.viewParamValues[viewId][p.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                void runActiveParameterizedView(derivedSummary);
            }
        });
        wrap.append(label, input);
        els.paramsBar.appendChild(wrap);
    }

    const runBtn = document.createElement("button");
    runBtn.type = "button";
    runBtn.id = "view-params-bar-run-btn";
    runBtn.className = "btn btn-primary";
    runBtn.textContent = "Run View";
    runBtn.addEventListener("click", () => void runActiveParameterizedView(derivedSummary));
    els.paramsBar.appendChild(runBtn);

    const promptBtn = document.createElement("button");
    promptBtn.type = "button";
    promptBtn.id = "view-params-bar-prompt-btn";
    promptBtn.className = "btn btn-secondary";
    promptBtn.textContent = "Parameters…";
    promptBtn.addEventListener("click", () => {
        openViewParamsModal(derivedSummary, { mode: "open" });
    });
    els.paramsBar.appendChild(promptBtn);
}

export async function runActiveParameterizedView(derivedSummary, options = {}) {
    const params = getEffectiveViewParameters(derivedSummary);
    const vals = getEffectiveViewParamValues(derivedSummary.id, params);
    if (!hasAllRequiredViewParams(params, vals)) {
        openViewParamsModal(derivedSummary, { mode: "open", restoreScroll: options.restoreScroll || null });
        return false;
    }
    resetPaginationState();
    if (derivedSummary.materialized) {
        const ok = await appActions.refreshDerivedDatasource(derivedSummary.id, { paramValues: vals, quiet: true });
        if (!ok) return false;
    }
    return await reloadActiveViewRows({ restoreScroll: options.restoreScroll || null });
}

export function setViewParamsError(msg = "") {
    if (!els.viewParamsError) return;
    if (!msg) {
        els.viewParamsError.textContent = "";
        els.viewParamsError.classList.add("hidden");
    } else {
        els.viewParamsError.textContent = msg;
        els.viewParamsError.classList.remove("hidden");
    }
}

export function validateViewParamInput(param, rawStr) {
    const trimmed = rawStr == null ? "" : String(rawStr).trim();
    if (trimmed === "") {
        if (param.required !== false) {
            return `Parameter '${param.label || param.name}' is required.`;
        }
        return null;
    }
    const t = String(param.type || "STRING").toUpperCase();
    if (t === "INTEGER" && !/^-?\d+$/.test(trimmed)) {
        return `Parameter '${param.label || param.name}' must be an integer.`;
    }
    if (t === "DECIMAL" && !Number.isFinite(Number(trimmed))) {
        return `Parameter '${param.label || param.name}' must be a decimal number.`;
    }
    if (t === "BOOLEAN" && !["true", "false", "1", "0", "yes", "no"].includes(trimmed.toLowerCase())) {
        return `Parameter '${param.label || param.name}' must be true or false.`;
    }
    if (t === "UUID" && !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(trimmed)) {
        return `Parameter '${param.label || param.name}' must be a valid UUID.`;
    }
    return null;
}

export function openViewParamsModal(derivedSummary, options = {}) {
    if (!els.viewParamsModal || !derivedSummary) return;
    const params = getEffectiveViewParameters(derivedSummary);
    const mode = options.mode || "open";
    const viewId = derivedSummary.id;
    const paramStore = options.paramStore || state.viewParamValues;
    const baseVals = paramStore === state.viewParamValues
        ? getEffectiveViewParamValues(viewId, params)
        : (() => {
            const stored = (viewId && paramStore[viewId]) ? paramStore[viewId] : {};
            const out = {};
            for (const p of params) {
                const key = p.name;
                if (stored[key] !== undefined && stored[key] !== null && String(stored[key]) !== "") {
                    out[key] = String(stored[key]);
                } else if (p.defaultValue !== undefined && p.defaultValue !== null && String(p.defaultValue) !== "") {
                    out[key] = String(p.defaultValue);
                } else {
                    out[key] = "";
                }
            }
            return out;
        })();
    const initialVals = (options.initialValues && typeof options.initialValues === "object")
        ? { ...baseVals, ...options.initialValues }
        : baseVals;

    state.viewParamsPromptContext = {
        derivedSummary,
        params,
        mode,
        paramStore,
        restoreScroll: options.restoreScroll || null,
        onConfirm: options.onConfirm || null
    };

    if (els.viewParamsTitle) {
        els.viewParamsTitle.textContent = options.title || (mode === "preview"
            ? `Preview Parameters · ${viewId}`
            : `Parameters · View ${viewId}`);
    }
    if (els.viewParamsDesc) {
        els.viewParamsDesc.textContent = derivedSummary.description || "";
        els.viewParamsDesc.classList.toggle("hidden", !derivedSummary.description);
    }
    if (els.viewParamsHint) {
        els.viewParamsHint.textContent = options.footerHint || "Fill in the specified parameter values to run this View.";
    }
    if (els.viewParamsSubmit) {
        els.viewParamsSubmit.textContent = options.submitLabel || (mode === "preview" ? "Preview with Parameters" : "Run View");
    }
    setViewParamsError("");

    els.viewParamsFields.innerHTML = "";
    let firstInput = null;
    for (const p of params) {
        const field = document.createElement("div");
        field.className = "view-param-prompt-field";

        const header = document.createElement("div");
        header.className = "view-param-header";

        const labelEl = document.createElement("label");
        labelEl.className = "view-param-label-text";
        labelEl.htmlFor = `vp-input-${p.name}`;
        labelEl.textContent = p.label || p.name;
        header.appendChild(labelEl);

        const typeBadge = document.createElement("span");
        typeBadge.className = "ds-badge";
        typeBadge.textContent = p.type || "STRING";
        header.appendChild(typeBadge);

        field.appendChild(header);

        if (p.description) {
            const hint = document.createElement("div");
            hint.className = "form-hint";
            hint.textContent = p.description;
            field.appendChild(hint);
        }

        const t = String(p.type || "STRING").toUpperCase();
        let control;
        if (t === "BOOLEAN") {
            control = document.createElement("select");
            control.id = `vp-input-${p.name}`;
            for (const [val, text] of [["", "-- Select --"], ["true", "true"], ["false", "false"]]) {
                const opt = document.createElement("option");
                opt.value = val;
                opt.textContent = text;
                control.appendChild(opt);
            }
            control.value = initialVals[p.name] || "";
        } else if (t === "TEXT") {
            control = document.createElement("textarea");
            control.id = `vp-input-${p.name}`;
            control.rows = 3;
            control.value = initialVals[p.name] || "";
            control.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : `Enter ${p.label || p.name}`;
        } else {
            control = document.createElement("input");
            control.type = "text";
            control.id = `vp-input-${p.name}`;
            if (t === "INTEGER") control.inputMode = "numeric";
            else if (t === "DECIMAL") control.inputMode = "decimal";
            else if (t === "UUID") control.spellcheck = false;
            control.value = initialVals[p.name] || "";
            control.placeholder = p.defaultValue ? `Default: ${p.defaultValue}` : `Enter ${p.label || p.name}`;
            control.addEventListener("keydown", (e) => {
                if (e.key === "Enter") {
                    e.preventDefault();
                    void submitViewParamsModal();
                }
            });
        }
        control.dataset.paramName = p.name;
        if (!firstInput) firstInput = control;
        field.appendChild(control);
        els.viewParamsFields.appendChild(field);
    }

    els.viewParamsModal.classList.remove("hidden");
    if (firstInput) {
        firstInput.focus();
        if (typeof firstInput.select === "function") {
            firstInput.select();
        }
    }
}

export function closeViewParamsModal(submitted = false) {
    if (!els.viewParamsModal) return;
    const ctx = state.viewParamsPromptContext;
    els.viewParamsModal.classList.add("hidden");
    state.viewParamsPromptContext = null;
    if (!submitted && ctx && ctx.mode === "open" && state.activeView?.kind === "derived" && state.activeView.id === ctx.derivedSummary.id && !state.schema) {
        els.gridTitle.textContent = `View: ${ctx.derivedSummary.id}`;
        updateActiveSubtitle();
        renderPluginStrip([]);
        state.rows = [];
        state.pageInfo = null;
        els.gridBar.classList.remove("hidden");
        els.gridHead.innerHTML = "";
        els.gridBody.innerHTML = `<tr class="grid-empty-row"><td>Enter parameter values above and click Run View.</td></tr>`;
        if (els.dataGrid) els.dataGrid.classList.remove("hidden");
        if (els.recordView) els.recordView.classList.add("hidden");
        if (els.gridContainer) els.gridContainer.classList.remove("is-record-mode");
        els.paginationBar.classList.add("hidden");
    }
}

export async function submitViewParamsModal() {
    const ctx = state.viewParamsPromptContext;
    if (!ctx) return;
    const { derivedSummary, params, mode, restoreScroll, onConfirm } = ctx;
    const values = {};
    for (const p of params) {
        const el = els.viewParamsFields.querySelector(`[data-param-name="${CSS.escape(p.name)}"]`);
        const raw = el ? el.value : "";
        const err = validateViewParamInput(p, raw);
        if (err) {
            setViewParamsError(err);
            el?.focus();
            return;
        }
        values[p.name] = raw;
    }

    const store = ctx.paramStore || state.viewParamValues;
    store[derivedSummary.id] = { ...values };
    closeViewParamsModal(true);

    if (typeof onConfirm === "function") {
        await onConfirm(values);
        return;
    }

    if (mode === "refresh") {
        await appActions.refreshDerivedDatasource(derivedSummary.id, { paramValues: values });
        return;
    }

    renderViewParamsBar(derivedSummary);
    if (derivedSummary.materialized) {
        const ok = await appActions.refreshDerivedDatasource(derivedSummary.id, { paramValues: values, quiet: true });
        if (!ok) return;
    }
    await reloadActiveViewRows({ restoreScroll });
}

export async function openDerivedTable(derivedSummary, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "derived",
        id: derivedSummary.id,
        table: derivedSummary.id,
        meta: derivedSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();

    const params = getEffectiveViewParameters(derivedSummary);
    if (params.length > 0) {
        if (options.queryParams && typeof options.queryParams === "object") {
            const existing = state.viewParamValues[derivedSummary.id] || {};
            state.viewParamValues[derivedSummary.id] = { ...existing, ...options.queryParams };
        }
        renderViewParamsBar(derivedSummary);
        const vals = getEffectiveViewParamValues(derivedSummary.id, params);
        const suppliedAllRequiredViaUri = Boolean(
            options.queryParams
            && Object.keys(options.queryParams).length > 0
            && hasAllRequiredViewParams(params, vals)
        );
        if (suppliedAllRequiredViaUri) {
            if (derivedSummary.materialized) {
                await appActions.refreshDerivedDatasource(derivedSummary.id, { paramValues: vals, quiet: true });
            }
            return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
        }
        openViewParamsModal(derivedSummary, { mode: "open", restoreScroll });
        return true;
    }

    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openRestResource(restId, resourceMeta, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "rest",
        id: restId,
        table: resourceMeta.name,
        meta: resourceMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openDsTable(dsSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "ds",
        id: dsSummary.id,
        table: tableName,
        meta: dsSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openProgTable(progSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "prog",
        id: progSummary.id,
        table: tableName,
        meta: progSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openFileTable(fileSummary, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "file",
        id: fileSummary.id,
        table: tableName,
        meta: fileSummary,
        txtViewMode: isTxtFileMeta(fileSummary)
            ? (options.txtViewMode || (isTxtTextMode(fileSummary) ? "TEXT" : "ROWS"))
            : null,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export function renderExposedResourceView(res) {
    if (!res) return;
    els.gridTitle.textContent = `Shared ds:// · ${res.resourceName}`;
    if (els.exposedDetailDot) {
        els.exposedDetailDot.className = `status-dot ${res.enabled ? "on" : "off"}`;
    }
    if (els.exposedDetailName) {
        els.exposedDetailName.textContent = res.resourceName;
    }
    if (els.exposedDetailDesc) {
        els.exposedDetailDesc.textContent = res.description || "No description provided.";
    }
    if (els.exposedDetailBadges) {
        els.exposedDetailBadges.innerHTML = "";
        const kindBadge = document.createElement("span");
        kindBadge.className = "ds-badge";
        kindBadge.textContent = `${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`;
        els.exposedDetailBadges.appendChild(kindBadge);

        const statusBadge = document.createElement("span");
        statusBadge.className = `ds-badge ${res.enabled ? "ok" : "ro"}`;
        statusBadge.textContent = res.enabled ? "Active" : "Disabled";
        els.exposedDetailBadges.appendChild(statusBadge);
    }
    if (els.exposedDetailUri) {
        els.exposedDetailUri.textContent = res.resourceUri || "";
    }
    if (els.exposedDetailSource) {
        els.exposedDetailSource.textContent = res.datasourceId || "-";
    }
    if (els.exposedDetailMode) {
        els.exposedDetailMode.textContent = res.readOnly ? "Read-Only" : "Read & Write";
    }
    if (els.exposedDetailQuery) {
        els.exposedDetailQuery.textContent = res.allowQuery ? "Allowed" : "Disabled";
    }
    if (els.exposedDetailStatus) {
        els.exposedDetailStatus.textContent = res.enabled ? "Active (discoverable & addressable)" : "Disabled";
    }
    if (els.exposedDetailTablesLabel) {
        const hasSubset = Array.isArray(res.includedTables) && res.includedTables.length > 0;
        els.exposedDetailTablesLabel.textContent = hasSubset
            ? "Included Tables"
            : "Included Tables (All tables in datasource)";
    }
    if (els.exposedDetailTables) {
        els.exposedDetailTables.innerHTML = "";
        const tables = (Array.isArray(res.includedTables) && res.includedTables.length > 0)
            ? res.includedTables
            : (Array.isArray(res.tables) ? res.tables : []);
        if (tables.length === 0) {
            const hint = document.createElement("span");
            hint.className = "form-hint";
            hint.textContent = `No tables available in ${res.datasourceId || "datasource"}.`;
            els.exposedDetailTables.appendChild(hint);
        } else {
            for (const table of tables) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "table-chip";
                chip.textContent = table;
                chip.title = `Open ${res.resourceUri}/${table}`;
                chip.addEventListener("click", () => {
                    if (typeof appActions.navigateToDsUri === "function") {
                        void appActions.navigateToDsUri(`${res.resourceUri}/${table}`);
                    }
                });
                els.exposedDetailTables.appendChild(chip);
            }
        }
    }
}

export async function openExposedResourceView(resourceSummary, options = {}) {
    if (!resourceSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "exposed",
        id: resourceSummary.resourceName,
        table: resourceSummary.resourceName,
        meta: resourceSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    renderExposedResourceView(resourceSummary);
    updateActiveSubtitle();
    return true;
}

export function renderHookDetailView(hook) {
    if (!hook) return;
    const displayName = hook.pluginName || hook.hookId || "Code Hook";
    const runtimeLabel = hook.runtime || state.siteInfo?.runtimeMode || "jvm-inprocess";
    const hasColumn = Boolean(hook.columnName && String(hook.columnName).trim());
    const targetLabel = `${hook.datasourceId || ""}.${hook.tableName || ""}${hasColumn ? "." + hook.columnName : ""}`;
    const siteId = state.siteInfo?.siteId || "";
    const dsId = getCurrentDatasheetId();
    const hookUri = `ds://${siteId}/datasheets/${encodeURIComponent(dsId)}/logic/${hook.hookId}`;
    const pluginLower = String(hook.pluginName || "").toLowerCase();
    const isLoaded = Boolean(pluginLower && (
        (state.siteInfo?.plugins || []).some(p => String(p || "").toLowerCase() === pluginLower)
        || (state.siteInfo?.pluginDescriptors || []).some(d => String(d?.pluginName || "").toLowerCase() === pluginLower)
    ));

    els.gridTitle.textContent = `Code · ${displayName}`;
    if (els.hookDetailDot) {
        els.hookDetailDot.className = `status-dot ${isLoaded ? "on" : "off"}`;
    }
    if (els.hookDetailName) {
        els.hookDetailName.textContent = displayName;
    }
    if (els.hookDetailDesc) {
        els.hookDetailDesc.textContent = `${hasColumn ? "Column" : "Table"} validation hook bound to ${targetLabel}`;
    }
    if (els.hookDetailBadges) {
        els.hookDetailBadges.innerHTML = "";
        const runtimeBadge = document.createElement("span");
        runtimeBadge.className = "ds-badge";
        runtimeBadge.textContent = runtimeLabel;
        els.hookDetailBadges.appendChild(runtimeBadge);

        const scopeBadge = document.createElement("span");
        scopeBadge.className = "ds-badge";
        scopeBadge.textContent = hasColumn ? "Column" : "Table";
        els.hookDetailBadges.appendChild(scopeBadge);

        const statusBadge = document.createElement("span");
        statusBadge.className = `ds-badge ${isLoaded ? "ok" : "ro"}`;
        statusBadge.textContent = isLoaded ? "Loaded" : "Unloaded";
        els.hookDetailBadges.appendChild(statusBadge);
    }
    if (els.hookDetailUri) {
        els.hookDetailUri.textContent = hookUri;
    }
    if (els.hookDetailId) {
        els.hookDetailId.textContent = hook.hookId || "-";
    }
    if (els.hookDetailRuntime) {
        els.hookDetailRuntime.textContent = runtimeLabel;
    }
    if (els.hookDetailDatasource) {
        els.hookDetailDatasource.textContent = hook.datasourceId || "-";
    }
    if (els.hookDetailTable) {
        els.hookDetailTable.textContent = hook.tableName || "-";
    }
    if (els.hookDetailColumn) {
        if (hasColumn) {
            els.hookDetailColumn.textContent = hook.columnName;
            els.hookDetailColumn.classList.add("is-code");
        } else {
            els.hookDetailColumn.textContent = "All columns (table-level)";
            els.hookDetailColumn.classList.remove("is-code");
        }
    }
    if (els.hookDetailClass) {
        els.hookDetailClass.textContent = hook.className || "-";
    }
    const classLower = String(hook.className || "").toLowerCase();
    const wsComp = (state.codeWorkspace?.components || state.siteInfo?.codeWorkspace?.components || []).find(
        c => c?.relativePath && (
            String(c.pluginName || "").toLowerCase() === pluginLower
            || (classLower && String(c.className || "").toLowerCase() === classLower)
        )
    ) || null;
    if (els.hookDetailGitRepo) {
        els.hookDetailGitRepo.textContent = hook.gitRepo
            ? `git:${hook.gitRepo}`
            : (wsComp?.relativePath ? `code/${wsComp.relativePath}` : "-");
    }
    if (els.hookDetailGitCommit) {
        els.hookDetailGitCommit.textContent = hook.gitRepo
            ? (hook.gitCommitHash || "HEAD")
            : (wsComp?.relativePath ? "Live (auto-reload)" : "-");
    }
    if (els.hookDetailLinks) {
        els.hookDetailLinks.innerHTML = "";
        const addLinkChip = (label, title, onClick) => {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "table-chip";
            chip.textContent = label;
            chip.title = title;
            chip.addEventListener("click", onClick);
            els.hookDetailLinks.appendChild(chip);
        };

        if (hook.datasourceId && hook.tableName) {
            const targetUri = `ds://${siteId}/datasheets/${encodeURIComponent(dsId)}/${hook.datasourceId}/${hook.tableName}`;
            addLinkChip(`${hook.datasourceId} / ${hook.tableName}`, `Open ${targetUri}`, () => {
                if (typeof appActions.navigateToDsUri === "function") {
                    void appActions.navigateToDsUri(targetUri);
                }
            });
        }
        if (hook.gitRepo) {
            addLinkChip(`git:${hook.gitRepo} / Source_Files`, `Browse source files in git:${hook.gitRepo}`, () => {
                void openGitTable(hook.gitRepo, "Source_Files");
            });
            addLinkChip(`git:${hook.gitRepo} / Commits`, `Browse commit history in git:${hook.gitRepo}`, () => {
                void openGitTable(hook.gitRepo, "Commits");
            });
        } else if (wsComp?.relativePath) {
            addLinkChip(`code/${wsComp.relativePath}`, "Open in Code Workbench", () => {
                void appActions.openCodeWorkbench?.({ filePath: wsComp.relativePath });
            });
        }
        addLinkChip("site:system / Hooks", "Inspect all registered hooks", () => {
            void openSystemTable("Hooks");
        });
        addLinkChip("site:system / Plugins", "Inspect available plugins", () => {
            void openSystemTable("Plugins");
        });
        addLinkChip("Runtimes & Artifacts", "Open Datasheet Code runtimes, workers, and Git artifact builder", () => {
            appActions.openLogicModal?.();
        });
    }
}

export async function openHookView(hookSummary, options = {}) {
    if (!hookSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "hook",
        id: hookSummary.hookId,
        table: hookSummary.pluginName || hookSummary.hookId,
        meta: hookSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    renderHookDetailView(hookSummary);
    updateActiveSubtitle();
    return true;
}

export async function openFormView(formSummary, options = {}) {
    if (!formSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "form",
        id: formSummary.id,
        table: formSummary.id,
        meta: formSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.gridTitle.textContent = formSummary.title && formSummary.title !== formSummary.id
        ? `Form: ${formSummary.title} (${formSummary.id})`
        : `Form: ${formSummary.id}`;
    updateActiveSubtitle();
    await controllers.formsController.renderRuntimeView(formSummary, options);
    return true;
}

function resolveSystemTableMeta(dsId, tableName) {
    const lowerDs = String(dsId || "").toLowerCase();
    const lowerTbl = String(tableName || "").toLowerCase();
    for (const sysDs of state.siteInfo?.systemDatasources || []) {
        if (String(sysDs.id || "").toLowerCase() === lowerDs) {
            const found = (sysDs.tables || []).find(t => String(t.name || "").toLowerCase() === lowerTbl);
            if (found) return found;
        }
        for (const child of sysDs.children || []) {
            if (String(child.id || "").toLowerCase() === lowerDs) {
                const found = (child.tables || []).find(t => String(t.name || "").toLowerCase() === lowerTbl);
                if (found) return found;
            }
        }
    }
    const readOnly = (lowerDs === "applications" && lowerTbl === "application_releases")
        || (lowerDs.startsWith("app:") && lowerTbl === "releases");
    return { name: tableName, readOnly };
}

export async function openFormDatasourceTable(dsId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    const resolvedMeta = options.tableMeta || resolveSystemTableMeta(dsId, tableName);
    state.activeView = {
        kind: "form-ds",
        id: dsId,
        table: tableName,
        meta: resolvedMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openAppView(appSummary, options = {}) {
    if (!appSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "app",
        id: appSummary.id,
        table: appSummary.id,
        meta: appSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.gridTitle.textContent = appSummary.name && appSummary.name !== appSummary.id
        ? `App: ${appSummary.name} (${appSummary.id})`
        : `App: ${appSummary.id}`;
    appActions.renderAppDetailView?.(appSummary);
    updateActiveSubtitle();
    return true;
}

export async function openAppDatasourceTable(dsId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    const resolvedMeta = options.tableMeta || resolveSystemTableMeta(dsId, tableName);
    state.activeView = {
        kind: "app-ds",
        id: dsId,
        table: tableName,
        meta: resolvedMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openReportView(reportSummary, options = {}) {
    if (!reportSummary) return false;
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "report",
        id: reportSummary.id,
        table: reportSummary.id,
        meta: reportSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    state.reportRuntimeFilter = options.filter || "";
    if (els.reportFilterInput) {
        els.reportFilterInput.value = state.reportRuntimeFilter;
    }
    if (els.reportFilterClearBtn) {
        els.reportFilterClearBtn.classList.toggle("hidden", !state.reportRuntimeFilter);
    }
    resetPendingChanges();
    resetViewGridState();
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.gridBar.classList.add("hidden");
    els.paginationBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.gridTitle.textContent = reportSummary.title && reportSummary.title !== reportSummary.id
        ? `Report: ${reportSummary.title} (${reportSummary.id})`
        : `Report: ${reportSummary.id}`;
    if (typeof appActions.renderReportViewer === "function") {
        await appActions.renderReportViewer(reportSummary, {
            filter: state.reportRuntimeFilter,
            viewParams: options.viewParams || null,
            resetFilterUi: true
        });
    }
    updateActiveSubtitle();
    return true;
}

export async function openReportDatasourceTable(dsId, tableName, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    const resolvedMeta = options.tableMeta || resolveSystemTableMeta(dsId, tableName);
    state.activeView = {
        kind: "report-ds",
        id: dsId,
        table: tableName,
        meta: resolvedMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");
    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function reloadActiveViewRows(options = {}) {
    if (!state.activeView) return false;
    const { kind, id, table, meta } = state.activeView;
    const { cursor = state.currentCursor, preserveSchema = false, preserveFilterFocus = false, restoreScroll = null, preserveScroll = false, skipIfEditing = false, suppressErrorBanner = false } = options;
    const maybeShowError = (msg) => {
        if (!suppressErrorBanner) {
            showBanner("error", msg);
        }
    };
    const isEditingBlocked = () => skipIfEditing && (state.dirtyEdits.size > 0 || getDirtyPendingInserts().length > 0 || Boolean(state.activeLookupDropdown) || isTxtEditorDirty() || controllers.formsController.isRuntimeDirty());
    if (isEditingBlocked()) return false;
    const renderAndRestore = (useFilterBody = false) => {
        const scrollTarget = restoreScroll || (preserveScroll && els.gridContainer
            ? { scrollTop: els.gridContainer.scrollTop, scrollLeft: els.gridContainer.scrollLeft }
            : null);
        if (useFilterBody) {
            renderGridBody();
        } else {
            renderGrid();
        }
        updatePaginationBar();
        applyRestoredScroll(scrollTarget);
    };
    if (!preserveSchema) {
        state.lookupOptionsCache = {};
        cleanupLookupDatalists();
    }
    const reqSeq = ++state.fetchSeq;
    const retryAction = () => reloadActiveViewRows(options);
    const reqMeta = (label) => ({ actionLabel: label, retryFn: retryAction, isMutation: false });

    if (kind === "erd") {
        return Boolean(await appActions.refreshActiveErdView?.({ preserveView: true }));
    }
    if (kind === "sql") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load SQL table: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "derived") {
        const viewParams = getEffectiveViewParameters(meta);
        if (viewParams.length > 0) {
            renderViewParamsBar(meta);
            const vals = getEffectiveViewParamValues(id, viewParams);
            if (!hasAllRequiredViewParams(viewParams, vals)) {
                openViewParamsModal(meta, { mode: "open", restoreScroll });
                return false;
            }
        }
        const qs = buildServerRowsQuery(cursor, true);
        const paramRowsSuffix = buildViewParamQuerySuffix(id, viewParams, Boolean(qs));
        const paramSchemaSuffix = buildViewParamQuerySuffix(id, viewParams, false);
        const rowsPromise = apiJson(`/api/v1/views/${encodeURIComponent(id)}/rows${qs}${paramRowsSuffix}`, reqMeta(`Load view ${id}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/views/${encodeURIComponent(id)}/schema${paramSchemaSuffix}`, reqMeta(`Load schema for view ${id}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (rowsRes.status === 400 && rowsRes.data?.code === "MISSING_VIEW_PARAMETERS") {
                openViewParamsModal(meta, { mode: "open", restoreScroll });
                return false;
            }
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load view: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `View: ${id}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load ds:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for ds:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load ds:// resource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `ds:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "prog") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load prog:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for prog:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load programmatic datasource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `prog:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "file") {
        if (isTxtEditorActive()) {
            const textRes = await apiJson(`/api/v1/files/${encodeURIComponent(id)}/text`, reqMeta(`Load text for file:${id}`));
            if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
            if (!textRes.ok) {
                if (!textRes.networkError) {
                    maybeShowError(`Failed to load text file: ${formatApiErrorMessage(textRes.data, textRes.status)}`);
                }
                return false;
            }
            const content = typeof textRes.data?.content === "string" ? textRes.data.content : "";
            state.schema = null;
            state.rows = [];
            state.pageInfo = null;
            state.txtEditorOriginal = content;
            state.txtEditorMeta = textRes.data;
            if (els.txtEditorPath) {
                els.txtEditorPath.textContent = `${textRes.data?.filePath || meta?.filePath || ""} (${textRes.data?.charset || "UTF-8"})`;
            }
            els.gridTitle.textContent = `file:${id} / ${table}`;
            els.pluginStrip.classList.add("hidden");
            updateContextualControls();
            updateActiveSubtitle();
            controllers.txtEditor.load(content);
            updateTxtEditorControls();
            return true;
        }
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load file:${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for file:${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load file datasource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `file:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "rest") {
        const qs = buildServerRowsQuery(cursor, true, meta);
        const rowsPromise = apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`, reqMeta(`Load rest:${id} / ${meta.name}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/schema`, reqMeta(`Load schema for rest:${id} / ${meta.name}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load REST resource: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        els.gridTitle.textContent = `rest:${id} / ${meta.name}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderRestParamsBar(id, meta);
        if (preserveFilterFocus) {
            renderGridBody();
        } else {
            renderGrid();
        }
        updatePaginationBar();
        applyRestoredScroll(restoreScroll);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "endpoints") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/system/tables/Endpoints/rows${qs}`, reqMeta("Load Hosted Endpoints"));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson("/api/v1/system/tables/Endpoints/schema", reqMeta("Load Endpoints schema"));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                maybeShowError(`Failed to load Hosted Endpoints grid: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = "site:system / Endpoints";
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "system") {
        const qs = buildServerRowsQuery(cursor, true);
        const rowsPromise = apiJson(`/api/v1/system/tables/${encodeURIComponent(table)}/rows${qs}`, reqMeta(`Load site:system / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`/api/v1/system/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load schema for site:system / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                maybeShowError(`Failed to load system table: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `site:system / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "git") {
        const endpointMap = {
            Commits: "commits",
            Branches: "branches",
            Source_Files: "files"
        };
        const [schemaRes, rowsRes] = await Promise.all([
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/schema`, reqMeta(`Load git:${id} / ${table}`)),
            apiJson(`/api/v1/logic/repos/${encodeURIComponent(id)}/${endpointMap[table]}`, reqMeta(`Load git:${id} / ${table}`))
        ]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;

        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                const errPayload = rowsRes.ok ? schemaRes.data : rowsRes.data;
                const errStatus = rowsRes.ok ? schemaRes.status : rowsRes.status;
                maybeShowError(`Failed to load Git virtual table: ${formatApiErrorMessage(errPayload, errStatus)}`);
            }
            return false;
        }

        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        state.pageInfo = null;
        els.gridTitle.textContent = `git:${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip([]);
        renderAndRestore(false);
        return true;
    } else if (kind === "rest-ops") {
        updateActiveSubtitle();
        state.pageInfo = null;
        renderAndRestore(false);
        return true;
    } else if (kind === "form") {
        const latest = (state.siteInfo?.forms || []).find(
            f => String(f.id || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            els.gridTitle.textContent = latest.title && latest.title !== latest.id
                ? `Form: ${latest.title} (${latest.id})`
                : `Form: ${latest.id}`;
            updateActiveSubtitle();
            const curFormId = controllers.formsController.runtimeState?.form?.id;
            if (preserveSchema && curFormId && String(curFormId).toLowerCase() === String(latest.id).toLowerCase()) {
                await controllers.formsController.refreshRuntimeDataPreservingState();
            } else {
                await controllers.formsController.renderRuntimeView(latest);
            }
        }
        return true;
    } else if (kind === "form-ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const isCatalog = String(id).toLowerCase() === "forms";
        const basePath = isCatalog
            ? `/api/v1/forms/tables/${encodeURIComponent(table)}`
            : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}`;
        const rowsPromise = apiJson(`${basePath}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`${basePath}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                maybeShowError(`Failed to load form datasource: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }
        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "app") {
        const latest = (state.siteInfo?.applications || []).find(
            a => String(a.id || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            els.gridTitle.textContent = latest.name && latest.name !== latest.id
                ? `App: ${latest.name} (${latest.id})`
                : `App: ${latest.id}`;
            appActions.renderAppDetailView?.(latest);
        }
        updateActiveSubtitle();
        return true;
    } else if (kind === "app-ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const isCatalog = String(id).toLowerCase() === "applications";
        const basePath = isCatalog
            ? `/api/v1/applications/tables/${encodeURIComponent(table)}`
            : `/api/v1/applications/${encodeURIComponent(String(id).slice(4))}/tables/${encodeURIComponent(table)}`;
        const rowsPromise = apiJson(`${basePath}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`${basePath}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                maybeShowError(`Failed to load application datasource: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }
        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "report") {
        const latest = (state.siteInfo?.reports || []).find(
            r => String(r.id || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            els.gridTitle.textContent = latest.title && latest.title !== latest.id
                ? `Report: ${latest.title} (${latest.id})`
                : `Report: ${latest.id}`;
            if (typeof appActions.renderReportViewer === "function") {
                await appActions.renderReportViewer(latest, { filter: state.reportRuntimeFilter || "" });
            }
        }
        updateActiveSubtitle();
        return true;
    } else if (kind === "report-ds") {
        const qs = buildServerRowsQuery(cursor, true);
        const isCatalog = String(id).toLowerCase() === "reports";
        const basePath = isCatalog
            ? `/api/v1/reports/tables/${encodeURIComponent(table)}`
            : `/api/v1/reports/${encodeURIComponent(String(id).slice(7))}/tables/${encodeURIComponent(table)}`;
        const rowsPromise = apiJson(`${basePath}/rows${qs}`, reqMeta(`Load ${id} / ${table}`));
        const schemaPromise = (preserveSchema && state.schema)
            ? Promise.resolve({ ok: true, data: state.schema })
            : apiJson(`${basePath}/schema`, reqMeta(`Load schema for ${id} / ${table}`));

        const [schemaRes, rowsRes] = await Promise.all([schemaPromise, rowsPromise]);
        if (reqSeq !== state.fetchSeq || isEditingBlocked()) return false;
        if (!schemaRes.ok || !rowsRes.ok) {
            if (!schemaRes.networkError && !rowsRes.networkError) {
                maybeShowError(`Failed to load report datasource: ${rowsRes.data?.error || schemaRes.data?.error || rowsRes.status}`);
            }
            return false;
        }
        state.schema = schemaRes.data;
        state.rows = rowsRes.data.rows || [];
        registerFileRowKeys(state.rows, rowsRes.data.rowKeys, false);
        registerRowEtags(state.rows, rowsRes.data.rowEtags, state.schema, false);
        state.staleRows.clear();
        state.pageInfo = rowsRes.data.pageInfo || null;
        state.loadingMore = false;
        state.virtualStart = 0;
        state.virtualEnd = 0;
        updateContextualControls();
        els.gridTitle.textContent = `${id} / ${table}`;
        updateActiveSubtitle();
        renderPluginStrip(state.schema.attachedPlugins || []);
        renderAndRestore(preserveFilterFocus);
        void appActions.refreshActiveGridEditingSnapshot?.();
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => maybePrefetchInfiniteIfUnderfilled());
        }
        return true;
    } else if (kind === "exposed") {
        const latest = (state.siteInfo?.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            renderExposedResourceView(latest);
        }
        updateActiveSubtitle();
        return true;
    } else if (kind === "hook") {
        const latest = (state.siteInfo?.hooks || []).find(
            h => String(h.hookId || "").toLowerCase() === String(id || "").toLowerCase()
        ) || meta;
        if (latest) {
            state.activeView.meta = latest;
            state.activeView.table = latest.pluginName || latest.hookId;
            renderHookDetailView(latest);
        }
        updateActiveSubtitle();
        return true;
    }
    return false;
}

export async function navigatePage(direction, options = {}) {
    if (!isServerPaginatedView() || state.paginationMode !== "pages") return;
    const { recordLanding = "first" } = options;
    const pi = state.pageInfo;
    const prevPageIndex = state.currentPageIndex;
    const prevCursor = state.currentCursor;
    const prevRecordViewIndex = state.recordViewIndex;
    const prevRecordViewNewTempId = state.recordViewNewTempId;
    let nextPageIndex = prevPageIndex;
    let nextCursor = prevCursor;

    if (direction === "first") {
        nextPageIndex = 1;
        nextCursor = null;
    } else if (direction === "next") {
        if (!pi?.hasMore || !pi.nextCursor) return;
        nextPageIndex = prevPageIndex + 1;
        nextCursor = pi.nextCursor;
    } else if (direction === "prev") {
        if (!pi?.hasPrev || !pi.prevCursor) return;
        nextPageIndex = Math.max(1, prevPageIndex - 1);
        nextCursor = pi.prevCursor;
    }

    state.currentPageIndex = nextPageIndex;
    state.currentCursor = nextCursor;
    if (state.gridLayoutMode === "record") {
        state.recordViewNewTempId = null;
        state.recordViewIndex = 0;
    }
    const loaded = await reloadActiveViewRows({ cursor: nextCursor, preserveSchema: true });
    if (!loaded) {
        state.currentPageIndex = prevPageIndex;
        state.currentCursor = prevCursor;
        state.recordViewIndex = prevRecordViewIndex;
        state.recordViewNewTempId = prevRecordViewNewTempId;
        if (connectionState.disconnected) {
            connectionState.pendingRetryFn = () => navigatePage(direction, options);
        }
        return;
    }
    state.activeCell = null;
    state.selectedRowIdx = null;
    if (state.gridLayoutMode === "record") {
        const loadedRows = getProcessedRows();
        state.recordViewNewTempId = null;
        state.recordViewIndex = (recordLanding === "last" && loadedRows.length > 0)
            ? loadedRows.length - 1
            : 0;
        renderGridBody();
    }
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
}

export async function loadNextInfiniteChunk() {
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (isConnectionModalOpen()) return;
    if (state.loadingMore || !state.pageInfo?.hasMore || !state.pageInfo?.nextCursor) return;

    const { kind, id, table, meta } = state.activeView;
    const reqSeq = state.fetchSeq;
    const prevTotal = state.pageInfo.totalCount;
    const prevEstimated = state.pageInfo.totalCountEstimated;
    state.loadingMore = true;
    updatePaginationBar();

    try {
        const qs = buildServerRowsQuery(state.pageInfo.nextCursor, false, kind === "rest" ? meta : null);
        let url;
        if (kind === "sql") {
            url = `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "derived") {
            const viewParams = getEffectiveViewParameters(meta);
            const paramRowsSuffix = buildViewParamQuerySuffix(id, viewParams, Boolean(qs));
            url = `/api/v1/views/${encodeURIComponent(id)}/rows${qs}${paramRowsSuffix}`;
        } else if (kind === "ds") {
            url = `/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "prog") {
            url = `/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "file") {
            url = `/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "form-ds") {
            url = String(id).toLowerCase() === "forms"
                ? `/api/v1/forms/tables/${encodeURIComponent(table)}/rows${qs}`
                : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "app-ds") {
            url = String(id).toLowerCase() === "applications"
                ? `/api/v1/applications/tables/${encodeURIComponent(table)}/rows${qs}`
                : `/api/v1/applications/${encodeURIComponent(String(id).slice(4))}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "report-ds") {
            url = String(id).toLowerCase() === "reports"
                ? `/api/v1/reports/tables/${encodeURIComponent(table)}/rows${qs}`
                : `/api/v1/reports/${encodeURIComponent(String(id).slice(7))}/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else if (kind === "endpoints" || kind === "system") {
            url = `/api/v1/system/tables/${encodeURIComponent(table)}/rows${qs}`;
        } else {
            url = `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(meta.name)}/rows${qs}`;
        }
        const rowsRes = await apiJson(url, {
            actionLabel: `Load more rows for ${table}`,
            retryFn: () => loadNextInfiniteChunk(),
            isMutation: false
        });
        if (reqSeq !== state.fetchSeq) return;

        if (!rowsRes.ok) {
            if (!rowsRes.networkError) {
                showBanner("error", `Failed to load next chunk: ${rowsRes.data?.error || rowsRes.status}`);
            }
            return;
        }
        const nextRows = rowsRes.data.rows || [];
        if (nextRows.length > 0) {
            state.rows = state.rows.concat(nextRows);
            if (kind === "file") {
                registerFileRowKeys(nextRows, rowsRes.data.rowKeys, true);
            }
            registerRowEtags(nextRows, rowsRes.data.rowEtags, state.schema, true);
        }
        const nextPi = rowsRes.data.pageInfo || null;
        if (nextPi) {
            state.pageInfo = {
                ...nextPi,
                totalCount: nextPi.totalCount != null ? nextPi.totalCount : prevTotal,
                totalCountEstimated: nextPi.totalCount != null ? nextPi.totalCountEstimated : prevEstimated
            };
        } else {
            state.pageInfo = { ...state.pageInfo, hasMore: false, nextCursor: null };
        }
        renderGridBody();
        updateActiveSubtitle();
    } finally {
        if (reqSeq === state.fetchSeq) {
            state.loadingMore = false;
            updatePaginationBar();
        }
    }
}

export function maybePrefetchInfiniteIfUnderfilled() {
    if (state.gridLayoutMode === "record") return;
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (state.loadingMore || !state.pageInfo?.hasMore) return;
    const el = els.gridContainer;
    if (!el) return;
    if (el.scrollHeight <= el.clientHeight + 40) {
        void loadNextInfiniteChunk();
    }
}

export async function setPaginationMode(mode) {
    const normalized = mode === "infinite" ? "infinite" : "pages";
    if (state.paginationMode === normalized) return;
    state.paginationMode = normalized;
    writeStorage("datasheet.paginationMode", normalized);
    resetPaginationState();
    if (isServerPaginatedView()) {
        await reloadActiveViewRows({ preserveSchema: true });
    } else {
        updatePaginationBar();
    }
}

export function handleGridContainerScroll() {
    if (state.gridLayoutMode === "record") return;
    if (!isServerPaginatedView() || state.paginationMode !== "infinite") return;
    if (state.scrollRafId !== null) return;
    state.scrollRafId = window.requestAnimationFrame(() => {
        state.scrollRafId = null;
        const el = els.gridContainer;
        const nearBottom = Boolean(el && (el.scrollTop + el.clientHeight >= el.scrollHeight - 320));
        const visibleRows = getProcessedRows();
        if (visibleRows.length > 0) {
            const { startIdx, endIdx } = computeVirtualWindow(visibleRows.length);
            if (startIdx !== state.virtualStart || endIdx !== state.virtualEnd) {
                renderGridBody();
            }
        }
        if (nearBottom || (el && (el.scrollTop + el.clientHeight >= el.scrollHeight - 320))) {
            void loadNextInfiniteChunk();
        }
    });
}

export function openRestOperationsGrid(restSource, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "rest-ops",
        id: restSource.id,
        table: "Operations",
        meta: restSource,
        displayUri: options.displayUri || null
    };
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    state.schema = {
        primaryKeyColumns: ["name"],
        columns: [
            { name: "method", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "pathTemplate", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "name", datasheetType: "STRING", primaryKey: true, editable: false },
            { name: "description", datasheetType: "STRING", primaryKey: false, editable: false },
            { name: "sampleBody", datasheetType: "JSON", primaryKey: false, editable: false }
        ]
    };
    state.rows = restSource.operations || [];
    els.gridTitle.textContent = `rest:${restSource.id} / Operations`;
    updateActiveSubtitle();
    renderPluginStrip([]);
    renderGrid();
    updatePaginationBar();
    applyRestoredScroll(restoreScroll);
    return true;
}

export function renderRestParamsBar(restId, resourceMeta) {
    const queryParams = resourceMeta.queryParams || [];
    const actions = resourceMeta.actions || [];
    if (queryParams.length === 0 && actions.length === 0) {
        els.paramsBar.classList.add("hidden");
        return;
    }
    els.paramsBar.classList.remove("hidden");
    els.paramsBar.innerHTML = "";

    for (const qp of queryParams) {
        const wrap = document.createElement("div");
        wrap.className = "param-field";
        const label = document.createElement("label");
        label.textContent = `${qp.name}:`;
        const input = document.createElement("input");
        input.value = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
        input.placeholder = qp.description || qp.name;
        const lkp = typeof findColumnLookup === "function" ? findColumnLookup(qp.name) : null;
        if (lkp && typeof attachDatalistForLookup === "function") {
            attachDatalistForLookup(input, qp.name, lkp, `rest-param-${qp.name}`);
        }
        input.addEventListener("input", () => {
            state.restParamValues[qp.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                resetPaginationState();
                void reloadActiveViewRows({ preserveSchema: true });
            }
        });
        wrap.appendChild(label);
        wrap.appendChild(input);
        els.paramsBar.appendChild(wrap);
    }

    if (queryParams.length > 0) {
        const runBtn = document.createElement("button");
        runBtn.className = "btn btn-secondary";
        runBtn.textContent = "Query REST";
        runBtn.addEventListener("click", () => {
            resetPaginationState();
            void reloadActiveViewRows({ preserveSchema: true });
        });
        els.paramsBar.appendChild(runBtn);
    }

    for (const act of actions) {
        const btn = document.createElement("button");
        btn.className = "btn btn-secondary";
        btn.textContent = `${act.method} ${act.name}`;
        btn.title = act.description || act.pathTemplate;
        btn.addEventListener("click", () => appActions.openRestProxyTryEndpoint(restId, act));
        els.paramsBar.appendChild(btn);
    }
}

export async function openEndpointsGrid(options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "endpoints",
        id: "site:system",
        table: "Endpoints",
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openSystemTable(tableName, tableMeta = null, options = {}) {
    if (tableName === "Endpoints") {
        return await openEndpointsGrid(options);
    }
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    const resolvedMeta = tableMeta
        || (state.siteInfo?.systemDatasource?.tables || []).find(t => t.name === tableName)
        || { name: tableName, readOnly: false };
    state.activeView = {
        kind: "system",
        id: "site:system",
        table: tableName,
        meta: resolvedMeta,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export async function openGitTable(repoName, virtualTable, options = {}) {
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();
    state.activeView = {
        kind: "git",
        id: repoName,
        table: virtualTable,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    resetPendingChanges();
    const restoreScroll = restoreViewStateOrDefault(state.activeView);
    appActions.highlightActiveNav(options.revealNav !== false);
    updateContextualControls();
    els.paramsBar.classList.add("hidden");

    return reloadActiveViewRows({ restoreScroll, suppressErrorBanner: Boolean(options.suppressErrorBanner) });
}

export function renderPluginStrip(plugins) {
    if (!plugins.length) {
        els.pluginStrip.classList.add("hidden");
        return;
    }
    els.pluginStrip.classList.remove("hidden");
    const items = plugins.map(p =>
        `${p.pluginId} on ${p.columnName || "*"} (${p.gitRepo || "local"}@${(p.gitCommitHash || "HEAD").slice(0, 8)})`
    );
    els.pluginStrip.textContent = `Attached Datasheet Code: ${items.join(" | ")}`;
}

export function wireViewsLoaderEvents() {
    // Pagination mode toggle & cursor navigation events
    els.modePagesBtn.addEventListener("click", () => void setPaginationMode("pages"));
    els.modeInfiniteBtn.addEventListener("click", () => void setPaginationMode("infinite"));
    els.pageFirstBtn.addEventListener("click", () => void navigatePage("first"));
    els.pagePrevBtn.addEventListener("click", () => void navigatePage("prev"));
    els.pageNextBtn.addEventListener("click", () => void navigatePage("next"));
    els.infiniteLoadMoreBtn.addEventListener("click", () => void loadNextInfiniteChunk());
    els.pageSizeSelect.value = String(state.pageSize);
    els.pageSizeSelect.addEventListener("change", () => {
        const parsed = Number.parseInt(els.pageSizeSelect.value, 10);
        if (!Number.isFinite(parsed) || parsed <= 0) return;
        state.pageSize = parsed;
        writeStorage("datasheet.pageSize", String(parsed));
        resetPaginationState();
        if (isServerPaginatedView()) {
            void reloadActiveViewRows({ preserveSchema: true });
        } else {
            updatePaginationBar();
        }
    });
    els.gridContainer.addEventListener("scroll", () => {
        closeLookupDropdown();
        handleGridContainerScroll();
    }, { passive: true });
    // Parameterized view prompt modal events
    if (els.viewParamsClose) els.viewParamsClose.addEventListener("click", () => closeViewParamsModal(false));
    if (els.viewParamsCancel) els.viewParamsCancel.addEventListener("click", () => closeViewParamsModal(false));
    if (els.viewParamsSubmit) els.viewParamsSubmit.addEventListener("click", () => void submitViewParamsModal());
    if (els.viewParamsModal) {
        els.viewParamsModal.addEventListener("click", (e) => {
            if (e.target === els.viewParamsModal) closeViewParamsModal(false);
        });
    }
}
