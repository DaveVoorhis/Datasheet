import { actions as appActions } from "./actions.js";
import { VIRTUAL_OVERSCAN, VIRTUAL_ROW_HEIGHT } from "./constants.js";
import { els } from "./dom.js";
import {
    compareGridValues,
    isNumericType,
    matchesColumnFilter,
    valueToFilterString
} from "./filter-utils.js";
import { state } from "./state.js";
import { writeStorage, writeStorageJson } from "./storage.js";
import {
    canInsertOrDeleteRows,
    formatCount,
    fullViewStateKey,
    getDirtyPendingInserts,
    isFullyLoadedLocally,
    isServerPaginatedView,
    resetPaginationState
} from "./view-state.js";

export function computeVirtualWindow(totalRows) {
    const el = els.gridContainer;
    const scrollTop = el ? el.scrollTop : 0;
    const viewportHeight = (el && el.clientHeight > 0) ? el.clientHeight : 540;
    const startIdx = Math.max(0, Math.floor(scrollTop / VIRTUAL_ROW_HEIGHT) - VIRTUAL_OVERSCAN);
    const endIdx = Math.min(totalRows, Math.ceil((scrollTop + viewportHeight) / VIRTUAL_ROW_HEIGHT) + VIRTUAL_OVERSCAN);
    return { startIdx, endIdx };
}

export function isEditableView() {
    if (!state.activeView) return false;
    if (state.activeView.kind === "sql") {
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id);
        return !(ds && ds.readOnly);
    }
    if (state.activeView.kind === "derived") {
        const meta = state.activeView.meta;
        return Boolean(meta && meta.materialized && meta.editable && !meta.readOnly);
    }
    const hasEditableColumns = !state.schema?.columns?.length || state.schema.columns.some(c => c.editable);
    return (
        (state.activeView.kind === "rest" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "ds" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "prog" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "file" && !state.activeView.meta?.readOnly) ||
        state.activeView.kind === "endpoints" ||
        (state.activeView.kind === "form-ds" && !state.activeView.meta?.readOnly && hasEditableColumns) ||
        (state.activeView.kind === "app-ds" && !state.activeView.meta?.readOnly && hasEditableColumns) ||
        (state.activeView.kind === "report-ds" && !state.activeView.meta?.readOnly && hasEditableColumns) ||
        (state.activeView.kind === "system" && !state.activeView.meta?.readOnly)
    );
}

const COL_ORDERS_STORAGE_KEY = "datasheet.colOrders";
const MAX_STORED_COL_ORDERS = 200;

export function viewKeyFor(view = state.activeView, cellInfo = state.cellInfo) {
    if (!view) return "";
    const cellKey = cellInfo?.cellDataDir || cellInfo?.cellId || "local";
    const wsId = cellInfo?.datasheet?.id || cellInfo?.datasheetId || state.currentDatasheetId || "default";
    return `${cellKey}::${wsId}::${view.kind}:${view.id}:${view.table}`;
}

export function activeViewKey() {
    return viewKeyFor(state.activeView, state.cellInfo);
}

export {
    compareGridValues,
    isNumericType,
    matchesColumnFilter,
    valueToFilterString
};

export function defaultColWidth(col) {
    if (col.datasheetType === "BOOLEAN") return 92;
    if (col.datasheetType === "INTEGER") return 105;
    if (col.datasheetType === "DECIMAL") return 115;
    if (col.datasheetType === "UUID") return 285;
    if (col.datasheetType === "JSON") return 210;
    if (col.name === "description" || col.name === "sqlTemplate" || col.name === "content") return 260;
    if (col.name === "name" || col.name === "pathTemplate" || col.name === "path") return 195;
    return 155;
}

export function getColWidth(col) {
    const viewWidths = state.colWidths[activeViewKey()];
    if (viewWidths && typeof viewWidths[col.name] === "number") {
        return viewWidths[col.name];
    }
    return defaultColWidth(col);
}

