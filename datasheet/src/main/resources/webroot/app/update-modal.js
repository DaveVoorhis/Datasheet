import { actions as appActions } from "./actions.js";
import { apiJson, fetchTablesForDatasource, getCurrentDatasheetId } from "./api.js";
import { closeAllWorkspacePanels, closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import { recordLastDisplayedView } from "./last-view.js";
import { clearWorkspaceGrid, loadSiteInfo, populateGroupDatalist } from "./sidebar.js";
import { state } from "./state.js";
import { collectAllDatasources } from "../shared/datasource-meta.js";
import { renderUpdateOutcomesGridHtml } from "../shared/update-result-renderer.js";
import {
    clearBanner,
    confirmDestructiveAction,
    copyText,
    escapeHtml,
    formatApiErrorMessage,
    showBanner
} from "./utils.js";
import {
    saveCurrentViewState,
    updateActiveSubtitle,
    updateContextualControls
} from "./view-state.js";
import { openViewParamsModal } from "./views-loader.js";

function listAllSourceDatasources() {
    const all = collectAllDatasources(state.siteInfo, {
        includeGit: true,
        includeSystemChildren: true
    });
    // Put Views first for convenience
    const views = all.filter(d => d.id.toLowerCase() === "views");
    const rest = all.filter(d => d.id.toLowerCase() !== "views");
    return [...views, ...rest];
}

export function collectWriteableTargetDatasources(siteInfo, operation = "INSERT") {
    const info = siteInfo || {};
    const op = String(operation || "INSERT").toUpperCase();
    const out = [];
    const push = (id, label, kind, tables) => {
        if (!id) return;
        out.push({ id, label, kind, tables: Array.isArray(tables) ? tables : [] });
    };

    for (const ds of info.datasources || []) {
        if (ds.readOnly) continue;
        push(ds.id, `${ds.id} (SQL${ds.databaseProduct ? ` · ${ds.databaseProduct}` : ""})`, "SQL", ds.tables || []);
    }
    for (const rs of info.restDatasources || []) {
        if (rs.readOnly) continue;
        push(`rest:${rs.id}`, `rest:${rs.id} (REST)`, "REST", (rs.resources || []).map(r => r.name));
    }
    for (const ext of info.dsDatasources || info.externalDatasources || []) {
        if (ext.readOnly) continue;
        const id = ext.datasourceId || `ds:${ext.id}`;
        push(id, `${id} (ds://${(ext.siteId || ext.cellId) ? ` · ${ext.siteId || ext.cellId}` : ""})`, "DS", ext.tables || []);
    }
    for (const prog of info.programmaticDatasources || []) {
        if (prog.readOnly) continue;
        const id = prog.datasourceId || `prog:${prog.id}`;
        push(id, `${id} (Programmatic${prog.pluginName ? ` · ${prog.pluginName}` : ""})`, "PROGRAMMATIC", prog.tables || []);
    }
    for (const f of info.fileDatasources || []) {
        if (f.readOnly) continue;
        const id = f.datasourceId || `file:${f.id}`;
        push(id, `${id} (${f.format || "FILE"})`, "FILE", f.tables || []);
    }
    const editableViews = (info.derivedDatasources || []).filter(
        d => d.materialized && d.editable && !d.readOnly
    );
    if (editableViews.length > 0) {
        push("views", "views (Editable Materialized Views)", "VIEW", editableViews.map(d => d.id));
    }
    if (op !== "DELETE") {
        for (const repo of info.gitRepos || []) {
            const name = typeof repo === "string" ? repo : repo?.name;
            if (!name) continue;
            push(`git:${name}`, `git:${name} (Git Source_Files)`, "GIT", ["Source_Files"]);
        }
    }
    return out;
}

function getEffectiveUpdateParameters(updateSummary) {
    if (!updateSummary) return [];
    return Array.isArray(updateSummary.parameters) ? updateSummary.parameters : [];
}

function getEffectiveUpdateParamValues(updateId, params) {
    const stored = (updateId && state.updateParamValues[updateId]) ? state.updateParamValues[updateId] : {};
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

function hasAllRequiredUpdateParams(params, values) {
    for (const p of params) {
        if (p.required === false) continue;
        const val = values ? values[p.name] : null;
        if (val == null || String(val).trim() === "") {
            return false;
        }
    }
    return true;
}

function setUpdateError(msg = "") {
    if (!els.updateError) return;
    if (!msg) {
        els.updateError.textContent = "";
        els.updateError.classList.add("hidden");
    } else {
        els.updateError.textContent = msg;
        els.updateError.classList.remove("hidden");
    }
}

function syncUpdateOpHint() {
    if (!els.updateOpHint || !els.updateOperation) return;
    const op = els.updateOperation.value;
    if (op === "INSERT") {
        els.updateOpHint.textContent = "INSERT appends every row from any source datasource into the target datasource (auto-generated PKs are omitted when blank).";
    } else if (op === "MERGE") {
        els.updateOpHint.textContent = "MERGE updates existing rows matching the target primary key (or Key Columns override) and inserts rows whose key does not yet exist.";
    } else {
        els.updateOpHint.textContent = "DELETE removes rows from the target datasource whose primary key matches the values from the source datasource (single-column source auto-matches single-PK target).";
    }
}

async function fetchSchemaForDatasourceTable(dsId, tableName) {
    if (!dsId || !tableName) return null;
    const lower = dsId.toLowerCase();
    let url = null;
    if (lower === "site:system" || lower === "cell:system") url = `/api/v1/system/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower === "forms") url = `/api/v1/forms/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("form:")) url = `/api/v1/forms/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower === "reports") url = `/api/v1/reports/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("report:")) url = `/api/v1/reports/${encodeURIComponent(dsId.slice(7))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower === "applications") url = `/api/v1/applications/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("app:")) url = `/api/v1/applications/${encodeURIComponent(dsId.slice(4))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower === "views") url = `/api/v1/views/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("rest:")) url = `/api/v1/rest/${encodeURIComponent(dsId.slice(5))}/resources/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("ds:")) url = `/api/v1/ds/${encodeURIComponent(dsId.slice(3))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("prog:")) url = `/api/v1/programmatic/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("file:")) url = `/api/v1/files/${encodeURIComponent(dsId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    else if (lower.startsWith("git:")) url = `/api/v1/logic/repos/${encodeURIComponent(dsId.slice(4))}/tables/${encodeURIComponent(tableName)}/schema`;
    else url = `/api/v1/datasources/${encodeURIComponent(dsId)}/tables/${encodeURIComponent(tableName)}/schema`;
    const res = await apiJson(url, { isMutation: false, skipDisconnectModal: true });
    return res.ok ? res.data : null;
}

function populateDatalist(datalistEl, columns) {
    if (!datalistEl) return;
    datalistEl.innerHTML = "";
    for (const c of columns || []) {
        const opt = document.createElement("option");
        opt.value = c.name;
        datalistEl.appendChild(opt);
    }
}

async function refreshSourceSchemaStrip() {
    if (!els.updateSourceSchemaStrip) return;
    const dsId = els.updateSourceDs?.value || "";
    const tbl = els.updateSourceTable?.value || "";
    if (!dsId || !tbl) {
        els.updateSourceSchemaStrip.innerHTML = "";
        populateDatalist(els.updateSourceColsDatalist, []);
        return;
    }
    const meta = await fetchSchemaForDatasourceTable(dsId, tbl);
    if (!meta) {
        els.updateSourceSchemaStrip.textContent = "Could not inspect source schema.";
        populateDatalist(els.updateSourceColsDatalist, []);
        return;
    }
    populateDatalist(els.updateSourceColsDatalist, meta.columns || []);
    const pks = new Set((meta.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
    const parts = (meta.columns || []).map(c => {
        const isPk = pks.has(String(c.name).toLowerCase());
        return `<span class="table-chip${isPk ? " is-pk" : ""}">${escapeHtml(c.name)}${isPk ? " (PK)" : ""}${c.datasheetType ? ` · ${escapeHtml(c.datasheetType)}` : ""}</span>`;
    });
    els.updateSourceSchemaStrip.innerHTML = parts.join("");
}

function collectInheritedViewParams(dsId, tableName) {
    if (String(dsId || "").toLowerCase() !== "views" || !tableName) {
        return [];
    }
    const views = state.siteInfo?.derivedDatasources || [];
    const seen = new Set();
    const visited = new Set();
    const out = [];
    const visit = (vName, boundLower) => {
        const key = String(vName || "").trim().toLowerCase();
        if (!key || visited.has(key)) return;
        visited.add(key);
        const v = views.find(d => String(d.id || "").toLowerCase() === key);
        if (!v) return;
        for (const p of v.parameters || []) {
            const pKey = String(p.name || "").toLowerCase();
            if (pKey && !boundLower.has(pKey) && !seen.has(pKey)) {
                seen.add(pKey);
                out.push(p);
            }
        }
        for (const inp of v.inputs || []) {
            if (String(inp.datasourceId || "").toLowerCase() !== "views") continue;
            const childBound = new Set(boundLower);
            for (const k of Object.keys(inp.queryParams || {})) {
                const clean = k.trim().toLowerCase();
                childBound.add(clean);
                if (clean.startsWith("param.")) childBound.add(clean.slice("param.".length));
            }
            visit(inp.tableName, childBound);
        }
    };
    visit(tableName, new Set());
    return out;
}

function addUpdateSourceParamRow(name = "", value = "", placeholder = "Default value (blank = prompt at runtime)") {
    if (!els.updateSourceParamsList) return;
    const row = document.createElement("div");
    row.className = "update-mapping-row";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "update-src-param-name";
    nameInput.placeholder = "param_name";
    nameInput.value = name;

    const eq = document.createElement("span");
    eq.textContent = "=";

    const valInput = document.createElement("input");
    valInput.type = "text";
    valInput.className = "update-src-param-val";
    valInput.placeholder = placeholder;
    valInput.value = value;

    const rmBtn = document.createElement("button");
    rmBtn.type = "button";
    rmBtn.className = "btn-danger-mini";
    rmBtn.textContent = "×";
    rmBtn.addEventListener("click", () => row.remove());

    row.append(nameInput, eq, valInput, rmBtn);
    els.updateSourceParamsList.appendChild(row);
}

function refreshSourceParamsUi(existingBindings = null) {
    if (!els.updateSourceParamsWrap || !els.updateSourceParamsList) return;
    const dsId = els.updateSourceDs?.value || "";
    const tbl = els.updateSourceTable?.value || "";
    const isView = String(dsId).toLowerCase() === "views";
    const inherited = collectInheritedViewParams(dsId, tbl);
    const bindings = existingBindings != null ? existingBindings : readUpdateSourceParams();
    const hasBindings = Object.keys(bindings).length > 0;
    els.updateSourceParamsWrap.classList.toggle("hidden", !isView && inherited.length === 0 && !hasBindings);

    if (!isView && inherited.length === 0 && !hasBindings) {
        els.updateSourceParamsList.innerHTML = "";
        return;
    }

    els.updateSourceParamsList.innerHTML = "";
    const added = new Set();
    for (const p of inherited) {
        const lower = String(p.name || "").toLowerCase();
        added.add(lower);
        const boundKey = Object.keys(bindings).find(k => k.toLowerCase() === lower);
        const val = boundKey ? bindings[boundKey] : "";
        const hint = p.defaultValue != null && String(p.defaultValue) !== ""
            ? `View default: ${p.defaultValue}`
            : `${p.type || "STRING"}${p.required === false ? " (optional)" : " (required)"}`;
        addUpdateSourceParamRow(p.name, val, hint);
    }
    for (const [k, v] of Object.entries(bindings)) {
        if (!added.has(k.toLowerCase())) {
            addUpdateSourceParamRow(k, v);
        }
    }
}

function readUpdateSourceParams() {
    const out = {};
    if (!els.updateSourceParamsList) return out;
    for (const row of els.updateSourceParamsList.querySelectorAll(".update-mapping-row")) {
        let name = (row.querySelector(".update-src-param-name")?.value || "").trim();
        if (name.startsWith(":")) name = name.slice(1).trim();
        if (name.startsWith("param.")) name = name.slice("param.".length).trim();
        const val = (row.querySelector(".update-src-param-val")?.value || "").trim();
        if (name && val !== "") {
            out[name] = val;
        }
    }
    return out;
}

async function populateSourceTables(preferredTable = null, existingBindings = null) {
    if (!els.updateSourceDs || !els.updateSourceTable) return;
    const dsId = els.updateSourceDs.value;
    const candidates = listAllSourceDatasources();
    const entry = candidates.find(c => c.id === dsId);
    let tables = entry?.tables || [];
    if (dsId && (!tables || tables.length === 0)) {
        tables = await fetchTablesForDatasource(dsId);
    }
    els.updateSourceTable.innerHTML = "";
    for (const t of tables) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        els.updateSourceTable.appendChild(opt);
    }
    const matchedTable = preferredTable
        ? tables.find(t => t.toLowerCase() === String(preferredTable).toLowerCase())
        : null;
    if (matchedTable) {
        els.updateSourceTable.value = matchedTable;
    }
    refreshSourceParamsUi(existingBindings);
    await refreshSourceSchemaStrip();
}

async function populateUpdateSourceDsSelect(preferredDs = null, preferredTable = null, existingBindings = null) {
    if (!els.updateSourceDs) return;
    const sources = listAllSourceDatasources();
    els.updateSourceDs.innerHTML = "";
    for (const s of sources) {
        const opt = document.createElement("option");
        opt.value = s.id;
        opt.textContent = s.label;
        els.updateSourceDs.appendChild(opt);
    }
    if (preferredDs && sources.some(s => s.id.toLowerCase() === String(preferredDs).toLowerCase())) {
        const match = sources.find(s => s.id.toLowerCase() === String(preferredDs).toLowerCase());
        els.updateSourceDs.value = match.id;
    }
    await populateSourceTables(preferredTable, existingBindings);
}

async function refreshTargetSchemaStrip() {
    if (!els.updateTargetSchemaStrip) return;
    const dsId = els.updateTargetDs?.value || "";
    const tbl = els.updateTargetTable?.value || "";
    if (!dsId || !tbl) {
        els.updateTargetSchemaStrip.innerHTML = "";
        populateDatalist(els.updateTargetColsDatalist, []);
        return;
    }
    const meta = await fetchSchemaForDatasourceTable(dsId, tbl);
    if (!meta) {
        els.updateTargetSchemaStrip.textContent = "Could not inspect target schema.";
        populateDatalist(els.updateTargetColsDatalist, []);
        return;
    }
    populateDatalist(els.updateTargetColsDatalist, meta.columns || []);
    const pks = new Set((meta.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
    const parts = (meta.columns || []).map(c => {
        const isPk = pks.has(String(c.name).toLowerCase());
        return `<span class="table-chip${isPk ? " is-pk" : ""}">${escapeHtml(c.name)}${isPk ? " (PK)" : ""}${c.datasheetType ? ` · ${escapeHtml(c.datasheetType)}` : ""}</span>`;
    });
    if (String(meta.tableType || "").toUpperCase() === "VIEW") {
        parts.unshift(`<span class="ds-badge ro">SQL VIEW (not writeable)</span>`);
    } else if (pks.size === 0 && (els.updateOperation?.value === "MERGE" || els.updateOperation?.value === "DELETE")) {
        parts.unshift(`<span class="ds-badge ro">No PK (MERGE/DELETE unavailable)</span>`);
    }
    els.updateTargetSchemaStrip.innerHTML = parts.join("");
}

async function populateTargetTables(preferredTable = null) {
    if (!els.updateTargetDs || !els.updateTargetTable) return;
    const dsId = els.updateTargetDs.value;
    const op = els.updateOperation?.value || "INSERT";
    const candidates = collectWriteableTargetDatasources(state.siteInfo, op);
    const entry = candidates.find(c => c.id === dsId);
    let tables = entry?.tables || [];
    if (dsId && (!tables || tables.length === 0)) {
        tables = await fetchTablesForDatasource(dsId);
    }
    els.updateTargetTable.innerHTML = "";
    for (const t of tables) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        els.updateTargetTable.appendChild(opt);
    }
    const matchedTable = preferredTable
        ? tables.find(t => t.toLowerCase() === String(preferredTable).toLowerCase())
        : null;
    if (matchedTable) {
        els.updateTargetTable.value = matchedTable;
    }
    await refreshTargetSchemaStrip();
}

async function populateUpdateTargetDsSelect(preferredDs = null, preferredTable = null) {
    if (!els.updateTargetDs) return;
    const op = els.updateOperation?.value || "INSERT";
    const prevDs = preferredDs || els.updateTargetDs.value;
    const prevTable = preferredTable || els.updateTargetTable?.value;
    const targets = collectWriteableTargetDatasources(state.siteInfo, op);
    els.updateTargetDs.innerHTML = "";
    for (const t of targets) {
        const opt = document.createElement("option");
        opt.value = t.id;
        opt.textContent = t.label;
        els.updateTargetDs.appendChild(opt);
    }
    if (prevDs && targets.some(t => t.id.toLowerCase() === String(prevDs).toLowerCase())) {
        const match = targets.find(t => t.id.toLowerCase() === String(prevDs).toLowerCase());
        els.updateTargetDs.value = match.id;
    }
    await populateTargetTables(prevTable);
}

function addUpdateMappingRow(inputCol = "", targetCol = "") {
    if (!els.updateMappingsList) return;
    const row = document.createElement("div");
    row.className = "update-mapping-row";

    const inInput = document.createElement("input");
    inInput.type = "text";
    inInput.className = "update-map-in";
    inInput.placeholder = "Source column";
    inInput.setAttribute("list", "update-source-cols-datalist");
    inInput.value = inputCol;

    const arrow = document.createElement("span");
    arrow.textContent = "→";

    const outInput = document.createElement("input");
    outInput.type = "text";
    outInput.className = "update-map-out";
    outInput.placeholder = "Target column";
    outInput.setAttribute("list", "update-target-cols-datalist");
    outInput.value = targetCol;

    const rmBtn = document.createElement("button");
    rmBtn.type = "button";
    rmBtn.className = "btn-danger-mini";
    rmBtn.textContent = "×";
    rmBtn.addEventListener("click", () => row.remove());

    row.append(inInput, arrow, outInput, rmBtn);
    els.updateMappingsList.appendChild(row);
}

function readUpdateMappings() {
    const out = {};
    if (!els.updateMappingsList) return out;
    for (const row of els.updateMappingsList.querySelectorAll(".update-mapping-row")) {
        const src = (row.querySelector(".update-map-in")?.value || "").trim();
        const dst = (row.querySelector(".update-map-out")?.value || "").trim();
        if (src && dst) {
            out[src] = dst;
        }
    }
    return out;
}

function collectUpdatePayload() {
    const keyColumns = (els.updateKeyColumns?.value || "")
        .split(",")
        .map(s => s.trim())
        .filter(Boolean);
    return {
        id: (els.updateId?.value || "").trim(),
        operation: els.updateOperation?.value || "INSERT",
        sourceDatasourceId: els.updateSourceDs?.value || "",
        sourceTableName: els.updateSourceTable?.value || "",
        sourceParams: readUpdateSourceParams(),
        targetDatasourceId: els.updateTargetDs?.value || "",
        targetTableName: els.updateTargetTable?.value || "",
        columnMappings: readUpdateMappings(),
        keyColumns,
        continueOnError: Boolean(els.updateContinueOnError?.checked),
        group: (els.updateGroup?.value || "").trim() || null,
        description: (els.updateDescription?.value || "").trim() || null
    };
}

export function renderUpdateExecutionResult(result, targetEl = els.updateResultSection) {
    if (!targetEl || !result) return;
    targetEl.classList.remove("hidden");
    const isDryRun = Boolean(result.dryRun);
    const title = isDryRun
        ? "Dry-Run Preview Result (No Rows Modified)"
        : (result.rolledBack ? "Execution Rolled Back" : "Execution Result");
    const metrics = [
        ["Input Rows", result.inputRowCount ?? 0],
        ["Inserted", result.insertedCount ?? 0],
        ["Updated", result.updatedCount ?? 0],
        ["Deleted", result.deletedCount ?? 0],
        ["Unchanged", result.unchangedCount ?? 0],
        ["Unmatched", result.unmatchedCount ?? 0],
        ["Rejected", result.rejectedCount ?? 0],
        ["Errors", result.errorCount ?? 0]
    ];
    const metricsHtml = metrics.map(([label, val]) => `
        <div class="update-metric-card">
            <span class="update-metric-label">${escapeHtml(label)}</span>
            <span class="update-metric-value">${escapeHtml(String(val))}</span>
        </div>
    `).join("");

    const warningsHtml = (result.warnings || []).length > 0
        ? `<div class="inline-status warn">${result.warnings.map(w => `<div>${escapeHtml(w)}</div>`).join("")}</div>`
        : "";

    const tableHtml = renderUpdateOutcomesGridHtml(result);
    const formattedJson = JSON.stringify(result, null, 2);

    const matchedInfo = [
        (result.matchedColumns || []).length > 0 ? `Matched columns: ${result.matchedColumns.join(", ")}` : "",
        (result.ignoredColumns || []).length > 0 ? `Ignored input columns: ${result.ignoredColumns.join(", ")}` : "",
        `Duration: ${result.durationMs ?? 0} ms`
    ].filter(Boolean).join(" · ");

    targetEl.innerHTML = `
        <div class="subpanel">
            <div class="nav-section-header update-result-header">
                <span class="ds-section-label">${escapeHtml(title)}</span>
                <div class="update-result-controls">
                    <span class="form-hint">${escapeHtml(matchedInfo)}</span>
                    <div class="mode-toggle" role="group" aria-label="Result view mode">
                        <button type="button" class="mode-btn active" data-update-result-mode="grid" aria-pressed="true">Grid</button>
                        <button type="button" class="mode-btn" data-update-result-mode="json" aria-pressed="false">JSON</button>
                    </div>
                    <button type="button" class="btn-mini" data-update-result-copy>Copy JSON</button>
                </div>
            </div>
            <div class="update-metrics-grid">${metricsHtml}</div>
            ${warningsHtml}
            <div class="update-result-grid-pane" data-update-result-pane="grid">${tableHtml}</div>
            <pre class="update-result-json-pre hidden" data-update-result-pane="json">${escapeHtml(formattedJson)}</pre>
        </div>
    `;

    const modeButtons = targetEl.querySelectorAll("[data-update-result-mode]");
    const gridPane = targetEl.querySelector('[data-update-result-pane="grid"]');
    const jsonPane = targetEl.querySelector('[data-update-result-pane="json"]');
    for (const btn of modeButtons) {
        btn.addEventListener("click", () => {
            const mode = btn.dataset.updateResultMode;
            for (const b of modeButtons) {
                const isActive = b.dataset.updateResultMode === mode;
                b.classList.toggle("active", isActive);
                b.setAttribute("aria-pressed", isActive ? "true" : "false");
            }
            gridPane?.classList.toggle("hidden", mode !== "grid");
            jsonPane?.classList.toggle("hidden", mode !== "json");
        });
    }

    const copyBtn = targetEl.querySelector("[data-update-result-copy]");
    if (copyBtn) {
        copyBtn.addEventListener("click", async () => {
            const copied = await copyText(formattedJson);
            if (!copied) return;
            const prev = copyBtn.textContent;
            copyBtn.textContent = "Copied";
            window.setTimeout(() => {
                if (copyBtn.isConnected) {
                    copyBtn.textContent = prev;
                }
            }, 1500);
        });
    }
}

function renderUpdateParamsBar(updateSummary) {
    const params = getEffectiveUpdateParameters(updateSummary);
    if (!els.paramsBar) return;
    if (params.length === 0) {
        els.paramsBar.classList.add("hidden");
        els.paramsBar.innerHTML = "";
        return;
    }
    const id = updateSummary.id;
    const vals = getEffectiveUpdateParamValues(id, params);
    if (!state.updateParamValues[id]) {
        state.updateParamValues[id] = { ...vals };
    }
    els.paramsBar.classList.remove("hidden");
    els.paramsBar.innerHTML = "";

    const barLabel = document.createElement("span");
    barLabel.className = "params-bar-label";
    barLabel.textContent = "Update Params:";
    els.paramsBar.appendChild(barLabel);

    for (const p of params) {
        const wrap = document.createElement("div");
        wrap.className = "param-field";
        const label = document.createElement("label");
        label.textContent = `${p.label || p.name}:`;
        const input = document.createElement("input");
        input.dataset.updateParam = p.name;
        input.value = vals[p.name] ?? "";
        input.placeholder = p.description || p.type || p.name;
        input.addEventListener("input", () => {
            if (!state.updateParamValues[id]) state.updateParamValues[id] = {};
            state.updateParamValues[id][p.name] = input.value;
        });
        input.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                void executeActiveUpdate({ dryRun: true });
            }
        });
        wrap.append(label, input);
        els.paramsBar.appendChild(wrap);
    }

    const previewBtn = document.createElement("button");
    previewBtn.type = "button";
    previewBtn.id = "update-params-bar-preview-btn";
    previewBtn.className = "btn btn-secondary";
    previewBtn.textContent = "Dry-Run Preview";
    previewBtn.addEventListener("click", () => void executeActiveUpdate({ dryRun: true }));
    els.paramsBar.appendChild(previewBtn);

    const runBtn = document.createElement("button");
    runBtn.type = "button";
    runBtn.id = "update-params-bar-run-btn";
    runBtn.className = "btn btn-primary";
    runBtn.textContent = "Run Update";
    runBtn.addEventListener("click", () => void executeActiveUpdate({ dryRun: false }));
    els.paramsBar.appendChild(runBtn);
}

