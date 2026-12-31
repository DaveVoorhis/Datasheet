import { actions as appActions } from "./actions.js";
import { SIDEBAR_DEFAULT_WIDTH, SIDEBAR_MIN_WIDTH, SIDEBAR_MIN_WORKSPACE_WIDTH } from "./constants.js";
import { writeStorage, writeStorageSet } from "./storage.js";
import { closeAllWorkspacePanels, els } from "./dom.js";
import { state } from "./state.js";
import { copyText, escapeHtml, showBanner } from "./utils.js";
import { apiJson, dsUrl, getCurrentDatasheetId } from "./api.js";
import { updateSiteBadgeConnectionState } from "./connection.js";
import { updatePendingChangesBadge } from "./pending-changes.js";
import {
    resetPendingChanges,
    resetViewGridState,
    updateActiveSubtitle,
    updateContextualControls,
    updatePaginationBar
} from "./view-state.js";
import { updateRowSelectionControls } from "./grid-model.js";
import { closeLookupDropdown } from "./grid-lookups.js";
import { clearRecordView } from "./record-view.js";
import {
    clearLastDisplayedView,
    markLastViewAsSynced,
    resetLastViewSyncCache,
    resolveLastViewCandidate,
    warmLocalLastView
} from "./last-view.js";
import {
    openAppDatasourceTable,
    openAppView,
    openDerivedTable,
    openDsTable,
    openEndpointsGrid,
    openExposedResourceView,
    openFileTable,
    openFormDatasourceTable,
    openFormView,
    openGitTable,
    openHookView,
    openProgTable,
    openReportDatasourceTable,
    openReportView,
    openRestOperationsGrid,
    openRestResource,
    openSqlTable,
    openSystemTable,
    renderExposedResourceView,
    renderHookDetailView
} from "./views-loader.js";

function formatHookRuntimeTag(runtime) {
    const norm = String(runtime || "").trim().toLowerCase();
    if (norm.startsWith("jvm")) return "JVM";
    if (norm === "python" || norm === "py") return "PY";
    if (norm === "js" || norm === "javascript" || norm === "node") return "JS";
    return String(runtime || "HOOK").trim().toUpperCase() || "HOOK";
}

export function renderEngineVersionBadge(info) {
    if (!els.engineVersionBadge) return;
    const engineVer = info?.engineVersion || info?.versions?.engine?.version || "";
    const sdkVer = info?.sdkVersion || info?.versions?.sdk?.version || "";
    const compatible = info?.versions?.sdkCompatible !== false;
    if (!engineVer) {
        els.engineVersionBadge.textContent = "";
        els.engineVersionBadge.classList.add("hidden");
        els.engineVersionBadge.classList.remove("is-warn");
        delete els.engineVersionBadge.dataset.engineVersion;
        delete els.engineVersionBadge.dataset.sdkVersion;
        return;
    }
    els.engineVersionBadge.textContent = `v${engineVer}`;
    els.engineVersionBadge.dataset.engineVersion = engineVer;
    if (sdkVer) {
        els.engineVersionBadge.dataset.sdkVersion = sdkVer;
    } else {
        delete els.engineVersionBadge.dataset.sdkVersion;
    }
    els.engineVersionBadge.classList.remove("hidden");
    els.engineVersionBadge.classList.toggle("is-warn", !compatible);
    let title = sdkVer
        ? `Datasheet Engine v${engineVer} · SDK v${sdkVer}`
        : `Datasheet Engine v${engineVer}`;
    if (!compatible) {
        title += " (SDK version mismatch)";
    }
    els.engineVersionBadge.title = title;
}

export function clearWorkspaceGrid(options = {}) {
    const { syncLocation = true, clearLastDisplayed = false, closePanels = true } = options;
    if (state.streamRefreshTimer !== null) {
        window.clearTimeout(state.streamRefreshTimer);
        state.streamRefreshTimer = null;
    }
    if (closePanels) {
        closeAllWorkspacePanels();
    }
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    state.activeView = null;
    state.schema = null;
    state.rows = [];
    resetPendingChanges();
    resetViewGridState();
    highlightActiveNav();
    const wsName = state.siteInfo?.datasheet?.name;
    const emptyTitle = wsName || "The Datasheet";
    const emptyMessage = "Navigate using the sidebar to find items of interest.";
    els.gridTitle.textContent = emptyTitle;
    els.gridSubtitle.textContent = "";
    if (els.workspaceEmptyTitle) {
        els.workspaceEmptyTitle.textContent = emptyTitle;
    }
    if (els.workspaceEmptyMessage) {
        els.workspaceEmptyMessage.textContent = emptyMessage;
    }
    els.gridHead.innerHTML = "";
    els.gridBody.innerHTML = "";
    clearRecordView();
    els.gridBar.classList.add("hidden");
    els.paramsBar.classList.add("hidden");
    els.pluginStrip.classList.add("hidden");
    updateContextualControls();
    updateRowSelectionControls([]);
    updatePaginationBar();
    if (clearLastDisplayed) {
        clearLastDisplayedView();
    }
    if (syncLocation && typeof appActions.syncLocationBar === "function") {
        appActions.syncLocationBar({ recordHistory: state.navHistory.length > 0 });
    }
}

function findSystemDatasourceTable(data, dsIdLower, tableLower) {
    for (const sysDs of data.systemDatasources || []) {
        if (String(sysDs.id || "").toLowerCase() === dsIdLower) {
            const tbl = (sysDs.tables || []).find(t => String(t.name || "").toLowerCase() === tableLower);
            if (tbl) return { dsId: sysDs.id, tableMeta: tbl };
        }
        for (const child of sysDs.children || []) {
            if (String(child.id || "").toLowerCase() === dsIdLower) {
                const tbl = (child.tables || []).find(t => String(t.name || "").toLowerCase() === tableLower);
                if (tbl) return { dsId: child.id, tableMeta: tbl };
            }
        }
    }
    return null;
}

