import { TxtEditorController } from "./txt-editor-tools.js";
import { FormsController } from "./forms-ui.js";
import { registerActions } from "./app/actions.js";
import { setControllers } from "./app/controllers.js";
import { TEXT_POPUP_ICON_SVG } from "./app/constants.js";
import { readStorage, writeStorage } from "./app/storage.js";
import { closeWorkspacePanel, els, isWorkspacePanelOpen, openWorkspacePanel } from "./app/dom.js";
import { state } from "./app/state.js";
import {
    clearBanner,
    confirmDestructiveAction,
    copyText,
    findExposedForDatasource,
    formatApiErrorMessage,
    getActiveBindableTarget,
    getActiveDatasourceId,
    isConnectionModalOpen,
    isTextCellModalOpen,
    showBanner
} from "./app/utils.js";
import { apiJson, dsUrl, getCurrentDatasheetId } from "./app/api.js";
import {
    dismissConnectionModal,
    getFrontendClientId,
    markConnectionRestored,
    notifyFrontendOpened,
    openConnectionModal,
    renderConnectionModal,
    reportConnectionFailure,
    retryConnection,
    startAuthKeepaliveLoop,
    startHeartbeatLoop,
    stopAuthKeepaliveLoop,
    updateSiteBadgeConnectionState,
    wireConnectionEvents
} from "./app/connection.js";
import {
    fetchTableEditingSnapshot,
    handleRowEditingEvent,
    refreshActiveGridEditingSnapshot,
    sendExternalEditingState,
    syncLocalGridEditingState
} from "./app/row-editing.js";
import {
    getDirtyPendingInserts,
    isFullyLoadedLocally,
    isServerPaginatedView,
    isSimpleServerFilterExpr,
    isTxtEditorActive,
    isTxtEditorDirty,
    resetPaginationState,
    resetPendingChanges,
    scheduleServerFilterReload,
    updateActiveSubtitle,
    updateTxtEditorControls
} from "./app/view-state.js";
import {
    arrangeColumnsBySortPrecedence,
    clearAllFilters,
    clearSelectedRows,
    compareGridValues,
    getProcessedRows,
    isEditableView,
    matchesColumnFilter,
    resetColumnOrder,
    selectAllVisibleRows,
    setGridLayoutMode,
    updateFilterBarControls,
    valueToFilterString
} from "./app/grid-model.js";
import {
    addPendingRow,
    commitDirtyEdits,
    deleteSelectedRows,
    discardAllPendingChanges,
    updateCommitButton
} from "./app/grid-mutations.js";
import { renderGrid, renderGridBody } from "./app/grid-render.js";
import {
    focusRecordNewRowFirstEditable,
    navigateRecord,
    syncRecordViewMultiSelectDom,
    syncRecordViewPendingActions
} from "./app/record-view.js";
import {
    closeViewParamsModal,
    loadNextInfiniteChunk,
    maybePrefetchInfiniteIfUnderfilled,
    navigatePage,
    openAppDatasourceTable,
    openAppView,
    openFormDatasourceTable,
    openFormView,
    openGitTable,
    openReportDatasourceTable,
    openReportView,
    openSqlTable,
    openSystemTable,
    openViewParamsModal,
    reloadActiveViewRows,
    wireViewsLoaderEvents
} from "./app/views-loader.js";
import {
    deleteActiveApplication,
    downloadAppBundle,
    downloadAppStandalone,
    openAppDeployPanel,
    openAppEditor,
    openAppReleasePanel,
    renderAppDetailView,
    wireApplicationsEvents
} from "./app/applications-panel.js";
import {
    openReportEditor,
    renderReportViewer,
    wireReportsEvents
} from "./app/reports-panel.js";
import { wirePendingChangesEvents } from "./app/pending-changes.js";
import {
    openErdView,
    refreshActiveErdView,
    syncErdDbSelectFromSiteInfo,
    wireErdViewerEvents
} from "./app/erd-viewer.js";
import { closeErdFkModal, wireErdEditorModalEvents } from "./app/erd-editor.js";
import {
    clearWorkspaceGrid,
    highlightActiveNav,
    loadSiteInfo,
    populateGroupDatalist,
    renderEngineVersionBadge,
    wireSidebarEvents
} from "./app/sidebar.js";
import {
    handleCodeStreamEvent,
    openCodeBufferInWorkbench,
    openCodeForEndpoints,
    openCodeForForm,
    openCodeForReport,
    openCodeForHook,
    openCodeForPlugin,
    openCodeWorkbench,
    openGitFileInWorkbench,
    openIdeForWorkspace,
    refreshCodeWorkspaceState,
    wireCodeWorkbenchEvents
} from "./app/code-workbench.js";
import {
    closeDebugWebSocket,
    initCodeDebugger,
    openCodeDebugger,
    syncDebugFloatingBar,
    wireCodeDebuggerEvents
} from "./app/code-debugger.js";
import {
    closeLiveStream,
    connectLiveStream,
    openAuthModal,
    openLogicModal,
    refreshIamStatus,
    removeLogicHook,
    wireIamStreamLogicEvents
} from "./app/iam-stream-logic.js";
import { openIamAdminModal, wireIamAdminEvents } from "./app/iam-admin.js";
import {
    applyTextCellModalEdit,
    closeTextCellModal,
    openGitEditor,
    openGitFileEditorByPath,
    openJsonCellModal,
    openNewEndpointModal,
    openOpenApiModal,
    openTextCellModal,
    updateTextCellModalStats,
    wireCodeModalsEvents
} from "./app/code-modals.js";
import {
    clearPendingModeSwitch,
    dropSqlViewFromUi,
    openCreateDerivedModal,
    openCreateSqlViewModal,
    openEditDerivedModal,
    openEditSqlViewModal,
    refreshDerivedDatasource,
    wireDerivedModalEvents
} from "./app/derived-modal.js";
import {
    openCreateProcedureModal,
    openEditProcedureModal,
    openSqlProcedureView,
    wireSqlProcEvents
} from "./app/sql-proc-panel.js";
import {
    openCreateUpdateModal,
    openEditUpdateModal,
    openUpdateView,
    renderUpdateDetailView,
    wireUpdateEvents
} from "./app/update-modal.js";
import {
    openEditDsModal,
    openEditExposedResourceModal,
    openExposeResourceModal,
    openLinkDsModal,
    refreshExternalDs,
    toggleExposedResourceEnabled,
    unexposeResource,
    wireDsSharingEvents
} from "./app/ds-sharing.js";
import { openFileModal, saveTxtEditorContent, wireFileModalEvents } from "./app/file-modal.js";
import { openEditGitModal, wireGitModalEvents } from "./app/git-modal.js";
import { openProgModal, wireProgModalEvents } from "./app/prog-modal.js";
import { openEditRestModal, openLinkRestModal, wireRestModalsEvents } from "./app/rest-modals.js";
import {
    openAddColumnModal,
    openConnectSqlModal,
    openCreateTableModal,
    openEditSqlModal,
    wireSqlModalsEvents
} from "./app/sql-modals.js";
import {
    openDatabaseMigratorModal,
    openMigratorModal,
    openTableMigratorModal,
    syncMigratorUiFromSiteInfo,
    wireMigratorEvents
} from "./app/migrator-modal.js";
import { openSqlSessionPanel, openSqlSessionWithQuery, syncSqlSessionUiFromSiteInfo, wireSqlSessionsEvents } from "./app/sql-sessions.js";
import { openHostedTryEndpoint, openRestProxyTryEndpoint, wireTryEndpointEvents } from "./app/try-endpoint.js";
import { wireTypesModalEvents } from "./app/types-modal.js";
import { openDatasheet, wireDatasheetWorkspaceEvents } from "./app/datasheet-workspace.js";
import {
    openMigrationsModalForDatasource,
    openSchemaModal,
    openSchemaModalForTable,
    wireSchemaModalEvents
} from "./app/schema-modal.js";
import { initThemeController } from "./app/theme.js";
import { initPwaController } from "./app/pwa.js";
import { restoreModalFocus, trapModalFocus } from "./shared/modal-a11y.js";
import {
    navigateHistoryBy,
    navigateToDsUri,
    renderLocationDatalist,
    syncLocationBar,
    wireLocationBarEvents
} from "./app/location-bar.js";