function buildSourceUri(siteId, updateMeta) {
    const srcDs = updateMeta?.sourceDatasourceId || "";
    const srcTable = updateMeta?.sourceTableName || "";
    if (!siteId || !srcDs || !srcTable) return null;
    const base = `ds://${siteId}/datasheets/${encodeURIComponent(getCurrentDatasheetId())}/${srcDs}/${srcTable}`;
    if (String(srcDs).toLowerCase() !== "views") return base;
    const qs = new URLSearchParams();
    const merged = { ...(updateMeta.sourceParams || {}), ...(state.updateParamValues[updateMeta.id] || {}) };
    for (const [k, v] of Object.entries(merged)) {
        if (v !== undefined && v !== null && String(v).trim() !== "") {
            qs.set(k, String(v).trim());
        }
    }
    const query = qs.toString();
    return query ? `${base}?${query}` : base;
}

export function renderUpdateDetailView(updateSummary) {
    if (!updateSummary || !els.updateDetailView) return;
    const siteId = state.siteInfo?.siteId || "local";
    const uri = updateSummary.uri || `ds://${siteId}/datasheets/${encodeURIComponent(getCurrentDatasheetId())}/updates/${updateSummary.id}`;
    els.gridTitle.textContent = `Update: ${updateSummary.id}`;
    if (els.updateDetailName) els.updateDetailName.textContent = updateSummary.id;
    if (els.updateDetailDesc) {
        els.updateDetailDesc.textContent = updateSummary.description || "";
        els.updateDetailDesc.classList.toggle("hidden", !updateSummary.description);
    }
    if (els.updateDetailDot) {
        const status = String(updateSummary.lastStatus || "").toUpperCase();
        els.updateDetailDot.className = `status-dot ${status === "ROLLED_BACK" || status === "FAILED" ? "off" : "on"}`;
    }
    if (els.updateDetailBadges) {
        const op = String(updateSummary.operation || "INSERT").toUpperCase();
        const opCls = op === "DELETE" ? "ro" : (op === "MERGE" ? "" : "ok");
        const badges = [`<span class="ds-badge ${opCls}">${escapeHtml(op)}</span>`];
        if (updateSummary.group) {
            badges.push(`<span class="ds-badge" title="Group: ${escapeHtml(updateSummary.group)}">${escapeHtml(updateSummary.group)}</span>`);
        }
        if ((updateSummary.parameters || []).length > 0) {
            badges.push(`<span class="ds-badge">PARAM</span>`);
        }
        if (updateSummary.lastStatus) {
            const st = String(updateSummary.lastStatus).toUpperCase();
            badges.push(`<span class="ds-badge ${st === "OK" ? "ok" : "ro"}">${escapeHtml(st)}</span>`);
        }
        els.updateDetailBadges.innerHTML = badges.join("");
    }
    if (els.updateDetailUri) els.updateDetailUri.textContent = uri;
    if (els.updateDetailOp) els.updateDetailOp.textContent = updateSummary.operation || "INSERT";

    if (els.updateDetailSource) {
        const srcDs = updateSummary.sourceDatasourceId || "";
        const srcTable = updateSummary.sourceTableName || "";
        const srcUri = buildSourceUri(siteId, updateSummary);
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "table-chip";
        btn.textContent = `${srcDs}/${srcTable}`;
        btn.title = srcUri ? `Open ${srcUri}` : "";
        btn.addEventListener("click", () => {
            if (srcUri) {
                void appActions.navigateToDsUri?.(srcUri);
            }
        });
        els.updateDetailSource.innerHTML = "";
        els.updateDetailSource.appendChild(btn);
    }

    if (els.updateDetailTarget) {
        const targetDs = updateSummary.targetDatasourceId || "";
        const targetTable = updateSummary.targetTableName || "";
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "table-chip";
        btn.textContent = `${targetDs}/${targetTable}`;
        const targetUri = `ds://${siteId}/datasheets/${encodeURIComponent(getCurrentDatasheetId())}/${targetDs}/${targetTable}`;
        btn.title = `Open ${targetUri}`;
        btn.addEventListener("click", () => {
            if (targetDs && targetTable) {
                void appActions.navigateToDsUri?.(targetUri);
            }
        });
        els.updateDetailTarget.innerHTML = "";
        els.updateDetailTarget.appendChild(btn);
    }

    if (els.updateDetailPolicy) {
        els.updateDetailPolicy.textContent = updateSummary.continueOnError
            ? "Continue on row error"
            : "Atomic rollback on error (SQL)";
    }
    if (els.updateDetailLastRun) {
        if (updateSummary.lastExecutedAt) {
            const s = updateSummary.lastSummary;
            const summaryStr = s
                ? ` · +${s.insertedCount || 0} / ~${s.updatedCount || 0} / -${s.deletedCount || 0}${s.rolledBack ? " (ROLLED BACK)" : ""}`
                : "";
            els.updateDetailLastRun.textContent = `${updateSummary.lastExecutedAt}${summaryStr}`;
        } else {
            els.updateDetailLastRun.textContent = "Never executed";
        }
    }
    if (els.updateDetailSourceParamsWrap && els.updateDetailSourceParams) {
        const spEntries = Object.entries(updateSummary.sourceParams || {});
        els.updateDetailSourceParamsWrap.classList.toggle("hidden", spEntries.length === 0);
        if (spEntries.length > 0) {
            els.updateDetailSourceParams.innerHTML = spEntries
                .map(([k, v]) => `<span class="table-chip">${escapeHtml(k)} = ${escapeHtml(String(v))}</span>`)
                .join("");
        }
    }
    if (els.updateDetailMappingsWrap && els.updateDetailMappings) {
        const mappings = updateSummary.columnMappings || {};
        const mapEntries = Object.entries(mappings);
        const keyCols = updateSummary.keyColumns || [];
        const hasAny = mapEntries.length > 0 || keyCols.length > 0;
        els.updateDetailMappingsWrap.classList.toggle("hidden", !hasAny);
        if (hasAny) {
            const chips = [
                ...keyCols.map(k => `<span class="table-chip is-pk">Key: ${escapeHtml(k)}</span>`),
                ...mapEntries.map(([src, dst]) => `<span class="table-chip">${escapeHtml(src)} → ${escapeHtml(dst)}</span>`)
            ];
            els.updateDetailMappings.innerHTML = chips.join("");
        }
    }

    renderUpdateParamsBar(updateSummary);

    const lastResult = state.lastUpdateResults[updateSummary.id];
    if (lastResult) {
        renderUpdateExecutionResult(lastResult, els.updateResultSection);
    } else if (els.updateResultSection) {
        els.updateResultSection.classList.add("hidden");
        els.updateResultSection.innerHTML = "";
    }
}