export function setColWidth(colName, widthPx) {
    const key = activeViewKey();
    if (!key) return;
    if (!state.colWidths[key]) {
        state.colWidths[key] = {};
    }
    state.colWidths[key][colName] = Math.max(70, Math.round(widthPx));
}

export function getOrderedColumns(schema = state.schema) {
    const cols = Array.isArray(schema?.columns) ? schema.columns : [];
    const key = activeViewKey();
    const savedOrder = key ? state.colOrders[key] : null;
    if (!Array.isArray(savedOrder) || savedOrder.length === 0) {
        return cols;
    }
    const byName = new Map(cols.map(c => [c.name, c]));
    const ordered = [];
    const seen = new Set();
    for (const name of savedOrder) {
        const col = byName.get(name);
        if (col && !seen.has(name)) {
            ordered.push(col);
            seen.add(name);
        }
    }
    for (const col of cols) {
        if (!seen.has(col.name)) {
            ordered.push(col);
            seen.add(col.name);
        }
    }
    return ordered;
}

export function persistColOrders() {
    const keys = Object.keys(state.colOrders);
    if (keys.length > MAX_STORED_COL_ORDERS) {
        for (const k of keys.slice(0, keys.length - MAX_STORED_COL_ORDERS)) {
            delete state.colOrders[k];
        }
    }
    writeStorageJson(COL_ORDERS_STORAGE_KEY, state.colOrders);
}

export function isDefaultColumnOrder(names, schema = state.schema) {
    const schemaCols = Array.isArray(schema?.columns) ? schema.columns.map(c => c.name) : [];
    if (!Array.isArray(names) || names.length !== schemaCols.length) {
        return false;
    }
    return names.every((n, i) => n === schemaCols[i]);
}

export function hasCustomColumnOrder(schema = state.schema) {
    const ordered = getOrderedColumns(schema).map(c => c.name);
    return ordered.length > 1 && !isDefaultColumnOrder(ordered, schema);
}

export function setColumnOrder(nextNames, { scrollToStart = false } = {}) {
    const key = activeViewKey();
    const schemaCols = Array.isArray(state.schema?.columns) ? state.schema.columns : [];
    if (!key || schemaCols.length === 0) return false;

    const validSet = new Set(schemaCols.map(c => c.name));
    const normalized = [];
    const seen = new Set();
    if (Array.isArray(nextNames)) {
        for (const name of nextNames) {
            if (validSet.has(name) && !seen.has(name)) {
                normalized.push(name);
                seen.add(name);
            }
        }
    }
    for (const col of schemaCols) {
        if (!seen.has(col.name)) {
            normalized.push(col.name);
            seen.add(col.name);
        }
    }

    delete state.colOrders[key];
    if (!isDefaultColumnOrder(normalized, state.schema)) {
        state.colOrders[key] = normalized;
    }
    persistColOrders();

    const prevScrollTop = els.gridContainer ? els.gridContainer.scrollTop : 0;
    const prevScrollLeft = els.gridContainer ? els.gridContainer.scrollLeft : 0;
    appActions.renderGrid();
    if (els.gridContainer) {
        els.gridContainer.scrollTop = prevScrollTop;
        els.gridContainer.scrollLeft = (scrollToStart || state.gridLayoutMode === "record") ? 0 : prevScrollLeft;
    }
    return true;
}

export function resetColumnOrder() {
    const key = activeViewKey();
    if (!key) return;
    delete state.colOrders[key];
    persistColOrders();
    const prevScrollTop = els.gridContainer ? els.gridContainer.scrollTop : 0;
    appActions.renderGrid();
    if (els.gridContainer) {
        els.gridContainer.scrollTop = prevScrollTop;
        els.gridContainer.scrollLeft = 0;
    }
}

