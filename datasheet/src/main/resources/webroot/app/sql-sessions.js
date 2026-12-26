import { actions as appActions } from "./actions.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    copyText,
    formatApiErrorMessage,
    showBanner
} from "./utils.js";
import { createColumnDragController, createColumnDragHandle } from "./grid-col-dnd.js";
import { apiJson } from "./api.js";
import { reloadActiveViewRows } from "./views-loader.js";
import { loadSiteInfo } from "./sidebar.js";
import { createToolbarCodeEditor } from "./cm-toolbar.js";

/** @type {any} */
let sqlCodeEditor = null;

function getSqlEditorValue() {
    return sqlCodeEditor ? sqlCodeEditor.getValue() : "";
}

function setSqlEditorValue(sqlText, { preserveHistory = true } = {}) {
    const editor = ensureSqlEditor();
    if (editor) {
        editor.setValue(String(sqlText ?? ""), { preserveHistory });
    }
}

function ensureSqlEditor() {
    if (sqlCodeEditor) return sqlCodeEditor;
    if (!els.sqlSessionEditorHost) return null;
    sqlCodeEditor = createToolbarCodeEditor(els.sqlSessionEditorHost, els.sqlSessionEditorToolbar, {
        language: "sql",
        contentId: "sql-session-editor",
        ariaLabel: "SQL query editor",
        placeholder: "SELECT * FROM Inventory LIMIT 50;\n-- Supports SELECT, WITH, VALUES, EXPLAIN, PRAGMA, DML, DDL, and multi-statement scripts (Cmd/Ctrl+Enter to run)",
        onRun: () => {
            const hasSelection = sqlCodeEditor.getSelection().length > 0;
            void executeSqlSessionQuery({ selectionOnly: hasSelection });
        },
        onOpenWorkbench: () => {
            void appActions.openCodeBufferInWorkbench?.({
                title: `SQL Session · ${sqlSessionState.datasourceId || "SQL"}`,
                content: getSqlEditorValue(),
                language: "sql",
                saveLabel: "Apply to SQL Session",
                returnPanelEl: els.sqlSessionPanel,
                onSave: (nextSql) => {
                    setSqlEditorValue(nextSql);
                    return true;
                },
                onRunSql: (nextSql) => {
                    setSqlEditorValue(nextSql);
                    closeWorkspacePanel(els.codeWorkbenchPanel);
                    openWorkspacePanel(els.sqlSessionPanel);
                    void executeSqlSessionQuery({ selectionOnly: false });
                }
            });
        }
    });
    return sqlCodeEditor;
}

export async function openSqlSessionWithQuery(sqlText, { datasourceId = null, run = false } = {}) {
    const dbList = state.siteInfo?.datasources || [];
    const targetDb = datasourceId || sqlSessionState.datasourceId || dbList[0]?.id || null;
    if (!targetDb) {
        showBanner("error", "No SQL datasource available to run SQL.");
        return false;
    }
    const opened = await openSqlSessionPanel(targetDb);
    setSqlEditorValue(String(sqlText ?? ""), { preserveHistory: true });
    if (run && opened) {
        await executeSqlSessionQuery({ selectionOnly: false });
    }
    return opened;
}

export const sqlSessionState = {
    /** @type {string|null} */
    datasourceId: null,
    /** @type {Record<string, any>} */
    sessionsByDb: {}, // datasourceId -> SessionInfo
    /** @type {Record<string, string[]>} */
    historyByDb: {}, // datasourceId -> string[]
    /** @type {any} */
    lastResponse: null,
    selectedStmtIdx: 0,
    /** @type {string|null} */
    sortCol: null,
    /** @type {"asc"|"desc"|null} */
    sortDir: null,
    /** @type {string[]|null} */
    colOrder: null,
    filterText: "",
    executing: false,
    dataChangedSinceOpen: false
};