export async function openUpdateView(updateSummary, options = {}) {
    if (!updateSummary) return false;
    closeAllWorkspacePanels();
    saveCurrentViewState();
    clearBanner();

    if (options.queryParams && typeof options.queryParams === "object") {
        const next = { ...(state.updateParamValues[updateSummary.id] || {}) };
        for (const [k, v] of Object.entries(options.queryParams)) {
            const cleanKey = k.startsWith("param.") ? k.slice("param.".length) : k;
            if (cleanKey) next[cleanKey] = String(v);
        }
        state.updateParamValues[updateSummary.id] = next;
    }

    state.activeView = {
        kind: "update",
        id: updateSummary.id,
        table: updateSummary.id,
        meta: updateSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    els.pluginStrip?.classList.add("hidden");
    appActions.highlightActiveNav?.(options.revealNav !== false);
    updateContextualControls();
    updateActiveSubtitle();
    renderUpdateDetailView(updateSummary);
    recordLastDisplayedView();
    appActions.syncLocationBar?.({ recordHistory: !options.skipHistory });
    return true;
}

export async function executeActiveUpdate(options = {}) {
    if (state.activeView?.kind !== "update") return null;
    const meta = (state.siteInfo?.updates || []).find(
        u => String(u.id).toLowerCase() === String(state.activeView.id).toLowerCase()
    ) || state.activeView.meta;
    if (!meta) return null;

    const dryRun = Boolean(options.dryRun);
    const params = getEffectiveUpdateParameters(meta);
    const vals = options.paramValuesOverride
        ? { ...options.paramValuesOverride }
        : getEffectiveUpdateParamValues(meta.id, params);

    if (!options.paramValuesOverride && params.length > 0 && !hasAllRequiredUpdateParams(params, vals)) {
        openViewParamsModal(meta, {
            mode: dryRun ? "update-preview" : "update",
            paramStore: state.updateParamValues,
            title: `${dryRun ? "Preview" : "Run"} Parameters · Update ${meta.id}`,
            footerHint: `Fill in the parameter values to ${dryRun ? "preview" : "run"} this Update.`,
            submitLabel: dryRun ? "Run Dry-Run Preview" : "Run Update",
            onConfirm: async (entered) => {
                renderUpdateParamsBar(meta);
                await executeActiveUpdate({ dryRun, paramValuesOverride: entered });
            }
        });
        return null;
    }

    if (!dryRun) {
        const paramNote = params.length > 0
            ? `\nParameters: ${params.map(p => `${p.name}=${vals[p.name] ?? ""}`).join(", ")}`
            : "";
        const ok = confirmDestructiveAction(
            `Run ${meta.operation} Update '${meta.id}' (${meta.sourceDatasourceId}/${meta.sourceTableName} → ${meta.targetDatasourceId}/${meta.targetTableName})?${paramNote}`
        );
        if (!ok) return null;
    }

    const endpoint = dryRun
        ? `/api/v1/updates/${encodeURIComponent(meta.id)}/preview`
        : `/api/v1/updates/${encodeURIComponent(meta.id)}/execute`;
    const res = await apiJson(endpoint, {
        method: "POST",
        body: JSON.stringify({ paramValues: vals, dryRun }),
        isMutation: !dryRun,
        actionLabel: `${dryRun ? "Preview" : "Execute"} update ${meta.id}`
    });

    if (res.status === 400 && res.data?.code === "MISSING_UPDATE_PARAMETERS") {
        openViewParamsModal(meta, {
            mode: dryRun ? "update-preview" : "update",
            paramStore: state.updateParamValues,
            title: `${dryRun ? "Preview" : "Run"} Parameters · Update ${meta.id}`,
            footerHint: `Fill in the parameter values to ${dryRun ? "preview" : "run"} this Update.`,
            submitLabel: dryRun ? "Run Dry-Run Preview" : "Run Update",
            onConfirm: async (entered) => {
                renderUpdateParamsBar(meta);
                await executeActiveUpdate({ dryRun, paramValuesOverride: entered });
            }
        });
        return null;
    }

    if (res.data && typeof res.data.inputRowCount === "number") {
        state.lastUpdateResults[meta.id] = res.data;
        renderUpdateExecutionResult(res.data, els.updateResultSection);
        if (!res.ok) {
            showBanner("error", res.data.rolledBack
                ? `Update '${meta.id}' rolled back due to row rejection/error.`
                : `Update '${meta.id}' completed with errors.`);
        } else if (dryRun) {
            showBanner("ok", `Dry-run preview complete for '${meta.id}': ${res.data.inputRowCount} input row(s).`);
        } else if ((res.data.rejectedCount || 0) > 0 || (res.data.errorCount || 0) > 0) {
            const failCount = (res.data.rejectedCount || 0) + (res.data.errorCount || 0);
            showBanner("error", `Update '${meta.id}' partially applied: +${res.data.insertedCount} / ~${res.data.updatedCount} / -${res.data.deletedCount} (${failCount} rejected/failed).`);
        } else {
            showBanner("ok", `Update '${meta.id}' executed: +${res.data.insertedCount} / ~${res.data.updatedCount} / -${res.data.deletedCount}.`);
        }
        if (!dryRun) {
            await loadSiteInfo({ autoOpenDefault: false });
        }
        return res.data;
    }

    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, `Failed to ${dryRun ? "preview" : "execute"} update '${meta.id}'.`));
    }
    return null;
}

