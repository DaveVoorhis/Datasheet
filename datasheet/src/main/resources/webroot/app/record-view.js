import { actions as appActions } from "./actions.js";
import { ROW_CHECK_SVG, ROW_DELETE_SVG } from "./constants.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { writeStorage } from "./storage.js";
import { getCustomTypeDef } from "./utils.js";
import {
    canAddColumns,
    canInsertOrDeleteRows,
    ensureTrailingBlankRow,
    getDirtyPendingInserts,
    isPendingInsertDirty,
    isServerPaginatedView,
    updatePaginationBar
} from "./view-state.js";
import {
    activeViewKey,
    getOrderedColumns,
    getProcessedRows,
    getRowKey,
    hasActiveFiltersOrSort,
    hasRowIdentity,
    isColumnResizeActive,
    pruneSelectedRowPks,
    setColumnOrder,
    toggleColumnSort,
    updateFilterBarControls,
    updateGridStats,
    updateRowSelectionControls
} from "./grid-model.js";
import { createColumnDragController, createColumnDragHandle } from "./grid-col-dnd.js";
import { closeLookupDropdown } from "./grid-lookups.js";
import {
    createColumnFilterControl,
    populateExistingValueCell,
    populatePendingInsertValueCell
} from "./grid-cells.js";
import { deleteRow, discardPendingInsert, commitSingleInsert } from "./grid-mutations.js";
import { formatEditorsSummary } from "../shared/row-editing-utils.js";
import { getFrontendClientId } from "./connection.js";

const DEFAULT_LABEL_WIDTH = 230;
const MIN_LABEL_WIDTH = 140;
const MAX_LABEL_WIDTH = 440;
const RECORD_LABEL_WIDTH_KEY = "datasheet.recordLabelWidth";

let labelResizeActive = false;

const recordFieldDnd = createColumnDragController({
    axis: "vertical",
    getOrderedColNames: () => getOrderedColumns(state.schema).map(c => c.name),
    getScrollContainer: () => els.gridContainer,
    getTopStickyHeight: () => {
        const header = els.recordView?.querySelector(".record-view-header");
        const thead = els.recordView?.querySelector(".record-fields-table thead");
        return (header?.getBoundingClientRect().height || 44) + (thead?.getBoundingClientRect().height || 32);
    },
    isResizeActive: () => labelResizeActive || isColumnResizeActive(),
    onDragStart: () => closeLookupDropdown(),
    onReorder: (nextOrder) => {
        setColumnOrder(nextOrder);
    }
});

function clampLabelWidth(px) {
    const n = Number(px);
    if (!Number.isFinite(n)) return DEFAULT_LABEL_WIDTH;
    return Math.max(MIN_LABEL_WIDTH, Math.min(MAX_LABEL_WIDTH, Math.round(n)));
}

function startLabelColumnResize(e, labelColEl, thEl) {
    e.preventDefault();
    e.stopPropagation();
    const resizer = e.currentTarget;
    resizer.classList.add("resizing");
    labelResizeActive = true;
    const startX = e.clientX;
    const startWidth = thEl.getBoundingClientRect().width;

    const onMove = (moveEvent) => {
        const nextWidth = clampLabelWidth(startWidth + (moveEvent.clientX - startX));
        state.recordLabelWidth = nextWidth;
        if (labelColEl) labelColEl.style.width = `${nextWidth}px`;
    };

    const finish = () => {
        document.removeEventListener("mousemove", onMove);
        document.removeEventListener("mouseup", finish);
        window.removeEventListener("blur", finish);
        labelResizeActive = false;
        resizer.classList.remove("resizing");
        writeStorage(RECORD_LABEL_WIDTH_KEY, String(state.recordLabelWidth));
        recordFieldDnd.suppressClickBriefly(150);
    };

    document.addEventListener("mousemove", onMove);
    document.addEventListener("mouseup", finish);
    window.addEventListener("blur", finish);
}

function getFocusableValueControls(tbody) {
    if (!tbody) return [];
    return Array.from(
        tbody.querySelectorAll(
            'td.rv-value-td input:not([disabled]), td.rv-value-td select:not([disabled]), td.rv-value-td textarea:not([disabled]), td.rv-value-td button:not([disabled])'
        )
    ).filter(el => el.tabIndex !== -1 && el.offsetParent !== null);
}

function getFocusableFilterControls(tbody) {
    if (!tbody) return [];
    return Array.from(
        tbody.querySelectorAll(
            'td.rv-filter-td input:not([disabled]), td.rv-filter-td select:not([disabled])'
        )
    ).filter(el => el.offsetParent !== null);
}

function getFocusableFieldInputs(tbody) {
    if (!tbody) return [];
    return Array.from(
        tbody.querySelectorAll(
            'td.rv-value-td input[data-col-name]:not([disabled]), td.rv-value-td select[data-col-name]:not([disabled]), td.rv-value-td textarea[data-col-name]:not([disabled])'
        )
    ).filter(el => !el.classList.contains("col-filter-input") && !el.classList.contains("col-filter-select"));
}

