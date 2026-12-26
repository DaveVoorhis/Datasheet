import { actions as appActions } from "./actions.js";
import { els } from "./dom.js";
import { state } from "./state.js";
import { clearBanner, copyText, findExposedForDatasource, formatApiErrorMessage, showBanner } from "./utils.js";
import { apiJson, getCurrentDatasheetId } from "./api.js";
import { saveCurrentViewState } from "./view-state.js";
import {
    openAppDatasourceTable,
    openAppView,
    openDerivedTable,
    openDsTable,
    openEndpointsGrid,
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
    openSystemTable
} from "./views-loader.js";
import { clearWorkspaceGrid, loadSiteInfo } from "./sidebar.js";
import { openLinkDsModal, updatePeerUrlHint } from "./ds-sharing.js";
import { openSqlSessionPanel, sqlSessionState } from "./sql-sessions.js";
import { openDatasheet } from "./datasheet-workspace.js";

export function decodeUriSegmentSafe(seg) {
    try {
        return decodeURIComponent(seg);
    } catch {
        return seg;
    }
}

export function parseDsUriString(raw) {
    const trimmed = String(raw || "").trim();
    if (!trimmed || !/^ds:\/\//i.test(trimmed)) return null;
    const withoutScheme = trimmed.slice(5);
    const hashIdx = withoutScheme.indexOf("#");
    const beforeHash = hashIdx >= 0 ? withoutScheme.slice(0, hashIdx) : withoutScheme;
    const qIdx = beforeHash.indexOf("?");
    const pathPart = qIdx >= 0 ? beforeHash.slice(0, qIdx) : beforeHash;
    const rawQuery = qIdx >= 0 ? beforeHash.slice(qIdx + 1) : "";

    const rawSegments = pathPart.split("/");
    const siteId = decodeUriSegmentSafe((rawSegments.shift() || "").trim());
    if (!siteId) return null;

    const segments = rawSegments
        .map(s => decodeUriSegmentSafe(s.trim()))
        .filter(s => s.length > 0);

    const queryParams = {};
    if (rawQuery) {
        const sp = new URLSearchParams(rawQuery);
        for (const [k, v] of sp.entries()) {
            queryParams[k] = v;
        }
    }

    const cleanUriNoQuery = segments.length > 0
        ? `ds://${siteId}/${segments.join("/")}`
        : `ds://${siteId}`;

    return {
        siteId,
        segments,
        queryParams,
        cleanUriNoQuery,
        raw: trimmed
    };
}

export function getCurrentResourceUri() {
    if (!state.siteInfo) return "";
    const siteId = state.siteInfo.siteId;
    const dsId = getCurrentDatasheetId();
    const encDs = encodeURIComponent(dsId);
    const dsPrefix = `ds://${siteId}/datasheets/${encDs}`;
    if (els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden") && sqlSessionState.datasourceId) {
        return `${dsPrefix}/${sqlSessionState.datasourceId}/sql`;
    }
    if (!state.activeView) {
        return state.siteInfo.datasheet?.uri || dsPrefix;
    }

    const { kind, id, table, meta, displayUri } = state.activeView;
    if (displayUri) return displayUri;

    if (kind === "sql") {
        const exposed = findExposedForDatasource(id, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `${dsPrefix}/${id}/${table}`;
    }
    if (kind === "sql-proc") {
        return `${dsPrefix}/${id}/procedures/${encodeURIComponent(table)}`;
    }
    if (kind === "erd") {
        return `${dsPrefix}/${id}/erd`;
    }
    if (kind === "derived") {
        const exposed = findExposedForDatasource("views", id).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${id}` : `${dsPrefix}/views/${id}`;
    }
    if (kind === "update") {
        return `${dsPrefix}/updates/${id}`;
    }
    if (kind === "rest") {
        const exposed = findExposedForDatasource(`rest:${id}`, meta?.name).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${meta.name}` : `${dsPrefix}/rest:${id}/${meta?.name || table}`;
    }
    if (kind === "rest-ops") {
        return `${dsPrefix}/rest:${id}/Operations`;
    }
    if (kind === "endpoints") {
        const exposed = findExposedForDatasource("site:system", "Endpoints").find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/Endpoints` : `${dsPrefix}/site:system/Endpoints`;
    }
    if (kind === "system") {
        const exposed = findExposedForDatasource("site:system", table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `${dsPrefix}/site:system/${table}`;
    }
    if (kind === "git") {
        const exposed = findExposedForDatasource(`git:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `${dsPrefix}/git:${id}/${table}`;
    }
    if (kind === "ds") {
        if (meta?.resourceUri) {
            const baseUri = String(meta.resourceUri).split(/[?#]/)[0].replace(/\/+$/, "");
            const parsed = parseDsUriString(baseUri);
            if (parsed && table) {
                const lastSeg = parsed.segments[parsed.segments.length - 1] || "";
                const isResRoot = (parsed.segments.length === 2 && parsed.segments[0].toLowerCase() === "resources")
                    || (parsed.segments.length === 4 && parsed.segments[0].toLowerCase() === "datasheets" && parsed.segments[2].toLowerCase() === "resources");
                const isDsRoot = parsed.segments.length === 1
                    || (parsed.segments.length === 3 && parsed.segments[0].toLowerCase() === "datasheets");
                if ((isResRoot || isDsRoot) && lastSeg.toLowerCase() !== String(table).toLowerCase()) {
                    return `${baseUri}/${table}`;
                }
            }
            return baseUri;
        }
        return `${dsPrefix}/ds:${id}/${table}`;
    }
    if (kind === "prog") {
        const exposed = findExposedForDatasource(`prog:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `${dsPrefix}/prog:${id}/${table}`;
    }
    if (kind === "file") {
        const exposed = findExposedForDatasource(`file:${id}`, table).find(r => r.enabled);
        return exposed ? `${exposed.resourceUri}/${table}` : `${dsPrefix}/file:${id}/${table}`;
    }
    if (kind === "form") {
        return `${dsPrefix}/forms/${id}`;
    }
    if (kind === "form-ds") {
        return `${dsPrefix}/${id}/${table}`;
    }
    if (kind === "app") {
        return `${dsPrefix}/apps/${id}`;
    }
    if (kind === "app-ds") {
        return `${dsPrefix}/${id}/${table}`;
    }
    if (kind === "report") {
        return `${dsPrefix}/reports/${id}`;
    }
    if (kind === "report-ds") {
        return `${dsPrefix}/${id}/${table}`;
    }
    if (kind === "exposed") {
        return meta?.resourceUri || `${dsPrefix}/resources/${id}`;
    }
    if (kind === "hook") {
        return `${dsPrefix}/logic/${id}`;
    }
    return dsPrefix;
}

export function setLocationInvalid(invalid) {
    if (els.dsLocationForm) {
        els.dsLocationForm.classList.toggle("is-invalid", Boolean(invalid));
    }
}

export function updateHistoryNavButtons() {
    if (els.locBackBtn) {
        els.locBackBtn.disabled = state.navHistoryIndex <= 0;
    }
    if (els.locForwardBtn) {
        els.locForwardBtn.disabled = state.navHistoryIndex < 0 || state.navHistoryIndex >= state.navHistory.length - 1;
    }
}

export function syncLocationBar(options = {}) {
    const { force = false, recordHistory = true } = options;
    if (!els.dsLocationInput) return;

    const uri = getCurrentResourceUri();
    const isFocused = document.activeElement === els.dsLocationInput;
    if (uri) {
        if (force || !isFocused) {
            els.dsLocationInput.value = uri;
            setLocationInvalid(false);
        }
        els.dsLocationInput.title = uri;

        const activeDsId = getCurrentDatasheetId();
        const isHome = !state.activeView && !(els.sqlSessionPanel && !els.sqlSessionPanel.classList.contains("hidden"));
        if (recordHistory && !state.isApplyingHistoryNav) {
            const currentEntry = state.navHistoryIndex >= 0 ? state.navHistory[state.navHistoryIndex] : null;
            if (!currentEntry || currentEntry.uri !== uri || currentEntry.datasheetId !== activeDsId || Boolean(currentEntry.isHome) !== isHome) {
                const nextHistory = state.navHistory.slice(0, Math.max(0, state.navHistoryIndex + 1));
                nextHistory.push({ uri, datasheetId: activeDsId, isHome });
                if (nextHistory.length > 100) {
                    nextHistory.shift();
                }
                state.navHistory = nextHistory;
                state.navHistoryIndex = state.navHistory.length - 1;
            }
        }
    }
    updateHistoryNavButtons();
}

export function renderLocationDatalist(info) {
    if (!els.dsLocationDatalist || !info || !info.siteId) return;
    const siteId = info.siteId;
    const dsId = getCurrentDatasheetId();
    const dsPrefix = `ds://${siteId}/datasheets/${encodeURIComponent(dsId)}`;
    const seen = new Set();
    const frag = document.createDocumentFragment();
    const addOption = (uri, label = "") => {
        if (!uri || seen.has(uri)) return;
        seen.add(uri);
        const opt = document.createElement("option");
        opt.value = uri;
        if (label) opt.label = label;
        frag.appendChild(opt);
    };

    for (const d of info.datasheets || []) {
        const uri = d.uri || `ds://${siteId}/datasheets/${encodeURIComponent(d.id)}`;
        const flags = [];
        if (d.id === dsId) flags.push("Viewing");
        if (d.loaded) flags.push("Loaded");
        if (d.isDefault) flags.push("Default");
        addOption(uri, `Datasheet: ${d.name || d.id}${flags.length ? ` (${flags.join(", ")})` : ""}`);
    }
    for (const ds of info.datasources || []) {
        addOption(`${dsPrefix}/${ds.id}/sql`, `SQL Session: ${ds.id}`);
        addOption(`${dsPrefix}/${ds.id}/erd`, `ERD Diagram: ${ds.id}`);
        for (const table of ds.tables || []) {
            addOption(`${dsPrefix}/${ds.id}/${table}`, `SQL: ${ds.id} / ${table}`);
        }
        for (const proc of ds.procedures || []) {
            if (proc?.name) {
                addOption(`${dsPrefix}/${ds.id}/procedures/${encodeURIComponent(proc.name)}`, `${proc.routineType || "PROC"}: ${ds.id} / ${proc.name}`);
            }
        }
    }
    if ((info.derivedDatasources || []).length > 0) {
        addOption(`${dsPrefix}/views`, "Views");
    }
    for (const d of info.derivedDatasources || []) {
        addOption(`${dsPrefix}/views/${d.id}`, `View: ${d.id}`);
    }
    if ((info.updates || []).length > 0) {
        addOption(`${dsPrefix}/updates`, "Updates");
    }
    for (const u of info.updates || []) {
        addOption(`${dsPrefix}/updates/${u.id}`, `Update (${u.operation || "INSERT"}): ${u.id}`);
    }
    if ((info.forms || []).length > 0) {
        addOption(`${dsPrefix}/forms`, "Forms");
        addOption(`${dsPrefix}/forms/Forms`, "forms / Forms");
        addOption(`${dsPrefix}/forms/Form_Columns`, "forms / Form_Columns");
        addOption(`${dsPrefix}/forms/Form_Rows`, "forms / Form_Rows");
        addOption(`${dsPrefix}/forms/Form_Cells`, "forms / Form_Cells");
    }
    for (const f of info.forms || []) {
        addOption(`${dsPrefix}/forms/${f.id}`, `Form: ${f.title || f.id}`);
        addOption(`${dsPrefix}/form:${f.id}/Form`, `form:${f.id} / Form`);
        addOption(`${dsPrefix}/form:${f.id}/Columns`, `form:${f.id} / Columns`);
        addOption(`${dsPrefix}/form:${f.id}/Rows`, `form:${f.id} / Rows`);
        addOption(`${dsPrefix}/form:${f.id}/Cells`, `form:${f.id} / Cells`);
    }
    if ((info.applications || []).length > 0) {
        addOption(`${dsPrefix}/applications`, "Applications Catalog");
        addOption(`${dsPrefix}/applications/Applications`, "applications / Applications");
        addOption(`${dsPrefix}/applications/Application_Forms`, "applications / Application_Forms");
        addOption(`${dsPrefix}/applications/Application_Reports`, "applications / Application_Reports");
        addOption(`${dsPrefix}/applications/Application_Releases`, "applications / Application_Releases");
    }
    for (const a of info.applications || []) {
        addOption(`${dsPrefix}/apps/${a.id}`, `Application: ${a.name || a.id}`);
        addOption(`${dsPrefix}/app:${a.id}/Application`, `app:${a.id} / Application`);
        addOption(`${dsPrefix}/app:${a.id}/Forms`, `app:${a.id} / Forms`);
        addOption(`${dsPrefix}/app:${a.id}/Reports`, `app:${a.id} / Reports`);
        addOption(`${dsPrefix}/app:${a.id}/Releases`, `app:${a.id} / Releases`);
    }
    if ((info.reports || []).length > 0) {
        addOption(`${dsPrefix}/reports`, "Reports Catalog");
        addOption(`${dsPrefix}/reports/Reports`, "reports / Reports");
        addOption(`${dsPrefix}/reports/Report_Columns`, "reports / Report_Columns");
        addOption(`${dsPrefix}/reports/Report_Breakpoints`, "reports / Report_Breakpoints");
        addOption(`${dsPrefix}/reports/Report_Sections`, "reports / Report_Sections");
        addOption(`${dsPrefix}/reports/Report_Charts`, "reports / Report_Charts");
    }
    for (const r of info.reports || []) {
        addOption(`${dsPrefix}/reports/${r.id}`, `Report: ${r.title || r.id}`);
        addOption(`${dsPrefix}/report:${r.id}/Report`, `report:${r.id} / Report`);
        addOption(`${dsPrefix}/report:${r.id}/Columns`, `report:${r.id} / Columns`);
        addOption(`${dsPrefix}/report:${r.id}/Breakpoints`, `report:${r.id} / Breakpoints`);
        addOption(`${dsPrefix}/report:${r.id}/Sections`, `report:${r.id} / Sections`);
        addOption(`${dsPrefix}/report:${r.id}/Charts`, `report:${r.id} / Charts`);
    }
    for (const rs of info.restDatasources || []) {
        for (const res of rs.resources || []) {
            addOption(`${dsPrefix}/rest:${rs.id}/${res.name}`, `REST: rest:${rs.id} / ${res.name}`);
        }
        if ((rs.operations || []).length > 0) {
            addOption(`${dsPrefix}/rest:${rs.id}/Operations`, `REST Ops: rest:${rs.id} / Operations`);
        }
    }
    for (const ds of info.dsDatasources || []) {
        for (const table of ds.tables || []) {
            addOption(`${dsPrefix}/ds:${ds.id}/${table}`, `Linked: ds:${ds.id} / ${table}`);
            if (ds.resourceUri) {
                const base = String(ds.resourceUri).split(/[?#]/)[0].replace(/\/+$/, "");
                const p = parseDsUriString(base);
                const last = p?.segments?.[p.segments.length - 1] || "";
                const isResRoot = p && ((p.segments.length === 2 && p.segments[0].toLowerCase() === "resources")
                    || (p.segments.length === 4 && p.segments[0].toLowerCase() === "datasheets" && p.segments[2].toLowerCase() === "resources"));
                const isDsRoot = p && (p.segments.length === 1
                    || (p.segments.length === 3 && p.segments[0].toLowerCase() === "datasheets"));
                const targetUri = ((isResRoot || isDsRoot) && last.toLowerCase() !== table.toLowerCase())
                    ? `${base}/${table}`
                    : base;
                addOption(targetUri, `Peer ds:// (${ds.id}): ${table}`);
            }
        }
    }
    for (const prog of info.programmaticDatasources || []) {
        for (const table of prog.tables || []) {
            addOption(`${dsPrefix}/prog:${prog.id}/${table}`, `Programmatic: prog:${prog.id} / ${table}`);
        }
    }
    for (const f of info.fileDatasources || []) {
        for (const table of f.tables || []) {
            addOption(`${dsPrefix}/file:${f.id}/${table}`, `${f.format || "File"}: file:${f.id} / ${table}`);
        }
    }
    for (const res of info.exposedResources || []) {
        if (!res.enabled) continue;
        addOption(res.resourceUri, `Shared (${res.resourceName}): ${res.datasourceId}`);
        const tbls = (res.includedTables && res.includedTables.length > 0) ? res.includedTables : (res.tables || []);
        for (const t of tbls) {
            addOption(`${res.resourceUri}/${t}`, `Shared (${res.resourceName}): ${t}`);
        }
    }
    for (const repo of info.gitRepos || []) {
        for (const vTable of ["Commits", "Branches", "Source_Files"]) {
            addOption(`${dsPrefix}/git:${repo}/${vTable}`, `Git: git:${repo} / ${vTable}`);
        }
    }
    addOption(`${dsPrefix}/site:system/Endpoints`, "Hosted REST Endpoints");
    addOption(`${dsPrefix}/endpoints`, "Hosted REST Endpoints (alias)");
    for (const t of info.systemDatasource?.tables || []) {
        addOption(`${dsPrefix}/site:system/${t.name}`, `System: ${t.name}`);
    }
    for (const h of info.hooks || []) {
        if (!h || !h.hookId) continue;
        const target = `${h.datasourceId || ""}.${h.tableName || ""}${h.columnName ? "." + h.columnName : ""}`;
        addOption(`${dsPrefix}/logic/${h.hookId}`, `Logic: ${h.pluginName || h.hookId} (${target})`);
    }

    els.dsLocationDatalist.innerHTML = "";
    els.dsLocationDatalist.appendChild(frag);
}

export function findRecordedRenameAdvisory(candidateId) {
    const renames = state.siteInfo?.datasourceRenames || [];
    const target = String(candidateId || "").trim().toLowerCase();
    if (!target) return null;
    for (const rec of renames) {
        const oldId = String(rec.oldId || "").toLowerCase();
        if (oldId === target) return rec;
        if (rec.kind === "VIEW" && oldId === `views/${target}`) return rec;
        if (rec.kind === "UPDATE" && oldId === `updates/${target}`) return rec;
    }
    return null;
}

export async function openDatasourceTarget(dsIdArg, tableArg = null, options = {}) {
    const { displayUri = null, queryParams = null } = options;
    const info = state.siteInfo;
    if (!info) return { ok: false, error: "Site info is not loaded yet." };

    const dsId = String(dsIdArg || "").trim();
    const dsLower = dsId.toLowerCase();
    const table = tableArg ? String(tableArg).trim() : null;

    if (dsLower === "site:system" || dsLower === "cell:system") {
        const sysTables = info.systemDatasource?.tables || [];
        const targetName = table || "Datasheets";
        const matched = sysTables.find(t => String(t.name).toLowerCase() === targetName.toLowerCase());
        if (!matched) {
            return { ok: false, error: `System table 'site:system/${targetName}' was not found.` };
        }
        const loaded = await openSystemTable(matched.name, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "views") {
        const viewsList = info.derivedDatasources || [];
        if (!table) {
            if (viewsList.length === 0) {
                return { ok: false, error: "No views are defined in this Datasheet yet." };
            }
            const loaded = await openDerivedTable(viewsList[0], { displayUri, queryParams });
            return { ok: Boolean(loaded) };
        }
        const derived = viewsList.find(d => String(d.id).toLowerCase() === table.toLowerCase());
        if (!derived) {
            const ren = findRecordedRenameAdvisory(`views/${table}`);
            if (ren) {
                return { ok: false, error: ren.advice || `View '${table}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `View '${table}' was not found in this Datasheet.` };
        }
        const loaded = await openDerivedTable(derived, { displayUri, queryParams });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "updates") {
        const updatesList = info.updates || [];
        if (!table) {
            if (updatesList.length === 0) {
                return { ok: false, error: "No updates are defined in this Datasheet yet." };
            }
            const loaded = await appActions.openUpdateView?.(updatesList[0], { displayUri, queryParams });
            return { ok: Boolean(loaded) };
        }
        const upd = updatesList.find(u => String(u.id).toLowerCase() === table.toLowerCase());
        if (!upd) {
            const ren = findRecordedRenameAdvisory(`updates/${table}`);
            if (ren) {
                return { ok: false, error: ren.advice || `Update '${table}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Update '${table}' was not found in this Datasheet.` };
        }
        const loaded = await appActions.openUpdateView?.(upd, { displayUri, queryParams });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "forms") {
        const catalogTables = ["Forms", "Form_Columns", "Form_Rows", "Form_Cells"];
        if (table && catalogTables.some(t => t.toLowerCase() === table.toLowerCase())) {
            const matched = catalogTables.find(t => t.toLowerCase() === table.toLowerCase());
            const loaded = await openFormDatasourceTable("forms", matched, { displayUri });
            return { ok: Boolean(loaded) };
        }
        const formsList = info.forms || [];
        const viewParams = (queryParams && typeof queryParams === "object" && Object.keys(queryParams).length > 0)
            ? { ...queryParams }
            : null;
        if (!table) {
            if (formsList.length === 0) {
                return { ok: false, error: "No forms are defined in this Datasheet yet." };
            }
            const loaded = await openFormView(formsList[0], { displayUri, viewParams });
            return { ok: Boolean(loaded) };
        }
        const matchedForm = formsList.find(f => String(f.id).toLowerCase() === table.toLowerCase());
        if (!matchedForm) {
            return { ok: false, error: `Form '${table}' was not found in this Datasheet.` };
        }
        const loaded = await openFormView(matchedForm, { displayUri, viewParams });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("form:")) {
        const formArg = dsId.slice("form:".length);
        const matchedForm = (info.forms || []).find(f => String(f.id).toLowerCase() === formArg.toLowerCase());
        if (!matchedForm) {
            return { ok: false, error: `Form '${formArg}' was not found in this Datasheet.` };
        }
        const tables = ["Form", "Columns", "Rows", "Cells"];
        const matchedTable = table
            ? tables.find(t => t.toLowerCase() === table.toLowerCase())
            : "Cells";
        if (!matchedTable) {
            return { ok: false, error: `Table '${table}' not found in form:${matchedForm.id}.` };
        }
        const loaded = await openFormDatasourceTable(`form:${matchedForm.id}`, matchedTable, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "applications") {
        const catalogTables = ["Applications", "Application_Forms", "Application_Reports", "Application_Releases"];
        const matchedTable = table
            ? catalogTables.find(t => t.toLowerCase() === table.toLowerCase())
            : "Applications";
        if (!matchedTable) {
            return { ok: false, error: `Table '${table}' not found in applications.` };
        }
        const loaded = await openAppDatasourceTable("applications", matchedTable, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("app:")) {
        const appArg = dsId.slice("app:".length);
        const matchedApp = (info.applications || []).find(a => String(a.id).toLowerCase() === appArg.toLowerCase());
        if (!matchedApp) {
            return { ok: false, error: `Application '${appArg}' was not found in this Datasheet.` };
        }
        const tables = ["Application", "Forms", "Reports", "Releases"];
        const matchedTable = table
            ? tables.find(t => t.toLowerCase() === table.toLowerCase())
            : "Forms";
        if (!matchedTable) {
            return { ok: false, error: `Table '${table}' not found in app:${matchedApp.id}.` };
        }
        const loaded = await openAppDatasourceTable(`app:${matchedApp.id}`, matchedTable, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower === "reports") {
        const catalogTables = ["Reports", "Report_Columns", "Report_Breakpoints", "Report_Sections", "Report_Charts"];
        if (table && catalogTables.some(t => t.toLowerCase() === table.toLowerCase())) {
            const matched = catalogTables.find(t => t.toLowerCase() === table.toLowerCase());
            const loaded = await openReportDatasourceTable("reports", matched, { displayUri });
            return { ok: Boolean(loaded) };
        }
        const reportsList = info.reports || [];
        if (!table) {
            if (reportsList.length === 0) {
                return { ok: false, error: "No reports are defined in this Datasheet yet." };
            }
            const loaded = await openReportView(reportsList[0], { displayUri, filter: queryParams?.filter || "" });
            return { ok: Boolean(loaded) };
        }
        const matchedReport = reportsList.find(r => String(r.id).toLowerCase() === table.toLowerCase());
        if (!matchedReport) {
            return { ok: false, error: `Report '${table}' was not found in this Datasheet.` };
        }
        const loaded = await openReportView(matchedReport, { displayUri, filter: queryParams?.filter || "" });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("report:")) {
        const reportArg = dsId.slice("report:".length);
        const matchedReport = (info.reports || []).find(r => String(r.id).toLowerCase() === reportArg.toLowerCase());
        if (!matchedReport) {
            return { ok: false, error: `Report '${reportArg}' was not found in this Datasheet.` };
        }
        const tables = ["Report", "Columns", "Breakpoints", "Sections", "Charts"];
        const matchedTable = table
            ? tables.find(t => t.toLowerCase() === table.toLowerCase())
            : "Report";
        if (!matchedTable) {
            return { ok: false, error: `Table '${table}' not found in report:${matchedReport.id}.` };
        }
        const loaded = await openReportDatasourceTable(`report:${matchedReport.id}`, matchedTable, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("rest:")) {
        const restId = dsId.slice("rest:".length);
        const rs = (info.restDatasources || []).find(r => String(r.id).toLowerCase() === restId.toLowerCase());
        if (!rs) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `REST datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `REST datasource 'rest:${restId}' was not found in this Datasheet.` };
        }
        if (table && table.toLowerCase() === "operations" && (rs.operations || []).length > 0) {
            const loaded = openRestOperationsGrid(rs, { displayUri });
            return { ok: Boolean(loaded) };
        }
        const resources = rs.resources || [];
        let res = null;
        if (!table) {
            res = resources[0] || null;
            if (!res && (rs.operations || []).length > 0) {
                const loaded = openRestOperationsGrid(rs, { displayUri });
                return { ok: Boolean(loaded) };
            }
        } else {
            const tLower = table.toLowerCase();
            res = resources.find(r => String(r.name || "").toLowerCase() === tLower)
                || resources.find(r => String(r.path || "").replace(/^\/+/, "").toLowerCase() === tLower);
        }
        if (!res) {
            return { ok: false, error: table ? `REST resource '${table}' was not found on rest:${rs.id}.` : `REST datasource rest:${rs.id} has no resources.` };
        }
        if (queryParams && typeof queryParams === "object") {
            for (const [k, v] of Object.entries(queryParams)) {
                state.restParamValues[k] = v;
            }
        }
        const loaded = await openRestResource(rs.id, res, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("git:")) {
        const repoArg = dsId.slice("git:".length);
        const repo = (info.gitRepos || []).find(r => String(r).toLowerCase() === repoArg.toLowerCase());
        if (!repo) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Git repository '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Git repository 'git:${repoArg}' was not found.` };
        }
        const virtualTables = ["Commits", "Branches", "Source_Files"];
        const targetTable = table || "Commits";
        const matched = virtualTables.find(t => t.toLowerCase() === targetTable.toLowerCase());
        if (!matched) {
            return { ok: false, error: `Git virtual table '${targetTable}' was not found (expected Commits, Branches, or Source_Files).` };
        }
        const loaded = await openGitTable(repo, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("ds:")) {
        const linkArg = dsId.slice("ds:".length);
        const linked = (info.dsDatasources || []).find(
            d => String(d.id).toLowerCase() === linkArg.toLowerCase()
                || String(d.datasourceId || "").toLowerCase() === dsLower
        );
        if (!linked) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Linked external datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Linked external datasource 'ds:${linkArg}' was not found in this Datasheet.` };
        }
        const tables = linked.tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in ds:${linked.id}.` : `Linked datasource ds:${linked.id} has no tables.` };
        }
        const loaded = await openDsTable(linked, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("prog:")) {
        const progArg = dsId.slice("prog:".length);
        const prog = (info.programmaticDatasources || []).find(
            p => String(p.id).toLowerCase() === progArg.toLowerCase()
                || String(p.datasourceId || "").toLowerCase() === dsLower
        );
        if (!prog) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `Programmatic datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `Programmatic datasource 'prog:${progArg}' was not found in this Datasheet.` };
        }
        let tables = Array.isArray(prog.tables) ? prog.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/programmatic/${encodeURIComponent(prog.id)}/tables`, {
                actionLabel: `List tables for prog:${prog.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                prog.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in prog:${prog.id}.` : `Programmatic datasource prog:${prog.id} has no tables.` };
        }
        const loaded = await openProgTable(prog, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    if (dsLower.startsWith("file:")) {
        const fileArg = dsId.slice("file:".length);
        const f = (info.fileDatasources || []).find(x => String(x.id).toLowerCase() === fileArg.toLowerCase());
        if (!f) {
            const ren = findRecordedRenameAdvisory(dsId);
            if (ren) {
                return { ok: false, error: ren.advice || `File datasource '${dsId}' was renamed to '${ren.newId}'.` };
            }
            return { ok: false, error: `File datasource 'file:${fileArg}' was not found in this Datasheet.` };
        }
        let tables = Array.isArray(f.tables) ? f.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/files/${encodeURIComponent(f.id)}/tables`, {
                actionLabel: `List tables for file:${f.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                f.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in file:${f.id}.` : `File datasource file:${f.id} has no tables.` };
        }
        const loaded = await openFileTable(f, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    const sqlDs = (info.datasources || []).find(d => String(d.id).toLowerCase() === dsLower);
    if (sqlDs) {
        let tables = Array.isArray(sqlDs.tables) ? sqlDs.tables : null;
        if (!tables || (table && !tables.some(t => String(t).toLowerCase() === table.toLowerCase()))) {
            const tRes = await apiJson(`/api/v1/datasources/${encodeURIComponent(sqlDs.id)}/tables`, {
                actionLabel: `List tables for ${sqlDs.id}`,
                isMutation: false
            });
            if (tRes.ok && Array.isArray(tRes.data?.tables)) {
                tables = tRes.data.tables;
                sqlDs.tables = tables;
            }
        }
        tables = tables || [];
        const matched = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!matched && table && table.toLowerCase() === "sql") {
            const opened = await openSqlSessionPanel(sqlDs.id);
            return { ok: Boolean(opened) };
        }
        if (!matched && table && table.toLowerCase() === "erd") {
            const opened = await appActions.openErdView?.(sqlDs.id, { displayUri });
            return { ok: Boolean(opened) };
        }
        if (!matched) {
            return { ok: false, error: table ? `Table '${table}' was not found in SQL datasource '${sqlDs.id}'.` : `SQL datasource '${sqlDs.id}' has no tables.` };
        }
        const loaded = await openSqlTable(sqlDs.id, matched, { displayUri });
        return { ok: Boolean(loaded) };
    }

    const ren = findRecordedRenameAdvisory(dsId);
    if (ren) {
        return { ok: false, error: ren.advice || `Datasource '${dsId}' was renamed to '${ren.newId}'.` };
    }
    return { ok: false, error: `Datasource '${dsId}' was not found in the active Datasheet.` };
}

export async function resolveLocalResourceSegments(selfSiteId, rawSegments, queryParams = {}, scopedDatasheetId = null) {
    const info = state.siteInfo;
    if (!info) return { ok: false, error: "Site info is not loaded yet." };

    let segments = [...rawSegments];
    if (segments.length >= 3) {
        const last = segments[segments.length - 1].toLowerCase();
        if (last === "rows" || last === "schema") {
            segments = segments.slice(0, -1);
        }
    }

    if (segments.length === 0) {
        const loaded = await openSystemTable("Datasheets");
        return { ok: Boolean(loaded) };
    }

    const effectiveDsId = scopedDatasheetId || getCurrentDatasheetId();
    const scopedPrefix = `ds://${selfSiteId}/datasheets/${encodeURIComponent(effectiveDsId)}`;
    const buildScopedDisplayUri = (suffixParts) => (
        `${scopedPrefix}/${suffixParts.join("/")}`
    );

    const firstLower = segments[0].toLowerCase();

    if (firstLower === "views") {
        const optView = segments[1] || null;
        return await openDatasourceTarget("views", optView, {
            displayUri: optView ? buildScopedDisplayUri(["views", optView]) : null,
            queryParams
        });
    }

    if (firstLower === "updates") {
        const optUpdate = segments[1] || null;
        return await openDatasourceTarget("updates", optUpdate, {
            displayUri: optUpdate ? buildScopedDisplayUri(["updates", optUpdate]) : null,
            queryParams
        });
    }

    if (firstLower === "forms") {
        const optForm = segments[1] || null;
        return openDatasourceTarget("forms", optForm, {
            displayUri: optForm ? buildScopedDisplayUri(["forms", optForm]) : null,
            queryParams
        });
    }

    if (firstLower === "apps") {
        const appsList = info.applications || [];
        const optApp = segments[1] || null;
        const target = optApp
            ? appsList.find(a => String(a.id).toLowerCase() === optApp.toLowerCase())
            : appsList[0];
        if (!target) {
            return {
                ok: false,
                error: optApp
                    ? `Application '${optApp}' was not found in this Datasheet.`
                    : "No applications are defined in this Datasheet yet."
            };
        }
        const loaded = await openAppView(target, {
            displayUri: buildScopedDisplayUri(["apps", target.id]) || `ds://${selfSiteId}/apps/${target.id}`
        });
        return { ok: Boolean(loaded) };
    }

    if (firstLower === "applications") {
        const optTable = segments[1] || "Applications";
        return openDatasourceTarget("applications", optTable, {
            displayUri: buildScopedDisplayUri(["applications", optTable])
        });
    }

    if (firstLower === "reports") {
        const optReport = segments[1] || null;
        return openDatasourceTarget("reports", optReport, {
            displayUri: optReport ? buildScopedDisplayUri(["reports", optReport]) : null,
            queryParams
        });
    }

    if (firstLower === "endpoints") {
        const loaded = await openEndpointsGrid();
        return { ok: Boolean(loaded) };
    }

    if (firstLower === "logic") {
        const hooksList = info.hooks || [];
        const optHook = segments[1] || null;
        if (!optHook) {
            if (hooksList.length > 0) {
                const loaded = await openHookView(hooksList[0], {
                    displayUri: buildScopedDisplayUri(["logic", hooksList[0].hookId]) || `ds://${selfSiteId}/logic/${hooksList[0].hookId}`
                });
                return { ok: Boolean(loaded) };
            }
            const hasHooksTable = (info.systemDatasource?.tables || []).some(t => t.name === "Hooks");
            if (hasHooksTable) {
                const loaded = await openSystemTable("Hooks", null, {
                    displayUri: buildScopedDisplayUri(["logic"])
                });
                return { ok: Boolean(loaded) };
            }
            return { ok: false, error: "No active logic hooks in this Datasheet." };
        }
        const optLower = optHook.toLowerCase();
        const matched = hooksList.find(h => String(h.hookId || "").toLowerCase() === optLower)
            || hooksList.find(h => String(h.pluginName || "").toLowerCase() === optLower);
        if (!matched) {
            return { ok: false, error: `Logic hook '${optHook}' was not found in this Datasheet.` };
        }
        const loaded = await openHookView(matched, {
            displayUri: buildScopedDisplayUri(["logic", matched.hookId]) || `ds://${selfSiteId}/logic/${matched.hookId}`
        });
        return { ok: Boolean(loaded) };
    }

    if (firstLower === "resources") {
        if (segments.length < 2) {
            const hasExposed = (info.systemDatasource?.tables || []).some(t => t.name === "Exposed_Resources");
            if (hasExposed) {
                const loaded = await openSystemTable("Exposed_Resources", null, {
                    displayUri: buildScopedDisplayUri(["resources"])
                });
                return { ok: Boolean(loaded) };
            }
            return { ok: false, error: "Specify a shared resource name after /resources/." };
        }
        const resName = segments[1];
        const optTable = segments[2] || null;
        const exposed = (info.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === resName.toLowerCase()
        );
        if (!exposed) {
            return { ok: false, error: `Shared resource 'resources/${resName}' was not found on site '${selfSiteId}'.` };
        }
        const included = Array.isArray(exposed.includedTables) ? exposed.includedTables : [];
        const fallbackTables = (included.length > 0 ? included : (exposed.tables || []));
        let chosenTable = optTable;
        if (chosenTable) {
            if (included.length > 0) {
                const incMatch = included.find(t => String(t).toLowerCase() === chosenTable.toLowerCase());
                if (!incMatch) {
                    return { ok: false, error: `Table '${chosenTable}' is not exposed by '${exposed.resourceName}'.` };
                }
                chosenTable = incMatch;
            }
        } else {
            chosenTable = fallbackTables[0] || null;
        }
        const displayUri = scopedPrefix
            ? (chosenTable ? `${scopedPrefix}/resources/${exposed.resourceName}/${chosenTable}` : `${scopedPrefix}/resources/${exposed.resourceName}`)
            : null;
        return await openDatasourceTarget(exposed.datasourceId, chosenTable, { displayUri, queryParams });
    }

    if (firstLower.startsWith("rest:") && segments.length > 2) {
        const restPath = segments.slice(1).join("/");
        return await openDatasourceTarget(segments[0], restPath, {
            displayUri: buildScopedDisplayUri(segments),
            queryParams
        });
    }

    if (segments.length >= 3 && segments[1].toLowerCase() === "procedures") {
        const sqlDs = (info.datasources || []).find(d => String(d.id).toLowerCase() === firstLower);
        if (sqlDs) {
            const procName = segments[2];
            const ok = await appActions.openSqlProcedureView?.(sqlDs.id, procName, {
                displayUri: buildScopedDisplayUri(segments)
            });
            return { ok: Boolean(ok) };
        }
    }

    const dsCandidate = segments[0];
    const tableCandidate = segments[1] || null;
    const directRes = await openDatasourceTarget(dsCandidate, tableCandidate, {
        displayUri: buildScopedDisplayUri(segments),
        queryParams
    });
    if (directRes.ok) return directRes;

    // Fallback: match bare shared resource name if unique (e.g. ds://site/<resourceName>[/<table>])
    if (!dsCandidate.includes(":")) {
        const exposed = (info.exposedResources || []).find(
            r => String(r.resourceName || "").toLowerCase() === dsCandidate.toLowerCase()
        );
        if (exposed) {
            return await resolveLocalResourceSegments(
                selfSiteId,
                ["resources", exposed.resourceName, ...(tableCandidate ? [tableCandidate] : [])],
                queryParams,
                scopedDatasheetId
            );
        }
        if (segments.length === 1) {
            const dcLower = dsCandidate.toLowerCase();
            const matchedHook = (info.hooks || []).find(
                h => String(h.pluginName || "").toLowerCase() === dcLower
                    || String(h.hookId || "").toLowerCase() === dcLower
            );
            if (matchedHook) {
                const loaded = await openHookView(matchedHook, {
                    displayUri: buildScopedDisplayUri(["logic", matchedHook.hookId]) || `ds://${selfSiteId}/logic/${matchedHook.hookId}`
                });
                return { ok: Boolean(loaded) };
            }
        }
    }

    return directRes;
}

export async function navigateLocalDsSegments(selfSiteId, rawSegments, queryParams = {}) {
    const info = state.siteInfo;
    if (!info) return { ok: false, error: "Site info is not loaded yet." };

    if (!rawSegments || rawSegments.length === 0) {
        const loaded = await openSystemTable("Datasheets");
        return { ok: Boolean(loaded) };
    }

    if (rawSegments[0].toLowerCase() === "datasheets") {
        if (rawSegments.length === 1) {
            const loaded = await openSystemTable("Datasheets");
            return { ok: Boolean(loaded) };
        }
        const targetWsArg = rawSegments[1];
        const ws = (info.datasheets || []).find(d => String(d.id).toLowerCase() === targetWsArg.toLowerCase());
        if (!ws) {
            return { ok: false, error: `Datasheet '${targetWsArg}' was not found on site '${selfSiteId}'.` };
        }

        const innerSegments = rawSegments.slice(2);
        const currentWsId = getCurrentDatasheetId();

        if (innerSegments.length === 0) {
            if (ws.id !== currentWsId) {
                const switched = await openDatasheet(ws.id, { autoOpenDefault: true });
                if (!switched) return { ok: false, error: `Failed to open Datasheet '${ws.id}'.` };
                return { ok: true };
            }
            if (!state.activeView) {
                return { ok: true };
            }
            if (state.activeView.kind === "system" || state.activeView.kind === "endpoints") {
                saveCurrentViewState();
                clearWorkspaceGrid({ syncLocation: false });
                await loadSiteInfo({ autoOpenDefault: true });
                return { ok: true };
            }
            return { ok: true };
        }

        if (ws.id !== currentWsId) {
            const switched = await openDatasheet(ws.id, { autoOpenDefault: false });
            if (!switched) return { ok: false, error: `Failed to open Datasheet '${ws.id}'.` };
        }
        return await resolveLocalResourceSegments(selfSiteId, innerSegments, queryParams, ws.id);
    }

    return await resolveLocalResourceSegments(selfSiteId, rawSegments, queryParams, getCurrentDatasheetId());
}

export function findMatchingLinkedDs(cleanUriNoQuery, targetSiteId, segments) {
    const linkedList = state.siteInfo?.dsDatasources || [];
    const targetClean = cleanUriNoQuery.replace(/\/+$/, "").toLowerCase();

    for (const ds of linkedList) {
        const dsUriClean = String(ds.resourceUri || "").split(/[?#]/)[0].replace(/\/+$/, "").toLowerCase();
        if (!dsUriClean) continue;
        if (dsUriClean === targetClean) {
            return { ds, table: null };
        }
        if (targetClean.startsWith(`${dsUriClean}/`)) {
            const remainder = cleanUriNoQuery.slice(dsUriClean.length + 1).split("/").filter(Boolean);
            return { ds, table: remainder[0] || null };
        }
    }

    if (segments.length >= 2) {
        const resName = segments[0].toLowerCase() === "resources" ? segments[1] : segments[0];
        const tableHint = segments[0].toLowerCase() === "resources" ? (segments[2] || null) : (segments[1] || null);
        const byCell = linkedList.find(ds => {
            if (!(ds.siteId || ds.cellId) || String(ds.siteId || ds.cellId).toLowerCase() !== targetSiteId.toLowerCase()) return false;
            const parsedLinked = parseDsUriString(ds.resourceUri);
            if (!parsedLinked) return false;
            const linkedName = parsedLinked.segments[0]?.toLowerCase() === "resources"
                ? parsedLinked.segments[1]
                : parsedLinked.segments[0];
            return linkedName && linkedName.toLowerCase() === resName.toLowerCase();
        });
        if (byCell) {
            return { ds: byCell, table: tableHint };
        }
    }
    return null;
}

export function pickUniqueLinkedDsId(suggestedId, targetSiteId, segments) {
    const rawBase = suggestedId || (segments[0]?.toLowerCase() === "resources" ? segments[1] : segments[0]) || targetSiteId || "external";
    const base = String(rawBase).replace(/[^a-zA-Z0-9_-]/g, "-").replace(/^-+|-+$/g, "") || "external";
    const existingIds = new Set((state.siteInfo?.dsDatasources || []).map(d => String(d.id).toLowerCase()));
    if (!existingIds.has(base.toLowerCase())) return base;
    let idx = 2;
    while (existingIds.has(`${base}-${idx}`.toLowerCase())) {
        idx += 1;
    }
    return `${base}-${idx}`;
}

export async function navigateRemoteDsUri(parsed) {
    const { siteId: targetSiteId, segments, cleanUriNoQuery, raw } = parsed;
    const existingMatch = findMatchingLinkedDs(cleanUriNoQuery, targetSiteId, segments);
    if (existingMatch) {
        const { ds, table } = existingMatch;
        const tables = ds.tables || [];
        const resolvedTable = table
            ? tables.find(t => String(t).toLowerCase() === table.toLowerCase())
            : tables[0];
        if (!resolvedTable) {
            return { ok: false, error: table ? `Table '${table}' not found in linked datasource '${ds.datasourceId}'.` : `Linked datasource '${ds.datasourceId}' has no tables.` };
        }
        const loaded = await openDsTable(ds, resolvedTable, { displayUri: cleanUriNoQuery });
        return { ok: Boolean(loaded) };
    }

    const previewRes = await apiJson("/api/v1/ds/preview", {
        method: "POST",
        body: JSON.stringify({ resourceUri: cleanUriNoQuery }),
        actionLabel: `Resolve ${cleanUriNoQuery}`,
        isMutation: false
    });
    if (!previewRes.ok) {
        const peerMap = state.siteInfo?.peers || {};
        const knownPeer = Object.keys(peerMap).some(k => k.toLowerCase() === targetSiteId.toLowerCase());
        const isRenamed = previewRes.status === 410 || previewRes.data?.code === "DATASOURCE_RENAMED";
        const errMsg = isRenamed
            ? formatApiErrorMessage(previewRes.data, previewRes.status)
            : (previewRes.data?.error || `Unable to resolve ${cleanUriNoQuery} (${previewRes.status}).`);
        if (!isRenamed && !knownPeer && typeof openLinkDsModal === "function") {
            openLinkDsModal();
            if (els.dsResourceUri) {
                els.dsResourceUri.value = raw;
                updatePeerUrlHint();
            }
            if (els.dsError) {
                els.dsError.textContent = `${errMsg} Enter the peer Site Base URL to link it.`;
                els.dsError.classList.remove("hidden");
            }
            if (els.dsPeerBaseUrl) els.dsPeerBaseUrl.focus();
        }
        return { ok: false, error: errMsg };
    }

    const preview = previewRes.data || {};
    const linkId = pickUniqueLinkedDsId(preview.suggestedId, targetSiteId, segments);
    const linkRes = await apiJson("/api/v1/ds", {
        method: "POST",
        body: JSON.stringify({ resourceUri: cleanUriNoQuery, id: linkId }),
        actionLabel: `Open external ${cleanUriNoQuery}`,
        isMutation: true
    });
    if (!linkRes.ok) {
        return { ok: false, error: linkRes.data?.error || `Failed to link ${cleanUriNoQuery} (${linkRes.status})` };
    }

    await loadSiteInfo({ autoOpenDefault: false });
    const linked = (state.siteInfo?.dsDatasources || []).find(d => d.id === linkRes.data?.id);
    if (!linked || !Array.isArray(linked.tables) || linked.tables.length === 0) {
        return { ok: false, error: `Linked ${cleanUriNoQuery}, but it returned no tables.` };
    }

    const segTable = segments.length >= 3 && segments[0].toLowerCase() === "resources"
        ? segments[2]
        : (segments.length >= 2 && segments[0].toLowerCase() !== "resources" ? segments[1] : null);
    const resolvedTable = (segTable && linked.tables.find(t => String(t).toLowerCase() === segTable.toLowerCase()))
        || linked.tables[0];

    const loaded = await openDsTable(linked, resolvedTable, { displayUri: cleanUriNoQuery });
    if (loaded) {
        showBanner("ok", `Opened external ${cleanUriNoQuery} as ds:${linked.id}.`);
    }
    return { ok: Boolean(loaded) };
}

export async function navigateToDsUri(rawUri, options = {}) {
    const { fromHistory = false, targetDatasheetId = null } = options;
    const parsed = parseDsUriString(rawUri);
    if (!parsed) {
        setLocationInvalid(true);
        showBanner("error", "Enter a valid ds:// URI (e.g. ds://<siteId>/datasheets/<id> or ds://<siteId>/<datasource>/<table>).");
        return false;
    }

    if (!state.siteInfo) {
        const infoOk = await loadSiteInfo({ autoOpenDefault: false });
        if (!infoOk) return false;
    }

    if (fromHistory) {
        state.isApplyingHistoryNav = true;
    }

    try {
        const selfSiteId = state.siteInfo?.siteId || "";
        const isSelf = !selfSiteId || parsed.siteId.toLowerCase() === selfSiteId.toLowerCase();

        if (fromHistory && targetDatasheetId) {
            const currentWs = getCurrentDatasheetId();
            const isDatasheetRoute = isSelf && parsed.segments[0]?.toLowerCase() === "datasheets";
            if (!isDatasheetRoute && targetDatasheetId !== currentWs) {
                await openDatasheet(targetDatasheetId, { autoOpenDefault: false });
            }
        }

        const result = isSelf
            ? await navigateLocalDsSegments(selfSiteId, parsed.segments, parsed.queryParams)
            : await navigateRemoteDsUri(parsed);

        if (!result || !result.ok) {
            setLocationInvalid(true);
            if (result?.error) {
                showBanner("error", result.error);
            }
            return false;
        }

        setLocationInvalid(false);
        syncLocationBar({ force: true, recordHistory: !fromHistory });
        return true;
    } finally {
        if (fromHistory) {
            state.isApplyingHistoryNav = false;
            updateHistoryNavButtons();
        }
    }
}

export function navigateToWorkspaceHome(options = {}) {
    const { recordHistory = true, clearLastDisplayed = true } = options;
    if (state.activeView) {
        saveCurrentViewState();
    }
    clearBanner();
    setLocationInvalid(false);
    clearWorkspaceGrid({ syncLocation: false, clearLastDisplayed });
    syncLocationBar({ force: true, recordHistory });
    return true;
}

export async function navigateHistoryBy(delta) {
    const nextIndex = state.navHistoryIndex + delta;
    if (nextIndex < 0 || nextIndex >= state.navHistory.length) return false;
    const entry = state.navHistory[nextIndex];
    if (!entry || !entry.uri) return false;

    const prevIndex = state.navHistoryIndex;
    state.navHistoryIndex = nextIndex;
    updateHistoryNavButtons();

    let ok = false;
    if (entry.isHome) {
        state.isApplyingHistoryNav = true;
        try {
            const currentWs = getCurrentDatasheetId();
            if (entry.datasheetId && entry.datasheetId !== currentWs) {
                const switched = await openDatasheet(entry.datasheetId, { autoOpenDefault: false });
                if (switched) {
                    ok = navigateToWorkspaceHome({ recordHistory: false, clearLastDisplayed: true });
                }
            } else {
                ok = navigateToWorkspaceHome({ recordHistory: false, clearLastDisplayed: true });
            }
        } finally {
            state.isApplyingHistoryNav = false;
            updateHistoryNavButtons();
        }
    } else {
        ok = await navigateToDsUri(entry.uri, {
            fromHistory: true,
            targetDatasheetId: entry.datasheetId || null
        });
    }
    if (!ok) {
        state.navHistoryIndex = prevIndex;
        updateHistoryNavButtons();
    }
    return ok;
}

export function wireLocationBarEvents() {
    // Browser-style ds:// location bar & history events
    if (els.dsLocationForm) {
        els.dsLocationForm.addEventListener("submit", (e) => {
            e.preventDefault();
            void navigateToDsUri(els.dsLocationInput?.value || "");
        });
    }
    if (els.dsLocationInput) {
        els.dsLocationInput.addEventListener("input", () => {
            setLocationInvalid(false);
        });
        els.dsLocationInput.addEventListener("focus", () => {
            els.dsLocationInput.select();
        });
        els.dsLocationInput.addEventListener("keydown", (e) => {
            if (e.key === "Escape") {
                e.preventDefault();
                setLocationInvalid(false);
                els.dsLocationInput.value = getCurrentResourceUri();
                els.dsLocationInput.blur();
            }
        });
    }
    if (els.dsLocationCopyBtn) {
        els.dsLocationCopyBtn.addEventListener("click", async () => {
            const uri = getCurrentResourceUri() || (els.dsLocationInput?.value || "").trim();
            if (!uri) return;
            await copyText(uri);
            els.dsLocationCopyBtn.textContent = "Copied";
            els.dsLocationCopyBtn.classList.add("copied");
            window.setTimeout(() => {
                if (els.dsLocationCopyBtn) {
                    els.dsLocationCopyBtn.textContent = "Copy";
                    els.dsLocationCopyBtn.classList.remove("copied");
                }
            }, 1200);
            showBanner("ok", `Copied ${uri}`);
        });
    }
    if (els.locBackBtn) {
        els.locBackBtn.addEventListener("click", () => void navigateHistoryBy(-1));
    }
    if (els.locForwardBtn) {
        els.locForwardBtn.addEventListener("click", () => void navigateHistoryBy(1));
    }
    if (els.locHomeBtn) {
        els.locHomeBtn.addEventListener("click", () => {
            navigateToWorkspaceHome({ recordHistory: true, clearLastDisplayed: true });
        });
    }
}