export async function openCreateUpdateModal() {
    setUpdateError("");
    state.updateEditingId = null;
    if (els.updateModalTitle) els.updateModalTitle.textContent = "Create Update";
    if (els.updateSubmit) els.updateSubmit.textContent = "Create Update";
    if (els.updateDeleteBtn) els.updateDeleteBtn.classList.add("hidden");
    if (els.updateRenameWrap) els.updateRenameWrap.classList.add("hidden");
    if (els.updateId) {
        els.updateId.value = "";
        els.updateId.disabled = false;
    }
    if (els.updateOperation) els.updateOperation.value = "INSERT";
    if (els.updateDescription) els.updateDescription.value = "";
    if (els.updateGroup) els.updateGroup.value = "";
    populateGroupDatalist(els.updatesGroupDatalist, state.siteInfo?.updates || []);
    if (els.updateKeyColumns) els.updateKeyColumns.value = "";
    if (els.updateContinueOnError) els.updateContinueOnError.checked = false;
    if (els.updatePreviewBox) {
        els.updatePreviewBox.classList.add("hidden");
        els.updatePreviewBox.innerHTML = "";
    }
    if (els.updateMappingsList) els.updateMappingsList.innerHTML = "";
    if (els.updateSourceParamsList) els.updateSourceParamsList.innerHTML = "";
    await populateUpdateSourceDsSelect(null, null, {});
    await populateUpdateTargetDsSelect(null, null);
    syncUpdateOpHint();
    openWorkspacePanel(els.updateModal);
}