export function focusAdjacentRecordField(currentColName, delta) {
    const tbody = els.recordView?.querySelector(".record-fields-tbody");
    if (!tbody) return;
    const fields = getFocusableFieldInputs(tbody);
    if (fields.length === 0) return;
    const idx = fields.findIndex(el => el.dataset.colName === currentColName);
    if (idx < 0) return;
    const nextIdx = idx + delta;
    if (nextIdx < 0 || nextIdx >= fields.length) return;
    const target = fields[nextIdx];
    target.focus();
    if (typeof target.select === "function" && target.tagName === "INPUT" && target.type !== "checkbox") {
        target.select();
    }
}

export function focusRecordNewRowFirstEditable() {
    const tbody = els.recordView?.querySelector(".record-fields-tbody");
    if (!tbody) return;
    const focusTarget =
        tbody.querySelector('td.rv-value-td input.cell-input[data-auto-pk="false"]') ||
        tbody.querySelector('td.rv-value-td input[type="checkbox"]') ||
        tbody.querySelector("td.rv-value-td input.cell-input");
    if (focusTarget) {
        focusTarget.focus({ preventScroll: true });
        focusTarget.scrollIntoView({ block: "nearest", inline: "nearest" });
    }
}

function computeScaffoldSignature(orderedColumns) {
    const colsSig = orderedColumns
        .map(c => `${c.name}:${c.primaryKey ? 1 : 0}:${c.datasheetType}:${c.customType || ""}`)
        .join("|");
    const sortSig = state.sortSpecs.map(s => `${s.col}:${s.dir}`).join(",");
    return [
        activeViewKey(),
        colsSig,
        state.showFilterRow ? "F1" : "F0",
        canAddColumns() ? "A1" : "A0",
        sortSig
    ].join(";;");
}

function resolveRecordSlot(visibleRows) {
    if (state.recordViewNewTempId != null) {
        const matched = state.pendingInserts.find(p => p.tempId === state.recordViewNewTempId) || null;
        if (matched) {
            return { mode: "new", pending: matched, row: null, rowIdx: -1 };
        }
        state.recordViewNewTempId = null;
    }

    if (visibleRows.length > 0) {
        const clamped = Math.max(0, Math.min(visibleRows.length - 1, Number(state.recordViewIndex) || 0));
        state.recordViewIndex = clamped;
        return { mode: "existing", pending: null, row: visibleRows[clamped], rowIdx: clamped };
    }

    const dirtyInserts = getDirtyPendingInserts();
    if (dirtyInserts.length > 0) {
        state.recordViewNewTempId = dirtyInserts[0].tempId;
        return { mode: "new", pending: dirtyInserts[0], row: null, rowIdx: -1 };
    }

    if (!hasActiveFiltersOrSort() && state.pendingInserts.length > 0) {
        const blank = state.pendingInserts[state.pendingInserts.length - 1];
        state.recordViewNewTempId = blank.tempId;
        return { mode: "new", pending: blank, row: null, rowIdx: -1 };
    }

    return { mode: "empty", pending: null, row: null, rowIdx: -1 };
}

