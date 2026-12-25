import { actions as appActions } from "./actions.js";
import { ROW_DELETE_SVG, VIRTUAL_ROW_HEIGHT } from "./constants.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { getCustomTypeDef } from "./utils.js";
import {
    canAddColumns,
    canInsertOrDeleteRows,
    ensureTrailingBlankRow,
    isServerPaginatedView,
    updatePaginationBar
} from "./view-state.js";
import {
    computeVirtualWindow,
    defaultColWidth,
    getColWidth,
    getOrderedColumns,
    getProcessedRows,
    getRowKey,
    hasActiveFiltersOrSort,
    hasRowIdentity,
    isColumnResizeActive,
    pruneSelectedRowPks,
    setColWidth,
    setColumnOrder,
    startColumnResize,
    toggleColumnSort,
    updateFilterBarControls,
    updateGridStats,
    updateLayoutToggleControls,
    updateRowSelectionControls
} from "./grid-model.js";
import { createColumnDragController, createColumnDragHandle } from "./grid-col-dnd.js";
import { closeLookupDropdown } from "./grid-lookups.js";
import { createColumnFilterControl, populateExistingValueCell } from "./grid-cells.js";
import { formatEditorsSummary } from "../shared/row-editing-utils.js";
import { getFrontendClientId } from "./connection.js";
import { deleteRow, renderPendingInsertRow } from "./grid-mutations.js";
import { renderRecordView, renderRecordViewBody } from "./record-view.js";

const mainGridColDnd = createColumnDragController({
    getOrderedColNames: () => getOrderedColumns(state.schema).map(c => c.name),
    getScrollContainer: () => els.gridContainer,
    getLeftStickyWidth: () => parseInt(els.dataGrid?.style.getPropertyValue("--row-gutter-width") || "84", 10) || 84,
    isResizeActive: isColumnResizeActive,
    onDragStart: () => closeLookupDropdown(),
    onReorder: (nextOrder) => {
        setColumnOrder(nextOrder);
    }
});

