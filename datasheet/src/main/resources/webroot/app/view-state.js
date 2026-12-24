import { actions as appActions } from "./actions.js";
import { controllers } from "./controllers.js";
import { closeWorkspacePanel, els } from "./dom.js";
import { isSimpleServerFilterExpr } from "./filter-utils.js";
import { getCurrentDatasheetId } from "./api.js";
import { recordLastDisplayedView } from "./last-view.js";
import { state } from "./state.js";
import {
    copyText,
    findExposedForDatasource,
    getActiveBindableTarget,
    getActiveDatasourceId,
    showBanner
} from "./utils.js";

export function canInsertOrDeleteRows() {
    if (!state.activeView) return false;
    if (state.activeView.kind === "sql") {
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id);
        if (ds && ds.readOnly) return false;
        return !(state.schema && String(state.schema.tableType || "").toUpperCase() === "VIEW");
    }
    if (state.activeView.kind === "derived") {
        const meta = state.activeView.meta;
        if (!meta || !meta.materialized || !meta.editable || meta.readOnly) return false;
        return Boolean(state.schema && Array.isArray(state.schema.primaryKeyColumns) && state.schema.primaryKeyColumns.length > 0);
    }
    if (state.activeView.kind === "rest") {
        return !state.activeView.meta?.readOnly;
    }
    if (state.activeView.kind === "ds" || state.activeView.kind === "prog") {
        if (state.activeView.meta?.readOnly) return false;
        if (state.schema && Array.isArray(state.schema.columns) && state.schema.columns.length > 0) {
            return state.schema.columns.some(c => c.editable);
        }
        return true;
    }
    if (state.activeView.kind === "file") {
        return !state.activeView.meta?.readOnly;
    }
    if (state.activeView.kind === "endpoints") {
        return true;
    }
    if (state.activeView.kind === "form-ds" || state.activeView.kind === "app-ds" || state.activeView.kind === "report-ds" || state.activeView.kind === "system") {
        if (state.activeView.meta?.readOnly) return false;
        if (state.schema && Array.isArray(state.schema.columns) && state.schema.columns.length > 0) {
            return state.schema.columns.some(c => c.editable);
        }
        return true;
    }
    return false;
}

export function isTxtFileMeta(meta) {
    if (!meta) return false;
    return String(meta.format || meta.configuredFormat || "").toUpperCase() === "TXT";
}

export function isTxtTextMode(meta) {
    return isTxtFileMeta(meta) && String(meta.txtMode || "ROWS").toUpperCase() === "TEXT";
}

export function getEffectiveTxtViewMode() {
    if (!state.activeView || state.activeView.kind !== "file" || !isTxtFileMeta(state.activeView.meta)) {
        return null;
    }
    if (state.activeView.txtViewMode === "TEXT" || state.activeView.txtViewMode === "ROWS") {
        return state.activeView.txtViewMode;
    }
    return isTxtTextMode(state.activeView.meta) ? "TEXT" : "ROWS";
}

export function isTxtEditorActive() {
    return getEffectiveTxtViewMode() === "TEXT";
}

export function isTxtEditorDirty() {
    if (!isTxtEditorActive() || !els.txtEditorTextarea) return false;
    return els.txtEditorTextarea.value !== state.txtEditorOriginal;
}

export function updateTxtEditorControls() {
    if (!els.txtEditorTextarea) return;
    const active = isTxtEditorActive();
    const ro = Boolean(state.txtEditorMeta?.readOnly ?? state.activeView?.meta?.readOnly);
    const current = els.txtEditorTextarea.value || "";
    const dirty = active && current !== state.txtEditorOriginal;
    els.txtEditorTextarea.readOnly = ro;
    if (els.txtEditorStats) {
        const lineCount = current.length === 0 ? 0 : current.split(/\r?\n/).length - (current.endsWith("\n") ? 1 : 0);
        const chars = current.length;
        els.txtEditorStats.textContent = `${lineCount} line${lineCount === 1 ? "" : "s"} · ${chars} chars${dirty ? " · Unsaved changes" : ""}`;
    }
    controllers.txtEditor.syncControls();
    appActions.updateCommitButton();
}

export function canAddColumns() {
    if (isTxtEditorActive()) return false;
    const kind = state.activeView?.kind;
    return Boolean((kind === "sql" || kind === "file") && state.schema && state.schema.canAddColumns);
}

