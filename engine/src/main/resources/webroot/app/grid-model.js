import { actions as appActions } from "./actions.js";
import { VIRTUAL_OVERSCAN, VIRTUAL_ROW_HEIGHT } from "./constants.js";
import { els } from "./dom.js";
import { state } from "./state.js";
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
    return (
        state.activeView.kind === "rest" ||
        (state.activeView.kind === "ds" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "prog" && !state.activeView.meta?.readOnly) ||
        (state.activeView.kind === "file" && !state.activeView.meta?.readOnly) ||
        state.activeView.kind === "endpoints" ||
        state.activeView.kind === "form-ds" ||
        (state.activeView.kind === "system" && !state.activeView.meta?.readOnly)
    );
}

export function activeViewKey() {
    if (!state.activeView) return "";
    return `${state.activeView.kind}:${state.activeView.id}:${state.activeView.table}`;
}

export function isNumericType(dsType) {
    return dsType === "INTEGER" || dsType === "DECIMAL";
}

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

export function arrangeColumnsBySortPrecedence() {
    if (!state.schema || !Array.isArray(state.schema.columns) || state.sortSpecs.length <= 1) {
        return;
    }
    const key = activeViewKey();
    if (!key) return;
    const currentOrdered = getOrderedColumns(state.schema);
    const currentNames = new Set(currentOrdered.map(c => c.name));
    const sortedNames = state.sortSpecs
        .map(s => s.col)
        .filter(name => currentNames.has(name));
    const sortedSet = new Set(sortedNames);
    const remainingNames = currentOrdered
        .filter(c => !sortedSet.has(c.name))
        .map(c => c.name);
    state.colOrders[key] = [...sortedNames, ...remainingNames];
    appActions.renderGrid();
    if (els.gridContainer) {
        els.gridContainer.scrollLeft = 0;
    }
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

export function valueToFilterString(val) {
    if (val == null) return "";
    if (typeof val === "object") return JSON.stringify(val);
    return String(val);
}

export function matchesColumnFilter(val, rawExpr, col) {
    const expr = String(rawExpr ?? "").trim();
    if (!expr) return true;

    if (col.datasheetType === "BOOLEAN") {
        const boolVal = val === true || val === 1 || String(val).toLowerCase() === "true";
        if (expr === "true") return boolVal;
        if (expr === "false") return !boolVal;
    }

    const lower = expr.toLowerCase();
    const isEmptyVal = val == null || String(val).trim() === "";
    if (lower === "=null" || lower === "is:null" || lower === "=empty") {
        return isEmptyVal;
    }
    if (lower === "!null" || lower === "not:null" || lower === "!empty") {
        return !isEmptyVal;
    }

    // Range syntax: min..max (supports decimals and dates)
    const rangeIdx = expr.indexOf("..");
    if (rangeIdx > 0 && rangeIdx < expr.length - 2 && expr.indexOf("..", rangeIdx + 2) === -1) {
        const loRaw = expr.slice(0, rangeIdx).trim();
        const hiRaw = expr.slice(rangeIdx + 2).trim();
        if (loRaw && hiRaw) {
            if (isEmptyVal) return false;
            if (isNumericType(col.datasheetType) || (!Number.isNaN(Number(loRaw)) && !Number.isNaN(Number(hiRaw)) && !Number.isNaN(Number(val)))) {
                const num = Number(val);
                const lo = Number(loRaw);
                const hi = Number(hiRaw);
                return Number.isFinite(num) && Number.isFinite(lo) && Number.isFinite(hi) && num >= lo && num <= hi;
            }
            const s = valueToFilterString(val).toLowerCase();
            return s >= loRaw.toLowerCase() && s <= hiRaw.toLowerCase();
        }
    }

    // Comparison operators: >=, <=, !=, >, <, =
    const opMatch = expr.match(/^(>=|<=|!=|>|<|=)\s*(.+)$/);
    if (opMatch) {
        const [, op, operand] = opMatch;
        const opLower = operand.trim().toLowerCase();
        if (isNumericType(col.datasheetType) && !isEmptyVal && !Number.isNaN(Number(operand)) && !Number.isNaN(Number(val))) {
            const left = Number(val);
            const right = Number(operand);
            switch (op) {
                case ">": return left > right;
                case ">=": return left >= right;
                case "<": return left < right;
                case "<=": return left <= right;
                case "=": return left === right;
                case "!=": return left !== right;
            }
        }
        const leftStr = valueToFilterString(val).trim().toLowerCase();
        switch (op) {
            case "=": return leftStr === opLower;
            case "!=": return leftStr !== opLower;
            case ">": return leftStr > opLower;
            case ">=": return leftStr >= opLower;
            case "<": return leftStr < opLower;
            case "<=": return leftStr <= opLower;
        }
    }

    // Negation prefix: !term
    if (expr.startsWith("!") && expr.length > 1) {
        const term = expr.slice(1).trim().toLowerCase();
        return !valueToFilterString(val).toLowerCase().includes(term);
    }

    return valueToFilterString(val).toLowerCase().includes(lower);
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

export function compareGridValues(a, b, col, dir) {
    const aEmpty = a == null || String(a).trim() === "";
    const bEmpty = b == null || String(b).trim() === "";
    if (aEmpty && bEmpty) return 0;
    if (aEmpty) return 1; // Keep blanks at bottom regardless of sort direction
    if (bEmpty) return -1;

    let cmp;
    if (isNumericType(col.datasheetType)) {
        const na = Number(a);
        const nb = Number(b);
        if (Number.isFinite(na) && Number.isFinite(nb)) {
            cmp = na - nb;
        } else {
            cmp = String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: "base" });
        }
    } else if (col.datasheetType === "BOOLEAN") {
        const ba = (a === true || a === 1 || String(a).toLowerCase() === "true") ? 1 : 0;
        const bb = (b === true || b === 1 || String(b).toLowerCase() === "true") ? 1 : 0;
        cmp = ba - bb;
    } else if (col.datasheetType === "DATE" || col.datasheetType === "TIMESTAMP") {
        const ta = Date.parse(String(a));
        const tb = Date.parse(String(b));
        if (!Number.isNaN(ta) && !Number.isNaN(tb)) {
            cmp = ta - tb;
        } else {
            cmp = String(a).localeCompare(String(b));
        }
    } else if (col.datasheetType === "UUID") {
        cmp = valueToFilterString(a).toLowerCase().localeCompare(valueToFilterString(b).toLowerCase());
    } else {
        cmp = valueToFilterString(a).localeCompare(valueToFilterString(b), undefined, { numeric: true, sensitivity: "base" });
    }
    return dir === "desc" ? -cmp : cmp;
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

export function updateFilterBarControls() {
    if (!els.gridBar) return;
    els.gridSearchClear.classList.toggle("hidden", state.globalFilter === "");
    els.clearFiltersBtn.classList.toggle("hidden", !hasActiveFiltersOrSort());
    els.toggleFiltersBtn.classList.toggle("active", state.showFilterRow);
    if (els.arrangeSortColsBtn) {
        const canArrange = state.sortSpecs.length > 1 && (state.schema?.columns?.length || 0) > 1;
        els.arrangeSortColsBtn.disabled = !canArrange;
    }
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
    updateRowSelectionControls(visibleRows);
}

export function clearSelectedRows() {
    state.selectedRowPks.clear();
    els.gridBody.querySelectorAll("tr.row-multi-selected").forEach(tr => tr.classList.remove("row-multi-selected"));
    els.gridBody.querySelectorAll("input.row-select-cb").forEach(cb => {
        cb.checked = false;
    });
    updateRowSelectionControls();
}

export function clearAllFilters() {
    state.globalFilter = "";
    state.colFilters = {};
    state.sortSpecs = [];
    state.selectedRowIdx = null;
    state.activeCell = null;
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

export function startColumnResize(e, colName, colEl, thEl) {
    e.preventDefault();
    e.stopPropagation();
    const resizer = e.currentTarget;
    resizer.classList.add("resizing");
    const startX = e.clientX;
    const startWidth = thEl.getBoundingClientRect().width;

    const onMove = (moveEvent) => {
        const nextWidth = Math.max(70, Math.round(startWidth + (moveEvent.clientX - startX)));
        colEl.style.width = `${nextWidth}px`;
        setColWidth(colName, nextWidth);
    };

    const onUp = () => {
        resizer.classList.remove("resizing");
        document.removeEventListener("mousemove", onMove);
        document.removeEventListener("mouseup", onUp);
    };

    document.addEventListener("mousemove", onMove);
    document.addEventListener("mouseup", onUp);
}

export function findColumnLookup(colName) {
    if (!colName || !state.schema || !Array.isArray(state.schema.lookups)) return null;
    const target = String(colName).toLowerCase();
    return state.schema.lookups.find(l => l.columnName && l.columnName.toLowerCase() === target) || null;
}