export function renameColumnInGridPreferences(oldColName, newColName) {
    const key = activeViewKey();
    if (!key || !oldColName || !newColName || oldColName === newColName) return;
    if (Array.isArray(state.colOrders[key])) {
        state.colOrders[key] = state.colOrders[key].map(n => (n === oldColName ? newColName : n));
        persistColOrders();
    }
    if (state.colWidths[key] && Object.prototype.hasOwnProperty.call(state.colWidths[key], oldColName)) {
        state.colWidths[key][newColName] = state.colWidths[key][oldColName];
        delete state.colWidths[key][oldColName];
    }
}

export function migrateGridPreferencesForTableRename(datasourceId, oldTable, newTable) {
    const oldKey = viewKeyFor({ kind: "sql", id: datasourceId, table: oldTable });
    const newKey = viewKeyFor({ kind: "sql", id: datasourceId, table: newTable });
    if (!oldKey || !newKey || oldKey === newKey) return;
    if (Array.isArray(state.colOrders[oldKey])) {
        delete state.colOrders[newKey];
        state.colOrders[newKey] = state.colOrders[oldKey];
        delete state.colOrders[oldKey];
        persistColOrders();
    }
    if (state.colWidths[oldKey]) {
        state.colWidths[newKey] = state.colWidths[oldKey];
        delete state.colWidths[oldKey];
    }
}

export function arrangeColumnsBySortPrecedence() {
    if (!state.schema || !Array.isArray(state.schema.columns) || state.sortSpecs.length <= 1) {
        return;
    }
    if (!activeViewKey()) return;
    const currentOrdered = getOrderedColumns(state.schema);
    const currentNames = new Set(currentOrdered.map(c => c.name));
    const sortedNames = state.sortSpecs
        .map(s => s.col)
        .filter(name => currentNames.has(name));
    const sortedSet = new Set(sortedNames);
    const remainingNames = currentOrdered
        .filter(c => !sortedSet.has(c.name))
        .map(c => c.name);
    setColumnOrder([...sortedNames, ...remainingNames], { scrollToStart: true });
}

export function registerFileRowKeys(rows, rowKeys, append = false) {
    if (!append || !(state.fileRowKeyMap instanceof WeakMap)) {
        state.fileRowKeyMap = new WeakMap();
    }
    if (!Array.isArray(rows) || !Array.isArray(rowKeys)) return;
    for (let i = 0; i < rows.length; i++) {
        if (rows[i] && rowKeys[i] != null) {
            state.fileRowKeyMap.set(rows[i], String(rowKeys[i]));
        }
    }
}

export function registerRowEtags(rows, rowEtags, schema = state.schema, append = false) {
    if (!append || !(state.rowEtags instanceof Map)) {
        state.rowEtags = new Map();
    }
    if (!Array.isArray(rows) || !Array.isArray(rowEtags)) return;
    for (let i = 0; i < rows.length; i++) {
        const etag = rowEtags[i];
        if (!etag) continue;
        const pk = getRowKey(rows[i], schema);
        if (pk != null) {
            state.rowEtags.set(String(pk), String(etag));
        }
    }
}

export function getRowByPk(pkVal, schema = state.schema) {
    if (pkVal == null || !Array.isArray(state.rows)) return null;
    const target = String(pkVal);
    for (const row of state.rows) {
        const pk = getRowKey(row, schema);
        if (pk != null && String(pk) === target) {
            return row;
        }
    }
    return null;
}

