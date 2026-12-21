import { actions as appActions } from "./actions.js";
import { SIDEBAR_DEFAULT_WIDTH, SIDEBAR_MIN_WIDTH, SIDEBAR_MIN_WORKSPACE_WIDTH } from "./constants.js";
import { writeStorage, writeStorageSet } from "./storage.js";
import { closeAllWorkspacePanels, els } from "./dom.js";
import { state } from "./state.js";
import { copyText, escapeHtml, showBanner } from "./utils.js";
import { apiJson } from "./api.js";
import { updateCellBadgeConnectionState } from "./connection.js";
import {
    resetPendingChanges,
    resetViewGridState,
    updateActiveSubtitle,
    updateContextualControls,
    updatePaginationBar
} from "./view-state.js";
import { updateRowSelectionControls } from "./grid-model.js";
import { closeLookupDropdown } from "./grid-lookups.js";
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
    const wsName = state.cellInfo?.activeDatasheet?.name;
    const emptyTitle = wsName || "The Datasheet";
    const emptyMessage = "Navigate using the sidebar to find items of interest.";
    els.gridTitle.textContent = emptyTitle;
    els.gridSubtitle.textContent = emptyMessage;
    if (els.workspaceEmptyTitle) {
        els.workspaceEmptyTitle.textContent = emptyTitle;
    }
    if (els.workspaceEmptyMessage) {
        els.workspaceEmptyMessage.textContent = emptyMessage;
    }
    els.gridHead.innerHTML = "";
    els.gridBody.innerHTML = "";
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
    const active = info.activeDatasheet || null;
    const list = info.datasheets || [];
    els.datasheetSelect.innerHTML = "";
    for (const item of list) {
        const opt = document.createElement("option");
        opt.value = item.id;
        opt.textContent = item.name && item.name !== item.id ? `${item.name} (${item.id})` : item.id;
        els.datasheetSelect.appendChild(opt);
    }
    const activeId = active?.id || list.find(d => d.active)?.id || "default";
    if (activeId) {
        els.datasheetSelect.value = activeId;
        if (info.cellId) {
            els.datasheetSelect.title = active?.uri || `ds://${info.cellId}/datasheets/${activeId}`;
        }
    }
}