export function renderGrid() {
    const schema = state.schema;
    if (!schema) return;
    ensureTrailingBlankRow();
    els.gridBar.classList.remove("hidden");
    updateLayoutToggleControls();

    const isRecord = state.gridLayoutMode === "record";
    if (els.dataGrid) {
        els.dataGrid.classList.toggle("hidden", isRecord);
    }
    if (els.recordView) {
        els.recordView.classList.toggle("hidden", !isRecord);
    }
    if (els.gridContainer) {
        els.gridContainer.classList.toggle("is-record-mode", isRecord);
    }
    if (isRecord) {
        renderRecordView();
        return;
    }

    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showAddCol = canAddColumns();
    const showDeleteCol = canInsertOrDeleteRows() && hasRowIdentity(schema);
    const showRowActionCol = showDeleteCol || state.pendingInserts.length > 0;
    const gutterWidth = (showAddCol || showRowActionCol) ? 84 : 46;

    const orderedColumns = getOrderedColumns(schema);

    if (els.dataGrid) {
        els.dataGrid.style.setProperty("--row-gutter-width", `${gutterWidth}px`);
        els.dataGrid.style.minWidth = orderedColumns.length === 0 ? "100%" : "";
    }

    // 1. Colgroup for predictable, resizable column widths
    els.gridColgroup.innerHTML = "";
    const colElements = new Map();

    const colGutter = document.createElement("col");
    colGutter.style.width = `${gutterWidth}px`;
    els.gridColgroup.appendChild(colGutter);

    if (showTryCol) {
        const cTry = document.createElement("col");
        cTry.style.width = "60px";
        els.gridColgroup.appendChild(cTry);
    }
    for (const col of orderedColumns) {
        const c = document.createElement("col");
        c.style.width = `${getColWidth(col)}px`;
        els.gridColgroup.appendChild(c);
        colElements.set(col.name, c);
    }

    // 2. Table Header Row (with sort + column resizers + drag-and-drop reorder)
    mainGridColDnd.reset();
    els.gridHead.innerHTML = "";
    const trHead = document.createElement("tr");
    trHead.className = "header-row";
    const canReorderCols = orderedColumns.length > 1;

    const thGutter = document.createElement("th");
    thGutter.className = "row-gutter-th";
    if (showAddCol) {
        thGutter.classList.add("has-add-col");
        const headWrap = document.createElement("div");
        headWrap.className = "row-gutter-head";

        const label = document.createElement("span");
        label.className = "row-gutter-label";
        label.textContent = "#";
        label.title = "Row number and row operations";

        const addColBtn = document.createElement("button");
        addColBtn.type = "button";
        addColBtn.className = "btn-add-col-header";
        addColBtn.textContent = "+ Col";
        addColBtn.title = `Add a new column to ${state.activeView.table}`;
        addColBtn.setAttribute("aria-label", "Add Column");
        addColBtn.addEventListener("click", appActions.openAddColumnModal);

        headWrap.append(label, addColBtn);
        thGutter.appendChild(headWrap);
    } else {
        thGutter.innerHTML = `#<span class="col-type">ROW</span>`;
    }
    trHead.appendChild(thGutter);

    if (showTryCol) {
        const thAction = document.createElement("th");
        thAction.innerHTML = `Try<span class="col-type">ACTION</span>`;
        trHead.appendChild(thAction);
    }

    for (const col of orderedColumns) {
        const th = document.createElement("th");
        th.className = "sortable-col";
        const sortIdx = state.sortSpecs.findIndex(s => s.col === col.name);
        const sortSpec = sortIdx >= 0 ? state.sortSpecs[sortIdx] : null;
        if (sortSpec) {
            th.classList.add("is-sorted");
        }

        const titleRow = document.createElement("div");
        titleRow.className = "th-title-row";

        const customDef = getCustomTypeDef(col.customType);
        const displayType = col.customType ? `${col.customType} (${col.datasheetType})` : col.datasheetType;

        const nameSpan = document.createElement("span");
        nameSpan.className = "th-name";
        nameSpan.textContent = `${col.name}${col.primaryKey ? " (PK)" : ""}`;
        nameSpan.title = `${col.name} (${displayType})${customDef?.description ? ` — ${customDef.description}` : ""} — Click to cycle sort (asc → desc → off); multiple columns stay active${canReorderCols ? "; drag header to reorder" : ""}`;

        const sortSpan = document.createElement("span");
        sortSpan.className = "sort-indicator";
        if (sortSpec) {
            const glyphSpan = document.createElement("span");
            glyphSpan.className = "sort-glyph";
            glyphSpan.textContent = sortSpec.dir === "asc" ? "▲" : "▼";
            sortSpan.appendChild(glyphSpan);
            if (state.sortSpecs.length > 1) {
                const rankSpan = document.createElement("span");
                rankSpan.className = "sort-rank";
                rankSpan.textContent = String(sortIdx + 1);
                rankSpan.title = `Sort priority ${sortIdx + 1}`;
                sortSpan.appendChild(rankSpan);
            }
        } else {
            sortSpan.textContent = "⇅";
        }

        if (canReorderCols) {
            titleRow.append(createColumnDragHandle(col.name), nameSpan, sortSpan);
        } else {
            titleRow.append(nameSpan, sortSpan);
        }

        const typeSpan = document.createElement("span");
        typeSpan.className = col.customType ? "col-type col-type-custom" : "col-type";
        typeSpan.textContent = col.customType || col.datasheetType;
        if (customDef) {
            typeSpan.title = `Custom type '${col.customType}' (stored as ${col.datasheetType})${customDef.description ? `: ${customDef.description}` : ""}`;
        }

        const resizer = document.createElement("div");
        resizer.className = "col-resizer";
        resizer.draggable = false;
        resizer.title = "Drag to resize column (double-click to reset)";
        resizer.addEventListener("dragstart", (e) => {
            e.preventDefault();
            e.stopPropagation();
        });
        resizer.addEventListener("mousedown", (e) => startColumnResize(
            e,
            col.name,
            colElements.get(col.name),
            th,
            () => mainGridColDnd.suppressClickBriefly(150)
        ));
        resizer.addEventListener("click", (e) => e.stopPropagation());
        resizer.addEventListener("dblclick", (e) => {
            e.stopPropagation();
            const defWidth = defaultColWidth(col);
            colElements.get(col.name).style.width = `${defWidth}px`;
            setColWidth(col.name, defWidth);
        });

        th.append(titleRow, typeSpan, resizer);
        mainGridColDnd.attachHeaderCell(th, col.name, { canReorder: canReorderCols });
        th.addEventListener("click", (e) => {
            if (e.target.closest(".col-resizer, .col-drag-handle")) return;
            if (mainGridColDnd.shouldSuppressClick()) return;
            toggleColumnSort(col.name);
        });
        trHead.appendChild(th);
    }

    els.gridHead.appendChild(trHead);

    // 3. Per-column Filter Row (preserved while typing into filter inputs)
    if (state.showFilterRow && orderedColumns.length > 0) {
        const trFilter = document.createElement("tr");
        trFilter.className = "filter-row";

        const thGutterFilter = document.createElement("th");
        thGutterFilter.className = "row-gutter-th row-gutter-filter-th";
        thGutterFilter.title = "Per-column filter row";
        thGutterFilter.textContent = "⌕";
        trFilter.appendChild(thGutterFilter);

        if (showTryCol) {
            trFilter.appendChild(document.createElement("th"));
        }

        for (const col of orderedColumns) {
            const thF = document.createElement("th");
            thF.appendChild(createColumnFilterControl(col, { idPrefix: "col-filter-dl" }));
            trFilter.appendChild(thF);
            mainGridColDnd.attachFilterCell(thF, col.name, { canReorder: canReorderCols });
        }

        els.gridHead.appendChild(trFilter);
    }

    updateFilterBarControls();
    renderGridBody();
}