function buildRecordViewScaffold(schema, orderedColumns) {
    recordFieldDnd.reset();
    els.recordView.innerHTML = "";

    const card = document.createElement("div");
    card.className = "record-view-card";
    card.dataset.recordScope = "true";

    const header = document.createElement("div");
    header.className = "record-view-header";
    card.appendChild(header);

    const emptyBanner = document.createElement("div");
    emptyBanner.className = "record-empty-banner hidden";
    card.appendChild(emptyBanner);

    if (orderedColumns.length === 0) {
        const noCols = document.createElement("div");
        noCols.className = "record-no-columns";
        const msg = document.createElement("p");
        msg.textContent = "No columns are defined for this table.";
        noCols.appendChild(msg);
        if (canAddColumns()) {
            const addColBtn = document.createElement("button");
            addColBtn.type = "button";
            addColBtn.className = "btn btn-secondary";
            addColBtn.textContent = "+ Add Column";
            addColBtn.addEventListener("click", appActions.openAddColumnModal);
            noCols.appendChild(addColBtn);
        }
        card.appendChild(noCols);
        els.recordView.appendChild(card);
        els.recordView.dataset.scaffoldSig = computeScaffoldSignature(orderedColumns);
        return;
    }

    const table = document.createElement("table");
    table.className = "record-fields-table";

    const colgroup = document.createElement("colgroup");
    const colLabel = document.createElement("col");
    colLabel.className = "rv-col-label";
    colLabel.style.width = `${clampLabelWidth(state.recordLabelWidth)}px`;
    const colVal = document.createElement("col");
    colVal.className = "rv-col-value";
    colgroup.append(colLabel, colVal);
    if (state.showFilterRow) {
        const colFilter = document.createElement("col");
        colFilter.className = "rv-col-filter";
        colFilter.style.width = "190px";
        colgroup.appendChild(colFilter);
    }
    table.appendChild(colgroup);

    const thead = document.createElement("thead");
    const headTr = document.createElement("tr");
    headTr.className = "rv-table-head-row";

    const thFieldHead = document.createElement("th");
    thFieldHead.className = "rv-head-field-th";
    const headWrap = document.createElement("div");
    headWrap.className = "rv-head-field-wrap";
    const headLabel = document.createElement("span");
    headLabel.textContent = "Field";
    headWrap.appendChild(headLabel);
    if (canAddColumns()) {
        const addColBtn = document.createElement("button");
        addColBtn.type = "button";
        addColBtn.className = "btn-add-col-header rv-add-col-btn";
        addColBtn.textContent = "+ Col";
        addColBtn.title = `Add a new column to ${state.activeView?.table || "table"}`;
        addColBtn.setAttribute("aria-label", "Add Column");
        addColBtn.addEventListener("click", appActions.openAddColumnModal);
        headWrap.appendChild(addColBtn);
    }
    const resizer = document.createElement("div");
    resizer.className = "col-resizer";
    resizer.draggable = false;
    resizer.title = "Drag to resize field label column (double-click to reset)";
    resizer.addEventListener("dragstart", (e) => {
        e.preventDefault();
        e.stopPropagation();
    });
    resizer.addEventListener("mousedown", (e) => startLabelColumnResize(e, colLabel, thFieldHead));
    resizer.addEventListener("click", (e) => e.stopPropagation());
    resizer.addEventListener("dblclick", (e) => {
        e.stopPropagation();
        state.recordLabelWidth = DEFAULT_LABEL_WIDTH;
        colLabel.style.width = `${DEFAULT_LABEL_WIDTH}px`;
        writeStorage(RECORD_LABEL_WIDTH_KEY, String(DEFAULT_LABEL_WIDTH));
    });
    thFieldHead.append(headWrap, resizer);
    headTr.appendChild(thFieldHead);

    const thValHead = document.createElement("th");
    thValHead.className = "rv-head-value-th";
    thValHead.textContent = "Value";
    headTr.appendChild(thValHead);

    if (state.showFilterRow) {
        const thFilterHead = document.createElement("th");
        thFilterHead.className = "rv-head-filter-th";
        thFilterHead.textContent = "Filter";
        headTr.appendChild(thFilterHead);
    }

    thead.appendChild(headTr);
    table.appendChild(thead);

    const tbody = document.createElement("tbody");
    tbody.className = "record-fields-tbody";

    // Column-scoped Tab navigation inside value and filter columns
    tbody.addEventListener("keydown", (e) => {
        if (e.key !== "Tab" || e.ctrlKey || e.metaKey || e.altKey) return;
        const target = e.target;
        if (!(target instanceof HTMLElement)) return;
        if (target.closest("td.rv-value-td")) {
            const list = getFocusableValueControls(tbody);
            const idx = list.indexOf(target);
            if (idx < 0) return;
            const nextIdx = idx + (e.shiftKey ? -1 : 1);
            if (nextIdx >= 0 && nextIdx < list.length) {
                e.preventDefault();
                list[nextIdx].focus();
            }
        } else if (target.closest("td.rv-filter-td")) {
            const list = getFocusableFilterControls(tbody);
            const idx = list.indexOf(target);
            if (idx < 0) return;
            const nextIdx = idx + (e.shiftKey ? -1 : 1);
            if (nextIdx >= 0 && nextIdx < list.length) {
                e.preventDefault();
                list[nextIdx].focus();
            }
        }
    });

    const canReorderCols = orderedColumns.length > 1;
    for (const col of orderedColumns) {
        const tr = document.createElement("tr");
        tr.className = "rv-field-row";
        tr.dataset.colName = col.name;

        const th = document.createElement("th");
        th.className = "rv-field-th sortable-col";
        th.scope = "row";
        const sortIdx = state.sortSpecs.findIndex(s => s.col === col.name);
        const sortSpec = sortIdx >= 0 ? state.sortSpecs[sortIdx] : null;
        if (sortSpec) {
            th.classList.add("is-sorted");
        }

        const customDef = getCustomTypeDef(col.customType);
        const displayType = col.customType ? `${col.customType} (${col.datasheetType})` : col.datasheetType;

        const titleRow = document.createElement("div");
        titleRow.className = "th-title-row rv-field-title-row";

        const nameSpan = document.createElement("span");
        nameSpan.className = "th-name";
        nameSpan.textContent = `${col.name}${col.primaryKey ? " (PK)" : ""}`;
        nameSpan.title = `${col.name} (${displayType})${customDef?.description ? ` — ${customDef.description}` : ""} — Click to cycle sort (asc → desc → off); multiple columns stay active${canReorderCols ? "; drag field row to reorder" : ""}`;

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

        th.append(titleRow, typeSpan);
        recordFieldDnd.attachHeaderCell(th, col.name, { canReorder: canReorderCols });
        recordFieldDnd.attachRowDropTarget(tr, col.name, { canReorder: canReorderCols });
        th.addEventListener("click", (e) => {
            if (e.target.closest(".col-resizer, .col-drag-handle")) return;
            if (recordFieldDnd.shouldSuppressClick()) return;
            toggleColumnSort(col.name);
        });

        const tdVal = document.createElement("td");
        tdVal.className = "rv-value-td";
        tdVal.dataset.colName = col.name;

        tr.append(th, tdVal);

        if (state.showFilterRow) {
            const tdFilter = document.createElement("td");
            tdFilter.className = "rv-filter-td";
            tdFilter.dataset.colName = col.name;
            tdFilter.appendChild(createColumnFilterControl(col, { idPrefix: "rv-filter-dl" }));
            tr.appendChild(tdFilter);
        }

        tbody.appendChild(tr);
    }

    table.appendChild(tbody);
    card.appendChild(table);
    els.recordView.appendChild(card);
    els.recordView.dataset.scaffoldSig = computeScaffoldSignature(orderedColumns);
}