export function updateContextualControls() {
    const isEndpoints = state.activeView && state.activeView.kind === "endpoints";
    const isRestOps = state.activeView && state.activeView.kind === "rest-ops";
    const isRest = state.activeView && state.activeView.kind === "rest";
    const isDs = Boolean(state.activeView && state.activeView.kind === "ds");
    const isProg = Boolean(state.activeView && state.activeView.kind === "prog");
    const isFile = Boolean(state.activeView && state.activeView.kind === "file");
    const isTxtFile = isFile && isTxtFileMeta(state.activeView?.meta);
    const txtMode = isTxtFile ? getEffectiveTxtViewMode() : null;
    const isTxtEditor = txtMode === "TEXT";
    const isDerived = Boolean(state.activeView && state.activeView.kind === "derived");
    const isUpdate = Boolean(state.activeView && state.activeView.kind === "update");
    const isForm = Boolean(state.activeView && state.activeView.kind === "form");
    const isApp = Boolean(state.activeView && state.activeView.kind === "app");
    const isReport = Boolean(state.activeView && state.activeView.kind === "report");
    const isErd = Boolean(state.activeView && state.activeView.kind === "erd");
    const isGit = Boolean(state.activeView && state.activeView.kind === "git");
    const isExposed = Boolean(state.activeView && state.activeView.kind === "exposed");
    const isHook = Boolean(state.activeView && state.activeView.kind === "hook");
    const isSql = Boolean(state.activeView && state.activeView.kind === "sql");
    const isSqlView = isSql && String(state.schema?.tableType || "").toUpperCase() === "VIEW";
    const isSqlProc = Boolean(state.activeView && state.activeView.kind === "sql-proc");
    const sqlDsMeta = isSql ? (state.cellInfo?.datasources || []).find(d => d.id === state.activeView.id) : null;
    const isSqlReadOnly = Boolean(sqlDsMeta?.readOnly);
    const hasNoView = !state.activeView;
    const hidesGrid = hasNoView || isExposed || isHook || isUpdate || isTxtEditor || isForm || isApp || isReport || isErd || isSqlProc;
    if (els.editRestBtn) {
        els.editRestBtn.classList.toggle("hidden", !(isRest || isRestOps));
    }
    if (els.refreshDsBtn) {
        els.refreshDsBtn.classList.toggle("hidden", !isDs);
    }
    if (els.editDsBtn) {
        els.editDsBtn.classList.toggle("hidden", !isDs);
    }
    if (els.editProgBtn) {
        els.editProgBtn.classList.toggle("hidden", !isProg);
    }
    if (els.txtViewModeToggle) {
        els.txtViewModeToggle.classList.toggle("hidden", !isTxtFile);
    }
    if (els.txtModeRowsBtn) {
        els.txtModeRowsBtn.classList.toggle("active", txtMode === "ROWS");
    }
    if (els.txtModeTextBtn) {
        els.txtModeTextBtn.classList.toggle("active", txtMode === "TEXT");
    }
    if (els.editFileBtn) {
        els.editFileBtn.classList.toggle("hidden", !isFile);
    }
    els.openapiBtn.classList.toggle("hidden", !isEndpoints);
    els.newEndpointBtn.classList.toggle("hidden", !isEndpoints);
    if (els.openEndpointsCodeBtn) {
        els.openEndpointsCodeBtn.classList.toggle("hidden", !isEndpoints);
    }
    if (els.refreshDerivedBtn) {
        els.refreshDerivedBtn.classList.toggle("hidden", !isDerived);
    }
    if (els.editDerivedBtn) {
        els.editDerivedBtn.classList.toggle("hidden", !isDerived);
    }
    if (els.migrateDerivedToSqlViewBtn) {
        els.migrateDerivedToSqlViewBtn.classList.toggle("hidden", !isDerived);
    }
    if (els.editSqlViewBtn) {
        els.editSqlViewBtn.classList.toggle("hidden", !isSqlView || isSqlReadOnly);
    }
    if (els.migrateSqlViewToDerivedBtn) {
        els.migrateSqlViewToDerivedBtn.classList.toggle("hidden", !isSqlView);
    }
    if (els.dropSqlViewBtn) {
        els.dropSqlViewBtn.classList.toggle("hidden", !isSqlView || isSqlReadOnly);
    }
    if (els.execSqlProcBtn) {
        els.execSqlProcBtn.classList.toggle("hidden", !isSqlProc);
    }
    if (els.editSqlProcBtn) {
        const procEditable = state.activeView?.meta?.editable !== false;
        els.editSqlProcBtn.classList.toggle("hidden", !isSqlProc || !procEditable);
    }
    if (els.openSqlProcSessionBtn) {
        els.openSqlProcSessionBtn.classList.toggle("hidden", !isSqlProc);
    }
    if (els.deleteSqlProcBtn) {
        const procEditable = state.activeView?.meta?.editable !== false;
        els.deleteSqlProcBtn.classList.toggle("hidden", !isSqlProc || !procEditable);
    }
    if (els.sqlProcDetailView) {
        els.sqlProcDetailView.classList.toggle("hidden", !isSqlProc);
    }
    if (els.previewUpdateBtn) {
        els.previewUpdateBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.runUpdateBtn) {
        els.runUpdateBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.openUpdateSourceBtn) {
        els.openUpdateSourceBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.openUpdateTargetBtn) {
        els.openUpdateTargetBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.editUpdateBtn) {
        els.editUpdateBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.deleteUpdateBtn) {
        els.deleteUpdateBtn.classList.toggle("hidden", !isUpdate);
    }
    if (els.editFormBtn) {
        els.editFormBtn.classList.toggle("hidden", !isForm);
    }
    if (els.formCodeBtn) {
        els.formCodeBtn.classList.toggle("hidden", !isForm);
    }
    if (els.launchAppBtn) els.launchAppBtn.classList.toggle("hidden", !isApp);
    if (els.editAppBtn) els.editAppBtn.classList.toggle("hidden", !isApp);
    if (els.releaseAppBtn) els.releaseAppBtn.classList.toggle("hidden", !isApp);
    if (els.exportAppBundleBtn) els.exportAppBundleBtn.classList.toggle("hidden", !isApp);
    if (els.exportAppStandaloneBtn) els.exportAppStandaloneBtn.classList.toggle("hidden", !isApp);
    if (els.deployAppRemoteBtn) els.deployAppRemoteBtn.classList.toggle("hidden", !isApp);
    if (els.openAppsDsBtn) els.openAppsDsBtn.classList.toggle("hidden", !isApp);
    if (els.deleteAppBtn) els.deleteAppBtn.classList.toggle("hidden", !isApp);
    if (els.editReportBtn) els.editReportBtn.classList.toggle("hidden", !isReport);
    if (els.reportCodeBtn) els.reportCodeBtn.classList.toggle("hidden", !isReport);
    if (els.refreshReportBtn) els.refreshReportBtn.classList.toggle("hidden", !isReport);
    if (els.exportReportPdfBtn) els.exportReportPdfBtn.classList.toggle("hidden", !isReport);
    if (els.exportReportDocxBtn) els.exportReportDocxBtn.classList.toggle("hidden", !isReport);
    if (els.exportReportDocBtn) els.exportReportDocBtn.classList.toggle("hidden", !isReport);
    if (els.exportReportHtmlBtn) els.exportReportHtmlBtn.classList.toggle("hidden", !isReport);
    if (els.openReportDsBtn) els.openReportDsBtn.classList.toggle("hidden", !isReport);
    if (els.deleteReportBtn) els.deleteReportBtn.classList.toggle("hidden", !isReport);
    if (els.editGitBtn) {
        els.editGitBtn.classList.toggle("hidden", !isGit);
    }
    if (els.openExposedBtn) {
        els.openExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.editExposedBtn) {
        els.editExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.toggleExposedBtn) {
        els.toggleExposedBtn.classList.toggle("hidden", !isExposed);
        if (isExposed) {
            const enabled = state.activeView?.meta?.enabled !== false;
            els.toggleExposedBtn.textContent = enabled ? "Disable" : "Enable";
            els.toggleExposedBtn.title = enabled ? "Disable ds:// resource" : "Enable ds:// resource";
        }
    }
    if (els.deleteExposedBtn) {
        els.deleteExposedBtn.classList.toggle("hidden", !isExposed);
    }
    if (els.openHookTargetBtn) {
        els.openHookTargetBtn.classList.toggle("hidden", !isHook);
    }
    if (els.openHookGitBtn) {
        els.openHookGitBtn.classList.toggle("hidden", !(isHook && Boolean(state.activeView?.meta?.gitRepo)));
    }
    if (els.openHookCodeBtn) {
        els.openHookCodeBtn.classList.toggle("hidden", !isHook);
    }
    if (els.openHooksDsBtn) {
        els.openHooksDsBtn.classList.toggle("hidden", !isHook);
    }
    if (els.deleteHookBtn) {
        els.deleteHookBtn.classList.toggle("hidden", !isHook);
    }
    if (els.exposedResourceView) {
        els.exposedResourceView.classList.toggle("hidden", !isExposed);
    }
    if (els.hookDetailView) {
        els.hookDetailView.classList.toggle("hidden", !isHook);
    }
    if (els.updateDetailView) {
        els.updateDetailView.classList.toggle("hidden", !isUpdate);
    }
    if (els.appDetailView) {
        els.appDetailView.classList.toggle("hidden", !isApp);
    }
    if (els.formRuntimeView) {
        els.formRuntimeView.classList.toggle("hidden", !isForm);
    }
    if (els.reportViewerView) {
        els.reportViewerView.classList.toggle("hidden", !isReport);
    }
    if (els.erdViewerView) {
        els.erdViewerView.classList.toggle("hidden", !isErd);
    }
    if (els.refreshErdBtn) els.refreshErdBtn.classList.toggle("hidden", !isErd);
    if (els.openErdSqlBtn) els.openErdSqlBtn.classList.toggle("hidden", !isErd);
    if (els.exportErdPdfBtn) els.exportErdPdfBtn.classList.toggle("hidden", !isErd);
    if (els.exportErdDocxBtn) els.exportErdDocxBtn.classList.toggle("hidden", !isErd);
    if (els.exportErdDocBtn) els.exportErdDocBtn.classList.toggle("hidden", !isErd);
    if (els.exportErdHtmlBtn) els.exportErdHtmlBtn.classList.toggle("hidden", !isErd);
    if (els.txtEditorView) {
        els.txtEditorView.classList.toggle("hidden", !isTxtEditor);
    }
    if (els.workspaceEmptyView) {
        els.workspaceEmptyView.classList.toggle("hidden", !hasNoView);
    }
    if (els.gridContainer) {
        els.gridContainer.classList.toggle("hidden", hidesGrid);
    }
    if (els.gridBar && hidesGrid) {
        els.gridBar.classList.add("hidden");
    }
    if (els.createFormFromGridBtn) {
        const bindable = getActiveBindableTarget();
        const isEndpointGrid = isEndpoints || isRestOps;
        els.createFormFromGridBtn.classList.toggle("hidden", (!bindable && !isEndpointGrid) || isTxtEditor);
        if (isEndpoints) {
            els.createFormFromGridBtn.title = "Generate a form from the selected hosted endpoint (or first row)";
        } else if (isRestOps) {
            els.createFormFromGridBtn.title = "Generate a form from the selected REST operation (or first row)";
        } else {
            els.createFormFromGridBtn.title = "Create a new form bound to this table";
        }
    }
    if (els.createReportFromGridBtn) {
        const bindable = getActiveBindableTarget();
        els.createReportFromGridBtn.classList.toggle("hidden", !bindable || isTxtEditor);
    }
    if (els.paginationBar && hidesGrid) {
        els.paginationBar.classList.add("hidden");
    }
    if (els.refreshBtn) {
        els.refreshBtn.classList.toggle("hidden", hasNoView || isExposed || isHook || isUpdate || isForm || isApp || isReport || isErd || isSqlProc);
    }
    if (els.commitBtn) {
        els.commitBtn.classList.toggle("hidden", hasNoView || isExposed || isHook || isUpdate || isForm || isApp || isReport || isErd || isSqlProc);
    }
    const isMigratableNonSql = Boolean(
        isDerived || isFile || isRest || isDs || isProg || isGit
        || (state.activeView && state.activeView.kind === "system")
    );
    if (els.migrateTableFromGridBtn) {
        const showMigBtn = (isSql || isMigratableNonSql) && !isTxtEditor;
        els.migrateTableFromGridBtn.classList.toggle("hidden", !showMigBtn);
        if (isSql) {
            els.migrateTableFromGridBtn.textContent = "Migrate Table";
            els.migrateTableFromGridBtn.title = "Copy or migrate this table to another SQL database, file, or view";
        } else if (isMigratableNonSql) {
            els.migrateTableFromGridBtn.textContent = "Migrate / Derive";
            els.migrateTableFromGridBtn.title = "Copy or derive this datastore into a SQL table, new database, file, or view";
        }
    }
    if (els.manageSchemaBtn) {
        els.manageSchemaBtn.classList.toggle("hidden", !(isSql && canAddColumns()));
    }
    if (els.sqlErdBtn) {
        els.sqlErdBtn.classList.toggle("hidden", !isSql);
    }
    if (els.sqlSessionBtn) {
        els.sqlSessionBtn.classList.toggle("hidden", !isSql);
    }
    els.addColumnBtn.classList.toggle("hidden", !canAddColumns());
    const showAddRow = canInsertOrDeleteRows();
    els.addRowBtn.classList.toggle("hidden", !showAddRow);
    els.addRowBtn.disabled = isTxtEditor;
    els.addRowBtn.title = isTxtEditor
        ? "Switch to Row View to insert rows"
        : "Insert a new row inline in the grid";
    appActions.updateCommitButton();

    if (els.shareActiveDsBtn) {
        const activeDs = getActiveDatasourceId();
        const showShare = Boolean(activeDs);
        els.shareActiveDsBtn.classList.toggle("hidden", !showShare);
        if (showShare) {
            const exposed = findExposedForDatasource(activeDs, state.activeView?.table);
            const activeExposed = exposed.find(r => r.enabled) || exposed[0] || null;
            els.shareActiveDsBtn.classList.toggle("is-shared", Boolean(activeExposed && activeExposed.enabled));
            if (activeExposed) {
                els.shareActiveDsBtn.innerHTML = `<span class="status-dot ${activeExposed.enabled ? "on" : "off"}"></span> Shared ds://`;
                els.shareActiveDsBtn.title = `Manage ${activeExposed.resourceUri}`;
            } else {
                els.shareActiveDsBtn.textContent = "Share ds://";
                els.shareActiveDsBtn.title = `Share ${activeDs} as a named ds:// URI resource`;
            }
        }
    }

    if (!isEndpoints && !isRestOps && !isRest) {
        closeWorkspacePanel(els.tryEndpoint);
    }
}