function initControllers() {
    const formsController = new FormsController({
        els,
        apiJson,
        formatApiErrorMessage,
        getSiteInfo: () => state.siteInfo,
        getActiveBindableTarget,
        openWorkspacePanel,
        closeWorkspacePanel,
        loadSiteInfo,
        openFormView: (form, opts) => openFormView(form, opts),
        openFormWithFilter: async (form, filterText) => {
            await openFormView(form);
            if (filterText) {
                await formsController.applyExternalGlobalFilter(filterText);
            }
        },
        openFormDatasource: (formId) => openFormDatasourceTable(`form:${formId}`, "Cells"),
        navigateToUri: (uri) => navigateToDsUri(uri),
        showBanner: (type, msg) => showBanner(type, msg),
        matchesColumnFilter,
        compareGridValues,
        valueToFilterString,
        isSimpleServerFilterExpr,
        clearWorkspaceGridIfActiveForm: (formId) => {
            if (state.activeView?.kind === "form"
                    && String(state.activeView.id || "").toLowerCase() === String(formId || "").toLowerCase()) {
                clearWorkspaceGrid({ clearLastDisplayed: true });
            }
        },
        openTextCellModal: (opts) => openTextCellModal(opts),
        openViewParamsModal: (viewSummary, opts) => openViewParamsModal(viewSummary, opts),
        openGitFileEditorByPath: (repo, path, content) => openGitFileEditorByPath(repo, path, content),
        openCodeForForm: (formObj, handlerName) => openCodeForForm(formObj, handlerName),
        openCodeForReport: (reportObj) => openCodeForReport(reportObj),
        refreshCodeWorkspaceState: (opts) => refreshCodeWorkspaceState(opts),
        populateGroupDatalist: (el, items) => populateGroupDatalist(el, items),
        openCodeWorkbench: (opts) => openCodeWorkbench(opts),
        openCodeBufferInWorkbench: (opts) => openCodeBufferInWorkbench(opts),
        getTextPopupIconSvg: () => TEXT_POPUP_ICON_SVG,
        getClientId: () => getFrontendClientId(),
        reportRowEditing: (dsId, tbl, rowKeys, surface = "form") => sendExternalEditingState(dsId, tbl, rowKeys, surface),
        fetchTableEditingSnapshot: (dsId, tbl) => fetchTableEditingSnapshot(dsId, tbl)
    });

    const txtEditor = new TxtEditorController({
        els,
        isActive: () => isTxtEditorActive(),
        isReadOnly: () => Boolean(state.txtEditorMeta?.readOnly ?? state.activeView?.meta?.readOnly),
        getFilename: () => {
            const fp = state.txtEditorMeta?.filePath || state.activeView?.meta?.filePath || "";
            const base = fp.split(/[\\/]/).pop();
            return base || `${state.activeView?.id || "notes"}.txt`;
        },
        onChanged: () => updateTxtEditorControls(),
        onSave: () => {
            if (isTxtEditorDirty() && isEditableView()) {
                void saveTxtEditorContent();
            }
        },
        onShowBanner: (type, msg) => showBanner(type, msg),
        readStorage,
        writeStorage
    });

    const textCellEditor = new TxtEditorController({
        els: {
            txtEditorCursor: els.textCellCursor,
            txtUndoBtn: els.textCellUndoBtn,
            txtRedoBtn: els.textCellRedoBtn,
            txtFindBtn: els.textCellFindBtn,
            txtReplaceBtn: els.textCellReplaceBtn,
            txtGotoBtn: els.textCellGotoBtn,
            txtWrapBtn: els.textCellWrapBtn,
            txtLinenumsBtn: els.textCellLinenumsBtn,
            txtToolsBtn: els.textCellToolsBtn,
            txtToolsMenu: els.textCellToolsMenu,
            txtFindBar: els.textCellFindBar,
            txtFindInput: els.textCellFindInput,
            txtFindCase: els.textCellFindCase,
            txtFindWord: els.textCellFindWord,
            txtFindRegex: els.textCellFindRegex,
            txtFindCount: els.textCellFindCount,
            txtFindPrevBtn: els.textCellFindPrevBtn,
            txtFindNextBtn: els.textCellFindNextBtn,
            txtFindToggleReplaceBtn: els.textCellFindToggleReplaceBtn,
            txtFindCloseBtn: els.textCellFindCloseBtn,
            txtReplaceRow: els.textCellReplaceRow,
            txtReplaceInput: els.textCellReplaceInput,
            txtReplaceInSel: els.textCellReplaceInSel,
            txtReplaceOneBtn: els.textCellReplaceOneBtn,
            txtReplaceAllBtn: els.textCellReplaceAllBtn,
            txtReplaceStatus: els.textCellReplaceStatus,
            txtGotoBar: els.textCellGotoBar,
            txtGotoInput: els.textCellGotoInput,
            txtGotoSubmitBtn: els.textCellGotoSubmitBtn,
            txtGotoCloseBtn: els.textCellGotoCloseBtn,
            txtGotoHint: els.textCellGotoHint,
            txtEditorGutter: els.textCellGutter,
            txtEditorStage: els.textCellStage,
            txtEditorHighlights: els.textCellHighlights,
            txtEditorTextarea: els.textCellTextarea
        },
        isActive: () => isTextCellModalOpen(),
        isReadOnly: () => Boolean(state.textCellContext?.readOnly),
        getFilename: () => `${state.textCellContext?.col?.name || "cell"}.txt`,
        onChanged: () => updateTextCellModalStats(),
        onSave: () => {
            if (!state.textCellContext?.readOnly) {
                applyTextCellModalEdit();
            }
        },
        onShowBanner: (type, msg) => showBanner(type, msg),
        readStorage,
        writeStorage,
        wrapStorageKey: "datasheet.textCellEditor.wordWrap",
        lineNumsStorageKey: "datasheet.textCellEditor.showLineNumbers"
    });

    setControllers({ formsController, txtEditor, textCellEditor });
    return { formsController, txtEditor, textCellEditor };
}