function renderRecordHeader(header, slot, visibleRows, schema) {
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;
    const showDeleteCol = canInsertOrDeleteRows() && hasRowIdentity(schema);
    const isServerPaged = isServerPaginatedView();
    const isPages = state.paginationMode === "pages";
    const pi = state.pageInfo;
    const dirtyInserts = getDirtyPendingInserts();

    const prevJumpFocused = document.activeElement?.id === "rv-jump-input";

    const navGroup = document.createElement("div");
    navGroup.className = "record-nav-group";

    const firstBtn = document.createElement("button");
    firstBtn.id = "rv-first-btn";
    firstBtn.type = "button";
    firstBtn.className = "btn-mini";
    firstBtn.textContent = "⏮";
    firstBtn.title = "First record";
    firstBtn.setAttribute("aria-label", "First record");

    const prevBtn = document.createElement("button");
    prevBtn.id = "rv-prev-btn";
    prevBtn.type = "button";
    prevBtn.className = "btn-mini";
    prevBtn.textContent = "◀ Prev";
    prevBtn.title = "Previous record (Alt+PageUp)";

    const nextBtn = document.createElement("button");
    nextBtn.id = "rv-next-btn";
    nextBtn.type = "button";
    nextBtn.className = "btn-mini";
    nextBtn.textContent = "Next ▶";
    nextBtn.title = "Next record (Alt+PageDown)";

    const lastBtn = document.createElement("button");
    lastBtn.id = "rv-last-btn";
    lastBtn.type = "button";
    lastBtn.className = "btn-mini";
    lastBtn.textContent = "⏭";
    lastBtn.title = "Last record";
    lastBtn.setAttribute("aria-label", "Last record");

    if (slot.mode === "new") {
        const hasPrevPage = Boolean(isServerPaged && isPages && (pi?.hasPrev || state.currentPageIndex > 1));
        firstBtn.disabled = visibleRows.length === 0 && !hasPrevPage;
        prevBtn.disabled = visibleRows.length === 0;
        const curDirtyIdx = dirtyInserts.findIndex(p => p.tempId === slot.pending?.tempId);
        nextBtn.disabled = !(curDirtyIdx >= 0 && curDirtyIdx < dirtyInserts.length - 1);
        lastBtn.disabled = visibleRows.length === 0;
    } else if (slot.mode === "existing") {
        const idx = slot.rowIdx;
        firstBtn.disabled = idx <= 0 && !(isServerPaged && isPages && (pi?.hasPrev || state.currentPageIndex > 1));
        prevBtn.disabled = idx <= 0 && !(isServerPaged && isPages && pi?.hasPrev);
        nextBtn.disabled = idx >= visibleRows.length - 1 && !(isServerPaged && pi?.hasMore);
        lastBtn.disabled = idx >= visibleRows.length - 1;
    } else {
        firstBtn.disabled = true;
        prevBtn.disabled = true;
        nextBtn.disabled = true;
        lastBtn.disabled = true;
    }

    firstBtn.addEventListener("click", () => void navigateRecord("first"));
    prevBtn.addEventListener("click", () => void navigateRecord("prev"));
    nextBtn.addEventListener("click", () => void navigateRecord("next"));
    lastBtn.addEventListener("click", () => void navigateRecord("last"));

    navGroup.append(firstBtn, prevBtn);

    if (slot.mode === "new") {
        const newBadge = document.createElement("span");
        newBadge.className = "record-new-badge";
        newBadge.textContent = isPendingInsertDirty(slot.pending)
            ? "New Record (unsaved)"
            : "New Record";
        navGroup.appendChild(newBadge);
        if (visibleRows.length > 0) {
            const existingHint = document.createElement("span");
            existingHint.className = "record-total-label";
            existingHint.textContent = `(${visibleRows.length} loaded)`;
            navGroup.appendChild(existingHint);
        }
    } else if (slot.mode === "empty") {
        const emptyLabel = document.createElement("span");
        emptyLabel.className = "record-total-label";
        emptyLabel.textContent = (state.rows.length > 0 || hasActiveFiltersOrSort())
            ? "0 matching records"
            : "0 records";
        navGroup.appendChild(emptyLabel);
    } else {
        const posWrap = document.createElement("span");
        posWrap.className = "record-position-wrap";

        const prefix = document.createElement("span");
        prefix.textContent = "Record";

        const jumpInput = document.createElement("input");
        jumpInput.id = "rv-jump-input";
        jumpInput.className = "record-jump-input";
        jumpInput.type = "number";
        jumpInput.min = "1";
        jumpInput.max = String(visibleRows.length);
        jumpInput.value = String(slot.rowIdx + 1);
        jumpInput.setAttribute("aria-label", "Record number");
        jumpInput.title = "Enter record number to jump to";
        jumpInput.addEventListener("change", () => {
            jumpToRecordNumber(jumpInput.value);
        });
        jumpInput.addEventListener("keydown", (e) => {
            if (e.key === "Enter") {
                e.preventDefault();
                jumpToRecordNumber(jumpInput.value);
            } else if (e.key === "Escape") {
                jumpInput.value = String(slot.rowIdx + 1);
                jumpInput.blur();
            }
        });

        const totalSpan = document.createElement("span");
        totalSpan.id = "rv-total-label";
        totalSpan.className = "record-total-label";
        if (isServerPaged && isPages && (pi?.hasMore || pi?.hasPrev)) {
            totalSpan.textContent = `of ${visibleRows.length} (page ${state.currentPageIndex})`;
        } else if (isServerPaged && !isPages && pi?.hasMore) {
            totalSpan.textContent = `of ${visibleRows.length}+`;
        } else {
            totalSpan.textContent = `of ${visibleRows.length}`;
        }

        posWrap.append(prefix, jumpInput, totalSpan);
        navGroup.appendChild(posWrap);
    }

    navGroup.append(nextBtn, lastBtn);

    if (canInsertOrDeleteRows()) {
        const newBtn = document.createElement("button");
        newBtn.id = "rv-new-btn";
        newBtn.type = "button";
        newBtn.className = "btn-mini";
        newBtn.textContent = "+ New";
        newBtn.title = "Create a new record";
        newBtn.disabled = slot.mode === "new" && !isPendingInsertDirty(slot.pending);
        newBtn.addEventListener("click", () => void navigateRecord("new"));
        navGroup.appendChild(newBtn);
    }

    const dirtyNewBtn = document.createElement("button");
    dirtyNewBtn.id = "rv-dirty-new-btn";
    dirtyNewBtn.type = "button";
    dirtyNewBtn.className = "btn-mini rv-dirty-new-btn";
    if (slot.mode !== "new" && dirtyInserts.length > 0) {
        dirtyNewBtn.textContent = `Unsaved New (${dirtyInserts.length})`;
        dirtyNewBtn.title = "Jump to unsaved new record";
    } else {
        dirtyNewBtn.classList.add("hidden");
    }
    dirtyNewBtn.addEventListener("click", () => void navigateRecord("jumpToPending"));
    navGroup.appendChild(dirtyNewBtn);

    const actionsGroup = document.createElement("div");
    actionsGroup.className = "record-actions-group";

    if (slot.mode === "existing") {
        const row = slot.row;
        const pkVal = getRowKey(row, schema);
        const pkKey = pkVal != null ? String(pkVal) : null;
        const remoteEditors = pkKey !== null && state.remoteRowEditors instanceof Map
            ? state.remoteRowEditors.get(pkKey)
            : null;
        const remoteSummary = remoteEditors ? formatEditorsSummary(remoteEditors, getFrontendClientId()) : "";

        const remotePill = document.createElement("span");
        remotePill.className = `rv-remote-pill${remoteSummary ? "" : " hidden"}`;
        remotePill.setAttribute("role", "status");
        if (remoteSummary) {
            remotePill.textContent = `Editing: ${remoteSummary}`;
            remotePill.title = `Unsaved edits by ${remoteSummary}`;
        }
        actionsGroup.appendChild(remotePill);

        const isStale = pkKey !== null && state.staleRows instanceof Map && state.staleRows.has(pkKey);
        const stalePill = document.createElement("span");
        stalePill.className = `rv-stale-pill${isStale ? "" : " hidden"}`;
        stalePill.setAttribute("role", "status");
        stalePill.textContent = "Stale";
        stalePill.title = "This record changed on the server while you have unsaved edits";
        actionsGroup.appendChild(stalePill);

        if (showTryCol) {
            const tryBtn = document.createElement("button");
            tryBtn.id = "rv-try-btn";
            tryBtn.type = "button";
            tryBtn.className = "btn-mini";
            tryBtn.textContent = "Try";
            tryBtn.title = "Try this endpoint or operation";
            tryBtn.addEventListener("click", () => {
                if (isRestOps) {
                    appActions.openRestProxyTryEndpoint(state.activeView.id, row);
                } else {
                    appActions.openHostedTryEndpoint(row);
                }
            });
            actionsGroup.appendChild(tryBtn);
        }

        if (showDeleteCol && pkVal !== null) {
            const selectLabel = document.createElement("label");
            selectLabel.className = "rv-select-label";
            selectLabel.title = `Select record ${pkKey} for batch deletion`;

            const selectCb = document.createElement("input");
            selectCb.id = "rv-select-cb";
            selectCb.type = "checkbox";
            selectCb.className = "row-select-cb";
            selectCb.checked = state.selectedRowPks.has(pkKey);
            selectCb.setAttribute("aria-label", `Select row ${pkVal}`);
            selectCb.addEventListener("change", () => {
                const card = els.recordView?.querySelector(".record-view-card");
                if (selectCb.checked) {
                    state.selectedRowPks.set(pkKey, pkVal);
                    card?.classList.add("row-multi-selected");
                } else {
                    state.selectedRowPks.delete(pkKey);
                    card?.classList.remove("row-multi-selected");
                }
                updateRowSelectionControls(getProcessedRows());
            });

            const selectText = document.createElement("span");
            selectText.textContent = "Select";
            selectLabel.append(selectCb, selectText);

            const delBtn = document.createElement("button");
            delBtn.id = "rv-delete-btn";
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini rv-delete-btn";
            delBtn.title = `Delete row ${pkVal}`;
            delBtn.setAttribute("aria-label", `Delete row ${pkVal}`);
            delBtn.innerHTML = `${ROW_DELETE_SVG}<span>Delete</span>`;
            delBtn.addEventListener("click", () => {
                void deleteRow(pkVal);
            });

            actionsGroup.append(selectLabel, delBtn);
        }
    } else if (slot.mode === "new" && slot.pending) {
        const pending = slot.pending;
        const insertBtn = document.createElement("button");
        insertBtn.id = "rv-insert-btn";
        insertBtn.type = "button";
        insertBtn.className = "btn-ok-mini rv-insert-btn";
        insertBtn.title = "Insert this record now";
        insertBtn.setAttribute("aria-label", "Insert this row now");
        insertBtn.innerHTML = `${ROW_CHECK_SVG}<span>Insert</span>`;
        insertBtn.addEventListener("click", () => {
            void commitSingleInsert(pending.tempId);
        });

        const discardBtn = document.createElement("button");
        discardBtn.id = "rv-discard-insert-btn";
        discardBtn.type = "button";
        discardBtn.className = `btn-danger-mini rv-discard-btn${isPendingInsertDirty(pending) ? "" : " hidden"}`;
        discardBtn.title = "Discard this unsaved new record";
        discardBtn.setAttribute("aria-label", "Discard unsaved row");
        discardBtn.innerHTML = `${ROW_DELETE_SVG}<span>Discard</span>`;
        discardBtn.addEventListener("click", () => {
            discardPendingInsert(pending.tempId);
        });

        actionsGroup.append(insertBtn, discardBtn);
    }

    header.replaceChildren(navGroup, actionsGroup);

    const card = els.recordView?.querySelector(".record-view-card");
    if (card) {
        window.requestAnimationFrame(() => {
            if (!header.isConnected || !card.isConnected) return;
            const h = Math.round(header.getBoundingClientRect().height);
            if (h > 0) card.style.setProperty("--rv-header-h", `${h}px`);
        });
    }

    if (prevJumpFocused) {
        const jumpEl = header.querySelector("#rv-jump-input");
        if (jumpEl) jumpEl.focus({ preventScroll: true });
    }
}