export function resetSqlSessionCache() {
    sqlSessionState.sessionsByDb = {};
    sqlSessionState.lastResponse = null;
    sqlSessionState.selectedStmtIdx = 0;
    sqlSessionState.sortCol = null;
    sqlSessionState.sortDir = null;
    sqlSessionState.colOrder = null;
    sqlSessionState.filterText = "";
    sqlSessionState.dataChangedSinceOpen = false;
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden")) {
        closeWorkspacePanel(els.sqlSessionPanel);
    }
}

export function setSqlSessionStatus(type, text) {
    if (!els.sqlSessionStatus) return;
    if (!text) {
        els.sqlSessionStatus.className = "inline-status hidden";
        els.sqlSessionStatus.textContent = "";
        return;
    }
    els.sqlSessionStatus.className = `inline-status ${type}`;
    els.sqlSessionStatus.textContent = text;
}

export function updateSqlSessionHeaderUi(sessionInfo = null) {
    const dbId = sqlSessionState.datasourceId;
    const dsSummary = (state.siteInfo?.datasources || []).find(d => d.id === dbId) || null;
    const info = sessionInfo || (dbId ? sqlSessionState.sessionsByDb[dbId] : null);
    if (els.sqlSessionTitle) {
        els.sqlSessionTitle.textContent = dbId ? `SQL Session — ${dbId}` : "SQL Session";
    }
    if (els.sqlSessionMeta) {
        const product = info?.databaseProduct || dsSummary?.databaseProduct || "JDBC";
        const sid = info?.sessionId ? ` · ${info.sessionId}` : "";
        els.sqlSessionMeta.textContent = `${product}${sid}`;
    }
    const readOnly = Boolean(info?.readOnly ?? dsSummary?.readOnly);
    if (els.sqlSessionRoBadge) {
        els.sqlSessionRoBadge.classList.toggle("hidden", !readOnly);
    }
    const inTx = Boolean(info?.inTransaction);
    if (els.sqlSessionTxBadge) {
        els.sqlSessionTxBadge.classList.toggle("hidden", !inTx);
    }
    if (els.sqlSessionCommitBtn) {
        els.sqlSessionCommitBtn.classList.toggle("hidden", !inTx);
    }
    if (els.sqlSessionRollbackBtn) {
        els.sqlSessionRollbackBtn.classList.toggle("hidden", !inTx);
    }
}

export function quoteSqlIdentifier(name) {
    return /^[A-Za-z_][A-Za-z0-9_]*$/.test(name) ? name : `"${String(name).replace(/"/g, '""')}"`;
}

export function renderSqlSessionTablesStrip(dbId) {
    if (!els.sqlSessionTablesStrip) return;
    els.sqlSessionTablesStrip.innerHTML = "";
    const ds = (state.siteInfo?.datasources || []).find(d => d.id === dbId);
    const tables = ds?.tables || [];
    const label = document.createElement("span");
    label.className = "sql-session-tables-label";
    label.textContent = tables.length > 0 ? "Tables:" : "No tables";
    els.sqlSessionTablesStrip.appendChild(label);

    for (const tbl of tables) {
        const chip = document.createElement("button");
        chip.type = "button";
        chip.className = "sql-session-table-chip";
        chip.textContent = tbl;
        chip.title = `Insert SELECT * FROM "${tbl}" LIMIT 50;`;
        chip.addEventListener("click", () => {
            const editor = ensureSqlEditor();
            if (!editor) return;
            const quoted = quoteSqlIdentifier(tbl);
            const sample = `SELECT * FROM ${quoted} LIMIT 50;`;
            const cur = editor.getValue().trim();
            if (!cur || /^SELECT \* FROM .+ LIMIT 50;$/i.test(cur)) {
                editor.setValue(sample, { preserveHistory: true });
            } else {
                editor.replaceSelection(quoted);
            }
            editor.focus();
        });
        els.sqlSessionTablesStrip.appendChild(chip);
    }
}

