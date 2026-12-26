import { DerivedGraphEditor } from "../derived-graph-editor.js";
import { DerivedQbeEditor } from "../derived-qbe-editor.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    escapeHtml,
    formatApiErrorMessage,
    getActiveDatasourceId,
    migrateDatasourceViewStateKeys,
    showBanner
} from "./utils.js";
import { apiJson, fetchSchemaColumnsForDatasourceTable, fetchTablesForDatasource } from "./api.js";
import { collectAllDatasources } from "../shared/datasource-meta.js";
import {
    extractSqlParamNamesClient,
    getEffectiveViewParamValues,
    getEffectiveViewParameters,
    hasAllRequiredViewParams,
    openDerivedTable,
    openViewParamsModal,
    reloadActiveViewRows
} from "./views-loader.js";
import { clearWorkspaceGrid, loadSiteInfo, populateGroupDatalist } from "./sidebar.js";
import { openSqlTable } from "./views-loader.js";
import { runWithRenameLiveGuard } from "./iam-stream-logic.js";
import { actions as appActions } from "./actions.js";
import { upgradeTextareaToCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let deriveSqlEditor = null;

function ensureDeriveSqlEditor() {
    if (deriveSqlEditor) return deriveSqlEditor;
    if (!els.deriveSql) return null;
    deriveSqlEditor = upgradeTextareaToCodeEditor(els.deriveSql, {
        language: "sql",
        fill: true,
        onChange: () => {
            if (pendingModeSwitch) {
                clearPendingModeSwitch();
                setDeriveModeWarning([]);
            }
        },
        onOpenWorkbench: (ed) => {
            const viewName = (els.deriveId?.value || state.deriveEditingId || "New View").trim();
            void appActions.openCodeBufferInWorkbench?.({
                title: `View SQL · ${viewName}`,
                content: ed.getValue(),
                language: "sql",
                saveLabel: "Apply to View",
                returnPanelEl: els.deriveModal,
                onSave: (nextSql) => {
                    setDeriveSqlValue(nextSql);
                    if (pendingModeSwitch) {
                        clearPendingModeSwitch();
                        setDeriveModeWarning([]);
                    }
                    return true;
                }
            });
        }
    });
    return deriveSqlEditor;
}

function getDeriveSqlValue() {
    const ed = ensureDeriveSqlEditor();
    return ed ? ed.getValue() : (els.deriveSql?.value || "");
}

function setDeriveSqlValue(val) {
    const ed = ensureDeriveSqlEditor();
    if (ed) {
        ed.setValue(String(val ?? ""), { preserveHistory: false });
    } else if (els.deriveSql) {
        els.deriveSql.value = String(val ?? "");
    }
}

export function listAllDatasourcesForDerivation(excludeDerivedId = null) {
    if (state.deriveTarget?.kind === "SQL_VIEW" && state.deriveTarget.datasourceId) {
        const targetId = state.deriveTarget.datasourceId;
        const matched = (state.siteInfo?.datasources || []).find(d => d.id === targetId);
        return [{
            id: targetId,
            label: `${targetId} (SQL${matched?.databaseProduct ? ` · ${matched.databaseProduct}` : ""})`,
            queryable: true
        }];
    }
    return collectAllDatasources(state.siteInfo, {
        includeGit: true,
        includeSystemChildren: true,
        excludeDerivedId
    }).map(d => ({
        id: d.id,
        label: d.label,
        queryable: d.queryable
    }));
}

export function populateDeriveSingleSourceSelect(selectedId = null) {
    if (!els.deriveSourceDs) return;
    const sources = listAllDatasourcesForDerivation(state.deriveEditingId).filter(s => s.queryable);
    els.deriveSourceDs.innerHTML = "";
    for (const s of sources) {
        const opt = document.createElement("option");
        opt.value = s.id;
        opt.textContent = s.label;
        els.deriveSourceDs.appendChild(opt);
    }
    if (selectedId && sources.some(s => s.id === selectedId)) {
        els.deriveSourceDs.value = selectedId;
    }
}

export function syncDeriveKindAndEditableUi() {
    const kind = els.deriveKind?.value || "CROSS_SOURCE_SQL";
    const isSingle = kind === "SQL_QUERY";
    if (els.deriveSingleSourceWrap) els.deriveSingleSourceWrap.classList.toggle("hidden", !isSingle);
    if (els.deriveInputsWrap) els.deriveInputsWrap.classList.toggle("hidden", isSingle);

    const mat = Boolean(els.deriveMaterialized?.checked);
    const ro = Boolean(els.deriveReadonly?.checked);
    const canEdit = mat && !ro;
    if (els.deriveEditable) {
        els.deriveEditable.disabled = !canEdit;
        if (!canEdit) els.deriveEditable.checked = false;
    }
    if (els.deriveEditableWrap) {
        els.deriveEditableWrap.classList.toggle("is-disabled", !canEdit);
    }
}

export function setDeriveError(msg = "") {
    if (!els.deriveError) return;
    if (!msg) {
        els.deriveError.textContent = "";
        els.deriveError.classList.add("hidden");
    } else {
        els.deriveError.textContent = msg;
        els.deriveError.classList.remove("hidden");
    }
}

export async function addDeriveInputRow(defaults = {}) {
    if (!els.deriveInputsList) return;
    const row = document.createElement("div");
    row.className = "derive-input-row";

    const aliasInput = document.createElement("input");
    aliasInput.type = "text";
    aliasInput.className = "derive-in-alias";
    aliasInput.placeholder = "alias";
    aliasInput.value = defaults.alias || "";

    const dsSelect = document.createElement("select");
    dsSelect.className = "derive-in-ds";
    const sources = listAllDatasourcesForDerivation(state.deriveEditingId);
    for (const s of sources) {
        const opt = document.createElement("option");
        opt.value = s.id;
        opt.textContent = s.label;
        dsSelect.appendChild(opt);
    }
    if (defaults.datasourceId && sources.some(s => s.id === defaults.datasourceId)) {
        dsSelect.value = defaults.datasourceId;
    }

    const tableSelect = document.createElement("select");
    tableSelect.className = "derive-in-table";

    const loadTablesForRow = async (preferredTable = null) => {
        const dsId = dsSelect.value;
        let tables = await fetchTablesForDatasource(dsId);
        if (dsId.toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        tableSelect.innerHTML = "";
        for (const t of tables) {
            const opt = document.createElement("option");
            opt.value = t;
            opt.textContent = t;
            tableSelect.appendChild(opt);
        }
        if (preferredTable && tables.includes(preferredTable)) {
            tableSelect.value = preferredTable;
        }
        if (!aliasInput.value.trim() || aliasInput.dataset.autoAlias === aliasInput.value.trim()) {
            const chosen = tableSelect.value || "src";
            const slug = chosen.toLowerCase().replace(/[^a-z0-9_]+/g, "_");
            aliasInput.value = slug;
            aliasInput.dataset.autoAlias = slug;
        }
    };

    dsSelect.addEventListener("change", () => void loadTablesForRow(null));
    tableSelect.addEventListener("change", () => {
        if (!aliasInput.value.trim() || aliasInput.dataset.autoAlias === aliasInput.value.trim()) {
            const slug = (tableSelect.value || "src").toLowerCase().replace(/[^a-z0-9_]+/g, "_");
            aliasInput.value = slug;
            aliasInput.dataset.autoAlias = slug;
        }
    });

    const removeBtn = document.createElement("button");
    removeBtn.type = "button";
    removeBtn.className = "btn-danger-mini";
    removeBtn.textContent = "×";
    removeBtn.title = "Remove input";
    removeBtn.addEventListener("click", () => row.remove());

    row.append(aliasInput, dsSelect, tableSelect, removeBtn);
    els.deriveInputsList.appendChild(row);
    await loadTablesForRow(defaults.tableName || null);
}

const deriveSchemaCache = new Map();

let deriveGraphSyncTimer = null;

let deriveNodePreviewSeq = 0;

let deriveNodePreviewTimer = null;

export async function fetchColumnsForDatasourceTable(datasourceId, tableName) {
    if (!datasourceId || !tableName) return [];
    const key = `${datasourceId}::${tableName}`;
    if (deriveSchemaCache.has(key)) return deriveSchemaCache.get(key);

    const lower = datasourceId.toLowerCase();
    let url = null;
    if (lower === "site:system" || lower === "cell:system") {
        url = `/api/v1/system/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower === "views") {
        url = `/api/v1/views/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("rest:")) {
        url = `/api/v1/rest/${encodeURIComponent(datasourceId.slice(5))}/resources/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("ds:")) {
        url = `/api/v1/ds/${encodeURIComponent(datasourceId.slice(3))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("prog:")) {
        url = `/api/v1/programmatic/${encodeURIComponent(datasourceId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("file:")) {
        url = `/api/v1/files/${encodeURIComponent(datasourceId.slice(5))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else if (lower.startsWith("git:")) {
        url = `/api/v1/logic/repos/${encodeURIComponent(datasourceId.slice(4))}/tables/${encodeURIComponent(tableName)}/schema`;
    } else {
        url = `/api/v1/datasources/${encodeURIComponent(datasourceId)}/tables/${encodeURIComponent(tableName)}/schema`;
    }
    const res = await apiJson(url, { actionLabel: `Inspect schema for ${datasourceId}/${tableName}`, isMutation: false });
    const cols = (res.ok && Array.isArray(res.data?.columns))
        ? res.data.columns.map(c => c.name).filter(Boolean)
        : [];
    if (cols.length > 0) deriveSchemaCache.set(key, cols);
    return cols;
}

let deriveGraphEditor = null;
let deriveQbeEditor = null;

function ensureDerivedEditors() {
    if (!deriveGraphEditor) {
        deriveGraphEditor = new DerivedGraphEditor({
    paletteEl: els.deriveGraphPalette,
    canvasWrapEl: els.deriveGraphCanvasWrap,
    canvasEl: els.deriveGraphCanvas,
    wiresSvgEl: els.deriveGraphWires,
    nodesLayerEl: els.deriveGraphNodes,
    inspectorEl: els.deriveGraphInspector,
    tutorialDEl: els.deriveGraphTutorialD,
    autoLayoutBtn: els.deriveGraphAutoLayoutBtn,
    getDatasources: () => listAllDatasourcesForDerivation(state.deriveEditingId),
    fetchTables: async (dsId) => {
        let tables = await fetchTablesForDatasource(dsId);
        if (String(dsId || "").toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        return tables;
    },
    fetchColumns: fetchColumnsForDatasourceTable,
    fetchColumnMetas: fetchSchemaColumnsForDatasourceTable,
    onChange: () => {
        if (state.deriveMode !== "GRAPH") return;
        if (pendingModeSwitch) {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        }
        deriveGraphEditor.markPreviewsStale();
        window.clearTimeout(deriveGraphSyncTimer);
        deriveGraphSyncTimer = window.setTimeout(() => void refreshDerivedGraphMetadata(), 220);
        if (els.deriveGraphNodePreview && !els.deriveGraphNodePreview.classList.contains("hidden") && deriveGraphEditor.previewNodeId) {
            window.clearTimeout(deriveNodePreviewTimer);
            deriveNodePreviewTimer = window.setTimeout(() => {
                const pid = deriveGraphEditor.previewNodeId;
                const node = pid ? deriveGraphEditor.getSpec().nodes.find(n => n.id === pid) : null;
                if (node && deriveGraphEditor.isNodeConfigured(node)) {
                    void previewDerivedGraphNode(pid);
                }
            }, 350);
        }
    },
    onPreviewNode: (nodeId) => {
        void previewDerivedGraphNode(nodeId);
    },
    onSelectNode: (node) => {
        if (!els.deriveGraphNodePreview || els.deriveGraphNodePreview.classList.contains("hidden")) return;
        if (!node) return;
        if (deriveGraphEditor.isNodeConfigured(node)) {
            void previewDerivedGraphNode(node.id);
        } else {
            const meta = deriveGraphEditor.getNodeMeta(node.op) || { title: node.op, glyph: "?", color: "#64748b" };
            deriveGraphEditor.setPreviewState(node.id, null);
            els.deriveGraphNodePreview.innerHTML = `
                <div class="dgraph-node-preview-header">
                    <div class="dgraph-node-preview-title">
                        <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                        <strong>${escapeHtml(node.label || meta.title)}</strong>
                        <span class="form-hint">(${escapeHtml(node.id)})</span>
                    </div>
                    <div class="dgraph-node-preview-actions">
                        <button type="button" class="btn-mini" data-node-prev-close>Close</button>
                    </div>
                </div>
                <div class="form-hint">Connect upstream inputs or configure this node to preview its results.</div>
            `;
            els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
        }
    }
});
    }
    if (!deriveQbeEditor) {
        deriveQbeEditor = new DerivedQbeEditor({
    rootEl: els.deriveQbeRoot,
    getDatasources: () => listAllDatasourcesForDerivation(state.deriveEditingId),
    fetchTables: async (dsId) => {
        let tables = await fetchTablesForDatasource(dsId);
        if (String(dsId || "").toLowerCase() === "views" && state.deriveEditingId) {
            tables = tables.filter(t => t.toLowerCase() !== state.deriveEditingId.toLowerCase());
        }
        return tables;
    },
    fetchColumns: fetchColumnsForDatasourceTable,
    fetchColumnMetas: fetchSchemaColumnsForDatasourceTable,
    onChange: () => {
        if (pendingModeSwitch) {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        }
    }
});
    }
    return { deriveGraphEditor, deriveQbeEditor };
}

export function extractPreviewColumnsAndRows(previewData) {
    const schemaCols = Array.isArray(previewData?.schema?.columns) ? previewData.schema.columns : [];
    const cols = schemaCols.length > 0
        ? schemaCols.map(c => ({ name: c.name, datasheetType: c.datasheetType || "" }))
        : (previewData?.columns || []).map(c => typeof c === "string"
            ? { name: c, datasheetType: "" }
            : { name: c?.name || "", datasheetType: c?.datasheetType || "" });
    const rows = previewData?.rows || [];
    const total = previewData?.rowCount ?? rows.length;
    return { cols, rows, total };
}

export function renderPreviewTableHtml(cols, rows, maxRows = 5) {
    if (cols.length === 0) {
        return `<div class="form-hint">No columns returned.</div>`;
    }
    const headHtml = cols.map(c =>
        `<th>${escapeHtml(c.name)}${c.datasheetType ? ` <small>(${escapeHtml(c.datasheetType)})</small>` : ""}</th>`
    ).join("");
    const sample = rows.slice(0, maxRows);
    const bodyHtml = sample.length === 0
        ? `<tr><td colspan="${cols.length}" class="form-hint">Query returned 0 rows.</td></tr>`
        : sample.map(r =>
            `<tr>${cols.map(c => `<td>${escapeHtml(r[c.name] == null ? "" : String(r[c.name]))}</td>`).join("")}</tr>`
        ).join("");
    return `<table class="preview-mini-table"><thead><tr>${headHtml}</tr></thead><tbody>${bodyHtml}</tbody></table>`;
}

export function clearDerivedGraphNodePreview() {
    ensureDerivedEditors();
    deriveNodePreviewSeq++;
    window.clearTimeout(deriveNodePreviewTimer);
    if (els.deriveGraphNodePreview) {
        els.deriveGraphNodePreview.classList.add("hidden");
        els.deriveGraphNodePreview.innerHTML = "";
    }
    deriveGraphEditor.clearPreviews();
}

export async function previewDerivedGraphNode(nodeId) {
    ensureDerivedEditors();
    if (!nodeId || !els.deriveGraphNodePreview) return;
    const graph = deriveGraphEditor.getSpec();
    const node = (graph.nodes || []).find(n => n.id === nodeId);
    if (!node) {
        clearDerivedGraphNodePreview();
        return;
    }
    const seq = ++deriveNodePreviewSeq;
    const meta = deriveGraphEditor.getNodeMeta(node.op) || { title: node.op, glyph: "?", color: "#64748b" };
    const nodeTitle = escapeHtml(node.label || meta.title);
    const isOut = graph.outputNodeId === nodeId;

    els.deriveGraphNodePreview.classList.remove("hidden");
    els.deriveGraphNodePreview.innerHTML = `
        <div class="dgraph-node-preview-header">
            <div class="dgraph-node-preview-title">
                <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                <strong>${nodeTitle}</strong>
                <span class="form-hint">(${escapeHtml(nodeId)})</span>
                <span class="form-hint">Evaluating node…</span>
            </div>
            <div class="dgraph-node-preview-actions">
                <button type="button" class="btn-mini" data-node-prev-close>Close</button>
            </div>
        </div>
    `;
    els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);

    const payload = {
        id: els.deriveId?.value.trim() || state.deriveEditingId || "preview-node",
        kind: els.deriveKind?.value || "CROSS_SOURCE_SQL",
        sourceDatasourceId: els.deriveKind?.value === "SQL_QUERY" ? (els.deriveSourceDs?.value || null) : null,
        definitionMode: "GRAPH",
        graph: { ...graph, outputNodeId: nodeId }
    };

    const res = await apiJson("/api/v1/views/preview", {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Preview graph node ${nodeId}`,
        isMutation: false
    });
    if (seq !== deriveNodePreviewSeq) return;

    if (!res.ok) {
        deriveGraphEditor.setPreviewState(nodeId, null);
        els.deriveGraphNodePreview.innerHTML = `
            <div class="dgraph-node-preview-header">
                <div class="dgraph-node-preview-title">
                    <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                    <strong>${nodeTitle}</strong>
                    <span class="form-hint">(${escapeHtml(nodeId)})</span>
                </div>
                <div class="dgraph-node-preview-actions">
                    <button type="button" class="btn-mini" data-node-prev-refresh>Refresh</button>
                    <button type="button" class="btn-mini" data-node-prev-close>Close</button>
                </div>
            </div>
            <div class="inline-status error">${escapeHtml(res.data?.error || `Node preview failed (${res.status})`)}</div>
        `;
        els.deriveGraphNodePreview.querySelector("[data-node-prev-refresh]")?.addEventListener("click", () => void previewDerivedGraphNode(nodeId));
        els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
        return;
    }

    const { cols, rows, total } = extractPreviewColumnsAndRows(res.data);
    const maxRows = 25;
    const compiledSql = res.data.compiledSql || "";
    deriveGraphEditor.setPreviewState(nodeId, { rowCount: total, colCount: cols.length, stale: false });

    els.deriveGraphNodePreview.innerHTML = `
        <div class="dgraph-node-preview-header">
            <div class="dgraph-node-preview-title">
                <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                <strong>${nodeTitle}</strong>
                <span class="form-hint">(${escapeHtml(nodeId)})</span>
                <span class="dgraph-node-preview-stats">${total} row(s), ${cols.length} column(s)${rows.length > maxRows ? ` (showing first ${maxRows})` : ""}</span>
            </div>
            <div class="dgraph-node-preview-actions">
                ${isOut ? "" : `<button type="button" class="btn-mini" data-node-prev-output>Set Output</button>`}
                <button type="button" class="btn-mini" data-node-prev-refresh>Refresh</button>
                <button type="button" class="btn-mini" data-node-prev-close>Close</button>
            </div>
        </div>
        ${compiledSql ? `<div class="dgraph-node-preview-sql" title="${escapeHtml(compiledSql)}"><code>${escapeHtml(compiledSql)}</code></div>` : ""}
        <div class="dgraph-node-preview-table-wrap">${renderPreviewTableHtml(cols, rows, maxRows)}</div>
    `;
    els.deriveGraphNodePreview.querySelector("[data-node-prev-output]")?.addEventListener("click", () => {
        const cur = deriveGraphEditor.getSpec();
        cur.outputNodeId = nodeId;
        deriveGraphEditor.setSpec(cur, deriveGraphEditor.nodeSchemas, els.deriveGraphTutorialD?.textContent || "");
        deriveGraphEditor.setPreviewState(nodeId, { rowCount: total, colCount: cols.length, stale: false });
        void refreshDerivedGraphMetadata();
        void previewDerivedGraphNode(nodeId);
    });
    els.deriveGraphNodePreview.querySelector("[data-node-prev-refresh]")?.addEventListener("click", () => void previewDerivedGraphNode(nodeId));
    els.deriveGraphNodePreview.querySelector("[data-node-prev-close]")?.addEventListener("click", clearDerivedGraphNodePreview);
}

let pendingModeSwitch = null;

export function deriveModeLabel(mode) {
    switch (mode) {
        case "SQL": return "SQL";
        case "GRAPH": return "Relational Graph";
        case "QBE": return "Query-by-Example (QBE)";
        default: return mode;
    }
}

export function clearPendingModeSwitch() {
    pendingModeSwitch = null;
}

export function setDeriveModeWarning(warnings = [], confirmState = null) {
    if (!els.deriveModeWarning) return;
    if ((!warnings || warnings.length === 0) && !confirmState) {
        els.deriveModeWarning.innerHTML = "";
        els.deriveModeWarning.classList.add("hidden");
        return;
    }
    els.deriveModeWarning.innerHTML = "";
    const msgDiv = document.createElement("div");
    msgDiv.className = "derive-mode-warn-text";
    msgDiv.textContent = warnings.join(" ");
    els.deriveModeWarning.appendChild(msgDiv);

    if (confirmState) {
        const actions = document.createElement("div");
        actions.className = "derive-mode-warn-actions";

        const proceedBtn = document.createElement("button");
        proceedBtn.type = "button";
        proceedBtn.id = "derive-mode-confirm-btn";
        proceedBtn.className = "btn btn-primary btn-sm";
        proceedBtn.textContent = `Enter ${deriveModeLabel(confirmState.targetMode)} Anyway`;
        proceedBtn.addEventListener("click", () => void confirmPendingModeSwitch());

        const cancelBtn = document.createElement("button");
        cancelBtn.type = "button";
        cancelBtn.id = "derive-mode-cancel-btn";
        cancelBtn.className = "btn btn-secondary btn-sm";
        cancelBtn.textContent = `Stay in ${deriveModeLabel(state.deriveMode)}`;
        cancelBtn.addEventListener("click", () => {
            clearPendingModeSwitch();
            setDeriveModeWarning([]);
        });

        actions.append(proceedBtn, cancelBtn);
        els.deriveModeWarning.appendChild(actions);
    }
    els.deriveModeWarning.classList.remove("hidden");
}

export function setDeriveModeUi(mode) {
    state.deriveMode = mode;
    if (els.deriveModeBtnSql) els.deriveModeBtnSql.classList.toggle("active", mode === "SQL");
    if (els.deriveModeBtnGraph) els.deriveModeBtnGraph.classList.toggle("active", mode === "GRAPH");
    if (els.deriveModeBtnQbe) els.deriveModeBtnQbe.classList.toggle("active", mode === "QBE");
    if (els.derivePaneSql) els.derivePaneSql.classList.toggle("hidden", mode !== "SQL");
    if (els.derivePaneGraph) els.derivePaneGraph.classList.toggle("hidden", mode !== "GRAPH");
    if (els.derivePaneQbe) els.derivePaneQbe.classList.toggle("hidden", mode !== "QBE");
    if (mode !== "GRAPH") {
        clearDerivedGraphNodePreview();
    }
}

export async function applyTranslatedSourceAndInputs(translated) {
    if (!translated) return;
    if (translated.kind && els.deriveKind) {
        els.deriveKind.value = translated.kind;
    }
    if (translated.sourceDatasourceId && els.deriveSourceDs) {
        populateDeriveSingleSourceSelect(translated.sourceDatasourceId);
    }
    if (Array.isArray(translated.inputs) && els.deriveInputsList) {
        els.deriveInputsList.innerHTML = "";
        for (const inp of translated.inputs) {
            await addDeriveInputRow(inp);
        }
        if (translated.inputs.length === 0 && els.deriveKind?.value === "CROSS_SOURCE_SQL") {
            await addDeriveInputRow({});
        }
    }
    if (typeof translated.sql === "string") {
        setDeriveSqlValue(translated.sql);
    }
    syncDeriveKindAndEditableUi();
}

export async function refreshDerivedGraphMetadata() {
    ensureDerivedEditors();
    const graph = deriveGraphEditor.getSpec();
    if (!graph.nodes || graph.nodes.length === 0) {
        deriveGraphEditor.setTutorialD("");
        return;
    }
    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: "GRAPH",
            targetMode: "GRAPH",
            kind: els.deriveKind?.value || "CROSS_SOURCE_SQL",
            sourceDatasourceId: els.deriveSourceDs?.value || null,
            graph
        }),
        actionLabel: "Sync relational graph",
        isMutation: false
    });
    if (res.ok && res.data) {
        deriveGraphEditor.setTutorialD(res.data.tutorialD || "");
        deriveGraphEditor.setNodeSchemas(res.data.nodeSchemas || {});
        if (typeof res.data.sql === "string") {
            setDeriveSqlValue(res.data.sql);
        }
    }
}

export async function enterDeriveModeWithTranslation(targetMode, tr, warnings = []) {
    ensureDerivedEditors();
    await applyTranslatedSourceAndInputs(tr);
    if (targetMode === "GRAPH") {
        deriveGraphEditor.setSpec(tr.graph, tr.nodeSchemas || {}, tr.tutorialD || "");
    } else if (targetMode === "QBE") {
        await deriveQbeEditor.setSpec(tr.qbe);
    }
    setDeriveModeUi(targetMode);
    setDeriveModeWarning(warnings);
}

export async function confirmPendingModeSwitch() {
    if (!pendingModeSwitch) return;
    const { targetMode, translated, warnings } = pendingModeSwitch;
    clearPendingModeSwitch();
    if (translated) {
        await enterDeriveModeWithTranslation(targetMode, translated, warnings);
    } else {
        setDeriveModeUi(targetMode);
        setDeriveModeWarning([]);
    }
}

export async function switchDeriveMode(targetMode) {
    if (!targetMode || targetMode === state.deriveMode) {
        clearPendingModeSwitch();
        setDeriveModeWarning([]);
        return;
    }
    setDeriveError("");
    clearPendingModeSwitch();
    setDeriveModeWarning([]);

    const payload = readDerivedPayload();
    const isEmptySource = (state.deriveMode === "GRAPH" && (payload.graph?.nodes?.length || 0) === 0)
        || (state.deriveMode === "QBE" && (payload.qbe?.tables?.length || 0) === 0)
        || (state.deriveMode === "SQL" && !payload.sql);
    if (isEmptySource) {
        setDeriveModeUi(targetMode);
        return;
    }

    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: state.deriveMode,
            targetMode,
            kind: payload.kind,
            sourceDatasourceId: payload.sourceDatasourceId,
            inputs: payload.inputs,
            sql: payload.sql,
            graph: payload.graph,
            qbe: payload.qbe
        }),
        actionLabel: `Switch view mode to ${targetMode}`,
        isMutation: false
    });
    if (!res.ok) {
        const errMsg = res.data?.error || `Translation failed (${res.status})`;
        pendingModeSwitch = { targetMode, translated: null, warnings: [] };
        setDeriveModeWarning(
            [`Cannot translate your ${deriveModeLabel(state.deriveMode)} definition to ${deriveModeLabel(targetMode)}: ${errMsg}. Switching now will lose unsaved edits in ${deriveModeLabel(state.deriveMode)}. Are you OK entering ${deriveModeLabel(targetMode)} mode, or would you like to choose another mode?`],
            { targetMode }
        );
        return;
    }
    const tr = res.data;
    const warnings = Array.isArray(tr.warnings) ? tr.warnings.filter(Boolean) : [];
    const hasLoss = tr.lossless === false || warnings.length > 0;
    if (hasLoss) {
        pendingModeSwitch = { targetMode, translated: tr, warnings };
        const detail = warnings.length > 0
            ? warnings.join(" ")
            : `Some parts of the current ${deriveModeLabel(state.deriveMode)} definition cannot be represented losslessly.`;
        setDeriveModeWarning(
            [`Switching to ${deriveModeLabel(targetMode)} will result in lost definition: ${detail} Are you OK entering ${deriveModeLabel(targetMode)} mode, or would you like to choose another mode?`],
            { targetMode }
        );
        return;
    }
    await enterDeriveModeWithTranslation(targetMode, tr, []);
}

function applyDeriveTargetModeUi() {
    const isSqlView = state.deriveTarget?.kind === "SQL_VIEW";
    if (els.deriveSqlViewBanner) {
        if (isSqlView) {
            const dsId = state.deriveTarget.datasourceId || "";
            const isEdit = Boolean(state.deriveTarget.editingViewName);
            els.deriveSqlViewBanner.textContent = isEdit
                ? `Editing native SQL Database View '${state.deriveTarget.editingViewName}' on '${dsId}' · Changes execute via Liquibase.`
                : `Creating native SQL Database View on '${dsId}' · Managed via Liquibase.`;
            els.deriveSqlViewBanner.classList.remove("hidden");
        } else {
            els.deriveSqlViewBanner.classList.add("hidden");
            els.deriveSqlViewBanner.textContent = "";
        }
    }
    if (els.deriveKind) {
        els.deriveKind.closest("label")?.classList.toggle("hidden", isSqlView);
    }
    if (els.deriveParamsWrap) els.deriveParamsWrap.classList.toggle("hidden", isSqlView);
    if (els.deriveDatasheetOptions) els.deriveDatasheetOptions.classList.toggle("hidden", isSqlView);
    if (els.deriveDeleteBtn) {
        els.deriveDeleteBtn.textContent = isSqlView ? "Drop SQL View" : "Delete View";
    }
    if (isSqlView && els.deriveRenameWrap) {
        els.deriveRenameWrap.classList.add("hidden");
    }
}

export async function openCreateSqlViewModal(datasourceId) {
    ensureDerivedEditors();
    if (!els.deriveModal || !datasourceId) return;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = null;
    state.deriveTarget = { kind: "SQL_VIEW", datasourceId, editingViewName: null };
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = `Create SQL View · ${datasourceId}`;
    els.deriveId.value = "";
    els.deriveId.disabled = false;
    els.deriveKind.value = "SQL_QUERY";
    populateDeriveSingleSourceSelect(datasourceId);
    els.deriveSourceDs.value = datasourceId;
    const dsMeta = (state.siteInfo?.datasources || []).find(d => d.id === datasourceId);
    const firstTable = (dsMeta?.tables || []).find(t => String(dsMeta?.tableTypes?.[t] || "TABLE").toUpperCase() !== "VIEW") || dsMeta?.tables?.[0] || "table_name";
    setDeriveSqlValue(`SELECT * FROM "${firstTable}"`);
    els.deriveSubmit.textContent = "Create SQL View";
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.add("hidden");
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    deriveGraphEditor.setSpec({ nodes: [], edges: [], outputNodeId: null }, {}, "");
    await deriveQbeEditor.setSpec({ tables: [], computedColumns: [], conditionBox: [], distinct: false, limit: null });
    setDeriveModeUi("SQL");
    syncDeriveKindAndEditableUi();
    applyDeriveTargetModeUi();
    openWorkspacePanel(els.deriveModal);
    els.deriveId.focus();
}

export async function openEditSqlViewModal(datasourceId, viewName) {
    ensureDerivedEditors();
    if (!els.deriveModal || !datasourceId || !viewName) return;
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/views/${encodeURIComponent(viewName)}`,
        { actionLabel: `Inspect SQL view ${datasourceId}.${viewName}`, isMutation: false }
    );
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    const meta = res.data;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = null;
    state.deriveTarget = { kind: "SQL_VIEW", datasourceId, editingViewName: meta.viewName || viewName };
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = `Edit SQL View · ${datasourceId}.${meta.viewName || viewName}`;
    els.deriveId.value = meta.viewName || viewName;
    els.deriveId.disabled = true;
    els.deriveKind.value = "SQL_QUERY";
    populateDeriveSingleSourceSelect(datasourceId);
    els.deriveSourceDs.value = datasourceId;
    setDeriveSqlValue(meta.selectSql || "");
    els.deriveSubmit.textContent = "Save SQL View";
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.remove("hidden");
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    deriveGraphEditor.setSpec({ nodes: [], edges: [], outputNodeId: null }, {}, "");
    await deriveQbeEditor.setSpec({ tables: [], computedColumns: [], conditionBox: [], distinct: false, limit: null });
    setDeriveModeUi("SQL");
    syncDeriveKindAndEditableUi();
    applyDeriveTargetModeUi();
    openWorkspacePanel(els.deriveModal);
}

export async function openCreateDerivedModal() {
    ensureDerivedEditors();
    if (!els.deriveModal) return;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = null;
    state.deriveTarget = { kind: "DATASHEET_VIEW", datasourceId: null, editingViewName: null };
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = "Create View";
    els.deriveId.value = "";
    els.deriveId.disabled = false;
    if (els.deriveRenameWrap) els.deriveRenameWrap.classList.add("hidden");
    if (els.deriveRenameInput) els.deriveRenameInput.value = "";
    els.deriveKind.value = "CROSS_SOURCE_SQL";
    populateDeriveSingleSourceSelect(getActiveDatasourceId() || null);
    els.deriveInputsList.innerHTML = "";

    const defaultDs = getActiveDatasourceId() || (state.siteInfo?.datasources?.[0]?.id || "");
    const defaultTable = state.activeView?.table || null;
    if (defaultDs) {
        const rawAlias = (defaultTable || "src").toLowerCase().replace(/[^a-z0-9_]+/g, "_");
        await addDeriveInputRow({
            alias: /^[a-z_]/.test(rawAlias) ? rawAlias : `t_${rawAlias}`,
            datasourceId: defaultDs,
            tableName: defaultTable
        });
    } else {
        await addDeriveInputRow({});
    }
    const firstAlias = els.deriveInputsList.querySelector(".derive-in-alias")?.value || "src";
    setDeriveSqlValue(`SELECT * FROM ${firstAlias}`);
    if (els.deriveParamsList) els.deriveParamsList.innerHTML = "";
    els.derivePk.value = "";
    if (els.deriveGroup) els.deriveGroup.value = "";
    populateGroupDatalist(els.viewsGroupDatalist, state.siteInfo?.derivedDatasources || []);
    els.deriveDescription.value = "";
    els.deriveMaterialized.checked = false;
    els.deriveEditable.checked = false;
    els.deriveReadonly.checked = false;
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.add("hidden");
    els.deriveSubmit.textContent = "Create View";
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    deriveGraphEditor.setSpec({ nodes: [], edges: [], outputNodeId: null }, {}, "");
    await deriveQbeEditor.setSpec({ tables: [], computedColumns: [], conditionBox: [], distinct: false, limit: null });
    setDeriveModeUi("SQL");
    syncDeriveKindAndEditableUi();
    applyDeriveTargetModeUi();
    openWorkspacePanel(els.deriveModal);
    els.deriveId.focus();
}

export async function openEditDerivedModal(derivedSummary) {
    ensureDerivedEditors();
    if (!els.deriveModal || !derivedSummary) return;
    deriveSchemaCache.clear();
    clearPendingModeSwitch();
    state.deriveEditingId = derivedSummary.id;
    state.deriveTarget = { kind: "DATASHEET_VIEW", datasourceId: null, editingViewName: null };
    if (els.deriveModalTitle) els.deriveModalTitle.textContent = `Edit View · ${derivedSummary.id}`;
    els.deriveId.value = derivedSummary.id;
    els.deriveId.disabled = true;
    if (els.deriveRenameWrap) els.deriveRenameWrap.classList.remove("hidden");
    if (els.deriveRenameInput) els.deriveRenameInput.value = derivedSummary.id || "";
    els.deriveKind.value = derivedSummary.kind || "CROSS_SOURCE_SQL";
    populateDeriveSingleSourceSelect(derivedSummary.sourceDatasourceId || null);
    els.deriveInputsList.innerHTML = "";
    for (const inp of derivedSummary.inputs || []) {
        await addDeriveInputRow(inp);
    }
    if ((derivedSummary.inputs || []).length === 0 && els.deriveKind.value === "CROSS_SOURCE_SQL") {
        await addDeriveInputRow({});
    }
    setDeriveSqlValue(derivedSummary.sql || "");
    if (els.deriveParamsList) {
        els.deriveParamsList.innerHTML = "";
        for (const p of derivedSummary.parameters || []) {
            addDeriveParamRow(p);
        }
    }
    els.derivePk.value = derivedSummary.primaryKeyColumn || "";
    if (els.deriveGroup) els.deriveGroup.value = derivedSummary.group || "";
    populateGroupDatalist(els.viewsGroupDatalist, state.siteInfo?.derivedDatasources || []);
    els.deriveDescription.value = derivedSummary.description || "";
    els.deriveMaterialized.checked = Boolean(derivedSummary.materialized);
    els.deriveReadonly.checked = Boolean(derivedSummary.configuredReadOnly);
    els.deriveEditable.checked = Boolean(derivedSummary.editable);
    if (els.deriveDeleteBtn) els.deriveDeleteBtn.classList.remove("hidden");
    els.deriveSubmit.textContent = "Save View Changes";
    els.derivePreviewBox.classList.add("hidden");
    els.derivePreviewBox.innerHTML = "";
    clearDerivedGraphNodePreview();
    setDeriveError("");
    setDeriveModeWarning([]);
    syncDeriveKindAndEditableUi();
    applyDeriveTargetModeUi();

    const mode = (derivedSummary.definitionMode || "SQL").toUpperCase();
    if (mode === "GRAPH" && derivedSummary.graph) {
        deriveGraphEditor.setSpec(derivedSummary.graph, {}, "");
        setDeriveModeUi("GRAPH");
        void refreshDerivedGraphMetadata();
    } else if (mode === "QBE" && derivedSummary.qbe) {
        await deriveQbeEditor.setSpec(derivedSummary.qbe);
        setDeriveModeUi("QBE");
    } else {
        setDeriveModeUi("SQL");
    }
    openWorkspacePanel(els.deriveModal);
}

export async function renameDerivedView() {
    const editingId = state.deriveEditingId;
    if (!editingId) return;
    const newId = (els.deriveRenameInput?.value || "").trim();
    setDeriveError("");
    if (!newId) {
        setDeriveError("Enter a new View name before renaming.");
        return;
    }
    const wasActive = state.activeView && state.activeView.kind === "derived" && state.activeView.id === editingId;
    const res = await runWithRenameLiveGuard(() => apiJson(`/api/v1/views/${encodeURIComponent(editingId)}/rename`, {
        method: "POST",
        body: JSON.stringify({ newId }),
        actionLabel: `Rename View '${editingId}' to '${newId}'`,
        retryFn: () => renameDerivedView(),
        isMutation: true
    }));
    if (!res.ok) {
        setDeriveError(formatApiErrorMessage(res.data, res.status));
        return;
    }
    const finalId = res.data.bareNewId || newId;
    migrateDatasourceViewStateKeys(["derived"], editingId, finalId);
    closeWorkspacePanel(els.deriveModal);
    await loadSiteInfo({ autoOpenDefault: !wasActive });
    const saved = (state.siteInfo?.derivedDatasources || []).find(d => d.id === finalId);
    if (saved && (wasActive || !state.activeView)) {
        await openDerivedTable(saved);
    }
    const refsTotal = res.data.updatedReferences?.total || 0;
    showBanner("ok", `Renamed View '${editingId}' to '${finalId}' (${refsTotal} internal reference(s) updated).`);
}

export function addDeriveParamRow(param = {}) {
    if (!els.deriveParamsList) return;
    const row = document.createElement("div");
    row.className = "derive-param-row";

    const nameInput = document.createElement("input");
    nameInput.type = "text";
    nameInput.className = "derive-param-name";
    nameInput.placeholder = "param_name";
    nameInput.value = param.name || "";
    nameInput.setAttribute("aria-label", "Parameter name");

    const typeSelect = document.createElement("select");
    typeSelect.className = "derive-param-type";
    typeSelect.setAttribute("aria-label", "Parameter type");
    for (const t of ["STRING", "TEXT", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "TIMESTAMP", "UUID"]) {
        const opt = document.createElement("option");
        opt.value = t;
        opt.textContent = t;
        typeSelect.appendChild(opt);
    }
    typeSelect.value = (param.type || "STRING").toUpperCase();

    const labelInput = document.createElement("input");
    labelInput.type = "text";
    labelInput.className = "derive-param-label";
    labelInput.placeholder = "Prompt label (opt)";
    labelInput.value = param.label || "";
    labelInput.setAttribute("aria-label", "Parameter label");

    const defaultInput = document.createElement("input");
    defaultInput.type = "text";
    defaultInput.className = "derive-param-default";
    defaultInput.placeholder = "Default (opt)";
    defaultInput.value = param.defaultValue ?? "";
    defaultInput.setAttribute("aria-label", "Parameter default value");

    const reqLabel = document.createElement("label");
    reqLabel.className = "derive-param-req-label";
    reqLabel.title = "Require a value when opening or invoking this View";
    const reqCb = document.createElement("input");
    reqCb.type = "checkbox";
    reqCb.className = "derive-param-required";
    reqCb.checked = param.required !== false;
    reqLabel.append(reqCb, "Req");

    const rmBtn = document.createElement("button");
    rmBtn.type = "button";
    rmBtn.className = "btn-danger-mini";
    rmBtn.textContent = "×";
    rmBtn.title = "Remove parameter";
    rmBtn.addEventListener("click", () => row.remove());

    row.append(nameInput, typeSelect, labelInput, defaultInput, reqLabel, rmBtn);
    els.deriveParamsList.appendChild(row);
}

export function readDeriveParameters() {
    if (!els.deriveParamsList) return [];
    const params = [];
    const seen = new Set();
    for (const row of els.deriveParamsList.querySelectorAll(".derive-param-row")) {
        let name = (row.querySelector(".derive-param-name")?.value || "").trim();
        if (name.startsWith(":")) name = name.slice(1).trim();
        if (!name || seen.has(name.toLowerCase())) continue;
        seen.add(name.toLowerCase());
        const type = row.querySelector(".derive-param-type")?.value || "STRING";
        const label = (row.querySelector(".derive-param-label")?.value || "").trim() || null;
        const defaultRaw = row.querySelector(".derive-param-default")?.value ?? "";
        const defaultValue = defaultRaw === "" ? null : defaultRaw;
        const required = Boolean(row.querySelector(".derive-param-required")?.checked);
        params.push({ name, type, label, defaultValue, required });
    }
    return params;
}

export async function detectDeriveParametersFromQuery() {
    setDeriveError("");
    const payload = readDerivedPayload();
    let sql = payload.sql;
    if (payload.definitionMode !== "SQL") {
        const compiled = await compileActiveModeIntoPayload(payload);
        if (!compiled.ok) {
            setDeriveError(compiled.error);
            return;
        }
        sql = compiled.payload.sql;
    }
    const found = extractSqlParamNamesClient(sql);
    const existing = new Set(readDeriveParameters().map(p => p.name.toLowerCase()));
    let added = 0;
    for (const name of found) {
        if (!existing.has(name.toLowerCase())) {
            addDeriveParamRow({ name, type: "STRING", required: true });
            existing.add(name.toLowerCase());
            added++;
        }
    }
    if (found.length === 0) {
        showBanner("ok", "No :parameter placeholders found in query.");
    } else if (added > 0) {
        showBanner("ok", `Added ${added} parameter(s) detected from query.`);
    }
}

export function readDerivedPayload() {
    ensureDerivedEditors();
    const id = els.deriveId.value.trim();
    const kind = els.deriveKind.value;
    const sourceDatasourceId = kind === "SQL_QUERY" ? (els.deriveSourceDs.value || null) : null;
    const inputs = [];
    if (kind === "CROSS_SOURCE_SQL") {
        for (const row of els.deriveInputsList.querySelectorAll(".derive-input-row")) {
            const alias = row.querySelector(".derive-in-alias").value.trim();
            const datasourceId = row.querySelector(".derive-in-ds").value;
            const table = row.querySelector(".derive-in-table").value;
            if (alias && datasourceId && table) {
                inputs.push({ alias, datasourceId, tableName: table });
            }
        }
    }
    const mode = state.deriveMode || "SQL";
    return {
        id: id || (state.deriveEditingId || ""),
        kind,
        sourceDatasourceId,
        inputs,
        sql: getDeriveSqlValue().trim(),
        definitionMode: mode,
        graph: mode === "GRAPH" ? deriveGraphEditor.getSpec() : null,
        qbe: mode === "QBE" ? deriveQbeEditor.getSpec() : null,
        parameters: readDeriveParameters(),
        primaryKeyColumn: els.derivePk.value.trim() || null,
        materialized: Boolean(els.deriveMaterialized.checked),
        editable: Boolean(els.deriveMaterialized.checked && els.deriveEditable.checked && !els.deriveReadonly.checked),
        readOnly: Boolean(els.deriveReadonly.checked),
        group: (els.deriveGroup?.value || "").trim() || null,
        description: els.deriveDescription.value.trim() || null
    };
}

export async function compileActiveModeIntoPayload(payload) {
    ensureDerivedEditors();
    if (payload.definitionMode === "SQL") {
        if (!payload.sql) {
            return { ok: false, error: "SQL query is required." };
        }
        return { ok: true, payload };
    }
    const res = await apiJson("/api/v1/views/translate", {
        method: "POST",
        body: JSON.stringify({
            sourceMode: payload.definitionMode,
            targetMode: payload.definitionMode,
            kind: payload.kind,
            sourceDatasourceId: payload.sourceDatasourceId,
            inputs: payload.inputs,
            sql: payload.sql,
            graph: payload.graph,
            qbe: payload.qbe
        }),
        actionLabel: `Compile ${payload.definitionMode} derivation`,
        isMutation: false
    });
    if (!res.ok) {
        return { ok: false, error: res.data?.error || `Failed compiling ${payload.definitionMode} definition` };
    }
    const tr = res.data;
    await applyTranslatedSourceAndInputs(tr);
    if (payload.definitionMode === "GRAPH") {
        deriveGraphEditor.setTutorialD(tr.tutorialD || "");
        deriveGraphEditor.setNodeSchemas(tr.nodeSchemas || {});
    }
    return {
        ok: true,
        payload: {
            ...payload,
            kind: tr.kind || payload.kind,
            sourceDatasourceId: tr.sourceDatasourceId ?? payload.sourceDatasourceId,
            inputs: tr.inputs || payload.inputs,
            sql: tr.sql || payload.sql
        }
    };
}

export async function runPreviewDerivedWithParams(payload, paramValues = {}) {
    els.derivePreviewBox.classList.remove("hidden");
    els.derivePreviewBox.innerHTML = `<span class="form-hint">Running derivation preview…</span>`;
    const res = await apiJson("/api/v1/views/preview", {
        method: "POST",
        body: JSON.stringify({ ...payload, paramValues }),
        actionLabel: "Preview view",
        retryFn: () => runPreviewDerivedWithParams(payload, paramValues),
        isMutation: false
    });
    if (!res.ok) {
        els.derivePreviewBox.classList.add("hidden");
        setDeriveError(res.data?.error || `Preview failed (${res.status})`);
        return;
    }
    const { cols, rows, total } = extractPreviewColumnsAndRows(res.data);
    els.derivePreviewBox.innerHTML = `
        <div><strong>Preview:</strong> ${total} row(s), ${cols.length} column(s)${rows.length > 5 ? " (showing first 5)" : ""}</div>
        <div style="overflow-x:auto">${renderPreviewTableHtml(cols, rows, 5)}</div>
    `;
}

export async function previewDerivedDatasource() {
    setDeriveError("");
    const rawPayload = readDerivedPayload();
    if (state.deriveTarget?.kind === "SQL_VIEW") {
        const dsId = state.deriveTarget.datasourceId;
        const compiled = await compileActiveModeIntoPayload(rawPayload);
        if (!compiled.ok) {
            setDeriveError(compiled.error);
            return;
        }
        els.derivePreviewBox.classList.remove("hidden");
        els.derivePreviewBox.innerHTML = `<span class="form-hint">Running SQL view preview…</span>`;
        const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(dsId)}/views/preview`, {
            method: "POST",
            body: JSON.stringify({ selectSql: compiled.payload.sql, maxRows: 100 }),
            actionLabel: "Preview SQL view",
            isMutation: false
        });
        if (!res.ok) {
            els.derivePreviewBox.classList.add("hidden");
            setDeriveError(formatApiErrorMessage(res.data, res.status));
            return;
        }
        const cols = (res.data?.columns || []).map(c => typeof c === "string" ? { name: c, datasheetType: "" } : c);
        const rows = res.data?.rows || [];
        els.derivePreviewBox.innerHTML = `
            <div><strong>Preview:</strong> ${rows.length} row(s), ${cols.length} column(s)${rows.length > 5 ? " (showing first 5)" : ""}</div>
            <div style="overflow-x:auto">${renderPreviewTableHtml(cols, rows, 5)}</div>
        `;
        return;
    }
    if (!rawPayload.id) rawPayload.id = "preview-temp";
    const compiled = await compileActiveModeIntoPayload(rawPayload);
    if (!compiled.ok) {
        setDeriveError(compiled.error);
        return;
    }
    const payload = compiled.payload;
    const params = getEffectiveViewParameters(payload);
    if (params.length > 0) {
        const vals = getEffectiveViewParamValues(payload.id, params);
        if (!hasAllRequiredViewParams(params, vals)) {
            openViewParamsModal(payload, {
                mode: "preview",
                onConfirm: async (entered) => {
                    await runPreviewDerivedWithParams(payload, entered);
                }
            });
            return;
        }
        await runPreviewDerivedWithParams(payload, vals);
        return;
    }
    await runPreviewDerivedWithParams(payload, {});
}

export async function submitDerivedDatasource() {
    setDeriveError("");
    const rawPayload = readDerivedPayload();
    if (state.deriveTarget?.kind === "SQL_VIEW") {
        const dsId = state.deriveTarget.datasourceId;
        const editingView = state.deriveTarget.editingViewName;
        const viewName = editingView || rawPayload.id;
        if (!viewName) {
            setDeriveError("SQL View name is required.");
            return;
        }
        const compiled = await compileActiveModeIntoPayload(rawPayload);
        if (!compiled.ok) {
            setDeriveError(compiled.error);
            return;
        }
        const res = editingView
            ? await apiJson(`/api/v1/datasources/${encodeURIComponent(dsId)}/views/${encodeURIComponent(editingView)}`, {
                method: "PUT",
                body: JSON.stringify({ selectSql: compiled.payload.sql }),
                actionLabel: `Update SQL view ${dsId}.${editingView}`,
                isMutation: true
            })
            : await apiJson(`/api/v1/datasources/${encodeURIComponent(dsId)}/views`, {
                method: "POST",
                body: JSON.stringify({ viewName, selectSql: compiled.payload.sql, replaceIfExists: false }),
                actionLabel: `Create SQL view ${dsId}.${viewName}`,
                isMutation: true
            });
        if (!res.ok) {
            setDeriveError(formatApiErrorMessage(res.data, res.status));
            return;
        }
        const savedName = res.data?.viewName || viewName;
        clearPendingModeSwitch();
        closeWorkspacePanel(els.deriveModal);
        await loadSiteInfo({ autoOpenDefault: false });
        await openSqlTable(dsId, savedName);
        showBanner("ok", `${editingView ? "Updated" : "Created"} SQL view '${dsId}.${savedName}' via Liquibase.`);
        return;
    }
    const editingId = state.deriveEditingId;
    if (!editingId && !rawPayload.id) {
        setDeriveError("View name is required.");
        return;
    }
    const compiled = await compileActiveModeIntoPayload(rawPayload);
    if (!compiled.ok) {
        setDeriveError(compiled.error);
        return;
    }
    const payload = compiled.payload;
    const params = getEffectiveViewParameters(payload);
    const paramValues = params.length > 0 ? getEffectiveViewParamValues(payload.id, params) : {};
    const res = editingId
        ? await apiJson(`/api/v1/views/${encodeURIComponent(editingId)}`, {
            method: "PATCH",
            body: JSON.stringify({ ...payload, refresh: true, paramValues }),
            actionLabel: `Update view ${editingId}`,
            retryFn: () => submitDerivedDatasource(),
            isMutation: true
        })
        : await apiJson("/api/v1/views", {
            method: "POST",
            body: JSON.stringify({ ...payload, refresh: true, paramValues }),
            actionLabel: `Create view ${payload.id}`,
            retryFn: () => submitDerivedDatasource(),
            isMutation: true
        });
    if (!res.ok) {
        setDeriveError(res.data?.error || `Save view failed (${res.status})`);
        return;
    }
    clearPendingModeSwitch();
    closeWorkspacePanel(els.deriveModal);
    await loadSiteInfo();
    const saved = (state.siteInfo?.derivedDatasources || []).find(d => d.id === res.data.id);
    if (saved) {
        await openDerivedTable(saved);
    }
    showBanner("ok", editingId
        ? `Updated view '${editingId}'.`
        : `Created view '${res.data.id}'.`);
}

export async function refreshDerivedDatasource(id, options = {}) {
    const derivedSummary = (state.siteInfo?.derivedDatasources || []).find(d => d.id === id)
        || (state.activeView?.kind === "derived" && state.activeView.id === id ? state.activeView.meta : null);
    const viewParams = getEffectiveViewParameters(derivedSummary);
    let paramValues = options.paramValues || null;
    if (!paramValues && viewParams.length > 0) {
        paramValues = getEffectiveViewParamValues(id, viewParams);
        if (!hasAllRequiredViewParams(viewParams, paramValues)) {
            openViewParamsModal(derivedSummary, { mode: "refresh" });
            return false;
        }
    }
    const res = await apiJson(`/api/v1/views/${encodeURIComponent(id)}/refresh`, {
        method: "POST",
        body: paramValues ? JSON.stringify({ paramValues }) : undefined,
        actionLabel: `Recompute view ${id}`,
        retryFn: () => refreshDerivedDatasource(id, options),
        isMutation: true
    });
    if (!res.ok) {
        if (res.status === 400 && res.data?.code === "MISSING_VIEW_PARAMETERS" && derivedSummary) {
            openViewParamsModal(derivedSummary, { mode: "refresh" });
            return false;
        }
        if (!res.networkError) {
            showBanner("error", `Failed to recompute view '${id}': ${res.data?.error || res.status}`);
        }
        return false;
    }
    await loadSiteInfo();
    if (state.activeView && state.activeView.kind === "derived" && state.activeView.id === id) {
        const updated = (state.siteInfo?.derivedDatasources || []).find(d => d.id === id);
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        }
        if (!options.quiet) {
            await reloadActiveViewRows();
        }
    }
    if (!options.quiet) {
        showBanner("ok", `Recomputed view '${id}' (${res.data.lastRowCount ?? 0} row(s)).`);
    }
    return true;
}

export async function deleteDerivedDatasource(id) {
    if (!confirmDestructiveAction(`Permanently delete View '${id}'?`)) {
        return;
    }
    const res = await apiJson(`/api/v1/views/${encodeURIComponent(id)}`, {
        method: "DELETE",
        actionLabel: `Delete view ${id}`,
        retryFn: () => deleteDerivedDatasource(id),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to delete view '${id}': ${res.data?.error || res.status}`);
        }
        return;
    }
    if (els.deriveModal && !els.deriveModal.classList.contains("hidden") && state.deriveEditingId === id) {
        closeWorkspacePanel(els.deriveModal);
    }
    if (state.activeView && state.activeView.kind === "derived" && state.activeView.id === id) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Deleted view '${id}'.`);
}

export function wireDerivedModalEvents() {
    ensureDerivedEditors();
    ensureDeriveSqlEditor();
    // Views modal events
    if (els.deriveModalClose) {
        els.deriveModalClose.addEventListener("click", () => closeWorkspacePanel(els.deriveModal));
    }
    if (els.deriveRenameBtn) {
        els.deriveRenameBtn.addEventListener("click", () => void renameDerivedView());
    }
    if (els.deriveModeBtnSql) els.deriveModeBtnSql.addEventListener("click", () => void switchDeriveMode("SQL"));
    if (els.deriveModeBtnGraph) els.deriveModeBtnGraph.addEventListener("click", () => void switchDeriveMode("GRAPH"));
    if (els.deriveModeBtnQbe) els.deriveModeBtnQbe.addEventListener("click", () => void switchDeriveMode("QBE"));
    if (els.deriveKind) els.deriveKind.addEventListener("change", syncDeriveKindAndEditableUi);
    if (els.deriveMaterialized) els.deriveMaterialized.addEventListener("change", syncDeriveKindAndEditableUi);
    if (els.deriveReadonly) els.deriveReadonly.addEventListener("change", syncDeriveKindAndEditableUi);
    if (els.deriveAddInputBtn) els.deriveAddInputBtn.addEventListener("click", () => void addDeriveInputRow({}));
    if (els.deriveAddParamBtn) els.deriveAddParamBtn.addEventListener("click", () => addDeriveParamRow({}));
    if (els.deriveDetectParamsBtn) els.deriveDetectParamsBtn.addEventListener("click", () => void detectDeriveParametersFromQuery());
    if (els.derivePreviewBtn) els.derivePreviewBtn.addEventListener("click", () => void previewDerivedDatasource());
    if (els.deriveSubmit) els.deriveSubmit.addEventListener("click", () => void submitDerivedDatasource());
    if (els.deriveDeleteBtn) {
        els.deriveDeleteBtn.addEventListener("click", () => {
            if (state.deriveTarget?.kind === "SQL_VIEW" && state.deriveTarget.editingViewName) {
                void dropSqlViewFromUi(state.deriveTarget.datasourceId, state.deriveTarget.editingViewName);
            } else if (state.deriveEditingId) {
                void deleteDerivedDatasource(state.deriveEditingId);
            }
        });
    }
}

export async function dropSqlViewFromUi(datasourceId, viewName) {
    if (!confirmDestructiveAction(`Drop SQL view '${datasourceId}.${viewName}'? (Recorded in Liquibase changelog and revertible.)`)) {
        return;
    }
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(datasourceId)}/views/${encodeURIComponent(viewName)}`,
        {
            method: "DELETE",
            actionLabel: `Drop SQL view ${datasourceId}.${viewName}`,
            isMutation: true
        }
    );
    if (!res.ok) {
        showBanner("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    if (els.deriveModal && !els.deriveModal.classList.contains("hidden")) {
        closeWorkspacePanel(els.deriveModal);
    }
    if (state.activeView?.kind === "sql"
            && state.activeView.id === datasourceId
            && state.activeView.table === viewName) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadSiteInfo({ autoOpenDefault: false });
    showBanner("ok", `Dropped SQL view '${datasourceId}.${viewName}' via Liquibase.`);
}