export function renderRecordView() {
    const schema = state.schema;
    if (!schema || !els.recordView) return;
    ensureTrailingBlankRow();
    els.gridBar.classList.remove("hidden");

    const orderedColumns = getOrderedColumns(schema);
    buildRecordViewScaffold(schema, orderedColumns);
    updateFilterBarControls();
    renderRecordViewBody();
}

export function renderRecordViewBody() {
    const schema = state.schema;
    if (!schema || !els.recordView) return;
    ensureTrailingBlankRow();

    const orderedColumns = getOrderedColumns(schema);
    const sig = computeScaffoldSignature(orderedColumns);
    if (!els.recordView.querySelector(".record-view-card") || els.recordView.dataset.scaffoldSig !== sig) {
        buildRecordViewScaffold(schema, orderedColumns);
    }

    const visibleRows = getProcessedRows();
    pruneSelectedRowPks(visibleRows);
    updateGridStats(visibleRows);
    updateRowSelectionControls(visibleRows);

    const card = els.recordView.querySelector(".record-view-card");
    const header = els.recordView.querySelector(".record-view-header");
    const emptyBanner = els.recordView.querySelector(".record-empty-banner");
    const tbody = els.recordView.querySelector(".record-fields-tbody");
    if (!card || !header || !emptyBanner) return;

    const slot = resolveRecordSlot(visibleRows);
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";

    card.classList.remove("new-row", "row-stale", "row-remote-editing", "row-multi-selected", "is-active-row");
    delete card.dataset.pkKey;
    delete card.dataset.tempId;
    delete card.dataset.remoteEditors;

    if (slot.mode === "existing") {
        state.selectedRowIdx = slot.rowIdx;
        const pkVal = getRowKey(slot.row, schema);
        const pkKey = pkVal != null ? String(pkVal) : null;
        if (pkKey !== null) {
            card.dataset.pkKey = pkKey;
            if (state.staleRows instanceof Map && state.staleRows.has(pkKey)) {
                card.classList.add("row-stale");
            }
            if (state.selectedRowPks.has(pkKey)) {
                card.classList.add("row-multi-selected");
            }
            const remoteEditors = state.remoteRowEditors instanceof Map
                ? state.remoteRowEditors.get(pkKey)
                : null;
            const remoteSummary = remoteEditors ? formatEditorsSummary(remoteEditors, getFrontendClientId()) : "";
            if (remoteSummary) {
                card.classList.add("row-remote-editing");
                card.dataset.remoteEditors = remoteSummary;
            }
        }
        emptyBanner.classList.add("hidden");
    } else if (slot.mode === "new" && slot.pending) {
        state.selectedRowIdx = null;
        card.classList.add("new-row");
        card.dataset.tempId = String(slot.pending.tempId);
        emptyBanner.classList.add("hidden");
    } else {
        state.selectedRowIdx = null;
        emptyBanner.classList.remove("hidden");
        emptyBanner.textContent = (state.rows.length > 0 || hasActiveFiltersOrSort())
            ? "No rows match the active filter(s). Click Clear to show all rows."
            : "No rows to display.";
    }

    renderRecordHeader(header, slot, visibleRows, schema);

    if (tbody) {
        const colByName = new Map(orderedColumns.map(c => [c.name, c]));
        tbody.querySelectorAll("tr.rv-field-row").forEach(rowTr => {
            const colName = rowTr.dataset.colName;
            const col = colByName.get(colName);
            const tdVal = rowTr.querySelector("td.rv-value-td");
            if (!col || !tdVal) return;

            tdVal.className = "rv-value-td";
            tdVal.innerHTML = "";
            rowTr.classList.remove("is-active-row");

            if (slot.mode === "existing") {
                const pkVal = getRowKey(slot.row, schema);
                const pkKey = pkVal != null ? String(pkVal) : null;
                const isStaleRow = pkKey !== null && state.staleRows instanceof Map && state.staleRows.has(pkKey);
                populateExistingValueCell({
                    td: tdVal,
                    rowEl: card,
                    focusTargetRowEl: rowTr,
                    col,
                    row: slot.row,
                    rowIdx: slot.rowIdx,
                    pkVal,
                    pkKey,
                    isStaleRow,
                    isEndpoints,
                    isRestOps,
                    visibleRows,
                    onNavigateVertical: (delta, name) => focusAdjacentRecordField(name, delta),
                    jsonTruncateLen: 140
                });
            } else if (slot.mode === "new" && slot.pending) {
                const pendingIdx = state.pendingInserts.indexOf(slot.pending);
                const navRowIdx = visibleRows.length + Math.max(0, pendingIdx);
                populatePendingInsertValueCell({
                    td: tdVal,
                    rowEl: card,
                    focusTargetRowEl: rowTr,
                    col,
                    pending: slot.pending,
                    navRowIdx,
                    visibleRows,
                    onNavigateVertical: (delta, name) => focusAdjacentRecordField(name, delta),
                    jsonTruncateLen: 140
                });
            } else {
                tdVal.classList.add("rv-value-empty");
                tdVal.textContent = "—";
            }
        });
    }

    updatePaginationBar(visibleRows.length);
}