export function renderSqlSessionHistorySelect(dbId) {
    if (!els.sqlSessionHistorySelect) return;
    const items = sqlSessionState.historyByDb[dbId] || [];
    els.sqlSessionHistorySelect.innerHTML = "";
    const first = document.createElement("option");
    first.value = "";
    first.textContent = `History (${items.length})`;
    els.sqlSessionHistorySelect.appendChild(first);
    items.forEach((sql, idx) => {
        const opt = document.createElement("option");
        opt.value = String(idx);
        const flat = sql.replace(/\s+/g, " ").trim();
        opt.textContent = flat.length > 56 ? `${flat.slice(0, 53)}…` : flat;
        els.sqlSessionHistorySelect.appendChild(opt);
    });
}

export function syncSqlSessionUiFromSiteInfo() {
    const dbList = state.siteInfo?.datasources || [];
    if (els.sqlSessionDbSelect) {
        els.sqlSessionDbSelect.innerHTML = "";
        for (const ds of dbList) {
            const opt = document.createElement("option");
            opt.value = ds.id;
            opt.textContent = `${ds.id} (${ds.databaseProduct})${ds.readOnly ? " [RO]" : ""}`;
            els.sqlSessionDbSelect.appendChild(opt);
        }
        if (sqlSessionState.datasourceId && dbList.some(d => d.id === sqlSessionState.datasourceId)) {
            els.sqlSessionDbSelect.value = sqlSessionState.datasourceId;
        }
    }
    if (sqlSessionState.datasourceId) {
        renderSqlSessionTablesStrip(sqlSessionState.datasourceId);
        updateSqlSessionHeaderUi();
    }
}

export async function ensureSqlSessionForDb(datasourceId, { forceNew = false } = {}) {
    if (!datasourceId) return null;
    const existing = sqlSessionState.sessionsByDb[datasourceId];
    if (existing && !forceNew) {
        updateSqlSessionHeaderUi(existing);
        return existing;
    }
    if (existing) {
        void apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/sql-sessions/${encodeURIComponent(existing.sessionId)}`, {
            method: "DELETE",
            skipDisconnectModal: true
        });
        delete sqlSessionState.sessionsByDb[datasourceId];
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(datasourceId)}/sql-sessions`, {
        method: "POST",
        body: JSON.stringify({}),
        actionLabel: `Open SQL session for ${datasourceId}`,
        retryFn: () => ensureSqlSessionForDb(datasourceId, { forceNew }),
        isMutation: true
    });
    if (!res.ok) {
        setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
        return null;
    }
    sqlSessionState.sessionsByDb[datasourceId] = res.data;
    updateSqlSessionHeaderUi(res.data);
    return res.data;
}