export async function openEditUpdateModal(updateSummary) {
    if (!updateSummary) return;
    setUpdateError("");
    state.updateEditingId = updateSummary.id;
    if (els.updateModalTitle) els.updateModalTitle.textContent = `Edit Update · ${updateSummary.id}`;
    if (els.updateSubmit) els.updateSubmit.textContent = "Save Changes";
    if (els.updateDeleteBtn) els.updateDeleteBtn.classList.remove("hidden");
    if (els.updateRenameWrap) els.updateRenameWrap.classList.remove("hidden");
    if (els.updateRenameInput) els.updateRenameInput.value = updateSummary.id;
    if (els.updateId) {
        els.updateId.value = updateSummary.id;
        els.updateId.disabled = true;
    }
    if (els.updateOperation) els.updateOperation.value = updateSummary.operation || "INSERT";
    if (els.updateDescription) els.updateDescription.value = updateSummary.description || "";
    if (els.updateGroup) els.updateGroup.value = updateSummary.group || "";
    populateGroupDatalist(els.updatesGroupDatalist, state.siteInfo?.updates || []);
    if (els.updateKeyColumns) els.updateKeyColumns.value = (updateSummary.keyColumns || []).join(", ");
    if (els.updateContinueOnError) els.updateContinueOnError.checked = Boolean(updateSummary.continueOnError);
    if (els.updatePreviewBox) {
        els.updatePreviewBox.classList.add("hidden");
        els.updatePreviewBox.innerHTML = "";
    }
    if (els.updateMappingsList) els.updateMappingsList.innerHTML = "";

    await populateUpdateSourceDsSelect(
        updateSummary.sourceDatasourceId,
        updateSummary.sourceTableName,
        updateSummary.sourceParams || {});
    await populateUpdateTargetDsSelect(updateSummary.targetDatasourceId, updateSummary.targetTableName);
    for (const [src, dst] of Object.entries(updateSummary.columnMappings || {})) {
        addUpdateMappingRow(src, dst);
    }
    syncUpdateOpHint();
    openWorkspacePanel(els.updateModal);
}

