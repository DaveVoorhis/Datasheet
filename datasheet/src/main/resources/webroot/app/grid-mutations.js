import { actions as appActions } from "./actions.js";
import { controllers } from "./controllers.js";
import { ROW_CHECK_SVG, ROW_DELETE_SVG } from "./constants.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import {
    clearBanner,
    confirmDestructiveAction,
    showBanner
} from "./utils.js";
import { apiJson } from "./api.js";
import {
    canHaveTrailingBlankRow,
    canInsertOrDeleteRows,
    createBlankPendingInsert,
    ensureTrailingBlankRow,
    getDirtyPendingInserts,
    isPendingInsertDirty,
    isTxtEditorActive,
    isTxtEditorDirty,
    resetPendingChanges,
    updateTxtEditorControls
} from "./view-state.js";
import { showRowConflictModal } from "../shared/conflict-modal.js";
import {
    canMultiSelectRows,
    getOrderedColumns,
    getProcessedRows,
    getRowByPk,
    isEditableView
} from "./grid-model.js";
import { placeholderForNewCell, populatePendingInsertValueCell } from "./grid-cells.js";

export { placeholderForNewCell };

export function createPendingDiscardBtn(pending) {
    const discardBtn = document.createElement("button");
    discardBtn.type = "button";
    discardBtn.className = "btn-danger-mini row-op-btn";
    discardBtn.title = "Cancel this pending insert";
    discardBtn.setAttribute("aria-label", "Discard unsaved row");
    discardBtn.innerHTML = ROW_DELETE_SVG;
    discardBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        discardPendingInsert(pending.tempId);
    });
    return discardBtn;
}

export function syncPendingInsertRowActionsDom(pending) {
    if (!pending || !els.gridBody) return;
    const escapedTemp = CSS.escape(String(pending.tempId));
    const tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${escapedTemp}"]`);
    if (!tr) return;
    const actions = tr.querySelector(".row-actions");
    if (!actions) return;
    const existingDiscard = actions.querySelector("button.btn-danger-mini");
    const dirty = isPendingInsertDirty(pending);
    if (dirty && !existingDiscard) {
        actions.appendChild(createPendingDiscardBtn(pending));
    } else if (!dirty && existingDiscard) {
        existingDiscard.remove();
    }
}

export function syncTrailingBlankRowDom(editedPending, visibleRows = getProcessedRows()) {
    const isRecord = state.gridLayoutMode === "record";
    if (!isRecord && editedPending) {
        syncPendingInsertRowActionsDom(editedPending);
    }
    if (!canHaveTrailingBlankRow()) {
        if (isRecord) {
            appActions.syncRecordViewPendingActions?.(editedPending);
        }
        return;
    }
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const showTryCol = isEndpoints || isRestOps;

    if (editedPending && !isPendingInsertDirty(editedPending)) {
        const idx = state.pendingInserts.indexOf(editedPending);
        if (idx >= 0) {
            const trailingRows = state.pendingInserts.slice(idx + 1);
            if (trailingRows.length > 0 && trailingRows.every(p => !isPendingInsertDirty(p))) {
                if (!isRecord) {
                    for (const extra of trailingRows) {
                        const extraTr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${extra.tempId}"]`);
                        if (extraTr) extraTr.remove();
                    }
                }
                state.pendingInserts.length = idx + 1;
            }
        }
    }

    const last = state.pendingInserts[state.pendingInserts.length - 1];
    if (!last || isPendingInsertDirty(last)) {
        const blank = createBlankPendingInsert(state.schema);
        state.pendingInserts.push(blank);
        if (!isRecord) {
            const navRowIdx = visibleRows.length + state.pendingInserts.length - 1;
            const tr = renderPendingInsertRow(blank, state.schema, showTryCol, navRowIdx, visibleRows);
            els.gridBody.appendChild(tr);
        }
    }
    if (isRecord) {
        appActions.syncRecordViewPendingActions?.(editedPending);
    }
}