export function createVirtualSpacerRow(colSpan, heightPx) {
    const tr = document.createElement("tr");
    tr.className = "virtual-spacer";
    tr.setAttribute("aria-hidden", "true");
    const td = document.createElement("td");
    td.colSpan = colSpan;
    td.style.height = `${Math.max(0, Math.round(heightPx))}px`;
    tr.appendChild(td);
    return tr;
}

export function renderGridBody() {
    const schema = state.schema;
    if (!schema) return;
    ensureTrailingBlankRow();

    const isRecord = state.gridLayoutMode === "record";
    if (els.dataGrid) {
        els.dataGrid.classList.toggle("hidden", isRecord);
    }
    if (els.recordView) {
        els.recordView.classList.toggle("hidden", !isRecord);
    }
    if (els.gridContainer) {
        els.gridContainer.classList.toggle("is-record-mode", isRecord);
    }
    if (isRecord) {
        renderRecordViewBody();
        return;
    }

    const prevActiveEl = document.activeElement;
    const activeNewRow = prevActiveEl && els.gridBody.contains(prevActiveEl) ? prevActiveEl.closest("tr.new-row") : null;
    const restoreTempId = activeNewRow ? activeNewRow.dataset.tempId : null;
    const restoreColName = activeNewRow ? prevActiveEl.dataset.colName : null;

    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showDeleteCol = canInsertOrDeleteRows() && hasRowIdentity(schema);
    const orderedColumns = getOrderedColumns(schema);
    const colSpan = 1 + (showTryCol ? 1 : 0) + orderedColumns.length;

    const visibleRows = getProcessedRows();
    pruneSelectedRowPks(visibleRows);
    updateGridStats(visibleRows);
    updateRowSelectionControls(visibleRows);

    const isServerPaged = isServerPaginatedView();
    const isVirtualized = isServerPaged && state.paginationMode === "infinite" && visibleRows.length > 0;
    const prevScrollTop = isVirtualized && els.gridContainer ? els.gridContainer.scrollTop : null;
    if (els.dataGrid) {
        els.dataGrid.classList.toggle("is-virtualized", isVirtualized);
    }

    if (visibleRows.length === 0 && state.pendingInserts.length === 0) {
        state.virtualStart = 0;
        state.virtualEnd = 0;
        const trEmpty = document.createElement("tr");
        trEmpty.className = "grid-empty-row";
        const tdEmpty = document.createElement("td");
        tdEmpty.colSpan = colSpan;
        tdEmpty.textContent = (state.rows.length > 0 || hasActiveFiltersOrSort())
            ? "No rows match the active filter(s). Click Clear to show all rows."
            : "No rows to display.";
        trEmpty.appendChild(tdEmpty);
        els.gridBody.replaceChildren(trEmpty);
        updatePaginationBar(0);
        return;
    }

    let startIdx = 0;
    let endIdx = visibleRows.length;
    if (isVirtualized) {
        const win = computeVirtualWindow(visibleRows.length);
        startIdx = win.startIdx;
        endIdx = win.endIdx;
    }
    state.virtualStart = startIdx;
    state.virtualEnd = endIdx;

    const fragment = document.createDocumentFragment();
    if (isVirtualized && startIdx > 0) {
        fragment.appendChild(createVirtualSpacerRow(colSpan, startIdx * VIRTUAL_ROW_HEIGHT));
    }

    const rowNumberOffset = (isServerPaged && state.paginationMode === "pages")
        ? (state.currentPageIndex - 1) * state.pageSize
        : 0;

    for (let rowIdx = startIdx; rowIdx < endIdx; rowIdx++) {
        const row = visibleRows[rowIdx];
        const tr = document.createElement("tr");
        if (state.selectedRowIdx === rowIdx) {
            tr.classList.add("row-selected");
        }
        const pkVal = getRowKey(row, schema);
        const pkKey = pkVal != null ? String(pkVal) : null;
        if (pkKey !== null) {
            tr.dataset.pkKey = pkKey;
        }
        const isStaleRow = pkKey !== null && state.staleRows instanceof Map && state.staleRows.has(pkKey);
        if (isStaleRow) {
            tr.classList.add("row-stale");
        }
        const remoteEditors = pkKey !== null && state.remoteRowEditors instanceof Map
            ? state.remoteRowEditors.get(pkKey)
            : null;
        const remoteSummary = remoteEditors ? formatEditorsSummary(remoteEditors, getFrontendClientId()) : "";
        if (remoteSummary) {
            tr.classList.add("row-remote-editing");
            tr.dataset.remoteEditors = remoteSummary;
        }
        if (showDeleteCol && pkKey !== null) {
            if (state.selectedRowPks.has(pkKey)) {
                tr.classList.add("row-multi-selected");
            }
        }

        // Anchored left-side view: multi-select checkbox + row number + row operations
        const tdGutter = document.createElement("td");
        tdGutter.className = "row-gutter-td";
        tdGutter.addEventListener("click", (e) => {
            if (e.target.closest("button, input")) return;
            state.selectedRowIdx = state.selectedRowIdx === rowIdx ? null : rowIdx;
            els.gridBody.querySelectorAll("tr.row-selected").forEach(el => el.classList.remove("row-selected"));
            if (state.selectedRowIdx === rowIdx) {
                tr.classList.add("row-selected");
            }
        });
        const rowNumText = String(rowNumberOffset + rowIdx + 1);
        if (showDeleteCol && pkVal !== null) {
            tdGutter.classList.add("has-row-ops");
            tdGutter.title = "Check to select row or click row number to highlight";
            const content = document.createElement("div");
            content.className = "row-gutter-content";

            const selectCb = document.createElement("input");
            selectCb.type = "checkbox";
            selectCb.className = "row-select-cb";
            selectCb.checked = state.selectedRowPks.has(pkKey);
            selectCb.title = `Select row ${pkVal}`;
            selectCb.setAttribute("aria-label", `Select row ${pkVal}`);
            selectCb.addEventListener("click", (e) => e.stopPropagation());
            selectCb.addEventListener("change", () => {
                if (selectCb.checked) {
                    state.selectedRowPks.set(pkKey, pkVal);
                    tr.classList.add("row-multi-selected");
                } else {
                    state.selectedRowPks.delete(pkKey);
                    tr.classList.remove("row-multi-selected");
                }
                updateRowSelectionControls(visibleRows);
            });

            const numSpan = document.createElement("span");
            numSpan.className = "row-gutter-num";
            numSpan.textContent = rowNumText;

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini row-op-btn";
            delBtn.title = `Delete row ${pkVal}`;
            delBtn.setAttribute("aria-label", `Delete row ${pkVal}`);
            delBtn.innerHTML = ROW_DELETE_SVG;
            delBtn.addEventListener("click", (e) => {
                e.stopPropagation();
                void deleteRow(pkVal);
            });

            content.append(selectCb, numSpan, delBtn);
            tdGutter.appendChild(content);
        } else {
            tdGutter.textContent = rowNumText;
            tdGutter.title = "Click to select row";
        }
        if (remoteSummary) {
            const dot = document.createElement("span");
            dot.className = "row-editing-dot";
            const label = `Unsaved edits by ${remoteSummary}`;
            dot.title = label;
            dot.setAttribute("aria-label", label);
            tdGutter.appendChild(dot);
        }
        tr.appendChild(tdGutter);

        if (showTryCol) {
            const tdAct = document.createElement("td");
            const tryBtn = document.createElement("button");
            tryBtn.className = "btn-mini";
            tryBtn.textContent = "Try";
            tryBtn.addEventListener("click", () => {
                if (isRestOps) {
                    appActions.openRestProxyTryEndpoint(state.activeView.id, row);
                } else {
                    appActions.openHostedTryEndpoint(row);
                }
            });
            tdAct.appendChild(tryBtn);
            tr.appendChild(tdAct);
        }

        for (const col of orderedColumns) {
            const td = document.createElement("td");
            populateExistingValueCell({
                td,
                rowEl: tr,
                focusTargetRowEl: tr,
                col,
                row,
                rowIdx,
                pkVal,
                pkKey,
                isStaleRow,
                isEndpoints,
                isRestOps,
                visibleRows,
                jsonTruncateLen: 60
            });
            tr.appendChild(td);
        }

        fragment.appendChild(tr);
    }

    if (isVirtualized && endIdx < visibleRows.length) {
        fragment.appendChild(createVirtualSpacerRow(colSpan, (visibleRows.length - endIdx) * VIRTUAL_ROW_HEIGHT));
    }

    if (visibleRows.length === 0 && (state.rows.length > 0 || hasActiveFiltersOrSort())) {
        const trEmpty = document.createElement("tr");
        trEmpty.className = "grid-empty-row";
        const tdEmpty = document.createElement("td");
        tdEmpty.colSpan = colSpan;
        tdEmpty.textContent = "No rows match the active filter(s). Click Clear to show all rows.";
        trEmpty.appendChild(tdEmpty);
        fragment.appendChild(trEmpty);
    }

    state.pendingInserts.forEach((pending, idx) => {
        const navRowIdx = visibleRows.length + idx;
        fragment.appendChild(
            renderPendingInsertRow(pending, schema, showTryCol, navRowIdx, visibleRows)
        );
    });

    els.gridBody.replaceChildren(fragment);
    if (prevScrollTop !== null && els.gridContainer && Math.abs(els.gridContainer.scrollTop - prevScrollTop) > 1) {
        els.gridContainer.scrollTop = prevScrollTop;
    }
    if (restoreTempId && restoreColName) {
        const escapedTemp = CSS.escape(restoreTempId);
        const escapedCol = CSS.escape(restoreColName);
        const restored = els.gridBody.querySelector(`tr.new-row[data-temp-id="${escapedTemp}"] [data-col-name="${escapedCol}"]`);
        if (restored && document.activeElement !== restored) {
            restored.focus({ preventScroll: true });
        }
    }
    updatePaginationBar(visibleRows.length);
}