async function previewDraftUpdate(paramValuesOverride = null) {
    setUpdateError("");
    const payload = collectUpdatePayload();
    if (!payload.id) payload.id = "draft-update";
    const inherited = collectInheritedViewParams(payload.sourceDatasourceId, payload.sourceTableName)
        .map(p => {
            const bound = payload.sourceParams?.[p.name];
            return bound ? { ...p, defaultValue: bound } : p;
        });
    if (!paramValuesOverride && inherited.length > 0 && !hasAllRequiredUpdateParams(inherited, payload.sourceParams)) {
        openViewParamsModal({ id: payload.id, parameters: inherited, description: payload.description }, {
            mode: "update-preview",
            paramStore: state.updateParamValues,
            title: "Preview Parameters · Draft Update",
            footerHint: "Fill in parameter values to dry-run preview this Update.",
            submitLabel: "Preview Update",
            onConfirm: async (vals) => {
                await previewDraftUpdate(vals);
            }
        });
        return;
    }
    const body = { ...payload, paramValues: paramValuesOverride || {} };
    const res = await apiJson("/api/v1/updates/preview", {
        method: "POST",
        body: JSON.stringify(body),
        isMutation: false
    });
    if (!res.ok) {
        setUpdateError(formatApiErrorMessage(res.data, "Dry-run preview failed."));
        return;
    }
    if (els.updatePreviewBox) {
        renderUpdateExecutionResult(res.data, els.updatePreviewBox);
    }
}