export function renderPendingInsertRow(pending, schema, showTryCol, navRowIdx, visibleRows) {
    const tr = document.createElement("tr");
    tr.className = "new-row";
    tr.dataset.tempId = String(pending.tempId);

    const tdGutter = document.createElement("td");
    tdGutter.className = "row-gutter-td has-row-ops";
    tdGutter.title = "Unsaved new row";

    const content = document.createElement("div");
    content.className = "row-gutter-content";

    const numSpan = document.createElement("span");
    numSpan.className = "row-gutter-num";
    numSpan.textContent = "+";

    const actions = document.createElement("div");
    actions.className = "row-actions";

    const saveBtn = document.createElement("button");
    saveBtn.type = "button";
    saveBtn.className = "btn-ok-mini row-op-btn";
    saveBtn.title = "Insert this row now";
    saveBtn.setAttribute("aria-label", "Insert this row now");
    saveBtn.innerHTML = ROW_CHECK_SVG;
    saveBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        void commitSingleInsert(pending.tempId);
    });

    actions.append(saveBtn);
    if (isPendingInsertDirty(pending)) {
        actions.append(createPendingDiscardBtn(pending));
    }
    content.append(numSpan, actions);
    tdGutter.appendChild(content);
    tr.appendChild(tdGutter);

    if (showTryCol) {
        tr.appendChild(document.createElement("td"));
    }

    for (const col of getOrderedColumns(schema)) {
        const td = document.createElement("td");
        populatePendingInsertValueCell({
            td,
            rowEl: tr,
            focusTargetRowEl: tr,
            col,
            pending,
            navRowIdx,
            visibleRows,
            jsonTruncateLen: 60
        });
        tr.appendChild(td);
    }

    return tr;
}

export function addPendingRow() {
    if (!state.activeView || !state.schema || !canInsertOrDeleteRows()) return;
    if (!state.schema.columns || state.schema.columns.length === 0) {
        showBanner("error", "Cannot insert row: no columns are defined for this table.");
        return;
    }
    clearBanner();

    const pending = ensureTrailingBlankRow();
    if (!pending) return;

    if (state.gridLayoutMode === "record") {
        state.recordViewNewTempId = pending.tempId;
        appActions.renderGridBody();
        if (els.gridContainer) els.gridContainer.scrollTop = 0;
        appActions.focusRecordNewRowFirstEditable?.();
        return;
    }

    let tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${pending.tempId}"]`);
    if (!tr) {
        appActions.renderGridBody();
        tr = els.gridBody.querySelector(`tr.new-row[data-temp-id="${pending.tempId}"]`);
    }
    if (tr) {
        const focusTarget =
            tr.querySelector('input.cell-input[data-auto-pk="false"], input[type="checkbox"]') ||
            tr.querySelector("input.cell-input");
        if (focusTarget) {
            focusTarget.focus({ preventScroll: true });
        }
        tr.scrollIntoView({ block: "nearest", inline: "nearest" });
        if (focusTarget) {
            focusTarget.scrollIntoView({ block: "nearest", inline: "nearest" });
        }
    }
}

export function discardPendingInsert(tempId) {
    state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== tempId);
    if (state.recordViewNewTempId === tempId) {
        state.recordViewNewTempId = null;
    }
    updateCommitButton();
    appActions.renderGrid();
    clearBanner();
}

export function discardAllPendingChanges() {
    if (isTxtEditorActive()) {
        if (!isTxtEditorDirty() || !els.txtEditorTextarea) return;
        controllers.txtEditor.resetToOriginal(state.txtEditorOriginal);
        clearBanner();
        updateTxtEditorControls();
        return;
    }
    if (state.dirtyEdits.size === 0 && getDirtyPendingInserts().length === 0) return;
    resetPendingChanges();
    clearBanner();
    appActions.renderGrid();
}

export function buildInsertPayload(pending, schema) {
    const payload = {};
    for (const col of schema.columns || []) {
        const raw = pending.values[col.name];
        const isTouched = pending.touched.has(col.name);

        if (col.datasheetType === "BOOLEAN") {
            if (isTouched || !col.nullable || col.defaultValue != null) {
                payload[col.name] = Boolean(raw);
            }
            continue;
        }

        if (col.datasheetType === "JSON") {
            if (isTouched && raw !== undefined) {
                payload[col.name] = raw;
            } else if (!col.nullable && col.defaultValue == null) {
                payload[col.name] = raw ?? {};
            }
            continue;
        }

        const str = raw == null ? "" : String(raw);
        if (str.trim() === "") {
            continue;
        }

        if (col.datasheetType === "INTEGER") {
            const parsed = Number(str.trim());
            if (!Number.isInteger(parsed)) {
                throw new Error(`Column '${col.name}' must be an integer.`);
            }
            payload[col.name] = parsed;
        } else if (col.datasheetType === "DECIMAL") {
            const parsed = Number(str.trim());
            if (!Number.isFinite(parsed)) {
                throw new Error(`Column '${col.name}' must be a number.`);
            }
            payload[col.name] = parsed;
        } else if (col.datasheetType === "UUID") {
            const trimmed = str.trim();
            if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(trimmed)) {
                throw new Error(`Column '${col.name}' must be a valid UUID.`);
            }
            payload[col.name] = trimmed.toLowerCase();
        } else {
            payload[col.name] = str;
        }
    }

    if (Object.keys(payload).length === 0) {
        throw new Error("Enter at least one column value before inserting the row.");
    }
    return payload;
}