export function getRowKey(row, schema = state.schema) {
    if (!row) return null;
    const pkCol = (schema?.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    if (pkCol) {
        return row[pkCol] ?? null;
    }
    if (state.activeView?.kind === "file" && state.fileRowKeyMap instanceof WeakMap) {
        const mapped = state.fileRowKeyMap.get(row);
        if (mapped != null) return mapped;
    }
    return null;
}

export function hasRowIdentity(schema = state.schema) {
    const pkCol = (schema?.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;
    return Boolean(pkCol || state.activeView?.kind === "file");
}

export function getEffectiveCellValue(row, colName) {
    const pkVal = getRowKey(row);
    if (pkVal !== null) {
        const edit = state.dirtyEdits.get(`${pkVal}::${colName}`);
        if (edit) return edit.value;
    }
    return row[colName];
}

export function matchesGlobalFilter(row, query, columns, pkCol) {
    const q = query.trim().toLowerCase();
    if (!q) return true;
    for (const col of columns) {
        const val = getEffectiveCellValue(row, col.name, pkCol);
        if (valueToFilterString(val).toLowerCase().includes(q)) {
            return true;
        }
    }
    return false;
}

export function getProcessedRows() {
    const schema = state.schema;
    if (!schema) return [];
    const columns = schema.columns || [];
    const pkCol = (schema.primaryKeyColumns && schema.primaryKeyColumns[0]) || null;

    let list = state.rows.filter(row => {
        if (!matchesGlobalFilter(row, state.globalFilter, columns, pkCol)) {
            return false;
        }
        for (const col of columns) {
            const f = state.colFilters[col.name];
            if (f && !matchesColumnFilter(getEffectiveCellValue(row, col.name, pkCol), f, col)) {
                return false;
            }
        }
        return true;
    });

    if (state.sortSpecs.length > 0) {
        const colByName = new Map(columns.map(c => [c.name, c]));
        list = [...list].sort((rowA, rowB) => {
            for (const spec of state.sortSpecs) {
                const col = colByName.get(spec.col);
                if (!col) continue;
                const cmp = compareGridValues(
                    getEffectiveCellValue(rowA, col.name, pkCol),
                    getEffectiveCellValue(rowB, col.name, pkCol),
                    col,
                    spec.dir
                );
                if (cmp !== 0) return cmp;
            }
            return 0;
        });
    }

    return list;
}

export function toggleColumnSort(colName) {
    const idx = state.sortSpecs.findIndex(s => s.col === colName);
    if (idx === -1) {
        state.sortSpecs.push({ col: colName, dir: "asc" });
    } else if (state.sortSpecs[idx].dir === "asc") {
        state.sortSpecs[idx].dir = "desc";
    } else {
        state.sortSpecs.splice(idx, 1);
    }
    state.selectedRowIdx = null;
    state.activeCell = null;
    state.recordViewIndex = 0;
    state.recordViewNewTempId = null;
    updateFilterBarControls();
    if (isServerPaginatedView() && !isFullyLoadedLocally()) {
        resetPaginationState();
        appActions.renderGrid();
        void appActions.reloadActiveViewRows({ preserveSchema: true });
    } else {
        appActions.renderGrid();
    }
}

export function hasActiveFiltersOrSort() {
    if (state.globalFilter.trim() !== "") return true;
    if (state.sortSpecs.length > 0) return true;
    return Object.values(state.colFilters).some(v => String(v ?? "").trim() !== "");
}

export function updateLayoutToggleControls() {
    const isRecord = state.gridLayoutMode === "record";
    if (els.layoutGridBtn) {
        els.layoutGridBtn.classList.toggle("active", !isRecord);
        els.layoutGridBtn.setAttribute("aria-pressed", String(!isRecord));
    }
    if (els.layoutRecordBtn) {
        els.layoutRecordBtn.classList.toggle("active", isRecord);
        els.layoutRecordBtn.setAttribute("aria-pressed", String(isRecord));
    }
}

export function setGridLayoutMode(mode) {
    const normalized = mode === "record" ? "record" : "grid";
    const prevMode = state.gridLayoutMode;
    if (prevMode === normalized) {
        updateLayoutToggleControls();
        return;
    }

    const visibleRows = state.schema ? getProcessedRows() : [];
    if (normalized === "record") {
        if (state.activeCell?.isNew) {
            const pendingIdx = state.activeCell.rowIdx - visibleRows.length;
            const pending = pendingIdx >= 0 ? state.pendingInserts[pendingIdx] : null;
            if (pending) {
                state.recordViewNewTempId = pending.tempId;
            } else {
                state.recordViewNewTempId = null;
                state.recordViewIndex = Math.max(0, Math.min(Math.max(0, visibleRows.length - 1), state.recordViewIndex));
            }
        } else if (state.activeCell && !state.activeCell.isNew) {
            state.recordViewNewTempId = null;
            state.recordViewIndex = Math.max(0, Math.min(Math.max(0, visibleRows.length - 1), state.activeCell.rowIdx));
        } else if (state.selectedRowIdx != null) {
            state.recordViewNewTempId = null;
            state.recordViewIndex = Math.max(0, Math.min(Math.max(0, visibleRows.length - 1), state.selectedRowIdx));
        } else {
            state.recordViewNewTempId = null;
            state.recordViewIndex = Math.max(0, Math.min(Math.max(0, visibleRows.length - 1), state.recordViewIndex));
        }
    } else {
        if (state.recordViewNewTempId == null && visibleRows.length > 0) {
            state.selectedRowIdx = Math.max(0, Math.min(visibleRows.length - 1, state.recordViewIndex));
        }
    }

    state.gridLayoutMode = normalized;
    writeStorage("datasheet.gridLayoutMode", normalized);
    updateLayoutToggleControls();

    if (!state.schema) {
        return;
    }

    appActions.renderGrid();
    if (normalized === "record") {
        if (els.gridContainer) {
            els.gridContainer.scrollTop = 0;
            els.gridContainer.scrollLeft = 0;
        }
    } else {
        const scrollTarget = state.recordViewNewTempId != null
            ? els.gridBody?.querySelector(`tr.new-row[data-temp-id="${CSS.escape(String(state.recordViewNewTempId))}"]`)
            : els.gridBody?.querySelector("tr.row-selected");
        if (scrollTarget && typeof scrollTarget.scrollIntoView === "function") {
            scrollTarget.scrollIntoView({ block: "nearest", inline: "nearest" });
        }
        state.recordViewNewTempId = null;
        if (state.paginationMode === "infinite" && state.pageInfo?.hasMore) {
            window.requestAnimationFrame(() => appActions.maybePrefetchInfiniteIfUnderfilled?.());
        }
    }
}

export function updateFilterBarControls() {
    if (!els.gridBar) return;
    els.gridSearchClear.classList.toggle("hidden", state.globalFilter === "");
    els.clearFiltersBtn.classList.toggle("hidden", !hasActiveFiltersOrSort());
    els.toggleFiltersBtn.classList.toggle("active", state.showFilterRow);
    if (els.arrangeSortColsBtn) {
        const canArrange = state.sortSpecs.length > 1 && (state.schema?.columns?.length || 0) > 1;
        els.arrangeSortColsBtn.disabled = !canArrange;
    }
    if (els.resetColOrderBtn) {
        els.resetColOrderBtn.classList.toggle("hidden", !hasCustomColumnOrder());
    }
    updateLayoutToggleControls();
}

export function canMultiSelectRows() {
    return Boolean(state.activeView && state.schema && canInsertOrDeleteRows() && hasRowIdentity(state.schema));
}

export function pruneSelectedRowPks(visibleRows) {
    if (!canMultiSelectRows()) {
        state.selectedRowPks.clear();
        return;
    }
    const visibleKeys = new Set();
    for (const row of visibleRows) {
        const pkVal = getRowKey(row);
        if (pkVal != null) {
            visibleKeys.add(String(pkVal));
        }
    }
    for (const key of state.selectedRowPks.keys()) {
        if (!visibleKeys.has(key)) {
            state.selectedRowPks.delete(key);
        }
    }
}

export function updateRowSelectionControls(visibleRows = getProcessedRows()) {
    if (!els.rowSelectionControls) return;
    const enabled = canMultiSelectRows();
    els.rowSelectionControls.classList.toggle("hidden", !enabled);
    if (!enabled) return;

    const selectableCount = visibleRows.reduce((acc, row) => acc + (getRowKey(row) != null ? 1 : 0), 0);
    const selectedCount = state.selectedRowPks.size;

    if (els.selectAllRowsBtn) {
        els.selectAllRowsBtn.disabled = selectableCount === 0 || selectedCount >= selectableCount;
    }
    if (els.clearSelectedRowsBtn) {
        els.clearSelectedRowsBtn.disabled = selectedCount === 0;
    }
    if (els.deleteSelectedBtn) {
        els.deleteSelectedBtn.disabled = selectedCount === 0;
        els.deleteSelectedBtn.textContent = selectedCount > 0
            ? `Delete selected (${selectedCount})`
            : "Delete selected";
    }
}

export function selectAllVisibleRows() {
    if (!canMultiSelectRows()) return;
    const visibleRows = getProcessedRows();
    for (const row of visibleRows) {
        const pkVal = getRowKey(row);
        if (pkVal != null) {
            state.selectedRowPks.set(String(pkVal), pkVal);
        }
    }
    els.gridBody.querySelectorAll("tr[data-pk-key]").forEach(tr => {
        tr.classList.add("row-multi-selected");
        const cb = tr.querySelector("input.row-select-cb");
        if (cb) cb.checked = true;
    });
    appActions.syncRecordViewMultiSelectDom?.();
    updateRowSelectionControls(visibleRows);
}

export function clearSelectedRows() {
    state.selectedRowPks.clear();
    els.gridBody.querySelectorAll("tr.row-multi-selected").forEach(tr => tr.classList.remove("row-multi-selected"));
    els.gridBody.querySelectorAll("input.row-select-cb").forEach(cb => {
        cb.checked = false;
    });
    appActions.syncRecordViewMultiSelectDom?.();
    updateRowSelectionControls();
}

export function clearAllFilters() {
    state.globalFilter = "";
    state.colFilters = {};
    state.sortSpecs = [];
    state.selectedRowIdx = null;
    state.activeCell = null;
    state.recordViewIndex = 0;
    state.recordViewNewTempId = null;
    const key = fullViewStateKey(state.activeView);
    if (key) delete state.viewStates[key];
    els.gridSearchInput.value = "";
    updateFilterBarControls();
    if (isServerPaginatedView() && !isFullyLoadedLocally()) {
        resetPaginationState();
        void appActions.reloadActiveViewRows({ preserveSchema: true });
    } else {
        appActions.renderGrid();
    }
}

export function formatStatNum(n) {
    if (!Number.isFinite(n)) return "";
    return Number.isInteger(n) ? String(n) : n.toFixed(2).replace(/\.?0+$/, "");
}

export function updateGridStats(visibleRows) {
    if (!state.schema) return;
    const loaded = state.rows.length;
    const shown = visibleRows.length;
    const pi = state.pageInfo;
    const parts = [];
    if (isServerPaginatedView() && pi && pi.totalCount != null) {
        const totalLabel = formatCount(pi.totalCount, pi.totalCountEstimated);
        if (shown !== loaded) {
            if (loaded >= pi.totalCount) {
                parts.push(`${shown.toLocaleString()} of ${totalLabel} rows`);
            } else {
                parts.push(`${shown.toLocaleString()} shown · ${loaded.toLocaleString()} of ${totalLabel} rows`);
            }
        } else if (loaded < pi.totalCount) {
            parts.push(`${loaded.toLocaleString()} of ${totalLabel} rows`);
        } else {
            parts.push(`${totalLabel} row${pi.totalCount === 1 ? "" : "s"}`);
        }
    } else if (shown !== loaded) {
        parts.push(`${shown} of ${loaded} rows`);
    } else {
        parts.push(`${loaded} row${loaded === 1 ? "" : "s"}`);
    }
    const dirtyInsertsCount = getDirtyPendingInserts().length;
    if (dirtyInsertsCount > 0) {
        parts.push(`${dirtyInsertsCount} new`);
    }
    if (state.sortSpecs.length > 0) {
        const sortDesc = state.sortSpecs.map(s => `${s.col} ${s.dir === "asc" ? "▲" : "▼"}`).join(", ");
        parts.push(`Sort: ${sortDesc}`);
    }
    els.gridStats.textContent = parts.join(" · ");

    if (!state.activeCell) {
        els.gridActiveCell.textContent = "";
        return;
    }

    const { rowIdx, colName, isNew } = state.activeCell;
    const col = (state.schema.columns || []).find(c => c.name === colName);
    if (!col) {
        els.gridActiveCell.textContent = "";
        return;
    }

    const pkCol = (state.schema.primaryKeyColumns && state.schema.primaryKeyColumns[0]) || null;
    let label = `${isNew ? "NEW" : `R${rowIdx + 1}`} · ${col.name} (${col.datasheetType})`;
    if (isNumericType(col.datasheetType) && visibleRows.length > 0) {
        let sum = 0;
        let count = 0;
        for (const r of visibleRows) {
            const v = getEffectiveCellValue(r, col.name, pkCol);
            if (v != null && String(v).trim() !== "") {
                const num = Number(v);
                if (Number.isFinite(num)) {
                    sum += num;
                    count++;
                }
            }
        }
        if (count > 0) {
            label += ` · Sum ${formatStatNum(sum)} · Avg ${formatStatNum(sum / count)}`;
        }
    }
    els.gridActiveCell.textContent = label;
}

export function setActiveCell(tr, td, rowIdx, colName, isNew = false) {
    els.gridBody.querySelectorAll("tr.is-active-row").forEach(el => el.classList.remove("is-active-row"));
    els.gridBody.querySelectorAll("td.is-active-cell").forEach(el => el.classList.remove("is-active-cell"));
    if (els.recordView) {
        els.recordView.querySelectorAll(".is-active-row").forEach(el => el.classList.remove("is-active-row"));
        els.recordView.querySelectorAll(".is-active-cell").forEach(el => el.classList.remove("is-active-cell"));
    }
    if (tr) tr.classList.add("is-active-row");
    if (td) td.classList.add("is-active-cell");
    state.activeCell = { rowIdx, colName, isNew };
    updateGridStats(getProcessedRows());
}

export function focusGridCell(rowIdx, colName) {
    const escapedCol = CSS.escape(colName);
    const target = els.gridBody.querySelector(`[data-row-idx="${rowIdx}"][data-col-name="${escapedCol}"]`);
    if (!target) return;
    target.focus();
    if (typeof target.select === "function" && target.tagName === "INPUT" && target.type !== "checkbox") {
        target.select();
    }
}

let columnResizeActive = false;

export function isColumnResizeActive() {
    return columnResizeActive;
}

export function startColumnResize(e, colName, colEl, thEl, onResizeEnd = null) {
    e.preventDefault();
    e.stopPropagation();
    const resizer = e.currentTarget;
    resizer.classList.add("resizing");
    columnResizeActive = true;
    const prevDraggable = Boolean(thEl?.draggable);
    if (thEl) {
        thEl.draggable = false;
    }
    const startX = e.clientX;
    const startWidth = thEl.getBoundingClientRect().width;

    const onMove = (moveEvent) => {
        const nextWidth = Math.max(70, Math.round(startWidth + (moveEvent.clientX - startX)));
        colEl.style.width = `${nextWidth}px`;
        setColWidth(colName, nextWidth);
    };

    const finish = () => {
        document.removeEventListener("mousemove", onMove);
        document.removeEventListener("mouseup", finish);
        window.removeEventListener("blur", finish);
        columnResizeActive = false;
        if (thEl) {
            thEl.draggable = prevDraggable;
        }
        resizer.classList.remove("resizing");
        if (typeof onResizeEnd === "function") {
            onResizeEnd();
        }
    };

    document.addEventListener("mousemove", onMove);
    document.addEventListener("mouseup", finish);
    window.addEventListener("blur", finish);
}

export function findColumnLookup(colName) {
    if (!colName || !state.schema || !Array.isArray(state.schema.lookups)) return null;
    const target = String(colName).toLowerCase();
    return state.schema.lookups.find(l => l.columnName && l.columnName.toLowerCase() === target) || null;
}