async function submitUpdate() {
    setUpdateError("");
    const payload = collectUpdatePayload();
    if (!payload.id) {
        setUpdateError("Update name is required.");
        els.updateId?.focus();
        return;
    }
    const editingId = state.updateEditingId;
    const url = editingId
        ? `/api/v1/updates/${encodeURIComponent(editingId)}`
        : "/api/v1/updates";
    const res = await apiJson(url, {
        method: editingId ? "PUT" : "POST",
        body: JSON.stringify(payload),
        isMutation: true,
        actionLabel: editingId ? `Save update ${editingId}` : `Create update ${payload.id}`
    });
    if (!res.ok) {
        setUpdateError(formatApiErrorMessage(res.data, "Could not save Update."));
        return;
    }
    closeWorkspacePanel(els.updateModal);
    await loadSiteInfo({ autoOpenDefault: false });
    const saved = (state.siteInfo?.updates || []).find(
        u => String(u.id).toLowerCase() === String(res.data.id || payload.id).toLowerCase()
    ) || res.data;
    await openUpdateView(saved);
    showBanner("ok", `${editingId ? "Updated" : "Created"} Update '${saved.id}'.`);
}

async function renameUpdate() {
    const editingId = state.updateEditingId;
    if (!editingId) return;
    const newId = (els.updateRenameInput?.value || "").trim();
    if (!newId || newId === editingId) return;
    setUpdateError("");
    await runWithRenameLiveGuard(async () => {
        const res = await apiJson(`/api/v1/updates/${encodeURIComponent(editingId)}/rename`, {
            method: "POST",
            body: JSON.stringify({ newId }),
            isMutation: true,
            actionLabel: `Rename update ${editingId}`
        });
        if (!res.ok) {
            setUpdateError(formatApiErrorMessage(res.data, "Could not rename Update."));
            return;
        }
        const finalId = res.data.bareNewId || newId;
        state.updateEditingId = finalId;
        if (state.updateParamValues[editingId]) {
            state.updateParamValues[finalId] = state.updateParamValues[editingId];
            delete state.updateParamValues[editingId];
        }
        if (state.lastUpdateResults[editingId]) {
            state.lastUpdateResults[finalId] = state.lastUpdateResults[editingId];
            delete state.lastUpdateResults[editingId];
        }
        await loadSiteInfo({ autoOpenDefault: false });
        const updated = (state.siteInfo?.updates || []).find(u => u.id === finalId);
        if (updated) {
            if (els.updateId) els.updateId.value = finalId;
            if (els.updateModalTitle) els.updateModalTitle.textContent = `Edit Update · ${finalId}`;
            await openUpdateView(updated);
        }
        showBanner("ok", `Renamed Update '${editingId}' to '${finalId}'.`);
    });
}