export async function navigateRecord(action) {
    if (!state.schema) return;
    const visibleRows = getProcessedRows();
    const isServerPaged = isServerPaginatedView();
    const isPages = state.paginationMode === "pages";
    const pi = state.pageInfo;

    if (action === "first") {
        if (isServerPaged && isPages && (state.currentPageIndex > 1 || pi?.hasPrev)) {
            await appActions.navigatePage("first", { recordLanding: "first" });
            return;
        }
        state.recordViewNewTempId = null;
        state.recordViewIndex = 0;
        renderRecordViewBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        return;
    }

    if (action === "prev") {
        if (state.recordViewNewTempId != null) {
            const dirty = getDirtyPendingInserts();
            const curIdx = dirty.findIndex(p => p.tempId === state.recordViewNewTempId);
            if (curIdx > 0) {
                state.recordViewNewTempId = dirty[curIdx - 1].tempId;
            } else if (visibleRows.length > 0) {
                state.recordViewNewTempId = null;
                state.recordViewIndex = visibleRows.length - 1;
            } else {
                return;
            }
        } else if (state.recordViewIndex > 0) {
            state.recordViewIndex -= 1;
        } else if (isServerPaged && isPages && pi?.hasPrev) {
            await appActions.navigatePage("prev", { recordLanding: "last" });
            return;
        } else {
            return;
        }
        renderRecordViewBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        return;
    }

    if (action === "next") {
        if (state.recordViewNewTempId != null) {
            const dirty = getDirtyPendingInserts();
            const curIdx = dirty.findIndex(p => p.tempId === state.recordViewNewTempId);
            if (curIdx >= 0 && curIdx < dirty.length - 1) {
                state.recordViewNewTempId = dirty[curIdx + 1].tempId;
                renderRecordViewBody();
                if (els.gridContainer) els.gridContainer.scrollTop = 0;
            }
            return;
        }
        if (state.recordViewIndex < visibleRows.length - 1) {
            state.recordViewIndex += 1;
            renderRecordViewBody();
            if (els.gridContainer) els.gridContainer.scrollTop = 0;
            return;
        }
        if (isServerPaged && isPages && pi?.hasMore) {
            await appActions.navigatePage("next", { recordLanding: "first" });
            return;
        }
        if (isServerPaged && !isPages && pi?.hasMore) {
            const prevLen = visibleRows.length;
            await appActions.loadNextInfiniteChunk();
            const afterRows = getProcessedRows();
            if (afterRows.length > prevLen) {
                state.recordViewIndex = prevLen;
                state.recordViewNewTempId = null;
                renderRecordViewBody();
                if (els.gridContainer) els.gridContainer.scrollTop = 0;
            }
        }
        return;
    }

    if (action === "last") {
        if (visibleRows.length === 0) return;
        state.recordViewNewTempId = null;
        state.recordViewIndex = visibleRows.length - 1;
        renderRecordViewBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        return;
    }

    if (action === "new") {
        if (!canInsertOrDeleteRows()) return;
        const blank = ensureTrailingBlankRow();
        if (!blank) return;
        state.recordViewNewTempId = blank.tempId;
        renderRecordViewBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        focusRecordNewRowFirstEditable();
        return;
    }

    if (action === "jumpToPending") {
        const dirty = getDirtyPendingInserts();
        if (dirty.length === 0) return;
        state.recordViewNewTempId = dirty[0].tempId;
        renderRecordViewBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        focusRecordNewRowFirstEditable();
    }
}