export function isPendingInsertDirty(pending) {
    return Boolean(pending && pending.touched && pending.touched.size > 0);
}

export function getDirtyPendingInserts() {
    return state.pendingInserts.filter(isPendingInsertDirty);
}

export function createBlankPendingInsert(schema = state.schema) {
    const values = {};
    for (const col of (schema?.columns || [])) {
        if (col.datasheetType === "BOOLEAN") {
            const def = String(col.defaultValue ?? "").trim().toLowerCase();
            values[col.name] = def === "true" || def === "1";
        } else if (col.datasheetType === "JSON") {
            values[col.name] = undefined;
        } else {
            values[col.name] = "";
        }
    }
    return {
        tempId: state.nextTempRowId++,
        values,
        touched: new Set()
    };
}

export function canHaveTrailingBlankRow() {
    return Boolean(
        state.activeView &&
        state.schema &&
        canInsertOrDeleteRows() &&
        Array.isArray(state.schema.columns) &&
        state.schema.columns.length > 0
    );
}

export function ensureTrailingBlankRow() {
    if (!canHaveTrailingBlankRow()) {
        state.pendingInserts = state.pendingInserts.filter(isPendingInsertDirty);
        return null;
    }
    const dirty = state.pendingInserts.filter(isPendingInsertDirty);
    const last = state.pendingInserts[state.pendingInserts.length - 1];
    if (last && !isPendingInsertDirty(last)) {
        state.pendingInserts = [...dirty, last];
        return last;
    }
    const blank = createBlankPendingInsert(state.schema);
    state.pendingInserts = [...dirty, blank];
    return blank;
}