async function restoreLastDisplayedView(data, candidate) {
    if (!candidate || !candidate.kind) return false;
    const kind = String(candidate.kind).toLowerCase();
    const idLower = String(candidate.id || "").toLowerCase();
    const tableLower = String(candidate.table || "").toLowerCase();

    if (kind === "sql") {
        const ds = (data.datasources || []).find(d => String(d.id || "").toLowerCase() === idLower);
        if (!ds || !tableLower) return false;
        const matchedTable = (ds.tables || []).find(t => String(t).toLowerCase() === tableLower);
        if (!matchedTable) return false;
        return Boolean(await openSqlTable(ds.id, matchedTable, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "sql-proc") {
        const ds = (data.datasources || []).find(d => String(d.id || "").toLowerCase() === idLower);
        if (!ds || !tableLower) return false;
        const matchedProc = (ds.procedures || []).find(p => String(p.name || "").toLowerCase() === tableLower);
        if (!matchedProc) return false;
        return Boolean(await appActions.openSqlProcedureView?.(ds.id, matchedProc.name, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "erd") {
        const ds = (data.datasources || []).find(d => String(d.id || "").toLowerCase() === idLower);
        if (!ds) return false;
        return Boolean(await appActions.openErdView?.(ds.id, { revealNav: false }));
    }
    if (kind === "derived") {
        const derived = (data.derivedDatasources || []).find(d => String(d.id || "").toLowerCase() === idLower);
        if (!derived) return false;
        return Boolean(await openDerivedTable(derived, {
            revealNav: false,
            suppressErrorBanner: true,
            queryParams: candidate.viewParams || null
        }));
    }
    if (kind === "update") {
        const upd = (data.updates || []).find(u => String(u.id || "").toLowerCase() === idLower);
        if (!upd) return false;
        return Boolean(await appActions.openUpdateView?.(upd, {
            revealNav: false,
            queryParams: candidate.viewParams || null
        }));
    }
    if (kind === "rest") {
        const rs = (data.restDatasources || []).find(r => String(r.id || "").toLowerCase() === idLower);
        if (!rs || !tableLower) return false;
        const res = (rs.resources || []).find(r => String(r.name || "").toLowerCase() === tableLower);
        if (!res) return false;
        return Boolean(await openRestResource(rs.id, res, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "rest-ops") {
        const rs = (data.restDatasources || []).find(r => String(r.id || "").toLowerCase() === idLower);
        if (!rs || !(rs.operations || []).length) return false;
        return Boolean(openRestOperationsGrid(rs, { revealNav: false }));
    }
    if (kind === "ds") {
        const ds = (data.dsDatasources || []).find(d => String(d.id || "").toLowerCase() === idLower);
        if (!ds || !tableLower) return false;
        const matchedTable = (ds.tables || []).find(t => String(t).toLowerCase() === tableLower);
        if (!matchedTable) return false;
        return Boolean(await openDsTable(ds, matchedTable, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "prog") {
        const prog = (data.programmaticDatasources || []).find(p => String(p.id || "").toLowerCase() === idLower);
        if (!prog || !tableLower) return false;
        const matchedTable = (prog.tables || []).find(t => String(t).toLowerCase() === tableLower);
        if (!matchedTable) return false;
        return Boolean(await openProgTable(prog, matchedTable, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "file") {
        const fileMeta = (data.fileDatasources || []).find(f => String(f.id || "").toLowerCase() === idLower);
        if (!fileMeta || !tableLower) return false;
        const matchedTable = (fileMeta.tables || []).find(t => String(t).toLowerCase() === tableLower);
        if (!matchedTable) return false;
        return Boolean(await openFileTable(fileMeta, matchedTable, {
            revealNav: false,
            suppressErrorBanner: true,
            txtViewMode: candidate.txtViewMode || undefined
        }));
    }
    if (kind === "git") {
        const repo = (data.gitRepos || []).find(r => String(r).toLowerCase() === idLower);
        if (!repo || !tableLower) return false;
        const matchedTable = ["Commits", "Branches", "Source_Files"].find(t => t.toLowerCase() === tableLower);
        if (!matchedTable) return false;
        return Boolean(await openGitTable(repo, matchedTable, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "exposed") {
        const res = (data.exposedResources || []).find(r => String(r.resourceName || "").toLowerCase() === idLower);
        if (!res) return false;
        return Boolean(await openExposedResourceView(res, { revealNav: false }));
    }
    if (kind === "hook") {
        const hook = (data.hooks || []).find(h => String(h.hookId || "").toLowerCase() === idLower);
        if (!hook) return false;
        return Boolean(await openHookView(hook, { revealNav: false }));
    }
    if (kind === "endpoints") {
        return Boolean(await openEndpointsGrid({ revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "system") {
        if (!tableLower) return false;
        const tbl = (data.systemDatasource?.tables || []).find(t => String(t.name || "").toLowerCase() === tableLower);
        if (!tbl) return false;
        return Boolean(await openSystemTable(tbl.name, tbl, { revealNav: false, suppressErrorBanner: true }));
    }
    if (kind === "form") {
        const form = (data.forms || []).find(f => String(f.id || "").toLowerCase() === idLower);
        if (!form) return false;
        return Boolean(await openFormView(form, { revealNav: false }));
    }
    if (kind === "form-ds") {
        if (!tableLower) return false;
        const match = findSystemDatasourceTable(data, idLower, tableLower);
        if (!match) return false;
        return Boolean(await openFormDatasourceTable(match.dsId, match.tableMeta.name, {
            revealNav: false,
            suppressErrorBanner: true,
            tableMeta: match.tableMeta
        }));
    }
    if (kind === "app") {
        const app = (data.applications || []).find(a => String(a.id || "").toLowerCase() === idLower);
        if (!app) return false;
        return Boolean(await openAppView(app, { revealNav: false }));
    }
    if (kind === "app-ds") {
        if (!tableLower) return false;
        const match = findSystemDatasourceTable(data, idLower, tableLower);
        if (!match) return false;
        return Boolean(await openAppDatasourceTable(match.dsId, match.tableMeta.name, {
            revealNav: false,
            suppressErrorBanner: true,
            tableMeta: match.tableMeta
        }));
    }
    if (kind === "report") {
        const report = (data.reports || []).find(r => String(r.id || "").toLowerCase() === idLower);
        if (!report) return false;
        return Boolean(await openReportView(report, { revealNav: false }));
    }
    if (kind === "report-ds") {
        if (!tableLower) return false;
        const match = findSystemDatasourceTable(data, idLower, tableLower);
        if (!match) return false;
        return Boolean(await openReportDatasourceTable(match.dsId, match.tableMeta.name, {
            revealNav: false,
            suppressErrorBanner: true,
            tableMeta: match.tableMeta
        }));
    }
    return false;
}

export function renderDatasheetSwitcher(info) {
    if (!els.datasheetSelect) return;
    const current = info.datasheet || null;
    const list = info.datasheets || [];
    els.datasheetSelect.innerHTML = "";
    for (const item of list) {
        const opt = document.createElement("option");
        opt.value = item.id;
        const suffixes = [];
        if (item.loaded) suffixes.push("loaded");
        if (item.isDefault) suffixes.push("default");
        const suffixStr = suffixes.length ? ` [${suffixes.join(", ")}]` : "";
        opt.textContent = (item.name && item.name !== item.id ? `${item.name} (${item.id})` : item.id) + suffixStr;
        els.datasheetSelect.appendChild(opt);
    }
    const activeId = current?.id || state.currentDatasheetId || info.defaultDatasheetId || "default";
    if (activeId) {
        els.datasheetSelect.value = activeId;
        if (info.siteId) {
            els.datasheetSelect.title = current?.uri || `ds://${info.siteId}/datasheets/${encodeURIComponent(activeId)}`;
        }
    }
}

export async function loadSiteInfo(options = {}) {
    const { autoOpenDefault = true, datasheetId = null, refreshErd = true } = options;
    const targetDsId = String(datasheetId || state.currentDatasheetId || getCurrentDatasheetId() || "default").trim();
    const { ok, networkError, data } = await apiJson(dsUrl("/api/v1/info", targetDsId), {
        actionLabel: `Load Datasheet '${targetDsId}' info`,
        retryFn: () => loadSiteInfo(options),
        isMutation: false
    });
    if (!ok) {
        if (!networkError) {
            showBanner("error", data?.error || `Unable to load Datasheet '${targetDsId}'.`);
        }
        return false;
    }
    state.currentDatasheetId = data.datasheetId || data.datasheet?.id || targetDsId;
    state.siteInfo = data;
    state.datasheetTypes = Array.isArray(data.datasheetTypes) ? data.datasheetTypes : [];
    const caps = data.capabilities || null;
    if (caps) {
        const toggleCap = (el, allowed) => {
            if (el && allowed === false) {
                el.classList.add("hidden");
            } else if (el && allowed === true) {
                el.classList.remove("hidden");
            }
        };
        toggleCap(els.connectSqlBtn, caps.canCreateDatasource);
        toggleCap(els.linkRestBtn, caps.canCreateDatasource);
        toggleCap(els.linkDsBtn, caps.canCreateDatasource);
        toggleCap(els.linkProgBtn, caps.canCreateDatasource);
        toggleCap(els.linkFileBtn, caps.canCreateDatasource);
        toggleCap(els.addFormBtn, caps.canCreateForm);
        toggleCap(els.newReportBtn, caps.canCreateReport);
        toggleCap(els.addAppBtn, caps.canCreateApplication);
    }
    renderEngineVersionBadge(data);
    updatePendingChangesBadge(data?.pendingChangesCount ?? 0);
    els.appShell?.classList.toggle("is-core-only", Boolean(data?.coreOnly));
    updateSiteBadgeConnectionState();
    await renderSidebar(data);
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden")) {
        appActions.syncSqlSessionUiFromSiteInfo();
    }
    if (els.migratorPanel && !els.migratorPanel.classList.contains("hidden")) {
        appActions.syncMigratorUiFromSiteInfo?.();
    }

    if (state.activeView && state.activeView.kind === "sql-proc") {
        const ds = (data.datasources || []).find(
            d => String(d.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        const proc = ds?.procedures?.find(
            p => String(p.name || "").toLowerCase() === String(state.activeView.table || "").toLowerCase()
        );
        if (!ds || !proc) {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "derived") {
        const updated = (data.derivedDatasources || []).find(d => d.id === state.activeView.id);
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        }
    }
    if (state.activeView && state.activeView.kind === "update") {
        const updated = (data.updates || []).find(
            u => String(u.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
            appActions.renderUpdateDetailView?.(updated);
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "form") {
        const updated = (data.forms || []).find(
            f => String(f.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "app") {
        const updated = (data.applications || []).find(
            a => String(a.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
            appActions.renderAppDetailView?.(updated);
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "report") {
        const updated = (data.reports || []).find(
            r => String(r.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.id;
            void appActions.renderReportViewer?.(updated, { filter: state.reportRuntimeFilter || "" });
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "erd") {
        const updated = (data.datasources || []).find(
            d => String(d.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            if (refreshErd !== false) {
                void appActions.refreshActiveErdView?.({ preserveView: true });
            }
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    appActions.syncErdDbSelectFromSiteInfo?.();
    if (state.activeView && state.activeView.kind === "exposed") {
        const updated = (data.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.resourceName;
            renderExposedResourceView(updated);
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    if (state.activeView && state.activeView.kind === "hook") {
        const updated = (data.hooks || []).find(
            h => String(h.hookId || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        );
        if (updated) {
            state.activeView.meta = updated;
            state.activeView.table = updated.pluginName || updated.hookId;
            renderHookDetailView(updated);
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }

    updateContextualControls();
    if (state.activeView) {
        updateActiveSubtitle();
        if (typeof appActions.syncLocationBar === "function") {
            appActions.syncLocationBar({ force: false, recordHistory: false });
        }
    }

    if (!state.activeView && autoOpenDefault) {
        let opened = false;
        const resolved = resolveLastViewCandidate(data);
        if (resolved.descriptor) {
            if (resolved.serverMatches) {
                markLastViewAsSynced(data, resolved.descriptor);
            }
            opened = Boolean(await restoreLastDisplayedView(data, resolved.descriptor));
            if (opened) {
                if (resolved.fromServer) {
                    warmLocalLastView(data, resolved.descriptor, resolved.updatedAt);
                }
            } else {
                resetLastViewSyncCache(data);
            }
        } else if (resolved.fromServer) {
            markLastViewAsSynced(data, null);
            warmLocalLastView(data, null, resolved.updatedAt);
        }
        if (!opened) {
            clearWorkspaceGrid({ syncLocation: true, clearLastDisplayed: false });
        }
    } else if (!state.activeView && typeof appActions.syncLocationBar === "function") {
        appActions.syncLocationBar({ force: false, recordHistory: state.navHistory.length > 0 });
    }
    return true;
}

export function getActiveDatasheetIdForTree() {
    return state.currentDatasheetId
        || state.siteInfo?.datasheet?.id
        || state.siteInfo?.datasheetId
        || els.datasheetSelect?.value
        || "default";
}

export function treeGroupStorageKey(groupKey) {
    return `${getActiveDatasheetIdForTree()}::${groupKey}`;
}

export function isTreeGroupCollapsed(groupKey, defaultCollapsed = false) {
    const fullKey = treeGroupStorageKey(groupKey);
    if (defaultCollapsed) {
        return !state.expandedTreeGroups.has(fullKey);
    }
    return state.collapsedTreeGroups.has(fullKey);
}

export function setTreeGroupCollapsed(groupKey, collapsed, defaultCollapsed = false) {
    const fullKey = treeGroupStorageKey(groupKey);
    if (defaultCollapsed) {
        if (collapsed) {
            state.expandedTreeGroups.delete(fullKey);
        } else {
            state.expandedTreeGroups.add(fullKey);
        }
        writeStorageSet("datasheet.expandedTreeGroups", state.expandedTreeGroups);
        return;
    }
    if (collapsed) {
        state.collapsedTreeGroups.add(fullKey);
    } else {
        state.collapsedTreeGroups.delete(fullKey);
    }
    writeStorageSet("datasheet.collapsedTreeGroups", state.collapsedTreeGroups);
}

export function applyTreeGroupState(groupEl, toggleBtn, childrenEl, collapsed) {
    groupEl.classList.toggle("is-collapsed", collapsed);
    toggleBtn.setAttribute("aria-expanded", String(!collapsed));
    childrenEl.classList.toggle("hidden", collapsed);
}

/**
 * Renders a collapsible parent node in the sidebar tree for any multi-item source or repo.
 */
export function buildCollapsibleNavGroup({
    groupKey,
    titleText,
    titleAttr = null,
    badges = [],
    actions = [],
    children = [],
    defaultCollapsed = false,
    actionsBelowTitle = false
}) {
    const group = document.createElement("div");
    group.className = "tree-group";
    group.dataset.groupKey = groupKey;
    if (defaultCollapsed) {
        group.dataset.defaultCollapsed = "true";
    }

    const header = document.createElement("div");
    header.className = actionsBelowTitle ? "nav-group-header is-stacked" : "nav-group-header";

    const toggleBtn = document.createElement("button");
    toggleBtn.type = "button";
    toggleBtn.className = "nav-group-toggle";

    const caret = document.createElement("span");
    caret.className = "tree-caret";
    caret.setAttribute("aria-hidden", "true");
    caret.textContent = "▾";
    toggleBtn.appendChild(caret);

    const title = document.createElement("span");
    title.className = "nav-group-title";
    title.textContent = titleText;
    if (titleAttr) {
        title.title = titleAttr;
    }
    toggleBtn.appendChild(title);
    header.appendChild(toggleBtn);

    if (badges.length > 0 || actions.length > 0) {
        const actionsWrap = document.createElement("div");
        actionsWrap.className = "nav-group-actions";
        for (const el of badges) actionsWrap.appendChild(el);
        for (const el of actions) actionsWrap.appendChild(el);
        header.appendChild(actionsWrap);
    }
    group.appendChild(header);

    const childrenEl = document.createElement("div");
    childrenEl.className = "nav-group-children tree-children";
    for (const child of children) {
        childrenEl.appendChild(child);
    }
    group.appendChild(childrenEl);

    const initialCollapsed = isTreeGroupCollapsed(groupKey, defaultCollapsed);
    applyTreeGroupState(group, toggleBtn, childrenEl, initialCollapsed);

    toggleBtn.addEventListener("click", () => {
        const nextCollapsed = !group.classList.contains("is-collapsed");
        setTreeGroupCollapsed(groupKey, nextCollapsed, defaultCollapsed);
        applyTreeGroupState(group, toggleBtn, childrenEl, nextCollapsed);
    });

    return group;
}

function buildSystemDatasourceNavGroup(ds, { defaultCollapsed = false } = {}) {
    const dsId = ds.id || "site:system";
    const kind = String(ds.kind || "SYSTEM").toUpperCase();
    const badgeLabel = ds.badge || (kind === "FORM"
        ? "FORM"
        : (kind === "APPLICATION" ? "APP" : (kind === "REPORT" ? "RPT" : "SYS")));
    const badgeClass = kind === "FORM"
        ? "ds-badge form"
        : (kind === "APPLICATION"
            ? "ds-badge app"
            : (kind === "REPORT" ? "ds-badge rpt" : "ds-badge sys"));

    const badgeEl = document.createElement("span");
    badgeEl.className = badgeClass;
    badgeEl.textContent = badgeLabel;

    const children = [];
    for (const tableMeta of ds.tables || []) {
        const tableName = tableMeta.name;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "nav-item";
        const badgeText = tableMeta.readOnly ? `${badgeLabel} · RO` : badgeLabel;

        if (kind === "FORM") {
            btn.dataset.navKey = `form-ds:${dsId}:${tableName}`;
            btn.innerHTML = `<span>${escapeHtml(tableName)}</span><span class="col-type">${escapeHtml(badgeText)}</span>`;
            btn.addEventListener("click", () => void openFormDatasourceTable(dsId, tableName, { tableMeta }));
        } else if (kind === "APPLICATION") {
            btn.dataset.navKey = `app-ds:${dsId}:${tableName}`;
            btn.innerHTML = `<span>${escapeHtml(tableName)}</span><span class="col-type">${escapeHtml(badgeText)}</span>`;
            btn.addEventListener("click", () => void openAppDatasourceTable(dsId, tableName, { tableMeta }));
        } else if (kind === "REPORT") {
            btn.dataset.navKey = `report-ds:${dsId}:${tableName}`;
            btn.innerHTML = `<span>${escapeHtml(tableName)}</span><span class="col-type">${escapeHtml(badgeText)}</span>`;
            btn.addEventListener("click", () => void openReportDatasourceTable(dsId, tableName, { tableMeta }));
        } else {
            const isEndpointsTable = tableName === "Endpoints";
            btn.dataset.navKey = isEndpointsTable
                ? "endpoints:site:system:Endpoints"
                : `system:site:system:${tableName}`;
            btn.innerHTML = `<span>${escapeHtml(tableName)}</span><span class="col-type">${escapeHtml(badgeText)}</span>`;
            btn.addEventListener("click", () => {
                if (isEndpointsTable) {
                    void openEndpointsGrid();
                } else {
                    void openSystemTable(tableName, tableMeta);
                }
            });
        }
        children.push(btn);
    }

    for (const childDs of ds.children || []) {
        children.push(buildSystemDatasourceNavGroup(childDs, { defaultCollapsed: true }));
    }

    return buildCollapsibleNavGroup({
        groupKey: `system:${dsId}`,
        titleText: dsId,
        titleAttr: ds.description || `${dsId} system datasource`,
        badges: [badgeEl],
        children,
        defaultCollapsed
    });
}

export function setTreeSectionCollapsed(sectionKey, collapsed) {
    if (sectionKey === "system") {
        state.showSystemDatasources = !collapsed;
        writeStorage("datasheet.showSystemDatasources", String(state.showSystemDatasources));
        syncSystemDatasourcesVisibility();
        return;
    }
    if (collapsed) {
        state.collapsedTreeSections.add(sectionKey);
    } else {
        state.collapsedTreeSections.delete(sectionKey);
    }
    writeStorageSet("datasheet.collapsedTreeSections", state.collapsedTreeSections);
    syncTreeSectionsVisibility();
}

export function syncTreeSectionsVisibility() {
    document.querySelectorAll(".nav-section[data-section-key]").forEach(section => {
        const key = section.dataset.sectionKey;
        if (!key || key === "system") return;
        const collapsed = state.collapsedTreeSections.has(key);
        section.classList.toggle("is-collapsed", collapsed);
        const toggleBtn = section.querySelector(":scope > .nav-section-header .nav-section-toggle");
        if (toggleBtn) {
            toggleBtn.setAttribute("aria-expanded", String(!collapsed));
        }
        const body = section.querySelector(":scope > .nav-section-body");
        if (body) {
            body.classList.toggle("hidden", collapsed);
        }
    });
}

export async function renderSidebar(info) {
    renderDatasheetSwitcher(info);

    // 1. SQL Datasources
    els.sqlNav.innerHTML = "";
    const sqlSources = info.datasources || [];
    if (sqlSources.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No SQL databases connected — click + Connect";
        els.sqlNav.appendChild(empty);
    }
    for (const ds of sqlSources) {
        const actions = [];
        const erdBtn = document.createElement("button");
        erdBtn.type = "button";
        erdBtn.className = "btn-mini sql-erd-open-btn";
        erdBtn.dataset.navKey = `erd:${ds.id}:ERD`;
        erdBtn.textContent = "ERD";
        erdBtn.title = `View graphical Entity-Relationship Diagram for ${ds.id}`;
        erdBtn.addEventListener("click", () => void appActions.openErdView?.(ds.id));
        actions.push(erdBtn);
        const sqlBtn = document.createElement("button");
        sqlBtn.type = "button";
        sqlBtn.className = "btn-mini sql-session-open-btn";
        sqlBtn.textContent = "SQL";
        sqlBtn.title = `Open interactive SQL session for ${ds.id}`;
        sqlBtn.addEventListener("click", () => void appActions.openSqlSessionPanel(ds.id));
        actions.push(sqlBtn);
        const migrateBtn = document.createElement("button");
        migrateBtn.type = "button";
        migrateBtn.className = "btn-mini sql-migrate-open-btn";
        migrateBtn.dataset.datasourceId = ds.id;
        migrateBtn.textContent = "Migrate";
        migrateBtn.title = `Copy or migrate database ${ds.id} to another SQL database or DBMS`;
        migrateBtn.addEventListener("click", () => void appActions.openDatabaseMigratorModal?.(ds.id));
        actions.push(migrateBtn);
        if (!ds.readOnly) {
            const addTableBtn = document.createElement("button");
            addTableBtn.type = "button";
            addTableBtn.className = "btn-mini";
            addTableBtn.textContent = "+ Table";
            addTableBtn.title = `Create a new table in ${ds.id}`;
            addTableBtn.addEventListener("click", () => appActions.openCreateTableModal(ds.id));
            actions.push(addTableBtn);
        }
        const editDbBtn = document.createElement("button");
        editDbBtn.type = "button";
        editDbBtn.className = "btn-mini sql-edit-btn";
        editDbBtn.textContent = "Edit";
        editDbBtn.title = `Edit SQL connection, tables, or remove ${ds.id}`;
        editDbBtn.addEventListener("click", () => void appActions.openEditSqlModal(ds.id));
        actions.push(editDbBtn);

        const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(ds.id)}/tables`, {
            actionLabel: `List tables for ${ds.id}`,
            retryFn: () => loadSiteInfo(),
            isMutation: false
        });
        const tables = (tRes.ok && tRes.data.tables) ? tRes.data.tables : [];
        const tableTypes = (tRes.ok && tRes.data.tableTypes) ? tRes.data.tableTypes : {};
        const views = (tRes.ok && Array.isArray(tRes.data.views)) ? tRes.data.views : [];
        const procedures = (tRes.ok && Array.isArray(tRes.data.procedures)) ? tRes.data.procedures : [];
        const supportsProcs = Boolean(tRes.ok && tRes.data.supportsStoredProcedures);
        ds.tables = tables;
        ds.tableTypes = tableTypes;
        ds.views = views;
        ds.procedures = procedures;
        ds.supportsStoredProcedures = supportsProcs;

        if (!ds.readOnly) {
            const addViewBtn = document.createElement("button");
            addViewBtn.type = "button";
            addViewBtn.className = "btn-mini sql-add-view-btn";
            addViewBtn.textContent = "+ View";
            addViewBtn.title = `Create a native SQL database view in ${ds.id}`;
            addViewBtn.addEventListener("click", () => void appActions.openCreateSqlViewModal?.(ds.id));
            const editIdx = actions.indexOf(editDbBtn);
            actions.splice(editIdx >= 0 ? editIdx : actions.length, 0, addViewBtn);

            if (supportsProcs) {
                const addProcBtn = document.createElement("button");
                addProcBtn.type = "button";
                addProcBtn.className = "btn-mini sql-add-proc-btn";
                addProcBtn.textContent = "+ Proc";
                addProcBtn.title = `Create a stored procedure or function in ${ds.id}`;
                addProcBtn.addEventListener("click", () => void appActions.openCreateProcedureModal?.(ds.id));
                const nextEditIdx = actions.indexOf(editDbBtn);
                actions.splice(nextEditIdx >= 0 ? nextEditIdx : actions.length, 0, addProcBtn);
            }
        }

        const children = [];
        if (tables.length === 0 && procedures.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = tRes.networkError ? "Unavailable (offline)" : "No tables yet — click + Table";
            children.push(empty);
        }
        for (const table of tables) {
            const tType = String(tableTypes[table] || "TABLE").toUpperCase();
            const isView = tType === "VIEW";
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `sql:${ds.id}:${table}`;
            btn.dataset.sqlType = isView ? "VIEW" : "TABLE";
            btn.innerHTML = isView
                ? `<span>${escapeHtml(table)}</span><span class="ds-badge view">VIEW</span>`
                : `<span>${escapeHtml(table)}</span><span class="col-type">SQL</span>`;
            btn.addEventListener("click", () => openSqlTable(ds.id, table));
            children.push(btn);
        }
        for (const proc of procedures) {
            const rType = String(proc.routineType || "PROCEDURE").toUpperCase();
            const badge = rType === "FUNCTION" ? "FUNC" : "PROC";
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "nav-item";
            btn.dataset.navKey = `sql-proc:${ds.id}:${proc.name}`;
            btn.title = `${rType}: ${ds.id}.${proc.name}${proc.returnType ? ` -> ${proc.returnType}` : ""}`;
            btn.innerHTML = `<span>${escapeHtml(proc.name)}</span><span class="ds-badge proc">${badge}</span>`;
            btn.addEventListener("click", () => void appActions.openSqlProcedureView?.(ds.id, proc.name, { meta: proc }));
            children.push(btn);
        }
        els.sqlNav.appendChild(buildCollapsibleNavGroup({
            groupKey: `sql:${ds.id}`,
            titleText: `${ds.id} (${ds.databaseProduct})`,
            titleAttr: `${ds.id} (${ds.databaseProduct})`,
            actions,
            children,
            actionsBelowTitle: true
        }));
    }

    // 2. External REST Datasources
    els.restNav.innerHTML = "";
    const restSources = info.restDatasources || [];
    if (restSources.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No external REST APIs linked";
        els.restNav.appendChild(empty);
    } else {
        for (const rs of restSources) {
            const children = [];
            for (const res of rs.resources || []) {
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = `rest:${rs.id}:${res.name}`;
                btn.innerHTML = `<span>${escapeHtml(res.name)}</span><span class="col-type">REST</span>`;
                btn.addEventListener("click", () => openRestResource(rs.id, res));
                children.push(btn);
            }

            if ((rs.operations || []).length > 0) {
                const opsBtn = document.createElement("button");
                opsBtn.className = "nav-item";
                opsBtn.dataset.navKey = `rest-ops:${rs.id}:Operations`;
                opsBtn.innerHTML = `<span>Operations</span><span class="col-type">${rs.operations.length} ops</span>`;
                opsBtn.addEventListener("click", () => openRestOperationsGrid(rs));
                children.push(opsBtn);
            }

            if (children.length === 0) {
                const empty = document.createElement("div");
                empty.className = "nav-empty";
                empty.textContent = "No resources defined";
                children.push(empty);
            }

            els.restNav.appendChild(buildCollapsibleNavGroup({
                groupKey: `rest:${rs.id}`,
                titleText: `rest:${rs.id}`,
                titleAttr: `rest:${rs.id}`,
                children
            }));
        }
    }

    // 3. Linked External ds:// Sources
    if (els.dsNav) {
        els.dsNav.innerHTML = "";
        const dsSources = info.dsDatasources || [];
        if (dsSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No linked ds:// sources — click + Link";
            els.dsNav.appendChild(empty);
        } else {
            for (const ds of dsSources) {
                const badges = [];
                if (ds.readOnly) {
                    const roBadge = document.createElement("span");
                    roBadge.className = "ds-badge ro";
                    roBadge.textContent = "RO";
                    badges.push(roBadge);
                }

                const children = [];
                if (ds.resourceUri) {
                    const subUri = document.createElement("button");
                    subUri.type = "button";
                    subUri.className = "nav-suburi";
                    subUri.textContent = ds.resourceUri;
                    subUri.title = `Click to copy ${ds.resourceUri}`;
                    subUri.addEventListener("click", async () => {
                        await copyText(ds.resourceUri);
                        showBanner("ok", `Copied ${ds.resourceUri}`);
                    });
                    children.push(subUri);
                }

                const tables = ds.tables || [];
                if (tables.length === 0) {
                    const empty = document.createElement("div");
                    empty.className = "nav-empty";
                    empty.textContent = "No tables available";
                    children.push(empty);
                }
                for (const table of tables) {
                    const btn = document.createElement("button");
                    btn.className = "nav-item";
                    btn.dataset.navKey = `ds:${ds.id}:${table}`;
                    btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">DS</span>`;
                    btn.addEventListener("click", () => openDsTable(ds, table));
                    children.push(btn);
                }
                els.dsNav.appendChild(buildCollapsibleNavGroup({
                    groupKey: `ds:${ds.id}`,
                    titleText: ds.datasourceId || `ds:${ds.id}`,
                    titleAttr: `${ds.datasourceId || "ds:" + ds.id}${ds.resourceUri ? " · " + ds.resourceUri : ""}`,
                    badges,
                    children
                }));
            }
        }
    }

    // 3a. Programmatic Datasources (prog:<id>)
    if (els.progNav) {
        els.progNav.innerHTML = "";
        const progSources = info.programmaticDatasources || [];
        if (progSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No programmatic sources — click + Mount";
            els.progNav.appendChild(empty);
        } else {
            for (const prog of progSources) {
                const rwBadge = document.createElement("span");
                rwBadge.className = `ds-badge ${prog.readOnly ? "ro" : "ok"}`;
                rwBadge.textContent = prog.readOnly ? "RO" : "RW";

                const tRes = await apiJson(`/api/v1/programmatic/${encodeURIComponent(prog.id)}/tables`, {
                    actionLabel: `List tables for prog:${prog.id}`,
                    retryFn: () => loadSiteInfo(),
                    isMutation: false
                });
                const tables = (tRes.ok && Array.isArray(tRes.data?.tables)) ? tRes.data.tables : [];
                prog.tables = tables;
                if (tRes.ok && typeof tRes.data?.readOnly === "boolean") {
                    prog.readOnly = tRes.data.readOnly;
                    rwBadge.className = `ds-badge ${prog.readOnly ? "ro" : "ok"}`;
                    rwBadge.textContent = prog.readOnly ? "RO" : "RW";
                }

                const children = [];
                if (tables.length === 0) {
                    const empty = document.createElement("div");
                    empty.className = "nav-empty";
                    empty.textContent = tRes.ok ? "No tables exposed" : "Plugin unavailable";
                    children.push(empty);
                }
                for (const table of tables) {
                    const btn = document.createElement("button");
                    btn.className = "nav-item";
                    btn.dataset.navKey = `prog:${prog.id}:${table}`;
                    btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">${prog.readOnly ? "RO" : "RW"}</span>`;
                    btn.addEventListener("click", () => openProgTable(prog, table));
                    children.push(btn);
                }
                els.progNav.appendChild(buildCollapsibleNavGroup({
                    groupKey: `prog:${prog.id}`,
                    titleText: `${prog.datasourceId || "prog:" + prog.id} (${prog.pluginName})`,
                    titleAttr: `${prog.datasourceId || "prog:" + prog.id} · ${prog.pluginName} (${prog.runtime || "jvm-inprocess"})`,
                    badges: [rwBadge],
                    children
                }));
            }
        }
    }

    // 3b0. File Datasources (file:<id>)
    if (els.fileNav) {
        els.fileNav.innerHTML = "";
        const fileSources = info.fileDatasources || [];
        if (fileSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No files — click + File";
            els.fileNav.appendChild(empty);
        } else {
            for (const f of fileSources) {
                const rwBadge = document.createElement("span");
                rwBadge.className = `ds-badge ${f.readOnly ? "ro" : "ok"}`;
                rwBadge.textContent = f.readOnly ? "RO" : "RW";

                let tables = Array.isArray(f.tables) ? f.tables : null;
                if (!tables) {
                    const tRes = await apiJson(`/api/v1/files/${encodeURIComponent(f.id)}/tables`, {
                        actionLabel: `List tables for file:${f.id}`,
                        retryFn: () => loadSiteInfo(),
                        isMutation: false
                    });
                    tables = (tRes.ok && Array.isArray(tRes.data?.tables)) ? tRes.data.tables : [];
                    f.tables = tables;
                    if (tRes.ok && typeof tRes.data?.readOnly === "boolean") {
                        f.readOnly = tRes.data.readOnly;
                        rwBadge.className = `ds-badge ${f.readOnly ? "ro" : "ok"}`;
                        rwBadge.textContent = f.readOnly ? "RO" : "RW";
                    }
                }

                const fmtLabel = f.format || f.configuredFormat || "FILE";
                const displayName = f.id;
                const fullId = f.datasourceId || `file:${f.id}`;
                const isMultiTabExcel = (fmtLabel === "XLS" || fmtLabel === "XLSX") && tables.length > 1;

                if (!isMultiTabExcel) {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = `nav-item${tables.length === 0 ? " is-disabled" : ""}`;
                    const singleTable = tables.length === 1 ? tables[0] : (f.tableName || f.id);
                    if (tables.length === 1) {
                        btn.dataset.navKey = `file:${f.id}:${singleTable}`;
                    }
                    btn.title = f.probeError
                        ? `${fullId} · ${f.filePath} (${f.probeError})`
                        : `${fullId} · ${f.filePath}`;
                    const rwBadgeHtml = `<span class="ds-badge ${f.readOnly ? "ro" : "ok"}">${f.readOnly ? "RO" : "RW"}</span>`;
                    const errBadgeHtml = tables.length === 0 && f.probeError
                        ? `<span class="ds-badge ro">ERR</span>`
                        : "";
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayName)}</span><span class="nav-item-badges">${errBadgeHtml}${rwBadgeHtml}<span class="col-type">${escapeHtml(fmtLabel)}</span></span>`;
                    btn.addEventListener("click", () => {
                        if (tables.length === 1) {
                            void openFileTable(f, singleTable);
                        } else {
                            appActions.openFileModal(f);
                        }
                    });
                    els.fileNav.appendChild(btn);
                } else {
                    const children = [];
                    for (const table of tables) {
                        const btn = document.createElement("button");
                        btn.type = "button";
                        btn.className = "nav-item";
                        btn.dataset.navKey = `file:${f.id}:${table}`;
                        btn.innerHTML = `<span class="nav-item-text">${escapeHtml(table)}</span><span class="col-type">${escapeHtml(fmtLabel)}</span>`;
                        btn.addEventListener("click", () => openFileTable(f, table));
                        children.push(btn);
                    }
                    const fmtBadge = document.createElement("span");
                    fmtBadge.className = "col-type";
                    fmtBadge.textContent = fmtLabel;
                    els.fileNav.appendChild(buildCollapsibleNavGroup({
                        groupKey: `file:${f.id}`,
                        titleText: displayName,
                        titleAttr: `${fullId} · ${f.filePath}`,
                        badges: [rwBadge, fmtBadge],
                        children
                    }));
                }
            }
        }
    }

    // 3b. Views (views/<id>)
    if (els.derivedNav) {
        els.derivedNav.innerHTML = "";
        const derivedSources = info.derivedDatasources || [];
        populateGroupDatalist(els.viewsGroupDatalist, derivedSources);
        if (derivedSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No views — click + View";
            els.derivedNav.appendChild(empty);
        } else {
            buildGroupedNavTree(els.derivedNav, derivedSources, {
                keyPrefix: "views-grp",
                getGroupPath: d => d.group || "",
                renderItem: d => {
                    const btn = document.createElement("button");
                    btn.className = "nav-item";
                    btn.dataset.navKey = `views:${d.id}`;
                    const paramNames = (d.parameters || []).map(p => `:${p.name}`).join(", ");
                    btn.title = [d.group ? `[${d.group}]` : "", d.description || d.sql || d.id, paramNames ? `Parameters: ${paramNames}` : ""].filter(Boolean).join(" · ");
                    const matBadgeText = d.materialized
                        ? (d.editable && !d.readOnly ? "MAT·RW" : "MAT")
                        : "LIVE";
                    const matBadgeCls = `ds-badge${d.materialized && d.editable && !d.readOnly ? " ok" : ""}`;
                    const modeLabel = (d.definitionMode && d.definitionMode !== "SQL")
                        ? d.definitionMode
                        : (d.kind === "CROSS_SOURCE_SQL" ? "X-SQL" : "VIEW");
                    const paramBadge = (d.parameters || []).length > 0 ? `<span class="ds-badge">PARAM</span>` : "";
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(d.id)}</span><span class="nav-item-badges">${paramBadge}<span class="${matBadgeCls}">${matBadgeText}</span><span class="col-type">${escapeHtml(modeLabel)}</span></span>`;
                    btn.dataset.searchText = [d.id, d.group, d.description, d.sourceDatasourceId, d.kind, modeLabel, paramNames].filter(Boolean).join(" ").toLowerCase();
                    btn.addEventListener("click", () => void openDerivedTable(d));
                    return btn;
                }
            });
        }
    }

    // 3b2. Updates (updates/<id>)
    if (els.updatesNav) {
        els.updatesNav.innerHTML = "";
        const updatesList = info.updates || [];
        populateGroupDatalist(els.updatesGroupDatalist, updatesList);
        if (updatesList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No updates — click + Update";
            els.updatesNav.appendChild(empty);
        } else {
            buildGroupedNavTree(els.updatesNav, updatesList, {
                keyPrefix: "updates-grp",
                getGroupPath: u => u.group || "",
                renderItem: u => {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "nav-item";
                    btn.dataset.navKey = `updates:${u.id}`;
                    const op = String(u.operation || "INSERT").toUpperCase();
                    const paramNames = (u.parameters || []).map(p => `:${p.name}`).join(", ");
                    btn.title = [
                        u.group ? `[${u.group}]` : "",
                        u.description || `${op}: ${u.sourceDatasourceId}/${u.sourceTableName} → ${u.targetDatasourceId}/${u.targetTableName}`,
                        `Source: ${u.sourceDatasourceId}/${u.sourceTableName}`,
                        `Target: ${u.targetDatasourceId}/${u.targetTableName}`,
                        paramNames ? `Parameters: ${paramNames}` : ""
                    ].filter(Boolean).join(" · ");
                    const opCls = op === "DELETE" ? "ds-badge ro" : (op === "MERGE" ? "ds-badge" : "ds-badge ok");
                    const paramBadge = (u.parameters || []).length > 0 ? `<span class="ds-badge">PARAM</span>` : "";
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(u.id)}</span><span class="nav-item-badges">${paramBadge}<span class="${opCls}">${escapeHtml(op)}</span></span>`;
                    btn.dataset.searchText = [u.id, u.group, op, u.description, u.sourceDatasourceId, u.sourceTableName, u.targetDatasourceId, u.targetTableName, paramNames].filter(Boolean).join(" ").toLowerCase();
                    btn.addEventListener("click", () => void appActions.openUpdateView?.(u));
                    return btn;
                }
            });
        }
    }

    // 3c. Forms (forms/<id>)
    if (els.formsNav) {
        els.formsNav.innerHTML = "";
        const formsList = info.forms || [];
        populateGroupDatalist(els.formsGroupDatalist, formsList);
        if (formsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No forms — click + Form";
            els.formsNav.appendChild(empty);
        } else {
            buildGroupedNavTree(els.formsNav, formsList, {
                keyPrefix: "forms-grp",
                getGroupPath: f => f.group || "",
                renderItem: f => {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "nav-item";
                    btn.dataset.navKey = `forms:${f.id}`;
                    const isBound = Boolean(f.datasourceId && f.tableName);
                    const isReadOnly = Boolean(f.readOnly);
                    const epBinding = f.properties?.endpointBinding || null;
                    const hasCodeBehind = Boolean(f.codeBehind && f.codeBehind.enabled !== false && f.codeBehind.pluginName);
                    const hasSubforms = Array.isArray(f.cells) && f.cells.some(c => c && (c.contentKind === "SUBFORM" || c.subform));
                    const bindingHint = isBound
                        ? `${f.datasourceId}.${f.tableName}`
                        : (epBinding
                            ? (epBinding.scope === "REST_OPERATION"
                                ? `REST Operation: rest:${epBinding.restId} ${epBinding.operationName || epBinding.pathTemplate}`
                                : `Endpoint: ${epBinding.method || "GET"} ${dsUrl("/endpoints")}${epBinding.pathTemplate || ""}`)
                            : "Unbound");
                    btn.title = [
                        f.title || f.id,
                        f.group ? `[${f.group}]` : "",
                        f.description,
                        bindingHint,
                        hasCodeBehind ? `Code-Behind: ${f.codeBehind.pluginName}` : ""
                    ].filter(Boolean).join(" · ");
                    const badges = [];
                    if (hasCodeBehind) badges.push(`<span class="ds-badge">CB</span>`);
                    if (hasSubforms) badges.push(`<span class="ds-badge sys">SUB</span>`);
                    if (isReadOnly) badges.push(`<span class="ds-badge ro">RO</span>`);
                    if (!isBound) {
                        if (epBinding) badges.push(`<span class="ds-badge">API</span>`);
                        else badges.push(`<span class="ds-badge off">UNBOUND</span>`);
                    }
                    const badgesHtml = badges.length > 0 ? `<span class="nav-item-badges">${badges.join("")}</span>` : "";
                    const displayText = f.title && f.title !== f.id ? f.title : f.id;
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayText)}</span>${badgesHtml}`;
                    btn.dataset.searchText = [f.id, f.title, f.group, f.description, bindingHint, hasCodeBehind ? f.codeBehind.pluginName : ""].filter(Boolean).join(" ").toLowerCase();
                    btn.addEventListener("click", () => void openFormView(f));
                    return btn;
                }
            });
        }
    }

    // 3d. Applications (apps/<id>)
    if (els.appsNav) {
        els.appsNav.innerHTML = "";
        const appsList = info.applications || [];
        populateGroupDatalist(els.appsGroupDatalist, appsList);
        if (appsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No apps — click + App";
            els.appsNav.appendChild(empty);
        } else {
            buildGroupedNavTree(els.appsNav, appsList, {
                keyPrefix: "apps-grp",
                getGroupPath: a => a.group || "",
                renderItem: app => {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "nav-item";
                    btn.dataset.navKey = `app:${app.id}`;
                    btn.title = [
                        app.name || app.id,
                        app.group ? `[${app.group}]` : "",
                        `Home: ${app.homeFormId}`,
                        app.description
                    ].filter(Boolean).join(" · ");
                    const badges = [];
                    if (app.readOnly) badges.push(`<span class="ds-badge ro">RO</span>`);
                    badges.push(`<span class="col-type">v${escapeHtml(app.version || "1.0.0")}</span>`);
                    const displayText = app.name && app.name !== app.id ? app.name : app.id;
                    const iconSrc = app.icon || app.iconUrl || "";
                    const iconHtml = iconSrc
                        ? `<img class="app-nav-icon" src="${escapeHtml(iconSrc)}" alt="">`
                        : "";
                    btn.innerHTML = `<span class="nav-item-label">${iconHtml}<span class="nav-item-text">${escapeHtml(displayText)}</span></span><span class="nav-item-badges">${badges.join("")}</span>`;
                    btn.dataset.searchText = [app.id, app.name, app.group, app.description, app.homeFormId, app.version].filter(Boolean).join(" ").toLowerCase();
                    btn.addEventListener("click", () => void openAppView(app));
                    return btn;
                }
            });
        }
    }

    // 3e. Summary Reports (reports/<id>)
    if (els.reportsNav) {
        els.reportsNav.innerHTML = "";
        const reportsList = info.reports || [];
        if (reportsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No reports — click + Report";
            els.reportsNav.appendChild(empty);
        } else {
            buildGroupedNavTree(els.reportsNav, reportsList, {
                keyPrefix: "reports-grp",
                getGroupPath: r => r.group || "",
                renderItem: r => {
                    const btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "nav-item";
                    btn.dataset.navKey = `report:${r.id}`;
                    const chartCount = (r.charts || []).length;
                    const srcHint = r.datasourceId ? `${r.datasourceId}.${r.tableName}` : "Custom";
                    const hasCodeBehind = Boolean(r.codeBehind && r.codeBehind.enabled !== false && r.codeBehind.pluginName);
                    btn.title = [
                        r.title || r.id,
                        r.group ? `[${r.group}]` : "",
                        r.description,
                        `Source: ${srcHint}`,
                        chartCount > 0 ? `${chartCount} chart(s)` : "",
                        hasCodeBehind ? `Code-Behind: ${r.codeBehind.pluginName}` : ""
                    ].filter(Boolean).join(" · ");
                    const displayText = r.title && r.title !== r.id ? r.title : r.id;
                    const cbBadge = hasCodeBehind ? `<span class="nav-item-badges"><span class="ds-badge">CB</span></span>` : "";
                    btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayText)}</span>${cbBadge}`;
                    btn.dataset.searchText = [r.id, r.title, r.subtitle, r.group, r.description, srcHint, hasCodeBehind ? r.codeBehind.pluginName : ""].filter(Boolean).join(" ").toLowerCase();
                    btn.addEventListener("click", () => void openReportView(r));
                    return btn;
                }
            });
        }
    }

    // 4. Shared via ds:// Resources
    if (els.exposedResourcesNav) {
        els.exposedResourcesNav.innerHTML = "";
        const exposed = info.exposedResources || [];
        if (exposed.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "Nothing shared yet — click + Share";
            els.exposedResourcesNav.appendChild(empty);
        } else {
            for (const res of exposed) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = `nav-item${res.enabled ? "" : " is-disabled"}`;
                btn.dataset.navKey = `exposed:${res.resourceName}:${res.resourceName}`;
                btn.dataset.resourceName = res.resourceName;
                btn.title = res.description
                    ? `${res.resourceUri} — ${res.description}`
                    : `${res.resourceUri} (${res.datasourceId})`;

                const modeText = `${res.sourceKind || "SQL"} · ${res.readOnly ? "RO" : "RW"}`;
                const statusBadge = res.enabled ? "" : `<span class="ds-badge ro">OFF</span>`;
                btn.innerHTML = `<span class="nav-item-label"><span class="status-dot ${res.enabled ? "on" : "off"}"></span><span class="nav-item-text">${escapeHtml(res.resourceName)}</span></span><span class="nav-item-badges">${statusBadge}<span class="col-type">${escapeHtml(modeText)}</span></span>`;
                btn.addEventListener("click", () => void openExposedResourceView(res));
                els.exposedResourcesNav.appendChild(btn);
            }
        }
    }

    // 5. Hosted REST Endpoints
    els.endpointsNav.innerHTML = "";
    const epBtn = document.createElement("button");
    epBtn.className = "nav-item";
    epBtn.dataset.navKey = "endpoints:site:system:Endpoints";
    epBtn.innerHTML = `<span>Endpoints</span><span class="col-type">${(info.endpoints || []).length} routes</span>`;
    epBtn.addEventListener("click", () => openEndpointsGrid());
    els.endpointsNav.appendChild(epBtn);

    // 6. Git-as-a-Database
    els.gitNav.innerHTML = "";
    for (const repo of info.gitRepos || []) {
        const children = [];
        for (const vTable of ["Commits", "Branches", "Source_Files"]) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `git:${repo}:${vTable}`;
            btn.innerHTML = `<span>${vTable}</span><span class="col-type">GIT</span>`;
            btn.addEventListener("click", () => openGitTable(repo, vTable));
            children.push(btn);
        }
        els.gitNav.appendChild(buildCollapsibleNavGroup({
            groupKey: `git:${repo}`,
            titleText: `git:${repo}`,
            titleAttr: `git:${repo}`,
            children
        }));
    }

    // 6.5. Live Code Workspace
    renderCodeSection(info);

    // 7. Active Datasheet Code Hooks
    els.hooksList.innerHTML = "";
    const sortedHooks = [...(info.hooks || [])].sort((a, b) => {
        const cmp = (x, y) => String(x || "").localeCompare(String(y || ""), undefined, { sensitivity: "base" });
        return cmp(a.pluginName, b.pluginName)
            || cmp(a.datasourceId, b.datasourceId)
            || cmp(a.tableName, b.tableName)
            || cmp(a.columnName, b.columnName)
            || cmp(a.hookId, b.hookId);
    });
    if (sortedHooks.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No active hooks";
        els.hooksList.appendChild(empty);
    } else {
        const pluginCounts = new Map();
        for (const hook of sortedHooks) {
            const pKey = String(hook.pluginName || "").toLowerCase();
            pluginCounts.set(pKey, (pluginCounts.get(pKey) || 0) + 1);
        }
        for (const hook of sortedHooks) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = "nav-item";
            btn.dataset.navKey = `hook:${hook.hookId}`;
            btn.dataset.hookId = hook.hookId;
            btn.dataset.pluginName = hook.pluginName || "";

            const shortHash = hook.gitCommitHash ? hook.gitCommitHash.slice(0, 8) : "HEAD";
            const runtimeLabel = hook.runtime || info.runtimeMode || "jvm-inprocess";
            const targetText = `${hook.datasourceId || ""}.${hook.tableName || ""}${hook.columnName ? "." + hook.columnName : ""}`;
            const pKey = String(hook.pluginName || "").toLowerCase();
            const isDuplicate = (pluginCounts.get(pKey) || 0) > 1;
            const displayText = isDuplicate && hook.pluginName
                ? `${hook.pluginName} (${hook.tableName}${hook.columnName ? "." + hook.columnName : ""})`
                : (hook.pluginName || hook.hookId);

            btn.title = `${hook.pluginName || hook.hookId} · Target: ${targetText} · Git: ${hook.gitRepo || "-"}@${shortHash} · Runtime: ${runtimeLabel}`;
            btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayText)}</span><span class="nav-item-badges"><span class="col-type">${escapeHtml(formatHookRuntimeTag(runtimeLabel))}</span></span>`;
            btn.addEventListener("click", () => void openHookView(hook));
            els.hooksList.appendChild(btn);
        }
    }

    // 8. System Datasources (site:system, forms/form:*, applications/app:*, toggleable)
    if (els.systemNav) {
        els.systemNav.innerHTML = "";
        const systemSources = (Array.isArray(info.systemDatasources) && info.systemDatasources.length > 0)
            ? info.systemDatasources
            : (info.systemDatasource ? [info.systemDatasource] : []);
        for (const sysDs of systemSources) {
            els.systemNav.appendChild(buildSystemDatasourceNavGroup(sysDs, { defaultCollapsed: false }));
        }
        syncSystemDatasourcesVisibility();
    }

    syncTreeSectionsVisibility();
    highlightActiveNav(false);
    applySidebarSearchFilter();
    if (typeof appActions.renderLocationDatalist === "function") {
        appActions.renderLocationDatalist(info);
    }
}

export function collectUniqueGroups(items) {
    const set = new Set();
    for (const item of (items || [])) {
        const g = String(item?.group || "").trim();
        if (g) {
            set.add(g);
            const parts = g.split("/").map(p => p.trim()).filter(Boolean);
            for (let i = 1; i < parts.length; i++) {
                set.add(parts.slice(0, i).join("/"));
            }
        }
    }
    return Array.from(set).sort((a, b) => a.localeCompare(b, undefined, { sensitivity: "base" }));
}

export function populateGroupDatalist(datalistEl, items) {
    if (!datalistEl) return;
    const groups = collectUniqueGroups(items);
    datalistEl.innerHTML = groups.map(g => `<option value="${escapeHtml(g)}"></option>`).join("");
}

function buildGroupedNavTree(container, items, { keyPrefix, getGroupPath, renderItem, defaultCollapsed = false }) {
    const rootNode = { children: new Map(), items: [], totalCount: 0 };
    for (const item of items) {
        const rawGroup = String(getGroupPath(item) || "").trim();
        const segs = rawGroup ? rawGroup.split("/").map(s => s.trim()).filter(Boolean) : [];
        let cursor = rootNode;
        cursor.totalCount++;
        let accPath = "";
        for (const seg of segs) {
            accPath = accPath ? `${accPath}/${seg}` : seg;
            if (!cursor.children.has(seg)) {
                cursor.children.set(seg, { name: seg, path: accPath, children: new Map(), items: [], totalCount: 0 });
            }
            cursor = cursor.children.get(seg);
            cursor.totalCount++;
        }
        cursor.items.push(item);
    }

    const renderNodeChildren = (node, targetEl) => {
        const sortedGroups = Array.from(node.children.values()).sort((a, b) =>
            a.name.localeCompare(b.name, undefined, { sensitivity: "base" }));
        for (const grp of sortedGroups) {
            const tempWrap = document.createElement("div");
            renderNodeChildren(grp, tempWrap);
            const childFrag = Array.from(tempWrap.children);
            const countBadge = document.createElement("span");
            countBadge.className = "nav-group-count";
            countBadge.textContent = String(grp.totalCount);
            const groupEl = buildCollapsibleNavGroup({
                groupKey: `${keyPrefix}:${grp.path}`,
                titleText: grp.name,
                titleAttr: grp.path,
                badges: [countBadge],
                children: childFrag,
                defaultCollapsed
            });
            groupEl.dataset.groupPath = grp.path;
            groupEl.dataset.groupSearchText = `${grp.name} ${grp.path}`.toLowerCase();
            targetEl.appendChild(groupEl);
        }
        for (const item of node.items) {
            targetEl.appendChild(renderItem(item));
        }
    };

    renderNodeChildren(rootNode, container);
}

let sidebarSearchDebounce = null;

export function applySidebarSearchFilter(rawQuery = state.sidebarSearchQuery) {
    const query = String(rawQuery ?? "");
    state.sidebarSearchQuery = query;
    const tokens = query.trim().toLowerCase().split(/\s+/).filter(Boolean);
    const hasQuery = tokens.length > 0;

    if (els.sidebarSearchClear) {
        els.sidebarSearchClear.classList.toggle("hidden", !query.length);
    }
    const treeRoot = document.getElementById("sidebar-tree");
    if (!treeRoot) return;

    if (!hasQuery) {
        treeRoot.querySelectorAll(".sidebar-search-hidden").forEach(el => el.classList.remove("sidebar-search-hidden"));
        treeRoot.querySelectorAll(".sidebar-search-force-open").forEach(el => el.classList.remove("sidebar-search-force-open"));
        if (els.sidebarSearchStatus) {
            els.sidebarSearchStatus.textContent = "";
            els.sidebarSearchStatus.classList.add("hidden");
        }
        return;
    }

    const matchesTokens = (text) => tokens.every(tok => text.includes(tok));
    let totalMatches = 0;

    const filterGroup = (groupEl, ancestorText) => {
        const ownText = `${ancestorText} ${groupEl.dataset.groupSearchText || ""} ${groupEl.querySelector(":scope > .nav-group-header .nav-group-title")?.textContent || ""}`.toLowerCase();
        const childrenWrap = groupEl.querySelector(":scope > .nav-group-children");
        if (!childrenWrap) {
            groupEl.classList.add("sidebar-search-hidden");
            groupEl.classList.remove("sidebar-search-force-open");
            return 0;
        }
        let matchCount = 0;
        for (const child of Array.from(childrenWrap.children)) {
            if (child.classList.contains("tree-group")) {
                matchCount += filterGroup(child, ownText);
            } else if (child.classList.contains("nav-item")) {
                const hay = `${ownText} ${child.dataset.searchText || ""} ${child.dataset.navKey || ""} ${child.textContent || ""} ${child.title || ""}`.toLowerCase();
                const hit = matchesTokens(hay);
                child.classList.toggle("sidebar-search-hidden", !hit);
                if (hit) matchCount++;
            } else if (child.classList.contains("nav-empty")) {
                child.classList.add("sidebar-search-hidden");
            }
        }
        if (matchCount > 0) {
            groupEl.classList.remove("sidebar-search-hidden");
            groupEl.classList.add("sidebar-search-force-open");
        } else {
            groupEl.classList.add("sidebar-search-hidden");
            groupEl.classList.remove("sidebar-search-force-open");
        }
        return matchCount;
    };

    const filterSection = (sectionEl, ancestorText) => {
        const titleEl = sectionEl.querySelector(":scope > .nav-section-header .nav-section-title");
        const ownText = `${ancestorText} ${sectionEl.dataset.sectionKey || ""} ${titleEl?.textContent || ""}`.toLowerCase();
        const bodyEl = sectionEl.querySelector(":scope > .nav-section-body");
        if (!bodyEl) {
            sectionEl.classList.add("sidebar-search-hidden");
            sectionEl.classList.remove("sidebar-search-force-open");
            return 0;
        }
        let matchCount = 0;
        for (const child of Array.from(bodyEl.children)) {
            if (child.classList.contains("nav-section")) {
                matchCount += filterSection(child, ownText);
            } else if (child.classList.contains("tree-group")) {
                matchCount += filterGroup(child, ownText);
            } else if (child.classList.contains("nav-item")) {
                const hay = `${ownText} ${child.dataset.searchText || ""} ${child.dataset.navKey || ""} ${child.textContent || ""} ${child.title || ""}`.toLowerCase();
                const hit = matchesTokens(hay);
                child.classList.toggle("sidebar-search-hidden", !hit);
                if (hit) matchCount++;
            } else if (child.classList.contains("nav-empty")) {
                child.classList.add("sidebar-search-hidden");
            }
        }
        if (matchCount > 0) {
            sectionEl.classList.remove("sidebar-search-hidden");
            sectionEl.classList.add("sidebar-search-force-open");
        } else {
            sectionEl.classList.add("sidebar-search-hidden");
            sectionEl.classList.remove("sidebar-search-force-open");
        }
        return matchCount;
    };

    for (const topSection of Array.from(treeRoot.querySelectorAll(":scope > .nav-section"))) {
        totalMatches += filterSection(topSection, "");
    }

    if (els.sidebarSearchStatus) {
        els.sidebarSearchStatus.classList.remove("hidden");
        els.sidebarSearchStatus.textContent = totalMatches === 0
            ? "No matching sidebar items"
            : `${totalMatches} match${totalMatches === 1 ? "" : "es"}`;
    }
}

export function renderCodeSection(info) {
    const ws = info?.codeWorkspace || state.codeWorkspace || null;
    if (ws) {
        state.codeWorkspace = ws;
    }
    if (els.codeStatusPill) {
        if (!ws) {
            els.codeStatusPill.textContent = "—";
            els.codeStatusPill.className = "code-status-pill is-idle";
        } else {
            const errCount = Number(ws.errorCount || 0);
            if (errCount > 0 || ws.status === "ERROR") {
                els.codeStatusPill.textContent = `${errCount || 1} error${errCount === 1 ? "" : "s"}`;
                els.codeStatusPill.className = "code-status-pill is-error";
                els.codeStatusPill.title = "Code workspace has build or syntax errors — click Edit to inspect";
            } else {
                const compCount = Number(ws.componentCount ?? (ws.components || []).length);
                els.codeStatusPill.textContent = compCount > 0 ? "OK" : "Idle";
                els.codeStatusPill.className = compCount > 0 ? "code-status-pill is-ok" : "code-status-pill is-idle";
                els.codeStatusPill.title = `${compCount} live component(s) in code/`;
            }
        }
    }
    if (!els.codeNav) return;
    els.codeNav.innerHTML = "";
    const comps = Array.isArray(ws?.components) ? ws.components : [];
    if (comps.length === 0) {
        const empty = document.createElement("div");
        empty.className = "nav-empty";
        empty.textContent = "No live code files yet";
        els.codeNav.appendChild(empty);
        applySidebarSearchFilter();
        return;
    }
    const kindOrder = ["FORM", "REPORT", "HOOK", "ENDPOINT", "DATASOURCE", "TYPE", "LOOKUP"];
    const kindTitles = {
        FORM: "Forms",
        REPORT: "Reports",
        HOOK: "Hooks",
        ENDPOINT: "Endpoints",
        DATASOURCE: "Datasources",
        TYPE: "Types",
        LOOKUP: "Lookups",
        OTHER: "Other"
    };
    const buckets = new Map();
    for (const comp of comps) {
        const rawKind = String(comp.kind || "").toUpperCase();
        const k = kindOrder.includes(rawKind) ? rawKind : "OTHER";
        if (!buckets.has(k)) buckets.set(k, []);
        buckets.get(k).push(comp);
    }

    const makeCompBtn = (comp) => {
        const btn = document.createElement("button");
        btn.type = "button";
        const hasPath = Boolean(comp.relativePath);
        btn.className = `nav-item${hasPath ? "" : " is-disabled"}`;
        btn.dataset.navKey = `code:${comp.pluginName || comp.relativePath}`;
        btn.dataset.codePath = comp.relativePath || "";
        const langTag = comp.language === "python" ? "PY" : (comp.language === "js" ? "JS" : "JAVA");
        btn.innerHTML = `<span class="nav-item-text">${escapeHtml(comp.pluginName || comp.relativePath)}</span><span class="nav-item-badges"><span class="col-type">${escapeHtml(langTag)}</span></span>`;
        btn.dataset.searchText = [comp.pluginName, comp.kind, comp.group, comp.language, comp.relativePath, comp.description].filter(Boolean).join(" ").toLowerCase();
        if (!hasPath) {
            btn.disabled = true;
            btn.title = `${comp.kind || "CODE"} · ${comp.pluginName || "Component"} — No editable source file in code/`;
        } else {
            btn.title = `${comp.kind || "CODE"}${comp.group ? ` · [${comp.group}]` : ""} · ${comp.relativePath}`;
            btn.addEventListener("click", () => {
                appActions.openCodeWorkbench?.({ filePath: comp.relativePath, pluginName: comp.pluginName || null });
            });
        }
        return btn;
    };

    for (const k of [...kindOrder, "OTHER"]) {
        const list = buckets.get(k);
        if (!list || list.length === 0) continue;
        list.sort((a, b) => String(a.pluginName || "").localeCompare(String(b.pluginName || "")));
        const bodyContainer = document.createElement("div");
        if (k === "FORM" || k === "REPORT") {
            buildGroupedNavTree(bodyContainer, list, {
                keyPrefix: `code-grp:${k.toLowerCase()}`,
                getGroupPath: c => c.group || "",
                renderItem: makeCompBtn,
                defaultCollapsed: false
            });
        } else {
            for (const comp of list) {
                bodyContainer.appendChild(makeCompBtn(comp));
            }
        }
        const children = Array.from(bodyContainer.children);
        const countBadge = document.createElement("span");
        countBadge.className = "nav-group-count";
        countBadge.textContent = String(list.length);
        const kindGroup = buildCollapsibleNavGroup({
            groupKey: `code-kind:${k}`,
            titleText: kindTitles[k] || k,
            titleAttr: `${kindTitles[k] || k} (${list.length})`,
            badges: [countBadge],
            children,
            defaultCollapsed: false
        });
        kindGroup.dataset.groupSearchText = `${k} ${kindTitles[k] || k}`.toLowerCase();
        els.codeNav.appendChild(kindGroup);
    }
    applySidebarSearchFilter();
}

export function syncSystemDatasourcesVisibility() {
    if (!els.systemNav) return;
    const visible = Boolean(state.showSystemDatasources);
    els.systemNav.classList.toggle("hidden", !visible);
    const systemSection = document.getElementById("system-section");
    if (systemSection) {
        systemSection.classList.toggle("is-collapsed", !visible);
        const sectionToggle = systemSection.querySelector(":scope > .nav-section-header .nav-section-toggle");
        if (sectionToggle) {
            sectionToggle.setAttribute("aria-expanded", String(visible));
        }
    }
}

export function highlightActiveNav(reveal = false) {
    const key = state.activeView
        ? (state.activeView.kind === "derived"
            ? `views:${state.activeView.id}`
            : (state.activeView.kind === "update"
                ? `updates:${state.activeView.id}`
                : (state.activeView.kind === "form"
                    ? `forms:${state.activeView.id}`
                    : (state.activeView.kind === "app"
                        ? `app:${state.activeView.id}`
                        : (state.activeView.kind === "report"
                            ? `report:${state.activeView.id}`
                            : (state.activeView.kind === "hook"
                                ? `hook:${state.activeView.id}`
                                : `${state.activeView.kind}:${state.activeView.id}:${state.activeView.table}`))))))
        : "";
    let matchedBtn = null;
    document.querySelectorAll(".nav-item").forEach(btn => {
        const isActive = Boolean(key) && btn.dataset.navKey === key;
        btn.classList.toggle("active", isActive);
        if (isActive) {
            if (!matchedBtn || (matchedBtn.closest("#system-section") && !btn.closest("#system-section"))) {
                matchedBtn = btn;
            }
        }
    });
    document.querySelectorAll(".sql-erd-open-btn").forEach(btn => {
        const isActive = Boolean(key) && btn.dataset.navKey === key;
        btn.classList.toggle("active", isActive);
        if (isActive && !matchedBtn) {
            matchedBtn = btn;
        }
    });
    if (reveal && matchedBtn) {
        let groupEl = matchedBtn.closest(".nav-group-children")?.closest(".tree-group[data-group-key]") || null;
        while (groupEl) {
            if (groupEl.classList.contains("is-collapsed")) {
                const gKey = groupEl.dataset.groupKey;
                const defaultCollapsed = groupEl.dataset.defaultCollapsed === "true";
                setTreeGroupCollapsed(gKey, false, defaultCollapsed);
                const gToggle = groupEl.querySelector(":scope > .nav-group-header > .nav-group-toggle");
                const gChildren = groupEl.querySelector(":scope > .nav-group-children");
                if (gToggle && gChildren) {
                    applyTreeGroupState(groupEl, gToggle, gChildren, false);
                }
            }
            groupEl = groupEl.parentElement?.closest(".tree-group[data-group-key]") || null;
        }
        let sectionEl = matchedBtn.closest(".nav-section[data-section-key]");
        while (sectionEl) {
            if (sectionEl.classList.contains("is-collapsed")) {
                const sKey = sectionEl.dataset.sectionKey;
                if (sKey) {
                    setTreeSectionCollapsed(sKey, false);
                }
            }
            sectionEl = sectionEl.parentElement?.closest(".nav-section[data-section-key]") || null;
        }
    }
}

export function getSidebarMaxWidth() {
    const viewportW = window.innerWidth || 1440;
    return Math.max(SIDEBAR_MIN_WIDTH, Math.min(640, viewportW - SIDEBAR_MIN_WORKSPACE_WIDTH));
}

export function clampSidebarWidth(width) {
    const maxW = getSidebarMaxWidth();
    const numeric = Number(width);
    const base = Number.isFinite(numeric) && numeric > 0 ? numeric : SIDEBAR_DEFAULT_WIDTH;
    return Math.round(Math.max(SIDEBAR_MIN_WIDTH, Math.min(maxW, base)));
}

export function applySidebarWidth(width, { persist = false } = {}) {
    const clamped = clampSidebarWidth(width);
    state.sidebarWidth = clamped;
    if (els.appShell) {
        els.appShell.style.setProperty("--sidebar-width", `${clamped}px`);
    }
    if (els.sidebarResizer) {
        els.sidebarResizer.setAttribute("aria-valuenow", String(clamped));
        els.sidebarResizer.setAttribute("aria-valuemin", String(SIDEBAR_MIN_WIDTH));
        els.sidebarResizer.setAttribute("aria-valuemax", String(getSidebarMaxWidth()));
    }
    if (persist) {
        writeStorage("datasheet.sidebarWidth", String(clamped));
    }
}

export function applySidebarCollapsedState() {
    const collapsed = Boolean(state.sidebarCollapsed);
    if (els.appShell) {
        els.appShell.classList.toggle("sidebar-collapsed", collapsed);
    }
    if (els.sidebar) {
        els.sidebar.setAttribute("aria-hidden", collapsed ? "true" : "false");
    }
    if (els.sidebarToggleBtn) {
        els.sidebarToggleBtn.setAttribute("aria-expanded", collapsed ? "false" : "true");
        els.sidebarToggleBtn.setAttribute("aria-label", collapsed ? "Restore sidebar" : "Maximise grid area");
        els.sidebarToggleBtn.title = collapsed ? "Show sidebar" : "Hide sidebar to maximise grid";
    }
}

export function wireSidebarEvents() {
    // Sidebar search wiring
    if (els.sidebarSearchInput) {
        els.sidebarSearchInput.addEventListener("input", () => {
            const val = els.sidebarSearchInput.value || "";
            if (els.sidebarSearchClear) {
                els.sidebarSearchClear.classList.toggle("hidden", !val.length);
            }
            window.clearTimeout(sidebarSearchDebounce);
            sidebarSearchDebounce = window.setTimeout(() => {
                applySidebarSearchFilter(val);
            }, 60);
        });
        els.sidebarSearchInput.addEventListener("keydown", (e) => {
            if (e.key === "Escape") {
                e.preventDefault();
                window.clearTimeout(sidebarSearchDebounce);
                els.sidebarSearchInput.value = "";
                applySidebarSearchFilter("");
            } else if (e.key === "Enter") {
                window.clearTimeout(sidebarSearchDebounce);
                applySidebarSearchFilter(els.sidebarSearchInput.value || "");
            }
        });
    }
    if (els.sidebarSearchClear) {
        els.sidebarSearchClear.addEventListener("click", () => {
            window.clearTimeout(sidebarSearchDebounce);
            if (els.sidebarSearchInput) {
                els.sidebarSearchInput.value = "";
                els.sidebarSearchInput.focus();
            }
            applySidebarSearchFilter("");
        });
    }
    // Collapsible sidebar section toggles
    document.querySelectorAll(".nav-section-toggle[data-section-key]").forEach(btn => {
        btn.addEventListener("click", () => {
            const key = btn.dataset.sectionKey;
            if (!key) return;
            if (key === "system") {
                setTreeSectionCollapsed("system", Boolean(state.showSystemDatasources));
            } else {
                setTreeSectionCollapsed(key, !state.collapsedTreeSections.has(key));
            }
        });
    });
    syncTreeSectionsVisibility();
    syncSystemDatasourcesVisibility();
    if (els.openCodeWorkbenchBtn) {
        els.openCodeWorkbenchBtn.addEventListener("click", () => appActions.openCodeWorkbench?.({}));
    }
    if (els.openCodeDebugBtn) {
        els.openCodeDebugBtn.addEventListener("click", () => appActions.openCodeDebugger?.());
    }
    if (els.codeDebugPill) {
        els.codeDebugPill.addEventListener("click", () => appActions.openCodeDebugger?.());
    }
    if (els.openCodeIdeBtn) {
        els.openCodeIdeBtn.addEventListener("click", () => appActions.openIdeForWorkspace?.("reveal"));
    }
    if (els.newCodeBtn) {
        els.newCodeBtn.addEventListener("click", () => appActions.openCodeWorkbench?.({ scaffold: { kind: "HOOK", language: "java" } }));
    }
    if (els.addHookBtn) {
        els.addHookBtn.addEventListener("click", () => appActions.openCodeWorkbench?.({ scaffold: { kind: "HOOK", language: "java" } }));
    }
    // Sidebar collapse toggle, drag resizer & initial width sync
    if (els.sidebarToggleBtn) {
        els.sidebarToggleBtn.addEventListener("click", () => {
            state.sidebarCollapsed = !state.sidebarCollapsed;
            writeStorage("datasheet.sidebarCollapsed", String(state.sidebarCollapsed));
            applySidebarCollapsedState();
        });
    }
    if (els.workspaceEmptyShowSidebarBtn) {
        els.workspaceEmptyShowSidebarBtn.addEventListener("click", () => {
            state.sidebarCollapsed = false;
            writeStorage("datasheet.sidebarCollapsed", "false");
            applySidebarCollapsedState();
        });
    }

    if (els.sidebarResizer) {
        els.sidebarResizer.addEventListener("pointerdown", (e) => {
            if (e.button !== 0 || state.sidebarCollapsed) return;
            e.preventDefault();
            const startX = e.clientX;
            const measuredWidth = els.sidebar ? els.sidebar.getBoundingClientRect().width : 0;
            const startWidth = measuredWidth > 0 ? measuredWidth : state.sidebarWidth;
            if (els.appShell) {
                els.appShell.classList.add("is-resizing-sidebar");
            }
            const onMove = (ev) => {
                applySidebarWidth(startWidth + (ev.clientX - startX), { persist: false });
            };
            const onUp = () => {
                window.removeEventListener("pointermove", onMove);
                window.removeEventListener("pointerup", onUp);
                window.removeEventListener("pointercancel", onUp);
                if (els.appShell) {
                    els.appShell.classList.remove("is-resizing-sidebar");
                }
                applySidebarWidth(state.sidebarWidth, { persist: true });
            };
            window.addEventListener("pointermove", onMove);
            window.addEventListener("pointerup", onUp);
            window.addEventListener("pointercancel", onUp);
        });

        els.sidebarResizer.addEventListener("dblclick", () => {
            if (state.sidebarCollapsed) return;
            applySidebarWidth(SIDEBAR_DEFAULT_WIDTH, { persist: true });
        });

        els.sidebarResizer.addEventListener("keydown", (e) => {
            if (state.sidebarCollapsed) return;
            const step = e.shiftKey ? 48 : 16;
            if (e.key === "ArrowLeft") {
                e.preventDefault();
                applySidebarWidth(state.sidebarWidth - step, { persist: true });
            } else if (e.key === "ArrowRight") {
                e.preventDefault();
                applySidebarWidth(state.sidebarWidth + step, { persist: true });
            } else if (e.key === "Home") {
                e.preventDefault();
                applySidebarWidth(SIDEBAR_MIN_WIDTH, { persist: true });
            } else if (e.key === "End") {
                e.preventDefault();
                applySidebarWidth(getSidebarMaxWidth(), { persist: true });
            } else if (e.key === "Enter") {
                e.preventDefault();
                applySidebarWidth(SIDEBAR_DEFAULT_WIDTH, { persist: true });
            }
        });
    }
    // Sidebar resize handler & startup layout state
    applySidebarWidth(state.sidebarWidth, { persist: false });
    applySidebarCollapsedState();
    window.addEventListener("resize", () => {
        applySidebarWidth(state.sidebarWidth, { persist: false });
    });
}