export function jumpToRecordNumber(rawVal) {
    const visibleRows = getProcessedRows();
    if (visibleRows.length === 0) return;
    const parsed = Number.parseInt(String(rawVal ?? "").trim(), 10);
    const clamped = Number.isFinite(parsed)
        ? Math.max(1, Math.min(visibleRows.length, parsed))
        : (state.recordViewIndex + 1);
    state.recordViewNewTempId = null;
    state.recordViewIndex = clamped - 1;
    renderRecordViewBody();
    if (els.gridContainer) els.gridContainer.scrollTop = 0;
}

export function syncRecordViewPendingActions(pending) {
    if (!els.recordView || state.gridLayoutMode !== "record") return;
    if (state.recordViewNewTempId != null && pending && pending.tempId === state.recordViewNewTempId) {
        const dirty = isPendingInsertDirty(pending);
        const discardBtn = els.recordView.querySelector("#rv-discard-insert-btn");
        if (discardBtn) {
            discardBtn.classList.toggle("hidden", !dirty);
        }
        const badge = els.recordView.querySelector(".record-new-badge");
        if (badge) {
            badge.textContent = dirty ? "New Record (unsaved)" : "New Record";
        }
        const newBtn = els.recordView.querySelector("#rv-new-btn");
        if (newBtn) {
            newBtn.disabled = !dirty;
        }
        return;
    }
    const dirtyNewBtn = els.recordView.querySelector("#rv-dirty-new-btn");
    if (dirtyNewBtn) {
        const dirtyInserts = getDirtyPendingInserts();
        if (state.recordViewNewTempId == null && dirtyInserts.length > 0) {
            dirtyNewBtn.textContent = `Unsaved New (${dirtyInserts.length})`;
            dirtyNewBtn.classList.remove("hidden");
        } else {
            dirtyNewBtn.classList.add("hidden");
        }
    }
}