export function formatSqlResultCellValue(val) {
    if (val === null || val === undefined) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

export function compareSqlResultValues(a, b, colType) {
    const aNull = a === null || a === undefined;
    const bNull = b === null || b === undefined;
    if (aNull && bNull) return 0;
    if (aNull) return 1;
    if (bNull) return -1;
    if (colType === "INTEGER" || colType === "DECIMAL" || (typeof a === "number" && typeof b === "number")) {
        const na = Number(a);
        const nb = Number(b);
        if (!Number.isNaN(na) && !Number.isNaN(nb)) {
            return na - nb;
        }
    }
    if (colType === "UUID") {
        return String(a).toLowerCase().localeCompare(String(b).toLowerCase());
    }
    return String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
}

export function getActiveSqlStatementResult() {
    const resp = sqlSessionState.lastResponse;
    if (!resp || !Array.isArray(resp.results) || resp.results.length === 0) return null;
    const idx = Math.max(0, Math.min(sqlSessionState.selectedStmtIdx, resp.results.length - 1));
    return resp.results[idx];
}

export function getOrderedSqlResultColumns(stmt) {
    const cols = Array.isArray(stmt?.columns) ? stmt.columns : [];
    const colTypes = Array.isArray(stmt?.columnTypes) ? stmt.columnTypes : [];
    const descriptors = cols.map((name, idx) => ({
        name,
        type: colTypes[idx] || ""
    }));
    const savedOrder = sqlSessionState.colOrder;
    if (!Array.isArray(savedOrder) || savedOrder.length === 0 || new Set(cols).size !== cols.length) {
        return descriptors;
    }
    const byName = new Map(descriptors.map(d => [d.name, d]));
    const ordered = [];
    const seen = new Set();
    for (const name of savedOrder) {
        const item = byName.get(name);
        if (item && !seen.has(name)) {
            ordered.push(item);
            seen.add(name);
        }
    }
    for (const item of descriptors) {
        if (!seen.has(item.name)) {
            ordered.push(item);
            seen.add(item.name);
        }
    }
    return ordered;
}

const sqlResultColDnd = createColumnDragController({
    getOrderedColNames: () => getOrderedSqlResultColumns(getActiveSqlStatementResult()).map(c => c.name),
    getScrollContainer: () => els.sqlSessionGridContainer,
    getLeftStickyWidth: () => 54,
    onReorder: (nextOrder) => {
        const container = els.sqlSessionGridContainer;
        const prevLeft = container ? container.scrollLeft : 0;
        const prevTop = container ? container.scrollTop : 0;
        sqlSessionState.colOrder = nextOrder;
        renderActiveSqlStatementResult();
        if (container) {
            container.scrollLeft = prevLeft;
            container.scrollTop = prevTop;
        }
    }
});

export function renderActiveSqlStatementResult() {
    sqlResultColDnd.reset();
    const stmt = getActiveSqlStatementResult();
    if (!stmt) {
        if (els.sqlSessionStmtTabs) els.sqlSessionStmtTabs.classList.add("hidden");
        if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.add("hidden");
        if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.add("hidden");
        if (els.sqlSessionMessageBox) els.sqlSessionMessageBox.classList.add("hidden");
        return;
    }

    const allResults = sqlSessionState.lastResponse?.results || [];
    if (els.sqlSessionStmtTabs) {
        if (allResults.length > 1) {
            els.sqlSessionStmtTabs.classList.remove("hidden");
            els.sqlSessionStmtTabs.innerHTML = "";
            allResults.forEach((r, idx) => {
                const tab = document.createElement("button");
                tab.type = "button";
                tab.className = `sql-stmt-tab${idx === sqlSessionState.selectedStmtIdx ? " active" : ""}`;
                const tag = r.kind === "RESULT_SET" ? `${r.rowCount ?? 0} rows` : `${r.updateCount ?? 0} affected`;
                tab.textContent = `#${idx + 1} (${tag})`;
                tab.title = r.sql || "";
                tab.addEventListener("click", () => {
                    sqlSessionState.selectedStmtIdx = idx;
                    sqlSessionState.sortCol = null;
                    sqlSessionState.sortDir = null;
                    sqlSessionState.colOrder = null;
                    renderActiveSqlStatementResult();
                });
                els.sqlSessionStmtTabs.appendChild(tab);
            });
        } else {
            els.sqlSessionStmtTabs.classList.add("hidden");
            els.sqlSessionStmtTabs.innerHTML = "";
        }
    }

    if (stmt.kind !== "RESULT_SET") {
        if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.add("hidden");
        if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.add("hidden");
        if (els.sqlSessionMessageBox) {
            els.sqlSessionMessageBox.classList.remove("hidden");
            els.sqlSessionMessageBox.textContent = `${stmt.message || "Statement completed"} (${stmt.durationMs ?? 0} ms)`;
        }
        return;
    }

    if (els.sqlSessionMessageBox) els.sqlSessionMessageBox.classList.add("hidden");
    if (els.sqlSessionResultBar) els.sqlSessionResultBar.classList.remove("hidden");
    if (els.sqlSessionGridContainer) els.sqlSessionGridContainer.classList.remove("hidden");

    const cols = stmt.columns || [];
    const colTypes = stmt.columnTypes || [];
    const orderedCols = getOrderedSqlResultColumns(stmt);
    const canReorder = orderedCols.length > 1 && new Set(cols).size === cols.length;
    const rawRows = stmt.rows || [];
    const needle = sqlSessionState.filterText.trim().toLowerCase();

    const visibleRows = needle
        ? rawRows.filter(r => cols.some(c => formatSqlResultCellValue(r[c]).toLowerCase().includes(needle)))
        : [...rawRows];

    if (sqlSessionState.sortCol && sqlSessionState.sortDir) {
        const sortCol = sqlSessionState.sortCol;
        const colIdx = cols.indexOf(sortCol);
        const colType = colIdx >= 0 ? colTypes[colIdx] : "STRING";
        const dirSign = sqlSessionState.sortDir === "desc" ? -1 : 1;
        visibleRows.sort((a, b) => {
            const av = a[sortCol];
            const bv = b[sortCol];
            const aNull = av === null || av === undefined;
            const bNull = bv === null || bv === undefined;
            if (aNull && bNull) return 0;
            if (aNull) return 1;
            if (bNull) return -1;
            return compareSqlResultValues(av, bv, colType) * dirSign;
        });
    }

    if (els.sqlSessionResultStats) {
        const countLabel = needle
            ? `${visibleRows.length} of ${rawRows.length} row(s)`
            : `${rawRows.length} row(s)`;
        const truncLabel = stmt.truncated ? " (truncated)" : "";
        const sortLabel = sqlSessionState.sortCol
            ? ` · Sort: ${sqlSessionState.sortCol} ${sqlSessionState.sortDir === "desc" ? "▼" : "▲"}`
            : "";
        els.sqlSessionResultStats.textContent = `${countLabel}${truncLabel} · ${stmt.durationMs ?? 0} ms${sortLabel}`;
    }

    if (els.sqlSessionResultHead) {
        els.sqlSessionResultHead.innerHTML = "";
        const tr = document.createElement("tr");
        const numTh = document.createElement("th");
        numTh.className = "row-num-col";
        numTh.textContent = "#";
        tr.appendChild(numTh);

        orderedCols.forEach((colDesc) => {
            const col = colDesc.name;
            const cType = colDesc.type;
            const th = document.createElement("th");
            th.className = "sql-res-sortable";
            const inner = document.createElement("div");
            inner.className = "sql-res-th-inner";
            if (canReorder) {
                inner.appendChild(createColumnDragHandle(col));
            }
            const nameSpan = document.createElement("span");
            nameSpan.className = "sql-res-col-name";
            const sortGlyph = sqlSessionState.sortCol === col
                ? (sqlSessionState.sortDir === "desc" ? " ▼" : " ▲")
                : "";
            nameSpan.textContent = `${col}${sortGlyph}`;
            inner.appendChild(nameSpan);
            th.appendChild(inner);
            if (cType) {
                const typeSpan = document.createElement("span");
                typeSpan.className = "col-type";
                typeSpan.textContent = cType;
                th.appendChild(typeSpan);
            }
            sqlResultColDnd.attachHeaderCell(th, col, { canReorder });
            th.addEventListener("click", (e) => {
                if (e.target.closest(".col-drag-handle")) return;
                if (sqlResultColDnd.shouldSuppressClick()) return;
                if (sqlSessionState.sortCol !== col) {
                    sqlSessionState.sortCol = col;
                    sqlSessionState.sortDir = "asc";
                } else if (sqlSessionState.sortDir === "asc") {
                    sqlSessionState.sortDir = "desc";
                } else {
                    sqlSessionState.sortCol = null;
                    sqlSessionState.sortDir = null;
                }
                renderActiveSqlStatementResult();
            });
            tr.appendChild(th);
        });
        els.sqlSessionResultHead.appendChild(tr);
    }

    if (els.sqlSessionResultBody) {
        els.sqlSessionResultBody.innerHTML = "";
        if (visibleRows.length === 0) {
            const emptyTr = document.createElement("tr");
            const td = document.createElement("td");
            td.colSpan = cols.length + 1;
            td.className = "sql-cell-null";
            td.textContent = rawRows.length === 0 ? "Query returned 0 rows." : "No rows match filter.";
            emptyTr.appendChild(td);
            els.sqlSessionResultBody.appendChild(emptyTr);
            return;
        }
        const frag = document.createDocumentFragment();
        visibleRows.forEach((row, rIdx) => {
            const tr = document.createElement("tr");
            const numTd = document.createElement("td");
            numTd.className = "row-num-cell";
            numTd.textContent = String(rIdx + 1);
            tr.appendChild(numTd);
            for (const { name: col } of orderedCols) {
                const td = document.createElement("td");
                const val = row[col];
                if (val === null || val === undefined) {
                    td.className = "sql-cell-null";
                    td.textContent = "NULL";
                } else {
                    td.textContent = formatSqlResultCellValue(val);
                }
                tr.appendChild(td);
            }
            frag.appendChild(tr);
        });
        els.sqlSessionResultBody.appendChild(frag);
    }
}

export async function openSqlSessionPanel(datasourceId = null) {
    const dbList = state.siteInfo?.datasources || [];
    if (dbList.length === 0) {
        showBanner("error", "Connect a SQL database first before opening a SQL session.");
        return false;
    }
    const preferred = datasourceId
        || (state.activeView?.kind === "sql" ? state.activeView.id : null)
        || sqlSessionState.datasourceId
        || dbList[0].id;
    const matched = dbList.find(d => d.id.toLowerCase() === String(preferred).toLowerCase()) || dbList[0];

    sqlSessionState.datasourceId = matched.id;
    sqlSessionState.dataChangedSinceOpen = false;
    syncSqlSessionUiFromSiteInfo();
    renderSqlSessionHistorySelect(matched.id);

    const editor = ensureSqlEditor();
    if (editor && !editor.getValue().trim()) {
        const firstTable = (matched.tables || [])[0];
        if (firstTable) {
            editor.setValue(`SELECT * FROM ${quoteSqlIdentifier(firstTable)} LIMIT 50;`, { preserveHistory: false });
        }
    }

    setSqlSessionStatus("", "");
    openWorkspacePanel(els.sqlSessionPanel);
    const session = await ensureSqlSessionForDb(matched.id);
    appActions.syncLocationBar({ force: true, recordHistory: false });
    renderActiveSqlStatementResult();
    if (editor) {
        editor.focus();
    }
    return Boolean(session);
}

export async function closeSqlSessionPanel() {
    closeWorkspacePanel(els.sqlSessionPanel);
    if (sqlSessionState.dataChangedSinceOpen && state.activeView) {
        sqlSessionState.dataChangedSinceOpen = false;
        await reloadActiveViewRows({ preserveSchema: false, preserveScroll: true });
    } else {
        appActions.syncLocationBar({ force: true, recordHistory: false });
    }
}

export async function executeSqlSessionQuery({ selectionOnly = false } = {}) {
    if (sqlSessionState.executing) return;
    const dbId = sqlSessionState.datasourceId;
    if (!dbId) return;
    const editor = ensureSqlEditor();
    let sql = editor ? editor.getValue() : "";
    if (selectionOnly && editor) {
        const sel = editor.getSelection();
        if (sel) {
            sql = sel;
        }
    }
    sql = sql.trim();
    if (!sql) {
        setSqlSessionStatus("error", "Enter a SQL query or statement to execute.");
        return;
    }

    sqlSessionState.executing = true;
    if (els.sqlSessionRunBtn) els.sqlSessionRunBtn.disabled = true;
    if (els.sqlSessionRunSelBtn) els.sqlSessionRunSelBtn.disabled = true;
    setSqlSessionStatus("info", "Executing SQL…");

    try {
        let session = await ensureSqlSessionForDb(dbId);
        if (!session) return;
        const maxRows = parseInt(els.sqlSessionMaxRows?.value || "1000", 10) || 1000;

        const runExec = (sessId) => apiJson(
            `/api/v1/datasources/${encodeURIComponent(dbId)}/sql-sessions/${encodeURIComponent(sessId)}/execute`,
            {
                method: "POST",
                body: JSON.stringify({ sql, maxRows }),
                actionLabel: `Execute SQL on ${dbId}`,
                retryFn: () => executeSqlSessionQuery({ selectionOnly }),
                isMutation: false
            }
        );

        let res = await runExec(session.sessionId);
        if (!res.ok && res.status === 400 && String(res.data?.error || "").includes("SQL session")) {
            session = await ensureSqlSessionForDb(dbId, { forceNew: true });
            if (session) {
                res = await runExec(session.sessionId);
            }
        }

        if (!res.ok) {
            setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
            return;
        }

        const data = res.data;
        if (sqlSessionState.sessionsByDb[dbId]) {
            sqlSessionState.sessionsByDb[dbId] = {
                ...sqlSessionState.sessionsByDb[dbId],
                inTransaction: Boolean(data.inTransaction)
            };
        }
        updateSqlSessionHeaderUi();

        const history = sqlSessionState.historyByDb[dbId] || [];
        sqlSessionState.historyByDb[dbId] = [sql, ...history.filter(h => h !== sql)].slice(0, 25);
        renderSqlSessionHistorySelect(dbId);

        sqlSessionState.lastResponse = data;
        sqlSessionState.sortCol = null;
        sqlSessionState.sortDir = null;
        sqlSessionState.colOrder = null;
        const results = data.results || [];
        let defaultIdx = results.length - 1;
        for (let i = results.length - 1; i >= 0; i--) {
            if (results[i].kind === "RESULT_SET") {
                defaultIdx = i;
                break;
            }
        }
        sqlSessionState.selectedStmtIdx = Math.max(0, defaultIdx);

        if (data.dataChanged || data.schemaChanged) {
            sqlSessionState.dataChangedSinceOpen = true;
        }

        const activeStmt = results[sqlSessionState.selectedStmtIdx];
        const summary = results.length === 1 && activeStmt
            ? `${activeStmt.message} (${data.totalDurationMs ?? 0} ms)`
            : `Executed ${data.executedCount ?? results.length} statement(s) in ${data.totalDurationMs ?? 0} ms`;
        setSqlSessionStatus("ok", summary);
        renderActiveSqlStatementResult();

        if (data.schemaChanged) {
            await loadSiteInfo({ autoOpenDefault: false });
        }
    } finally {
        sqlSessionState.executing = false;
        if (els.sqlSessionRunBtn) els.sqlSessionRunBtn.disabled = false;
        if (els.sqlSessionRunSelBtn) els.sqlSessionRunSelBtn.disabled = false;
    }
}

export async function finishSqlSessionTx(action) {
    const dbId = sqlSessionState.datasourceId;
    if (!dbId) return;
    const session = sqlSessionState.sessionsByDb[dbId];
    if (!session) return;
    if (action === "rollback" && !confirmDestructiveAction(
        `Roll back uncommitted SQL transaction on '${dbId}'? All uncommitted changes in this session will be lost.`
    )) {
        return;
    }
    const res = await apiJson(
        `/api/v1/datasources/${encodeURIComponent(dbId)}/sql-sessions/${encodeURIComponent(session.sessionId)}/${action}`,
        {
            method: "POST",
            body: JSON.stringify({}),
            actionLabel: `${action} SQL transaction on ${dbId}`,
            isMutation: true
        }
    );
    if (!res.ok) {
        setSqlSessionStatus("error", formatApiErrorMessage(res.data, res.status));
        return;
    }
    sqlSessionState.sessionsByDb[dbId] = res.data;
    updateSqlSessionHeaderUi(res.data);
    if (action === "commit") {
        sqlSessionState.dataChangedSinceOpen = true;
    }
    setSqlSessionStatus("ok", action === "commit" ? "Transaction committed." : "Transaction rolled back.");
}

export function wireSqlSessionsEvents() {
    // Interactive SQL Sessions events
    if (els.sqlSessionCloseBtn) {
        els.sqlSessionCloseBtn.addEventListener("click", () => void closeSqlSessionPanel());
    }
    if (els.sqlSessionRunBtn) {
        els.sqlSessionRunBtn.addEventListener("click", () => void executeSqlSessionQuery({ selectionOnly: false }));
    }
    if (els.sqlSessionRunSelBtn) {
        els.sqlSessionRunSelBtn.addEventListener("click", () => void executeSqlSessionQuery({ selectionOnly: true }));
    }
    if (els.sqlSessionClearBtn) {
        els.sqlSessionClearBtn.addEventListener("click", () => {
            const editor = ensureSqlEditor();
            if (editor) {
                editor.setValue("", { preserveHistory: true });
                editor.focus();
            }
        });
    }
    if (els.sqlSessionReconnectBtn) {
        els.sqlSessionReconnectBtn.addEventListener("click", async () => {
            const dbId = sqlSessionState.datasourceId;
            if (!dbId) return;
            const existing = sqlSessionState.sessionsByDb[dbId];
            if (existing?.inTransaction && !confirmDestructiveAction(
                `Start a new SQL session for '${dbId}' and discard the uncommitted transaction?`
            )) {
                return;
            }
            const s = await ensureSqlSessionForDb(dbId, { forceNew: true });
            if (s) {
                setSqlSessionStatus("ok", `Started new SQL session ${s.sessionId}.`);
            }
        });
    }
    if (els.sqlSessionCommitBtn) {
        els.sqlSessionCommitBtn.addEventListener("click", () => void finishSqlSessionTx("commit"));
    }
    if (els.sqlSessionRollbackBtn) {
        els.sqlSessionRollbackBtn.addEventListener("click", () => void finishSqlSessionTx("rollback"));
    }
    if (els.sqlSessionDbSelect) {
        els.sqlSessionDbSelect.addEventListener("change", async () => {
            const nextDb = els.sqlSessionDbSelect.value;
            if (!nextDb) return;
            sqlSessionState.datasourceId = nextDb;
            sqlSessionState.lastResponse = null;
            sqlSessionState.sortCol = null;
            sqlSessionState.sortDir = null;
            sqlSessionState.colOrder = null;
            renderSqlSessionTablesStrip(nextDb);
            renderSqlSessionHistorySelect(nextDb);
            setSqlSessionStatus("", "");
            await ensureSqlSessionForDb(nextDb);
            appActions.syncLocationBar({ force: true, recordHistory: false });
            renderActiveSqlStatementResult();
        });
    }
    if (els.sqlSessionHistorySelect) {
        els.sqlSessionHistorySelect.addEventListener("change", () => {
            const idx = parseInt(els.sqlSessionHistorySelect.value, 10);
            const dbId = sqlSessionState.datasourceId;
            const items = dbId ? (sqlSessionState.historyByDb[dbId] || []) : [];
            if (!Number.isNaN(idx) && items[idx]) {
                const editor = ensureSqlEditor();
                if (editor) {
                    editor.setValue(items[idx], { preserveHistory: true });
                    editor.focus();
                }
            }
            els.sqlSessionHistorySelect.value = "";
        });
    }
    if (els.sqlSessionResultFilter) {
        els.sqlSessionResultFilter.addEventListener("input", () => {
            sqlSessionState.filterText = els.sqlSessionResultFilter.value || "";
            renderActiveSqlStatementResult();
        });
    }
    if (els.sqlSessionCopyCsvBtn) {
        els.sqlSessionCopyCsvBtn.addEventListener("click", async () => {
            const stmt = getActiveSqlStatementResult();
            if (!stmt || stmt.kind !== "RESULT_SET") return;
            const cols = getOrderedSqlResultColumns(stmt).map(c => c.name);
            const rows = stmt.rows || [];
            const escCsv = (v) => {
                const s = formatSqlResultCellValue(v);
                return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
            };
            const csvLines = [
                cols.map(escCsv).join(","),
                ...rows.map(r => cols.map(c => escCsv(r[c])).join(","))
            ];
            await copyText(csvLines.join("\n"));
            setSqlSessionStatus("ok", `Copied ${rows.length} row(s) as CSV.`);
        });
    }
}