export async function deleteUpdate(id) {
    if (!id) return false;
    if (!confirmDestructiveAction(`Delete Update '${id}'?`)) return false;
    const res = await apiJson(`/api/v1/updates/${encodeURIComponent(id)}`, {
        method: "DELETE",
        isMutation: true,
        actionLabel: `Delete update ${id}`
    });
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, `Failed to delete Update '${id}'.`));
        return false;
    }
    delete state.updateParamValues[id];
    delete state.lastUpdateResults[id];
    if (!els.updateModal?.classList.contains("hidden") && state.updateEditingId === id) {
        closeWorkspacePanel(els.updateModal);
    }
    if (state.activeView?.kind === "update" && String(state.activeView.id).toLowerCase() === String(id).toLowerCase()) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Deleted Update '${id}'.`);
    return true;
}

export function wireUpdateEvents() {
    els.createUpdateBtn?.addEventListener("click", () => void openCreateUpdateModal());
    els.updateModalClose?.addEventListener("click", () => closeWorkspacePanel(els.updateModal));
    els.updateNewViewBtn?.addEventListener("click", () => void appActions.openCreateDerivedModal?.());
    els.updateOperation?.addEventListener("change", () => {
        syncUpdateOpHint();
        void populateUpdateTargetDsSelect();
    });
    els.updateSourceDs?.addEventListener("change", () => void populateSourceTables(null, {}));
    els.updateSourceTable?.addEventListener("change", () => {
        refreshSourceParamsUi({});
        void refreshSourceSchemaStrip();
    });
    els.updateAddSourceParamBtn?.addEventListener("click", () => addUpdateSourceParamRow("", ""));
    els.updateTargetDs?.addEventListener("change", () => void populateTargetTables(null));
    els.updateTargetTable?.addEventListener("change", () => void refreshTargetSchemaStrip());
    els.updateAddMappingBtn?.addEventListener("click", () => addUpdateMappingRow("", ""));
    els.updatePreviewBtn?.addEventListener("click", () => void previewDraftUpdate());
    els.updateSubmit?.addEventListener("click", () => void submitUpdate());
    els.updateRenameBtn?.addEventListener("click", () => void renameUpdate());
    els.updateDeleteBtn?.addEventListener("click", () => void deleteUpdate(state.updateEditingId));

    els.previewUpdateBtn?.addEventListener("click", () => void executeActiveUpdate({ dryRun: true }));
    els.runUpdateBtn?.addEventListener("click", () => void executeActiveUpdate({ dryRun: false }));
    els.openUpdateSourceBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "update") return;
        const srcUri = buildSourceUri(state.siteInfo?.siteId, state.activeView.meta);
        if (srcUri) {
            void appActions.navigateToDsUri?.(srcUri);
        }
    });
    els.openUpdateTargetBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "update") return;
        const meta = state.activeView.meta;
        if (meta?.targetDatasourceId && meta?.targetTableName && state.siteInfo?.siteId) {
            void appActions.navigateToDsUri?.(`ds://${state.siteInfo.siteId}/datasheets/${encodeURIComponent(getCurrentDatasheetId())}/${meta.targetDatasourceId}/${meta.targetTableName}`);
        }
    });
    els.editUpdateBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "update") return;
        const current = (state.siteInfo?.updates || []).find(
            u => String(u.id).toLowerCase() === String(state.activeView.id).toLowerCase()
        ) || state.activeView.meta;
        if (current) void openEditUpdateModal(current);
    });
    els.deleteUpdateBtn?.addEventListener("click", () => {
        if (state.activeView?.kind === "update") {
            void deleteUpdate(state.activeView.id);
        }
    });
    els.updateDetailCopyBtn?.addEventListener("click", async () => {
        const uri = els.updateDetailUri?.textContent || "";
        if (!uri) return;
        await copyText(uri);
        els.updateDetailCopyBtn.textContent = "Copied";
        window.setTimeout(() => {
            if (els.updateDetailCopyBtn) els.updateDetailCopyBtn.textContent = "Copy";
        }, 1200);
        showBanner("ok", `Copied ${uri}`);
    });
}