function wireWorkspaceToolbarEvents(formsController) {
    els.refreshBtn.addEventListener("click", async () => {
        clearBanner();
        if (!state.activeView) {
            await loadSiteInfo();
            return;
        }
        const hadPending = isTxtEditorActive()
            ? isTxtEditorDirty()
            : (state.dirtyEdits.size + getDirtyPendingInserts().length) > 0;
        if (isTxtEditorActive()) {
            if (hadPending && !confirmDestructiveAction("Discard unsaved text edits and reload from disk?")) {
                return;
            }
            await reloadActiveViewRows({ preserveSchema: true });
            return;
        }
        if (state.activeView.kind === "rest-ops") {
            const loaded = await loadSiteInfo();
            if (!loaded) return;
            resetPendingChanges();
            const updated = (state.siteInfo?.restDatasources || []).find(r => r.id === state.activeView.id);
            if (updated) {
                state.activeView.meta = updated;
                state.rows = updated.operations || [];
                updateActiveSubtitle();
            }
            renderGrid();
            return;
        }
        if (state.activeView.kind === "system" || state.activeView.kind === "endpoints") {
            const loaded = await loadSiteInfo();
            if (!loaded) return;
        }
        let ok;
        if (isServerPaginatedView() && state.paginationMode === "infinite") {
            const prevCursor = state.currentCursor;
            const prevPageIdx = state.currentPageIndex;
            const prevPageInfo = state.pageInfo;
            resetPaginationState();
            ok = await reloadActiveViewRows();
            if (!ok) {
                state.currentCursor = prevCursor;
                state.currentPageIndex = prevPageIdx;
                state.pageInfo = prevPageInfo;
            }
        } else {
            ok = await reloadActiveViewRows({ cursor: state.currentCursor });
        }
        if (ok && hadPending) {
            resetPendingChanges();
            renderGrid();
        }
    });
    if (els.shareActiveDsBtn) {
        els.shareActiveDsBtn.addEventListener("click", () => {
            const activeDs = getActiveDatasourceId();
            if (!activeDs) return;
            const activeTable = state.activeView?.table || null;
            const exposed = findExposedForDatasource(activeDs, activeTable);
            const existing = exposed.find(r => r.enabled) || exposed[0];
            if (existing) {
                void openEditExposedResourceModal(existing);
            } else {
                void openExposeResourceModal(activeDs, activeDs === "views" && activeTable ? [activeTable] : []);
            }
        });
    }
    if (els.editRestBtn) {
        els.editRestBtn.addEventListener("click", () => {
            if (state.activeView && (state.activeView.kind === "rest" || state.activeView.kind === "rest-ops")) {
                void openEditRestModal(state.activeView.id);
            }
        });
    }
    if (els.refreshDsBtn) {
        els.refreshDsBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "ds") {
                void refreshExternalDs(state.activeView.id);
            }
        });
    }
    if (els.editDsBtn) {
        els.editDsBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "ds") {
                const current = (state.siteInfo?.dsDatasources || []).find(d => d.id === state.activeView.id) || state.activeView.meta;
                if (current) openEditDsModal(current);
            }
        });
    }
    if (els.editProgBtn) {
        els.editProgBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "prog") {
                const current = (state.siteInfo?.programmaticDatasources || []).find(p => p.id === state.activeView.id) || state.activeView.meta;
                if (current) openProgModal(current);
            }
        });
    }
    if (els.editFileBtn) {
        els.editFileBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "file") {
                const current = (state.siteInfo?.fileDatasources || []).find(f => f.id === state.activeView.id) || state.activeView.meta;
                if (current) openFileModal(current);
            }
        });
    }
    if (els.refreshDerivedBtn) {
        els.refreshDerivedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "derived") {
                void refreshDerivedDatasource(state.activeView.id);
            }
        });
    }
    if (els.editDerivedBtn) {
        els.editDerivedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "derived") {
                const current = (state.siteInfo?.derivedDatasources || []).find(d => d.id === state.activeView.id) || state.activeView.meta;
                if (current) void openEditDerivedModal(current);
            }
        });
    }
    if (els.migrateDerivedToSqlViewBtn) {
        els.migrateDerivedToSqlViewBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "derived") {
                const meta = (state.siteInfo?.derivedDatasources || []).find(d => d.id === state.activeView.id) || state.activeView.meta;
                const defaultTargetDb = meta?.sourceDatasourceId
                    || meta?.inputs?.[0]?.datasourceId
                    || state.siteInfo?.datasources?.[0]?.id
                    || "";
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_VIEW",
                    sourceDatasourceId: "views",
                    sourceTable: state.activeView.id,
                    targetDatasourceId: defaultTargetDb,
                    targetTable: state.activeView.id.replace(/[^A-Za-z0-9_]+/g, "_")
                });
            }
        });
    }
    if (els.editSqlViewBtn) {
        els.editSqlViewBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql") {
                void openEditSqlViewModal(state.activeView.id, state.activeView.table);
            }
        });
    }
    if (els.migrateSqlViewToDerivedBtn) {
        els.migrateSqlViewToDerivedBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql") {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "DATASHEET_VIEW",
                    sourceDatasourceId: state.activeView.id,
                    sourceTable: state.activeView.table,
                    targetTable: state.activeView.table
                });
            }
        });
    }
    if (els.dropSqlViewBtn) {
        els.dropSqlViewBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "sql") {
                void dropSqlViewFromUi(state.activeView.id, state.activeView.table);
            }
        });
    }
    if (els.openMigratorGlobalBtn) {
        els.openMigratorGlobalBtn.addEventListener("click", () => {
            void openMigratorModal({ scope: "DATABASE", targetKind: "SQL_TABLE" });
        });
    }
    if (els.editGitBtn) {
        els.editGitBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "git") {
                openEditGitModal(state.activeView.id);
            }
        });
    }
    if (els.openExposedBtn) {
        els.openExposedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "exposed") {
                const current = (state.siteInfo?.exposedResources || []).find(
                    r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
                ) || state.activeView.meta;
                if (current && typeof navigateToDsUri === "function") {
                    void navigateToDsUri(current.resourceUri);
                }
            }
        });
    }
    if (els.editExposedBtn) {
        els.editExposedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "exposed") {
                const current = (state.siteInfo?.exposedResources || []).find(
                    r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
                ) || state.activeView.meta;
                if (current) void openEditExposedResourceModal(current);
            }
        });
    }
    if (els.toggleExposedBtn) {
        els.toggleExposedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "exposed") {
                const current = (state.siteInfo?.exposedResources || []).find(
                    r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
                ) || state.activeView.meta;
                if (current) void toggleExposedResourceEnabled(current);
            }
        });
    }
    if (els.deleteExposedBtn) {
        els.deleteExposedBtn.addEventListener("click", () => {
            if (state.activeView && state.activeView.kind === "exposed") {
                void unexposeResource(state.activeView.id);
            }
        });
    }
    if (els.exposedDetailCopyBtn) {
        els.exposedDetailCopyBtn.addEventListener("click", async () => {
            const uri = els.exposedDetailUri?.textContent || "";
            if (!uri) return;
            await copyText(uri);
            els.exposedDetailCopyBtn.textContent = "Copied";
            window.setTimeout(() => {
                if (els.exposedDetailCopyBtn) {
                    els.exposedDetailCopyBtn.textContent = "Copy";
                }
            }, 1200);
            showBanner("ok", `Copied ${uri}`);
        });
    }
    if (els.openHookTargetBtn) {
        els.openHookTargetBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "hook") return;
            const hook = (state.siteInfo?.hooks || []).find(
                h => String(h.hookId || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (hook?.datasourceId && hook?.tableName && state.siteInfo?.siteId) {
                const dsId = getCurrentDatasheetId();
                void navigateToDsUri(`ds://${state.siteInfo.siteId}/datasheets/${encodeURIComponent(dsId)}/${hook.datasourceId}/${hook.tableName}`);
            }
        });
    }
    if (els.openHookGitBtn) {
        els.openHookGitBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "hook") return;
            const hook = (state.siteInfo?.hooks || []).find(
                h => String(h.hookId || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (hook?.gitRepo) {
                void openGitTable(hook.gitRepo, "Source_Files");
            }
        });
    }
    if (els.openHookCodeBtn) {
        els.openHookCodeBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "hook") return;
            const hook = (state.siteInfo?.hooks || []).find(
                h => String(h.hookId || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (hook) {
                void openCodeForHook(hook);
            }
        });
    }
    if (els.openHooksDsBtn) {
        els.openHooksDsBtn.addEventListener("click", () => {
            void openSystemTable("Hooks");
        });
    }
    if (els.deleteHookBtn) {
        els.deleteHookBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "hook") {
                void removeLogicHook(state.activeView.id);
            }
        });
    }
    if (els.hookDetailCopyBtn) {
        els.hookDetailCopyBtn.addEventListener("click", async () => {
            const uri = els.hookDetailUri?.textContent || "";
            if (!uri) return;
            await copyText(uri);
            els.hookDetailCopyBtn.textContent = "Copied";
            window.setTimeout(() => {
                if (els.hookDetailCopyBtn) {
                    els.hookDetailCopyBtn.textContent = "Copy";
                }
            }, 1200);
            showBanner("ok", `Copied ${uri}`);
        });
    }
    if (els.manageSchemaBtn) {
        els.manageSchemaBtn.addEventListener("click", () => openSchemaModal("structure"));
    }
    if (els.sqlSessionBtn) {
        els.sqlSessionBtn.addEventListener("click", () => {
            const dbId = state.activeView?.kind === "sql" ? state.activeView.id : null;
            void openSqlSessionPanel(dbId);
        });
    }
    els.addColumnBtn.addEventListener("click", openAddColumnModal);
    els.addRowBtn.addEventListener("click", addPendingRow);
    els.discardBtn.addEventListener("click", discardAllPendingChanges);
    els.commitBtn.addEventListener("click", commitDirtyEdits);
    els.openapiBtn.addEventListener("click", openOpenApiModal);
    els.newEndpointBtn.addEventListener("click", openNewEndpointModal);
    if (els.openEndpointsCodeBtn) {
        els.openEndpointsCodeBtn.addEventListener("click", () => {
            void openCodeForEndpoints();
        });
    }
    els.connectSqlBtn.addEventListener("click", openConnectSqlModal);
    els.linkRestBtn.addEventListener("click", openLinkRestModal);
    if (els.linkDsBtn) {
        els.linkDsBtn.addEventListener("click", openLinkDsModal);
    }
    if (els.linkProgBtn) {
        els.linkProgBtn.addEventListener("click", () => openProgModal(null));
    }
    if (els.linkFileBtn) {
        els.linkFileBtn.addEventListener("click", () => openFileModal(null));
    }
    if (els.deriveDsBtn) {
        els.deriveDsBtn.addEventListener("click", () => void openCreateDerivedModal());
    }
    if (els.exposeResourceBtn) {
        els.exposeResourceBtn.addEventListener("click", () => void openExposeResourceModal());
    }

    // Forms toolbar & creation events
    if (els.addFormBtn) {
        els.addFormBtn.addEventListener("click", () => formsController.openEditor(null));
    }
    if (els.createFormFromGridBtn) {
        els.createFormFromGridBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "endpoints") {
                const visibleRows = getProcessedRows();
                const row = (state.selectedRowIdx != null && visibleRows[state.selectedRowIdx])
                    ? visibleRows[state.selectedRowIdx]
                    : visibleRows[0];
                if (row?.endpointId) {
                    void formsController.openEditorForEndpoint({ mode: "hosted", row });
                } else {
                    formsController.openEditor(null);
                }
                return;
            }
            if (state.activeView?.kind === "rest-ops") {
                const visibleRows = getProcessedRows();
                const op = (state.selectedRowIdx != null && visibleRows[state.selectedRowIdx])
                    ? visibleRows[state.selectedRowIdx]
                    : visibleRows[0];
                if (op?.name && state.activeView.id) {
                    void formsController.openEditorForEndpoint({
                        mode: "rest-proxy",
                        restId: state.activeView.id,
                        operation: op
                    });
                } else {
                    formsController.openEditor(null);
                }
                return;
            }
            const target = getActiveBindableTarget();
            if (target) {
                void formsController.openEditorForTable(target.datasourceId, target.tableName);
            }
        });
    }
    if (els.editFormBtn) {
        els.editFormBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "form") return;
            const formObj = (state.siteInfo?.forms || []).find(
                f => String(f.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (formObj) {
                formsController.openEditor(formObj);
            }
        });
    }
    if (els.formCodeBtn) {
        els.formCodeBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "form") return;
            const formObj = (state.siteInfo?.forms || []).find(
                f => String(f.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (formObj) {
                void openCodeForForm(formObj);
            }
        });
    }
    if (els.launchAppBtn) {
        els.launchAppBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "app") return;
            const path = state.activeView.meta?.launchPath || dsUrl(`/apps/${encodeURIComponent(state.activeView.id)}`);
            window.open(path, "_blank", "noopener,noreferrer");
        });
    }
    if (els.editAppBtn) {
        els.editAppBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "app") return;
            const appObj = (state.siteInfo?.applications || []).find(
                a => String(a.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (appObj) openAppEditor(appObj);
        });
    }
    if (els.releaseAppBtn) {
        els.releaseAppBtn.addEventListener("click", () => {
            if (state.activeView?.kind !== "app") return;
            const appObj = (state.siteInfo?.applications || []).find(
                a => String(a.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
            ) || state.activeView.meta;
            if (appObj) openAppReleasePanel(appObj);
        });
    }
    if (els.exportAppBundleBtn) {
        els.exportAppBundleBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "app") {
                void downloadAppBundle(state.activeView.id);
            }
        });
    }
    if (els.exportAppStandaloneBtn) {
        els.exportAppStandaloneBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "app") {
                void downloadAppStandalone(state.activeView.id);
            }
        });
    }
    if (els.deployAppRemoteBtn) {
        els.deployAppRemoteBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "app") {
                openAppDeployPanel({ tab: "remote", appId: state.activeView.id });
            }
        });
    }
    if (els.openAppsDsBtn) {
        els.openAppsDsBtn.addEventListener("click", () => {
            if (state.activeView?.kind === "app") {
                void openAppDatasourceTable(`app:${state.activeView.id}`, "Forms");
            }
        });
    }
    if (els.deleteAppBtn) {
        els.deleteAppBtn.addEventListener("click", () => {
            void deleteActiveApplication();
        });
    }
}