export function resetPendingChanges() {
    state.dirtyEdits.clear();
    state.staleRows.clear();
    state.pendingInserts = [];
    state.txtEditorOriginal = "";
    state.txtEditorMeta = null;
    controllers.txtEditor.clear();
    appActions.updateCommitButton();
    appActions.syncLocalGridEditingState?.();
}

export function isServerPaginatedView() {
    if (isTxtEditorActive()) return false;
    return Boolean(state.activeView && (
        state.activeView.kind === "sql" ||
        state.activeView.kind === "derived" ||
        state.activeView.kind === "rest" ||
        state.activeView.kind === "ds" ||
        state.activeView.kind === "prog" ||
        state.activeView.kind === "file" ||
        state.activeView.kind === "form-ds" ||
        state.activeView.kind === "app-ds" ||
        state.activeView.kind === "report-ds" ||
        state.activeView.kind === "endpoints" ||
        state.activeView.kind === "system"
    ));
}

export function isFullyLoadedLocally() {
    if (!isServerPaginatedView()) return true;
    const pi = state.pageInfo;
    if (!pi) return true;
    return !pi.hasMore && !pi.hasPrev && state.currentPageIndex === 1 && !pi.filter;
}

export { isSimpleServerFilterExpr };

export function buildServerRowsQuery(cursor, includeTotal, restMeta = null) {
    const params = new URLSearchParams();
    if (restMeta) {
        for (const qp of restMeta.queryParams || []) {
            const val = state.restParamValues[qp.name] ?? qp.defaultValue ?? "";
            if (val !== "") {
                params.set(qp.name, val);
            }
        }
    }
    params.set("limit", String(state.pageSize));
    if (cursor) {
        params.set("cursor", cursor);
    }
    if (!includeTotal) {
        params.set("includeTotal", "false");
    }
    if (state.sortSpecs.length > 0) {
        params.set("sortBy", state.sortSpecs.map(s => s.col).join(","));
        params.set("sortDir", state.sortSpecs.map(s => s.dir.toUpperCase()).join(","));
    }
    const globalTrim = state.globalFilter.trim();
    if (globalTrim) {
        params.set("filter", globalTrim);
    } else {
        const activeColEntries = Object.entries(state.colFilters)
            .filter(([, v]) => String(v ?? "").trim() !== "");
        if (activeColEntries.length === 1 && isSimpleServerFilterExpr(activeColEntries[0][1])) {
            params.set("filterColumn", activeColEntries[0][0]);
            params.set("filter", String(activeColEntries[0][1]).trim());
        }
    }
    return `?${params.toString()}`;
}