export async function loadCellInfo(options = {}) {
    const { autoOpenDefault = true } = options;
    const { ok, networkError, data } = await apiJson("/api/v1/cell/info", {
        actionLabel: "Load Cell Engine info",
        retryFn: () => loadCellInfo(options),
        isMutation: false
    });
    if (!ok) {
        if (!networkError) {
            showBanner("error", "Unable to reach Cell Engine API.");
        }
        return false;
    }
    state.cellInfo = data;
    state.datasheetTypes = Array.isArray(data.datasheetTypes) ? data.datasheetTypes : [];
    renderEngineVersionBadge(data);
    updateCellBadgeConnectionState();
    await renderSidebar(data);
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden")) {
        appActions.syncSqlSessionUiFromCellInfo();
    }
    if (els.migratorPanel && !els.migratorPanel.classList.contains("hidden")) {
        appActions.syncMigratorUiFromCellInfo?.();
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
            void appActions.refreshActiveErdView?.({ preserveView: true });
        } else {
            clearWorkspaceGrid({ clearLastDisplayed: true });
        }
    }
    appActions.syncErdDbSelectFromCellInfo?.();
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
    return state.cellInfo?.activeDatasheet?.id
        || state.cellInfo?.datasheets?.find(d => d.active)?.id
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
    const dsId = ds.id || "cell:system";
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
                ? "endpoints:cell:system:Endpoints"
                : `system:cell:system:${tableName}`;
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
            retryFn: () => loadCellInfo(),
            isMutation: false
        });
        const tables = (tRes.ok && tRes.data.tables) ? tRes.data.tables : [];
        ds.tables = tables;

        const children = [];
        if (tables.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = tRes.networkError ? "Unavailable (offline)" : "No tables yet — click + Table";
            children.push(empty);
        }
        for (const table of tables) {
            const btn = document.createElement("button");
            btn.className = "nav-item";
            btn.dataset.navKey = `sql:${ds.id}:${table}`;
            btn.innerHTML = `<span>${escapeHtml(table)}</span><span class="col-type">SQL</span>`;
            btn.addEventListener("click", () => openSqlTable(ds.id, table));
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
                    retryFn: () => loadCellInfo(),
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
                        retryFn: () => loadCellInfo(),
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
        if (derivedSources.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No views — click + View";
            els.derivedNav.appendChild(empty);
        } else {
            for (const d of derivedSources) {
                const btn = document.createElement("button");
                btn.className = "nav-item";
                btn.dataset.navKey = `views:${d.id}`;
                const paramNames = (d.parameters || []).map(p => `:${p.name}`).join(", ");
                btn.title = [d.description || d.sql || d.id, paramNames ? `Parameters: ${paramNames}` : ""].filter(Boolean).join(" · ");
                const matBadgeText = d.materialized
                    ? (d.editable && !d.readOnly ? "MAT·RW" : "MAT")
                    : "LIVE";
                const matBadgeCls = `ds-badge${d.materialized && d.editable && !d.readOnly ? " ok" : ""}`;
                const modeLabel = (d.definitionMode && d.definitionMode !== "SQL")
                    ? d.definitionMode
                    : (d.kind === "CROSS_SOURCE_SQL" ? "X-SQL" : "VIEW");
                const paramBadge = (d.parameters || []).length > 0 ? `<span class="ds-badge">PARAM</span>` : "";
                btn.innerHTML = `<span>${escapeHtml(d.id)}</span><span class="nav-item-badges">${paramBadge}<span class="${matBadgeCls}">${matBadgeText}</span><span class="col-type">${escapeHtml(modeLabel)}</span></span>`;
                btn.addEventListener("click", () => void openDerivedTable(d));
                els.derivedNav.appendChild(btn);
            }
        }
    }

    // 3b2. Updates (updates/<id>)
    if (els.updatesNav) {
        els.updatesNav.innerHTML = "";
        const updatesList = info.updates || [];
        if (updatesList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No updates — click + Update";
            els.updatesNav.appendChild(empty);
        } else {
            for (const u of updatesList) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "nav-item";
                btn.dataset.navKey = `updates:${u.id}`;
                const op = String(u.operation || "INSERT").toUpperCase();
                const paramNames = (u.parameters || []).map(p => `:${p.name}`).join(", ");
                btn.title = [
                    u.description || `${op}: ${u.sourceDatasourceId}/${u.sourceTableName} → ${u.targetDatasourceId}/${u.targetTableName}`,
                    `Source: ${u.sourceDatasourceId}/${u.sourceTableName}`,
                    `Target: ${u.targetDatasourceId}/${u.targetTableName}`,
                    paramNames ? `Parameters: ${paramNames}` : ""
                ].filter(Boolean).join(" · ");
                const opCls = op === "DELETE" ? "ds-badge ro" : (op === "MERGE" ? "ds-badge" : "ds-badge ok");
                const paramBadge = (u.parameters || []).length > 0 ? `<span class="ds-badge">PARAM</span>` : "";
                btn.innerHTML = `<span class="nav-item-text">${escapeHtml(u.id)}</span><span class="nav-item-badges">${paramBadge}<span class="${opCls}">${escapeHtml(op)}</span></span>`;
                btn.addEventListener("click", () => void appActions.openUpdateView?.(u));
                els.updatesNav.appendChild(btn);
            }
        }
    }

    // 3c. Forms (forms/<id>)
    if (els.formsNav) {
        els.formsNav.innerHTML = "";
        const formsList = info.forms || [];
        if (formsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No forms — click + Form";
            els.formsNav.appendChild(empty);
        } else {
            for (const f of formsList) {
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
                            : `Endpoint: ${epBinding.method || "GET"} /endpoints${epBinding.pathTemplate || ""}`)
                        : "Unbound");
                btn.title = [
                    f.title || f.id,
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
                btn.addEventListener("click", () => void openFormView(f));
                els.formsNav.appendChild(btn);
            }
        }
    }

    // 3d. Applications (apps/<id>)
    if (els.appsNav) {
        els.appsNav.innerHTML = "";
        const appsList = info.applications || [];
        if (appsList.length === 0) {
            const empty = document.createElement("div");
            empty.className = "nav-empty";
            empty.textContent = "No apps — click + App";
            els.appsNav.appendChild(empty);
        } else {
            for (const app of appsList) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "nav-item";
                btn.dataset.navKey = `app:${app.id}`;
                btn.title = [
                    app.name || app.id,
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
                btn.addEventListener("click", () => void openAppView(app));
                els.appsNav.appendChild(btn);
            }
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
            for (const r of reportsList) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "nav-item";
                btn.dataset.navKey = `report:${r.id}`;
                const chartCount = (r.charts || []).length;
                const srcHint = r.datasourceId ? `${r.datasourceId}.${r.tableName}` : "Custom";
                btn.title = [
                    r.title || r.id,
                    r.description,
                    `Source: ${srcHint}`,
                    chartCount > 0 ? `${chartCount} chart(s)` : ""
                ].filter(Boolean).join(" · ");
                const displayText = r.title && r.title !== r.id ? r.title : r.id;
                btn.innerHTML = `<span class="nav-item-text">${escapeHtml(displayText)}</span>`;
                btn.addEventListener("click", () => void openReportView(r));
                els.reportsNav.appendChild(btn);
            }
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
    epBtn.dataset.navKey = "endpoints:cell:system:Endpoints";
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

    // 7. Active Cell Logic Hooks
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
        empty.textContent = "No active logic hooks";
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

    // 8. System Datasources (cell:system, forms/form:*, applications/app:*, toggleable)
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
    if (typeof appActions.renderLocationDatalist === "function") {
        appActions.renderLocationDatalist(info);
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
        return;
    }
    const sorted = [...comps].sort((a, b) =>
        String(a.kind || "").localeCompare(String(b.kind || ""))
        || String(a.pluginName || "").localeCompare(String(b.pluginName || "")));
    for (const comp of sorted) {
        const btn = document.createElement("button");
        btn.type = "button";
        const hasPath = Boolean(comp.relativePath);
        btn.className = `nav-item${hasPath ? "" : " is-disabled"}`;
        btn.dataset.navKey = `code:${comp.pluginName || comp.relativePath}`;
        btn.dataset.codePath = comp.relativePath || "";
        const langTag = comp.language === "python" ? "PY" : (comp.language === "js" ? "JS" : "JAVA");
        btn.innerHTML = `<span class="nav-item-text">${escapeHtml(comp.pluginName || comp.relativePath)}</span><span class="nav-item-badges"><span class="col-type">${escapeHtml(langTag)}</span></span>`;
        if (!hasPath) {
            btn.disabled = true;
            btn.title = `${comp.kind || "CODE"} · ${comp.pluginName || "Component"} — No editable source file in code/`;
        } else {
            btn.title = `${comp.kind || "CODE"} · ${comp.relativePath}`;
            btn.addEventListener("click", () => {
                appActions.openCodeWorkbench?.({ filePath: comp.relativePath, pluginName: comp.pluginName || null });
            });
        }
        els.codeNav.appendChild(btn);
    }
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