function wireGridBarEvents() {
    let filterRenderTimer = null;
    els.gridSearchInput.addEventListener("input", () => {
        state.globalFilter = els.gridSearchInput.value;
        state.selectedRowIdx = null;
        state.activeCell = null;
        state.recordViewIndex = 0;
        state.recordViewNewTempId = null;
        updateFilterBarControls();
        if (filterRenderTimer !== null) {
            window.clearTimeout(filterRenderTimer);
            filterRenderTimer = null;
        }
        if (state.rows.length > 250) {
            filterRenderTimer = window.setTimeout(() => {
                filterRenderTimer = null;
                renderGridBody();
            }, 120);
        } else {
            renderGridBody();
        }
        if (isServerPaginatedView()) {
            scheduleServerFilterReload();
        }
    });
    els.gridSearchInput.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
            if (els.gridSearchInput.value !== "") {
                els.gridSearchInput.value = "";
                state.globalFilter = "";
                state.selectedRowIdx = null;
                state.activeCell = null;
                state.recordViewIndex = 0;
                state.recordViewNewTempId = null;
                updateFilterBarControls();
                renderGridBody();
                if (isServerPaginatedView()) {
                    scheduleServerFilterReload();
                }
            } else {
                els.gridSearchInput.blur();
            }
        } else if (e.key === "Enter" && isServerPaginatedView() && !isFullyLoadedLocally()) {
            if (state.serverFilterTimer) {
                window.clearTimeout(state.serverFilterTimer);
                state.serverFilterTimer = null;
            }
            resetPaginationState();
            void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
        }
    });
    els.gridSearchClear.addEventListener("click", () => {
        els.gridSearchInput.value = "";
        state.globalFilter = "";
        state.selectedRowIdx = null;
        state.activeCell = null;
        state.recordViewIndex = 0;
        state.recordViewNewTempId = null;
        updateFilterBarControls();
        renderGridBody();
        if (isServerPaginatedView() && !isFullyLoadedLocally()) {
            if (state.serverFilterTimer) {
                window.clearTimeout(state.serverFilterTimer);
                state.serverFilterTimer = null;
            }
            resetPaginationState();
            void reloadActiveViewRows({ preserveSchema: true, preserveFilterFocus: true });
        }
        els.gridSearchInput.focus();
    });
    els.toggleFiltersBtn.addEventListener("click", () => {
        state.showFilterRow = !state.showFilterRow;
        renderGrid();
    });
    els.clearFiltersBtn.addEventListener("click", clearAllFilters);
    if (els.layoutGridBtn) {
        els.layoutGridBtn.addEventListener("click", () => setGridLayoutMode("grid"));
    }
    if (els.layoutRecordBtn) {
        els.layoutRecordBtn.addEventListener("click", () => setGridLayoutMode("record"));
    }
    if (els.arrangeSortColsBtn) {
        els.arrangeSortColsBtn.addEventListener("click", arrangeColumnsBySortPrecedence);
    }
    if (els.resetColOrderBtn) {
        els.resetColOrderBtn.addEventListener("click", resetColumnOrder);
    }
    if (els.selectAllRowsBtn) {
        els.selectAllRowsBtn.addEventListener("click", selectAllVisibleRows);
    }
    if (els.clearSelectedRowsBtn) {
        els.clearSelectedRowsBtn.addEventListener("click", clearSelectedRows);
    }
    if (els.deleteSelectedBtn) {
        els.deleteSelectedBtn.addEventListener("click", () => void deleteSelectedRows());
    }
    if (els.migrateTableFromGridBtn) {
        els.migrateTableFromGridBtn.addEventListener("click", () => {
            const v = state.activeView;
            if (!v) return;
            if (v.kind === "sql" && v.id && v.table) {
                void openTableMigratorModal(v.id, v.table);
            } else if (v.kind === "derived" && v.id) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: "views",
                    sourceTable: v.id
                });
            } else if (v.kind === "file" && v.id && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: `file:${v.id}`,
                    sourceTable: v.table
                });
            } else if (v.kind === "rest" && v.id && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: `rest:${v.id}`,
                    sourceTable: v.table
                });
            } else if (v.kind === "ds" && v.id && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: `ds:${v.id}`,
                    sourceTable: v.table
                });
            } else if (v.kind === "prog" && v.id && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: `prog:${v.id}`,
                    sourceTable: v.table
                });
            } else if (v.kind === "git" && v.id && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: `git:${v.id}`,
                    sourceTable: v.table
                });
            } else if (v.kind === "system" && v.table) {
                void openMigratorModal({
                    scope: "TABLE",
                    targetKind: "SQL_TABLE",
                    sourceDatasourceId: v.id || "site:system",
                    sourceTable: v.table
                });
            }
        });
    }
}