export function syncRecordViewMultiSelectDom() {
    if (!els.recordView) return;
    const card = els.recordView.querySelector(".record-view-card");
    if (!card) return;
    const pkKey = card.dataset.pkKey;
    const selected = Boolean(pkKey != null && state.selectedRowPks.has(pkKey));
    card.classList.toggle("row-multi-selected", selected);
    const cb = card.querySelector("#rv-select-cb");
    if (cb) cb.checked = selected;
}

export function applyRecordViewRemoteEditingIndicators(editorsMap, selfId) {
    if (!els.recordView) return;
    const card = els.recordView.querySelector(".record-view-card");
    if (!card) return;
    const pkKey = card.dataset.pkKey;
    const editors = pkKey != null ? editorsMap.get(String(pkKey)) : null;
    const summary = editors ? formatEditorsSummary(editors, selfId) : "";
    const pill = card.querySelector(".rv-remote-pill");
    if (summary) {
        card.classList.add("row-remote-editing");
        card.dataset.remoteEditors = summary;
        if (pill) {
            pill.textContent = `Editing: ${summary}`;
            pill.title = `Unsaved edits by ${summary}`;
            pill.classList.remove("hidden");
        }
    } else {
        card.classList.remove("row-remote-editing");
        delete card.dataset.remoteEditors;
        if (pill) {
            pill.textContent = "";
            pill.classList.add("hidden");
        }
    }
}

export function markRecordViewStaleIfMatching(pkKey) {
    if (!els.recordView) return;
    const card = els.recordView.querySelector(".record-view-card");
    if (!card || card.dataset.pkKey !== String(pkKey)) return;
    card.classList.add("row-stale");
    card.querySelectorAll("td.rv-value-td.dirty").forEach(td => td.classList.add("cell-stale"));
    const stalePill = card.querySelector(".rv-stale-pill");
    if (stalePill) {
        stalePill.classList.remove("hidden");
    }
}

export function clearRecordView() {
    recordFieldDnd.reset();
    if (els.recordView) {
        els.recordView.innerHTML = "";
        delete els.recordView.dataset.scaffoldSig;
        els.recordView.classList.add("hidden");
    }
    if (els.gridContainer) {
        els.gridContainer.classList.remove("is-record-mode");
    }
    if (els.dataGrid) {
        els.dataGrid.classList.remove("hidden");
    }
}