export function buildMutationRowUrl(kind, id, table, pk = null) {
    const pkSuffix = pk != null ? `/${encodeURIComponent(pk)}` : "";
    if (kind === "sql") {
        return `/api/v1/datasources/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "derived") {
        return `/api/v1/views/${encodeURIComponent(id)}/rows${pkSuffix}`;
    }
    if (kind === "ds") {
        return `/api/v1/ds/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "prog") {
        return `/api/v1/programmatic/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "file") {
        return `/api/v1/files/${encodeURIComponent(id)}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "rest") {
        return `/api/v1/rest/${encodeURIComponent(id)}/resources/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "endpoints" || kind === "system") {
        return `/api/v1/system/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "form-ds") {
        return String(id).toLowerCase() === "forms"
            ? `/api/v1/forms/tables/${encodeURIComponent(table)}/rows${pkSuffix}`
            : `/api/v1/forms/${encodeURIComponent(String(id).slice(5))}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "app-ds") {
        return String(id).toLowerCase() === "applications"
            ? `/api/v1/applications/tables/${encodeURIComponent(table)}/rows${pkSuffix}`
            : `/api/v1/applications/${encodeURIComponent(String(id).slice(4))}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    if (kind === "report-ds") {
        return String(id).toLowerCase() === "reports"
            ? `/api/v1/reports/tables/${encodeURIComponent(table)}/rows${pkSuffix}`
            : `/api/v1/reports/${encodeURIComponent(String(id).slice(7))}/tables/${encodeURIComponent(table)}/rows${pkSuffix}`;
    }
    return null;
}

export async function commitSingleInsert(tempId) {
    if (!state.activeView || !state.schema) return;
    const pending = state.pendingInserts.find(p => p.tempId === tempId);
    if (!pending) return;

    clearBanner();
    let payload;
    try {
        payload = buildInsertPayload(pending, state.schema);
    } catch (err) {
        showBanner("error", err.message);
        return;
    }

    const { kind, id, table } = state.activeView;
    const url = buildMutationRowUrl(kind, id, table);
    const res = await apiJson(url, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Insert row into ${id} / ${table}`,
        retryFn: () => commitSingleInsert(tempId),
        isMutation: true
    });
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Insert rejected: ${res.data.reason || res.data.error || res.status}`);
        }
        return;
    }

    state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== tempId);
    if (state.recordViewNewTempId === tempId) {
        state.recordViewNewTempId = null;
    }
    updateCommitButton();
    if (kind === "system" || kind === "endpoints" || kind === "form-ds" || kind === "app-ds" || kind === "report-ds") {
        await appActions.loadSiteInfo();
    }
    await appActions.reloadActiveViewRows();
    showBanner("ok", `Inserted row into ${id} / ${table}.`);
}