export function resetPaginationState() {
    state.pageInfo = null;
    state.currentPageIndex = 1;
    state.currentCursor = null;
    state.loadingMore = false;
    state.virtualStart = 0;
    state.virtualEnd = 0;
    state.selectedRowPks.clear();
    if (els.gridContainer) {
        els.gridContainer.scrollTop = 0;
    }
}

export function resetViewGridState() {
    state.sortSpecs = [];
    state.colFilters = {};
    state.globalFilter = "";
    state.showFilterRow = true;
    state.activeCell = null;
    state.selectedRowIdx = null;
    state.selectedRowPks.clear();
    resetPaginationState();
    els.gridSearchInput.value = "";
    appActions.updateFilterBarControls();
}

export function fullViewStateKey(view = state.activeView) {
    if (!view) return null;
    const wsId = getCurrentDatasheetId();
    return `${wsId}::${view.kind}:${view.id}:${view.table}`;
}

export function saveCurrentViewState() {
    const key = fullViewStateKey(state.activeView);
    if (!key) return;
    state.viewStates[key] = {
        sortSpecs: Array.isArray(state.sortSpecs) ? state.sortSpecs.map(s => ({ ...s })) : [],
        colFilters: { ...(state.colFilters || {}) },
        globalFilter: state.globalFilter || "",
        showFilterRow: Boolean(state.showFilterRow),
        currentPageIndex: state.currentPageIndex || 1,
        currentCursor: state.currentCursor || null,
        scrollTop: els.gridContainer ? els.gridContainer.scrollTop : 0,
        scrollLeft: els.gridContainer ? els.gridContainer.scrollLeft : 0,
        activeCell: state.activeCell ? { ...state.activeCell } : null,
        selectedRowIdx: state.selectedRowIdx,
        selectedRowPks: Array.from(state.selectedRowPks.entries()),
        restParamValues: state.activeView?.kind === "rest" ? { ...(state.restParamValues || {}) } : null
    };
}

export function restoreViewStateOrDefault(view = state.activeView) {
    const key = fullViewStateKey(view);
    const saved = key ? state.viewStates[key] : null;
    if (!saved) {
        resetViewGridState();
        return null;
    }
    state.sortSpecs = Array.isArray(saved.sortSpecs) ? saved.sortSpecs.map(s => ({ ...s })) : [];
    state.colFilters = { ...(saved.colFilters || {}) };
    state.globalFilter = saved.globalFilter || "";
    state.showFilterRow = saved.showFilterRow !== undefined ? Boolean(saved.showFilterRow) : true;
    state.pageInfo = null;
    state.currentPageIndex = Math.max(1, saved.currentPageIndex || 1);
    state.currentCursor = saved.currentCursor || null;
    state.loadingMore = false;
    state.virtualStart = 0;
    state.virtualEnd = 0;
    state.activeCell = saved.activeCell ? { ...saved.activeCell } : null;
    state.selectedRowIdx = saved.selectedRowIdx ?? null;
    state.selectedRowPks = new Map(Array.isArray(saved.selectedRowPks) ? saved.selectedRowPks : []);
    if (view?.kind === "rest" && saved.restParamValues) {
        state.restParamValues = { ...saved.restParamValues };
    }
    els.gridSearchInput.value = state.globalFilter;
    appActions.updateFilterBarControls();
    return { scrollTop: saved.scrollTop || 0, scrollLeft: saved.scrollLeft || 0 };
}