function wireGlobalShortcuts({ txtEditor, textCellEditor }) {
    document.addEventListener("keydown", (e) => {
        if (e.key === "Tab") {
            const activeOverlay = [
                els.connectionModal, els.textCellModal, els.viewParamsModal, els.authModal, els.fileBrowserModal, els.addColModal, els.erdFkModal
            ].find(m => m && !m.classList.contains("hidden"));
            if (activeOverlay && trapModalFocus(e, activeOverlay)) {
                return;
            }
        }
        if (isConnectionModalOpen()) {
            if (e.key === "Escape") {
                e.preventDefault();
                dismissConnectionModal();
            }
            return;
        }
        if (isTextCellModalOpen()) {
            if (textCellEditor.handleGlobalKeyDown(e)) {
                return;
            }
            if (e.key === "Escape") {
                e.preventDefault();
                closeTextCellModal();
            }
            return;
        }
        if (els.viewParamsModal && !els.viewParamsModal.classList.contains("hidden")) {
            if (e.key === "Escape") {
                e.preventDefault();
                closeViewParamsModal(false);
            }
            return;
        }
        const anyOverlayModalOpen = [
            els.addColModal, els.erdFkModal, els.connectionModal, els.authModal, els.textCellModal, els.viewParamsModal, els.fileBrowserModal
        ].some(m => m && !m.classList.contains("hidden"));
        const anyModalOpen = anyOverlayModalOpen || isWorkspacePanelOpen();
        if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "s") {
            if (!anyModalOpen) {
                e.preventDefault();
                if (isTxtEditorActive()) {
                    if (isTxtEditorDirty() && isEditableView()) {
                        void saveTxtEditorContent();
                    }
                } else if (isEditableView() && (state.dirtyEdits.size + getDirtyPendingInserts().length) > 0) {
                    void commitDirtyEdits();
                }
            }
            return;
        }
        if (e.key === "Escape" && !state.activeLookupDropdown) {
            if (els.erdFkModal && !els.erdFkModal.classList.contains("hidden")) {
                e.preventDefault();
                closeErdFkModal();
                return;
            }
            if (els.fileBrowserModal && !els.fileBrowserModal.classList.contains("hidden")) {
                e.preventDefault();
                els.fileBrowserModal.classList.add("hidden");
                return;
            }
            if (els.authModal && !els.authModal.classList.contains("hidden")) {
                e.preventDefault();
                els.authModal.classList.add("hidden");
                restoreModalFocus(els.authModal);
                return;
            }
            if (els.tryEndpoint && !els.tryEndpoint.classList.contains("hidden")) {
                e.preventDefault();
                closeWorkspacePanel(els.tryEndpoint);
                return;
            }
        }
        if (!anyModalOpen && isTxtEditorActive() && txtEditor.handleGlobalKeyDown(e)) {
            return;
        }
        if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "l" && !anyOverlayModalOpen && els.dsLocationInput) {
            e.preventDefault();
            els.dsLocationInput.focus();
            els.dsLocationInput.select();
            return;
        }
        const target = e.target;
        const tag = target && target.tagName ? target.tagName.toUpperCase() : "";
        const inEditable = tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || Boolean(target && target.isContentEditable);
        if (e.altKey && !e.metaKey && !e.ctrlKey && !inEditable && !anyModalOpen) {
            if (e.key === "ArrowLeft" && typeof navigateHistoryBy === "function") {
                e.preventDefault();
                void navigateHistoryBy(-1);
                return;
            }
            if (e.key === "ArrowRight" && typeof navigateHistoryBy === "function") {
                e.preventDefault();
                void navigateHistoryBy(1);
                return;
            }
        }
        if (state.gridLayoutMode === "record" && !anyModalOpen && !state.activeLookupDropdown && els.gridContainer && !els.gridContainer.classList.contains("hidden")) {
            if (e.altKey && !e.metaKey && !e.ctrlKey && e.key === "PageUp") {
                e.preventDefault();
                void navigateRecord("prev");
                return;
            }
            if (e.altKey && !e.metaKey && !e.ctrlKey && e.key === "PageDown") {
                e.preventDefault();
                void navigateRecord("next");
                return;
            }
            if (!inEditable && !e.altKey && !e.metaKey && !e.ctrlKey && e.key === "ArrowLeft") {
                e.preventDefault();
                void navigateRecord("prev");
                return;
            }
            if (!inEditable && !e.altKey && !e.metaKey && !e.ctrlKey && e.key === "ArrowRight") {
                e.preventDefault();
                void navigateRecord("next");
                return;
            }
        }
        if (e.key === "/" && !e.metaKey && !e.ctrlKey && !e.altKey && !inEditable && !anyModalOpen && !els.gridBar.classList.contains("hidden")) {
            e.preventDefault();
            els.gridSearchInput.focus();
            els.gridSearchInput.select();
        }
    });
}