export async function executeDeleteRow(pkVal) {
    if (!state.activeView) return;
    const { kind, id, table } = state.activeView;
    const url = buildMutationRowUrl(kind, id, table, pkVal);
    const pkKey = String(pkVal);
    const baseEtag = state.rowEtags instanceof Map ? (state.rowEtags.get(pkKey) || null) : null;
    const res = await apiJson(url, {
        method: "DELETE",
        headers: baseEtag ? { "If-Match": baseEtag } : {},
        actionLabel: `Delete row '${pkVal}' from ${table}`,
        retryFn: () => executeDeleteRow(pkVal),
        isMutation: true
    });
    if (res.status === 412) {
        const decision = await showRowConflictModal({
            title: `Conflict deleting ${table} (row ${pkVal})`,
            pkLabel: pkKey,
            rowDeleted: Boolean(res.data?.rowDeleted),
            mode: "delete",
            baselineRow: getRowByPk(pkVal) || {},
            serverRow: res.data?.currentRow || {},
            columns: state.schema?.columns || null
        });
        if (decision === "reload") {
            state.selectedRowPks.delete(pkKey);
            state.staleRows.delete(pkKey);
            for (const [key, edit] of state.dirtyEdits.entries()) {
                if (String(edit.pk) === pkKey) {
                    state.dirtyEdits.delete(key);
                }
            }
            updateCommitButton();
            await appActions.reloadActiveViewRows();
            showBanner("ok", `Reloaded ${table} from server.`);
            return;
        }
        if (decision === "overwrite" && !res.data?.rowDeleted) {
            const retryHeaders = res.data?.currentEtag ? { "If-Match": res.data.currentEtag } : {};
            const retryRes = await apiJson(url, {
                method: "DELETE",
                headers: retryHeaders,
                actionLabel: `Delete row '${pkVal}' from ${table}`,
                isMutation: true
            });
            if (!retryRes.ok) {
                if (!retryRes.networkError) {
                    showBanner("error", `Delete rejected: ${retryRes.data?.reason || retryRes.data?.error || retryRes.status}`);
                }
                return;
            }
        } else {
            return;
        }
    } else if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Delete rejected: ${res.data.reason || res.data.error || res.status}`);
        }
        return;
    }
    state.selectedRowPks.delete(pkKey);
    state.staleRows.delete(pkKey);
    state.rowEtags.delete(pkKey);
    for (const [key, edit] of state.dirtyEdits.entries()) {
        if (edit.pk === pkVal || String(edit.pk) === pkKey) {
            state.dirtyEdits.delete(key);
        }
    }
    updateCommitButton();
    if (kind === "system" || kind === "endpoints" || kind === "form-ds" || kind === "app-ds" || kind === "report-ds") {
        await appActions.loadSiteInfo();
    }
    await appActions.reloadActiveViewRows();
    showBanner("ok", `Deleted row '${pkVal}'.`);
}

export async function deleteRow(pkVal) {
    if (!state.activeView) return;
    if (!confirmDestructiveAction(`Delete row '${pkVal}' from ${state.activeView.table}?`)) {
        return;
    }
    await executeDeleteRow(pkVal);
}

export async function deleteSelectedRows() {
    if (!state.activeView || !canMultiSelectRows()) return;
    const pkCol = (state.schema?.primaryKeyColumns && state.schema.primaryKeyColumns[0]) || null;
    const pks = Array.from(state.selectedRowPks.values());
    if (pks.length === 0) return;
    if (!pkCol || pkCol === "_row" || pkCol === "_ds_row") {
        pks.sort((a, b) => Number(b) - Number(a));
    }

    const { kind, id, table } = state.activeView;
    if (!confirmDestructiveAction(`Delete ${pks.length} selected row${pks.length === 1 ? "" : "s"} from ${table}?`)) {
        return;
    }

    clearBanner();
    const errors = [];
    let deletedCount = 0;
    let networkFailed = false;

    for (const pkVal of pks) {
        const url = buildMutationRowUrl(kind, id, table, pkVal);
        const pkKey = String(pkVal);
        const baseEtag = state.rowEtags instanceof Map ? (state.rowEtags.get(pkKey) || null) : null;
        let res = await apiJson(url, {
            method: "DELETE",
            headers: baseEtag ? { "If-Match": baseEtag } : {},
            actionLabel: `Delete selected row '${pkVal}' from ${table}`,
            retryFn: () => deleteSelectedRows(),
            isMutation: true
        });
        if (res.status === 412) {
            const decision = await showRowConflictModal({
                title: `Conflict deleting ${table} (row ${pkVal})`,
                pkLabel: pkKey,
                rowDeleted: Boolean(res.data?.rowDeleted),
                mode: "delete",
                baselineRow: getRowByPk(pkVal) || {},
                serverRow: res.data?.currentRow || {},
                columns: state.schema?.columns || null
            });
            if (decision === "overwrite" && !res.data?.rowDeleted) {
                res = await apiJson(url, {
                    method: "DELETE",
                    headers: res.data?.currentEtag ? { "If-Match": res.data.currentEtag } : {},
                    actionLabel: `Delete selected row '${pkVal}' from ${table}`,
                    isMutation: true
                });
            } else if (decision === "reload") {
                state.selectedRowPks.delete(pkKey);
                state.staleRows.delete(pkKey);
                continue;
            } else {
                errors.push(`Row ${pkVal}: skipped due to concurrent edit`);
                continue;
            }
        }
        if (res.networkError) {
            networkFailed = true;
            break;
        }
        if (!res.ok) {
            errors.push(`Row ${pkVal}: ${res.data.reason || res.data.error || res.status}`);
        } else {
            deletedCount++;
            state.selectedRowPks.delete(pkKey);
            state.staleRows.delete(pkKey);
            state.rowEtags.delete(pkKey);
            for (const [key, edit] of state.dirtyEdits.entries()) {
                if (edit.pk === pkVal || String(edit.pk) === pkKey) {
                    state.dirtyEdits.delete(key);
                }
            }
        }
    }

    updateCommitButton();
    if (networkFailed) {
        return;
    }

    if ((kind === "system" || kind === "endpoints" || kind === "form-ds" || kind === "app-ds" || kind === "report-ds") && deletedCount > 0) {
        await appActions.loadSiteInfo();
    }
    await appActions.reloadActiveViewRows();

    if (errors.length > 0) {
        const prefix = deletedCount > 0 ? `Deleted ${deletedCount} row(s), but failed on: ` : "Delete rejected: ";
        showBanner("error", `${prefix}${errors.join("; ")}`);
    } else {
        showBanner("ok", `Deleted ${deletedCount} selected row${deletedCount === 1 ? "" : "s"} from ${table}.`);
    }
}

export function updateCommitButton() {
    const count = isTxtEditorActive()
        ? (isTxtEditorDirty() ? 1 : 0)
        : (state.dirtyEdits.size + getDirtyPendingInserts().length);
    els.commitBtn.textContent = `Commit Changes (${count})`;
    els.commitBtn.disabled = count === 0;
    if (els.discardBtn) {
        els.discardBtn.classList.toggle("hidden", count === 0);
        els.discardBtn.textContent = `Discard (${count})`;
    }
    appActions.syncLocalGridEditingState?.();
}

export async function commitDirtyEdits() {
    if (isTxtEditorActive()) {
        if (!isTxtEditorDirty() || !isEditableView()) {
            return;
        }
        clearBanner();
        await appActions.saveTxtEditorContent();
        return;
    }
    const dirtyInserts = getDirtyPendingInserts();
    if ((state.dirtyEdits.size === 0 && dirtyInserts.length === 0) || !isEditableView()) {
        return;
    }
    clearBanner();

    const preparedInserts = [];
    for (const pending of dirtyInserts) {
        try {
            preparedInserts.push({ pending, payload: buildInsertPayload(pending, state.schema) });
        } catch (err) {
            showBanner("error", err.message);
            return;
        }
    }

    const byPk = new Map();
    for (const [key, edit] of state.dirtyEdits.entries()) {
        if (!byPk.has(edit.pk)) {
            byPk.set(edit.pk, { patch: {}, keys: [] });
        }
        const entry = byPk.get(edit.pk);
        entry.patch[edit.col] = edit.value;
        entry.keys.push(key);
    }

    const { kind, id, table } = state.activeView;
    const errors = [];
    const notices = [];
    let updatedCount = 0;
    let insertedCount = 0;
    let reloadedAny = false;
    let networkFailed = false;

    for (const [pk, entry] of byPk.entries()) {
        const pkKey = String(pk);
        const url = buildMutationRowUrl(kind, id, table, pk);
        const baseEtag = state.rowEtags instanceof Map ? (state.rowEtags.get(pkKey) || null) : null;
        let res = await apiJson(url, {
            method: "PATCH",
            headers: baseEtag ? { "If-Match": baseEtag } : {},
            body: JSON.stringify(entry.patch),
            actionLabel: `Commit changes to ${id} / ${table}`,
            retryFn: () => commitDirtyEdits(),
            isMutation: true
        });
        if (res.networkError) {
            networkFailed = true;
            break;
        }
        if (res.status === 412) {
            const rowDeleted = Boolean(res.data?.rowDeleted);
            const decision = await showRowConflictModal({
                title: `Conflict on ${table} (row ${pk})`,
                pkLabel: pkKey,
                rowDeleted,
                mode: "update",
                baselineRow: getRowByPk(pk) || {},
                localEdits: entry.patch,
                serverRow: res.data?.currentRow || {},
                columns: state.schema?.columns || null
            });
            if (decision === "reload") {
                for (const key of entry.keys) {
                    state.dirtyEdits.delete(key);
                }
                state.staleRows.delete(pkKey);
                reloadedAny = true;
                notices.push(`reloaded row ${pk}`);
                continue;
            }
            if (decision === "overwrite" && !rowDeleted) {
                const retryHeaders = res.data?.currentEtag ? { "If-Match": res.data.currentEtag } : {};
                res = await apiJson(url, {
                    method: "PATCH",
                    headers: retryHeaders,
                    body: JSON.stringify(entry.patch),
                    actionLabel: `Overwrite changes to ${id} / ${table}`,
                    isMutation: true
                });
                if (res.networkError) {
                    networkFailed = true;
                    break;
                }
                if (!res.ok) {
                    if (res.status === 412) {
                        state.staleRows.set(pkKey, {
                            eventType: res.data?.rowDeleted ? "ROW_DELETED" : "ROW_UPDATED",
                            serverRow: res.data?.currentRow || null,
                            detectedAt: Date.now()
                        });
                    }
                    errors.push(`Row ${pk}: ${res.data?.reason || res.data?.error || "Rejected"}`);
                    continue;
                }
                updatedCount++;
                for (const key of entry.keys) {
                    state.dirtyEdits.delete(key);
                }
                state.staleRows.delete(pkKey);
                const newEtag = res.etag || res.data?.etag;
                if (newEtag) {
                    state.rowEtags.set(pkKey, newEtag);
                }
                continue;
            }
            state.staleRows.set(pkKey, {
                eventType: rowDeleted ? "ROW_DELETED" : "ROW_UPDATED",
                serverRow: res.data?.currentRow || null,
                detectedAt: Date.now()
            });
            notices.push(`kept unsaved edits on row ${pk}`);
            continue;
        }
        if (!res.ok) {
            errors.push(`Row ${pk}: ${res.data.reason || res.data.error || "Rejected"}`);
        } else {
            updatedCount++;
            for (const key of entry.keys) {
                state.dirtyEdits.delete(key);
            }
            state.staleRows.delete(pkKey);
            const newEtag = res.etag || res.data?.etag;
            if (newEtag) {
                state.rowEtags.set(pkKey, newEtag);
            }
        }
    }

    if (!networkFailed) {
        for (const { pending, payload } of preparedInserts) {
            const url = buildMutationRowUrl(kind, id, table);
            const res = await apiJson(url, {
                method: "POST",
                body: JSON.stringify(payload),
                actionLabel: `Commit new row to ${id} / ${table}`,
                retryFn: () => commitDirtyEdits(),
                isMutation: true
            });
            if (res.networkError) {
                networkFailed = true;
                break;
            }
            if (!res.ok) {
                errors.push(`New row: ${res.data.reason || res.data.error || res.status}`);
            } else {
                insertedCount++;
                state.pendingInserts = state.pendingInserts.filter(p => p.tempId !== pending.tempId);
                if (state.recordViewNewTempId === pending.tempId) {
                    state.recordViewNewTempId = null;
                }
            }
        }
    }

    updateCommitButton();
    if (networkFailed) {
        return;
    }

    if ((kind === "system" || kind === "endpoints" || kind === "form-ds" || kind === "app-ds" || kind === "report-ds") && (updatedCount > 0 || insertedCount > 0)) {
        await appActions.loadSiteInfo();
    }
    await appActions.reloadActiveViewRows();

    if (errors.length > 0) {
        showBanner("error", `Blocked by Datasheet Logic — ${errors.join("; ")}`);
    } else if (updatedCount > 0 || insertedCount > 0 || reloadedAny) {
        const parts = [];
        if (updatedCount > 0) parts.push(`committed ${updatedCount} row update(s)`);
        if (insertedCount > 0) parts.push(`inserted ${insertedCount} row(s)`);
        if (notices.length > 0) parts.push(...notices);
        const summary = parts.join(" and ");
        showBanner(notices.some(n => n.startsWith("kept ")) ? "warn" : "ok",
            `${summary.charAt(0).toUpperCase() + summary.slice(1)}.`);
    } else if (notices.length > 0) {
        showBanner("warn", `Conflict unresolved — ${notices.join("; ")}.`);
    }
}