export function formatCount(count, estimated = false) {
    if (count == null) return "";
    return `${estimated ? "~" : ""}${Number(count).toLocaleString()}`;
}

export function updatePaginationBar(visibleRowsCount = null) {
    const paginated = isServerPaginatedView();
    els.paginationModeToggle.classList.toggle("hidden", !paginated);
    els.paginationBar.classList.toggle("hidden", !paginated);
    if (!paginated) return;

    const isInfinite = state.paginationMode === "infinite";
    els.modePagesBtn.classList.toggle("active", !isInfinite);
    els.modeInfiniteBtn.classList.toggle("active", isInfinite);
    els.explicitPageControls.classList.toggle("hidden", isInfinite);
    els.infiniteScrollControls.classList.toggle("hidden", !isInfinite);
    els.pageSizeCaption.textContent = isInfinite ? "Chunk size" : "Rows/page";
    els.pageSizeSelect.value = String(state.pageSize);

    const pi = state.pageInfo;
    const loadedCount = state.rows.length;
    const totalLabel = pi && pi.totalCount != null ? formatCount(pi.totalCount, pi.totalCountEstimated) : null;

    if (!isInfinite) {
        els.paginationModeBadge.textContent = "Cursor";
        if (loadedCount === 0) {
            els.paginationSummary.textContent = totalLabel != null ? `0 of ${totalLabel} rows` : "0 rows";
        } else {
            const startRow = (state.currentPageIndex - 1) * state.pageSize + 1;
            const endRow = startRow + loadedCount - 1;
            const rangeText = `Rows ${startRow.toLocaleString()}–${endRow.toLocaleString()}`;
            if (totalLabel != null) {
                els.paginationSummary.textContent = `${rangeText} of ${totalLabel}`;
            } else {
                els.paginationSummary.textContent = pi?.hasMore ? `${rangeText} (more available)` : rangeText;
            }
        }
        const totalPages = (pi && pi.totalCount != null && !pi.totalCountEstimated)
            ? Math.max(1, Math.ceil(pi.totalCount / state.pageSize))
            : null;
        els.pageIndicator.textContent = totalPages
            ? `Page ${state.currentPageIndex} / ${totalPages.toLocaleString()}`
            : `Page ${state.currentPageIndex}`;
        const hasPrev = Boolean(pi?.hasPrev) || state.currentPageIndex > 1;
        els.pageFirstBtn.disabled = !hasPrev;
        els.pagePrevBtn.disabled = !Boolean(pi?.hasPrev);
        els.pageNextBtn.disabled = !Boolean(pi?.hasMore);
    } else {
        els.paginationModeBadge.textContent = "Virtual Scroll";
        const domCount = Math.max(0, state.virtualEnd - state.virtualStart);
        const shownTotal = visibleRowsCount != null ? visibleRowsCount : loadedCount;
        const loadedPart = totalLabel != null
            ? `Loaded ${loadedCount.toLocaleString()} of ${totalLabel} rows`
            : `Loaded ${loadedCount.toLocaleString()} rows`;
        const virtualPart = shownTotal > 0 ? ` · ${domCount} DOM rows` : "";
        els.paginationSummary.textContent = `${loadedPart}${virtualPart}`;

        if (state.loadingMore) {
            els.infiniteStatus.textContent = "Loading next chunk…";
            els.infiniteLoadMoreBtn.classList.add("hidden");
        } else if (pi?.hasMore) {
            els.infiniteStatus.textContent = "Scroll down for more";
            els.infiniteLoadMoreBtn.classList.remove("hidden");
        } else {
            els.infiniteStatus.textContent = loadedCount > 0 ? "All rows loaded" : "No rows";
            els.infiniteLoadMoreBtn.classList.add("hidden");
        }
    }
}

export function scheduleServerFilterReload() {
    if (!isServerPaginatedView() || isFullyLoadedLocally()) return;
    if (state.serverFilterTimer) {
        window.clearTimeout(state.serverFilterTimer);
    }
    state.serverFilterTimer = window.setTimeout(() => {
        state.serverFilterTimer = null;
        resetPaginationState();
        void appActions.reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
    }, 260);
}

export function createSubtitleUriChip(uri, titlePrefix = "Click to copy") {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "subtitle-uri-chip";
    btn.textContent = uri;
    btn.title = `${titlePrefix} ${uri}`;
    btn.addEventListener("click", async () => {
        await copyText(uri);
        btn.classList.add("copied");
        window.setTimeout(() => btn.classList.remove("copied"), 1200);
        showBanner("ok", `Copied ${uri}`);
    });
    return btn;
}