let bootSplashDismissed = false;

function updateBootSplashStatus(text) {
    const el = document.getElementById("boot-splash-status");
    if (el && text) {
        el.textContent = text;
    }
}

function dismissBootSplash() {
    if (bootSplashDismissed) return;
    bootSplashDismissed = true;
    const splash = document.getElementById("boot-splash");
    if (!splash) return;
    splash.style.pointerEvents = "none";
    splash.dataset.fading = "true";
    splash.setAttribute("aria-hidden", "true");
    window.setTimeout(() => {
        splash.classList.add("hidden");
    }, 170);
}

window.addEventListener("error", () => dismissBootSplash(), { once: true });
window.addEventListener("unhandledrejection", () => dismissBootSplash(), { once: true });

function parseDatasheetIdFromPathname(pathname) {
    const m = String(pathname || "").match(/^\/datasheets\/([^/?#]+)(?:\/|$)/i);
    if (!m || !m[1]) return null;
    try {
        return decodeURIComponent(m[1]).trim() || null;
    } catch {
        return m[1].trim() || null;
    }
}

async function resolveInitialDatasheetId() {
    const fromPath = parseDatasheetIdFromPathname(window.location.pathname);
    if (fromPath) {
        return fromPath;
    }
    const fromStorage = String(readStorage("datasheet.currentDatasheetId", "") || "").trim();
    if (fromStorage) {
        return fromStorage;
    }
    const cellRes = await apiJson("/api/v1/site/info", {
        actionLabel: "Load Site Engine info",
        isMutation: false,
        skipDisconnectModal: true
    });
    if (cellRes.ok && cellRes.data?.defaultDatasheetId) {
        return String(cellRes.data.defaultDatasheetId).trim();
    }
    return "default";
}

async function bootstrapApp() {
    try {
        updateBootSplashStatus("Connecting to Site Engine…");
        void notifyFrontendOpened();
        const urlParams = new URLSearchParams(window.location.search);
        const authError = urlParams.get("authError");
        if (authError) {
            urlParams.delete("authError");
            const nextQs = urlParams.toString();
            window.history?.replaceState?.(null, "", window.location.pathname + (nextQs ? `?${nextQs}` : ""));
        }
        const iam = await refreshIamStatus();
        if (iam?.authEnabled && !iam?.authenticated) {
            const vRes = await apiJson("/api/v1/version", { isMutation: false, skipDisconnectModal: true });
            if (vRes.ok) {
                renderEngineVersionBadge(vRes.data);
            }
            updateSiteBadgeConnectionState();
            startAuthKeepaliveLoop();
            dismissBootSplash();
            openAuthModal(authError || "Authentication required. Sign in with an identity provider or apply a token.");
            return;
        }
        if (authError) {
            showBanner("error", authError);
        }
        stopAuthKeepaliveLoop();
        updateBootSplashStatus("Loading workspace metadata…");
        const rawSearchUri = new URLSearchParams(window.location.search).get("uri");
        const initialUri = rawSearchUri ? rawSearchUri.trim() : "";
        let initialDsId = await resolveInitialDatasheetId();
        state.currentDatasheetId = initialDsId;
        let loaded = await loadSiteInfo({ autoOpenDefault: !initialUri, datasheetId: initialDsId });
        if (!loaded && initialDsId !== "default") {
            const cellRes = await apiJson("/api/v1/site/info", { isMutation: false, skipDisconnectModal: true });
            const fallbackId = cellRes.ok && cellRes.data?.defaultDatasheetId
                ? String(cellRes.data.defaultDatasheetId).trim()
                : null;
            if (fallbackId && fallbackId !== initialDsId) {
                initialDsId = fallbackId;
                state.currentDatasheetId = initialDsId;
                loaded = await loadSiteInfo({ autoOpenDefault: !initialUri, datasheetId: initialDsId });
            }
        }
        if (loaded) {
            const activeId = getCurrentDatasheetId();
            state.currentDatasheetId = activeId;
            writeStorage("datasheet.currentDatasheetId", activeId);
            if (!initialUri && window.history?.replaceState) {
                const targetPath = `/datasheets/${encodeURIComponent(activeId)}`;
                if (window.location.pathname !== targetPath || window.location.search) {
                    window.history.replaceState({ datasheetId: activeId }, "", targetPath);
                }
            }
        }
        startHeartbeatLoop();
        if (loaded) {
            connectLiveStream();
            if (initialUri) {
                updateBootSplashStatus("Opening requested resource…");
                const normalizedUri = initialUri.replace(/^web\+ds:\/\//i, "ds://");
                await navigateToDsUri(normalizedUri);
                if (window.history?.replaceState) {
                    const targetPath = `/datasheets/${encodeURIComponent(getCurrentDatasheetId())}`;
                    window.history.replaceState({ datasheetId: getCurrentDatasheetId() }, "", targetPath);
                }
            }
        }
    } finally {
        dismissBootSplash();
    }
}

window.addEventListener("popstate", (event) => {
    const targetDs = event.state?.datasheetId || parseDatasheetIdFromPathname(window.location.pathname);
    if (targetDs && targetDs !== state.currentDatasheetId) {
        void openDatasheet(targetDs, { pushHistory: false, autoOpenDefault: true });
    }
});

registerActions({
    clearPendingModeSwitch,
    clearWorkspaceGrid,
    closeLiveStream,
    closeDebugWebSocket,
    connectLiveStream,
    focusRecordNewRowFirstEditable,
    getDirtyPendingInserts,
    handleCodeStreamEvent,
    handleRowEditingEvent,
    highlightActiveNav,
    loadSiteInfo,
    loadNextInfiniteChunk,
    markConnectionRestored,
    maybePrefetchInfiniteIfUnderfilled,
    navigatePage,
    navigateToDsUri,
    openAddColumnModal,
    openAppDatasourceTable,
    openAppDeployPanel,
    openAppEditor,
    openAppView,
    openAuthModal,
    openIamAdminModal,
    openCodeBufferInWorkbench,
    openCodeDebugger,
    openCodeForEndpoints,
    openCodeForForm,
    openCodeForReport,
    openCodeForHook,
    openCodeForPlugin,
    openCodeWorkbench,
    refreshCodeWorkspaceState,
    openGitFileInWorkbench,
    openConnectionModal,
    openConnectSqlModal,
    openCreateDerivedModal,
    openCreateProcedureModal,
    openCreateSqlViewModal,
    openCreateTableModal,
    openCreateUpdateModal,
    openDatabaseMigratorModal,
    openEditProcedureModal,
    openEditSqlModal,
    openEditSqlViewModal,
    openEditUpdateModal,
    openEndpointFormGenerator: (target, initialValues = null) => formsController.openEditorForEndpoint(target, initialValues),
    openErdView,
    openMigratorModal,
    openSqlProcedureView,
    openSchemaModalForTable,
    openMigrationsModalForDatasource,
    openFileModal,
    openFormView,
    openGitEditor,
    openHostedTryEndpoint,
    openIdeForWorkspace,
    openJsonCellModal,
    openLogicModal,
    openReportDatasourceTable,
    openReportEditor,
    openReportView,
    openRestProxyTryEndpoint,
    openSqlSessionPanel,
    openSqlSessionWithQuery,
    openSqlTable,
    openTableMigratorModal,
    openTextCellModal,
    openUpdateView,
    refreshActiveErdView,
    refreshActiveGridEditingSnapshot,
    refreshDerivedDatasource,
    reloadActiveViewRows,
    renderAppDetailView,
    renderConnectionModal,
    renderGrid,
    renderGridBody,
    renderLocationDatalist,
    renderReportViewer,
    renderUpdateDetailView,
    reportConnectionFailure,
    retryConnection,
    saveTxtEditorContent,
    sendExternalEditingState,
    setGridLayoutMode,
    syncDebugFloatingBar,
    syncErdDbSelectFromSiteInfo,
    syncLocalGridEditingState,
    syncLocationBar,
    syncMigratorUiFromSiteInfo,
    syncRecordViewMultiSelectDom,
    syncRecordViewPendingActions,
    syncSqlSessionUiFromSiteInfo,
    updateCommitButton,
    updateFilterBarControls
});

const { formsController, txtEditor, textCellEditor } = initControllers();
wireWorkspaceToolbarEvents(formsController);
wireGridBarEvents();
wireGlobalShortcuts({ txtEditor, textCellEditor });
wireConnectionEvents();
wireViewsLoaderEvents();
wireSidebarEvents();
wireIamStreamLogicEvents();
wireIamAdminEvents();
wireCodeModalsEvents();
wireDerivedModalEvents();
wireUpdateEvents();
wireDsSharingEvents();
wireFileModalEvents();
wireGitModalEvents();
wireProgModalEvents();
wireRestModalsEvents();
wireSqlModalsEvents();
wireSqlSessionsEvents();
wireTryEndpointEvents();
wireTypesModalEvents();
wireDatasheetWorkspaceEvents();
wireSchemaModalEvents();
wireLocationBarEvents();
wireApplicationsEvents();
wireReportsEvents();
wirePendingChangesEvents();
wireErdViewerEvents();
wireErdEditorModalEvents();
wireCodeWorkbenchEvents();
wireCodeDebuggerEvents();
wireMigratorEvents();
wireSqlProcEvents();
initThemeController(els.themeToggle);
initPwaController({
    swUrl: "/sw.js",
    swScope: "/",
    installBtn: els.pwaInstallBtn,
    appName: "The Datasheet",
    onInstalled: () => showBanner("ok", "The Datasheet has been installed as a browser app.")
});

void bootstrapApp().then(() => {
    void initCodeDebugger();
});