export function updateActiveSubtitle() {
    if (!state.activeView || !state.cellInfo) return;
    const { kind, id, table, meta } = state.activeView;
    const pi = state.pageInfo;
    const countText = pi && pi.totalCount != null
        ? `${formatCount(pi.totalCount, pi.totalCountEstimated)} rows`
        : `${state.rows.length}${pi?.hasMore ? "+" : ""} rows`;

    els.gridSubtitle.innerHTML = "";
    const appendText = (text) => {
        const span = document.createElement("span");
        span.textContent = text;
        els.gridSubtitle.appendChild(span);
    };

    const dsPrefix = `ds://${state.cellInfo.cellId}/datasheets/${encodeURIComponent(getCurrentDatasheetId())}`;
    if (kind === "sql") {
        const exposed = findExposedForDatasource(id, table).find(r => r.enabled);
        const directUri = `${dsPrefix}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${countText}`);
        if (String(state.schema?.tableType || "").toUpperCase() === "VIEW") {
            const viewBadge = document.createElement("span");
            viewBadge.className = "ds-badge view";
            viewBadge.textContent = "VIEW";
            els.gridSubtitle.appendChild(viewBadge);
        }
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === id);
        if (ds?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "sql-proc") {
        const procUri = `${dsPrefix}/${id}/procedures/${encodeURIComponent(table)}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(procUri));
        const rType = String(meta?.routineType || "PROCEDURE").toUpperCase();
        const badge = document.createElement("span");
        badge.className = "ds-badge proc";
        badge.textContent = rType;
        els.gridSubtitle.appendChild(badge);
        if (meta?.returnType) {
            appendText(`· Returns ${meta.returnType}`);
        }
    } else if (kind === "derived") {
        const exposed = findExposedForDatasource("views", id).find(r => r.enabled);
        const directUri = `${dsPrefix}/views/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${id}` : directUri));
        appendText(`· ${countText}`);
        const modeBadge = document.createElement("span");
        modeBadge.className = "ds-badge";
        modeBadge.textContent = meta?.materialized ? "Materialized" : "Live Virtual";
        els.gridSubtitle.appendChild(modeBadge);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Editable";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "update") {
        const directUri = `${dsPrefix}/updates/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        const op = String(meta?.operation || "INSERT").toUpperCase();
        const opBadge = document.createElement("span");
        opBadge.className = `ds-badge ${op === "DELETE" ? "ro" : (op === "MERGE" ? "" : "ok")}`;
        opBadge.textContent = op;
        els.gridSubtitle.appendChild(opBadge);
        appendText(`${meta?.sourceDatasourceId || ""}/${meta?.sourceTableName || ""} → ${meta?.targetDatasourceId || ""}/${meta?.targetTableName || ""}`);
    } else if (kind === "rest") {
        const exposed = findExposedForDatasource(`rest:${id}`, meta.name).find(r => r.enabled);
        const directUri = `${dsPrefix}/rest:${id}/${meta.name}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${meta.name}` : directUri));
        appendText(`· ${countText} (${meta.updateMethod || "PATCH"})`);
    } else if (kind === "rest-ops") {
        const directUri = `${dsPrefix}/rest:${id}/Operations`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· ${meta?.baseUrl || ""} · ${state.rows.length} callable operation(s) (${meta?.authType || "NONE"})`);
    } else if (kind === "ds") {
        const sourceUri = meta?.resourceUri || `ds://${id}/${table}`;
        appendText(`External ds:// from ${meta?.cellId || "peer"}`);
        els.gridSubtitle.appendChild(createSubtitleUriChip(sourceUri, "Copy source URI"));
        appendText(`· ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "prog") {
        const exposed = findExposedForDatasource(`prog:${id}`, table).find(r => r.enabled);
        const directUri = `${dsPrefix}/prog:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${meta?.pluginName || "Plugin"} (${meta?.runtime || "jvm-inprocess"}) · ${countText}`);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Update-able";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "file") {
        const exposed = findExposedForDatasource(`file:${id}`, table).find(r => r.enabled);
        const directUri = `${dsPrefix}/file:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        const fileCountText = isTxtEditorActive()
            ? (() => {
                const lc = state.txtEditorMeta?.lineCount ?? 0;
                return `${lc} ${lc === 1 ? "row" : "rows"}`;
            })()
            : countText;
        appendText(`· ${meta?.format || "FILE"} (${meta?.filePath || ""}) · ${fileCountText}`);
        const rwBadge = document.createElement("span");
        rwBadge.className = `ds-badge ${meta?.readOnly ? "ro" : "ok"}`;
        rwBadge.textContent = meta?.readOnly ? "Read-Only" : "Update-able";
        els.gridSubtitle.appendChild(rwBadge);
    } else if (kind === "endpoints") {
        const exposed = findExposedForDatasource("cell:system", "Endpoints").find(r => r.enabled);
        const directUri = `${dsPrefix}/cell:system/Endpoints`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/Endpoints` : directUri));
        appendText(`· ${countText} (hosted REST routes)`);
    } else if (kind === "system") {
        const exposed = findExposedForDatasource("cell:system", table).find(r => r.enabled);
        const directUri = `${dsPrefix}/cell:system/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        } else {
            const sysBadge = document.createElement("span");
            sysBadge.className = "ds-badge sys";
            sysBadge.textContent = "System";
            els.gridSubtitle.appendChild(sysBadge);
        }
    } else if (kind === "git") {
        const exposed = findExposedForDatasource(`git:${id}`, table).find(r => r.enabled);
        const directUri = `${dsPrefix}/git:${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(exposed ? `${exposed.resourceUri}/${table}` : directUri));
        appendText(`· Git-as-a-Database · ${state.rows.length} rows`);
    } else if (kind === "form") {
        const directUri = `${dsPrefix}/forms/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        const rCount = (meta?.rows || []).length;
        const cCount = (meta?.columns || []).length;
        const bindLabel = (meta?.datasourceId && meta?.tableName)
            ? `· ${meta.datasourceId} / ${meta.tableName}`
            : "· Unbound Form";
        appendText(`· ${rCount}×${cCount} Grid ${bindLabel}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
        if (String(meta?.datasourceId || "").toLowerCase() === "views" && meta?.tableName) {
            const vDef = (state.cellInfo?.derivedDatasources || []).find(
                d => String(d.id || "").toLowerCase() === String(meta.tableName).toLowerCase()
            );
            if (vDef && Array.isArray(vDef.parameters) && vDef.parameters.length > 0) {
                const pBadge = document.createElement("span");
                pBadge.className = "ds-badge";
                pBadge.textContent = "Parametric View";
                els.gridSubtitle.appendChild(pBadge);
            }
        }
        const enabledTargets = (meta?.writeTargets || []).filter(t => t && t.enabled !== false);
        if (enabledTargets.length > 0) {
            const wtBadge = document.createElement("span");
            wtBadge.className = "ds-badge ok";
            wtBadge.textContent = `${enabledTargets.length} Write Target${enabledTargets.length === 1 ? "" : "s"}`;
            els.gridSubtitle.appendChild(wtBadge);
        }
        if (meta?.codeBehind?.enabled && meta?.codeBehind?.pluginName) {
            const cbBadge = document.createElement("span");
            cbBadge.className = "ds-badge";
            cbBadge.textContent = `Code-Behind: ${meta.codeBehind.pluginName}`;
            els.gridSubtitle.appendChild(cbBadge);
        }
    } else if (kind === "form-ds") {
        const directUri = `${dsPrefix}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· Form Definition Datasource · ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "app") {
        const directUri = meta?.uri || `${dsPrefix}/apps/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· Standalone/Deployable Form-Only Application · Home: ${meta?.homeFormId || "-"}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only Data";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "app-ds") {
        const directUri = `${dsPrefix}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· Application Definition Datasource · ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "report") {
        const directUri = meta?.uri || `${dsPrefix}/reports/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        const srcText = meta?.datasourceId ? `${meta.datasourceId}.${meta.tableName}` : "Custom/Unbound";
        appendText(`· Summary Report · Source: ${srcText} · Charts: ${(meta?.charts || []).length}`);
    } else if (kind === "report-ds") {
        const directUri = `${dsPrefix}/${id}/${table}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        appendText(`· Report Definition Datasource · ${countText}`);
        if (meta?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "exposed") {
        const res = meta || {};
        const uri = res.resourceUri || `${dsPrefix}/resources/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(uri));
        appendText(`· ${res.datasourceId || ""} · ${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`);
        const statusBadge = document.createElement("span");
        statusBadge.className = `ds-badge ${res.enabled ? "ok" : "ro"}`;
        statusBadge.textContent = res.enabled ? "Active" : "Disabled";
        els.gridSubtitle.appendChild(statusBadge);
    } else if (kind === "erd") {
        const directUri = `${dsPrefix}/${id}/erd`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(directUri));
        const ds = (state.cellInfo?.datasources || []).find(d => d.id === id);
        const product = ds?.databaseProduct || meta?.databaseProduct || "SQL";
        appendText(`· Entity-Relationship Diagram · ${product}`);
        if (ds?.readOnly) {
            const ro = document.createElement("span");
            ro.className = "ds-badge ro";
            ro.textContent = "Read-Only";
            els.gridSubtitle.appendChild(ro);
        }
    } else if (kind === "hook") {
        const hook = meta || {};
        const uri = `${dsPrefix}/logic/${id}`;
        els.gridSubtitle.appendChild(createSubtitleUriChip(uri));
        const target = `${hook.datasourceId || ""}.${hook.tableName || ""}${hook.columnName ? "." + hook.columnName : ""}`;
        appendText(`· ${target}`);
        const runtimeLabel = hook.runtime || state.cellInfo.runtimeMode || "jvm-inprocess";
        const runtimeBadge = document.createElement("span");
        runtimeBadge.className = "ds-badge";
        runtimeBadge.textContent = runtimeLabel;
        els.gridSubtitle.appendChild(runtimeBadge);
    }
    if (typeof appActions.syncLocationBar === "function") {
        appActions.syncLocationBar({ force: false });
    }
    recordLastDisplayedView(state.activeView);
}

let pendingScrollRestoreRaf = null;

export function applyRestoredScroll(restoreScroll) {
    if (pendingScrollRestoreRaf !== null) {
        window.cancelAnimationFrame(pendingScrollRestoreRaf);
        pendingScrollRestoreRaf = null;
    }
    if (!restoreScroll || !els.gridContainer) return;
    const targetTop = restoreScroll.scrollTop || 0;
    const targetLeft = restoreScroll.scrollLeft || 0;
    els.gridContainer.scrollTop = targetTop;
    els.gridContainer.scrollLeft = targetLeft;
    if (targetTop === 0 && targetLeft === 0) {
        return;
    }
    const appliedTop = els.gridContainer.scrollTop;
    const appliedLeft = els.gridContainer.scrollLeft;
    pendingScrollRestoreRaf = window.requestAnimationFrame(() => {
        pendingScrollRestoreRaf = null;
        if (!els.gridContainer) return;
        if (els.gridContainer.scrollTop === appliedTop) {
            els.gridContainer.scrollTop = targetTop;
        }
        if (els.gridContainer.scrollLeft === appliedLeft) {
            els.gridContainer.scrollLeft = targetLeft;
        }
    });
}
