import { actions as appActions } from "./actions.js";
import { apiJson, fetchSchemaColumnsForDatasourceTable, fetchTablesForDatasource } from "./api.js";
import { collectAllDatasources } from "../shared/datasource-meta.js";
import { createInlineFilterFieldBuilder, createRuntimeFilterController } from "../shared/filter-expression-builder.js";
import { closeWorkspacePanel, els, openWorkspacePanel } from "./dom.js";
import { clearWorkspaceGrid, collectUniqueGroups, loadCellInfo } from "./sidebar.js";
import { state } from "./state.js";
import {
    confirmDestructiveAction,
    escapeHtml,
    formatApiErrorMessage,
    getActiveBindableTarget,
    showBanner
} from "./utils.js";
import { openReportDatasourceTable, openReportView } from "./views-loader.js";
import {
    downloadReportExport as downloadReportFile,
    ensurePlotlyLoaded,
    isDarkThemeActive,
    mountChartsIntoContainer,
    purgeMountedReportCharts,
    renderEvaluatedReportIntoElement,
    startReportChartThemeObserver
} from "./report-renderer.js";
import { ensureGridLayout, ReportGridDesigner } from "./report-grid-designer.js";

export { ensurePlotlyLoaded };

const CHART_TYPES_2D = [
    "BAR", "STACKED_BAR", "HORIZONTAL_BAR", "LINE", "AREA", "STACKED_AREA",
    "PIE", "DONUT", "SCATTER", "BUBBLE", "HISTOGRAM", "BOX",
    "WATERFALL", "HEATMAP", "RADAR", "GAUGE"
];
const CHART_TYPES_3D = [
    "BAR_3D", "STACKED_BAR_3D", "LINE_3D", "SCATTER_3D", "SURFACE_3D", "PIE_3D"
];
const ALL_CHART_TYPES = [...CHART_TYPES_2D, ...CHART_TYPES_3D];
const AGGREGATE_TYPES = ["NONE", "COUNT", "DISTINCT_COUNT", "SUM", "AVG", "MIN", "MAX", "MEDIAN", "STDDEV"];
const VALUE_FORMATS = ["AUTO", "TEXT", "INTEGER", "DECIMAL", "CURRENCY", "PERCENT", "DATE", "TIMESTAMP", "BOOLEAN"];
const SECTION_TYPES = [
    "TITLE_BANNER", "KPI_SUMMARY_BAR", "RICH_TEXT", "DETAIL_TABLE",
    "SUMMARY_TABLE", "CHART", "SUB_DATASET_TABLE", "PAGE_BREAK", "DIVIDER"
];
const SECTION_PLACEMENTS = ["REPORT_HEADER", "BODY", "REPORT_FOOTER"];

let availableSourceTablesCache = [];
let availableSourceFieldsCache = [];
let activeReportGeneralFilterBuilder = null;
let reportFilterController = null;
let gridDesigner = null;

function ensureGridDesigner() {
    if (gridDesigner) return gridDesigner;
    gridDesigner = new ReportGridDesigner({
        els,
        getDraft: () => state.reportEditorDraft,
        setDraft: (d) => { state.reportEditorDraft = d; },
        getState: () => state,
        getSourceFields: () => availableSourceFieldsCache,
        getSourceTables: () => availableSourceTablesCache,
        refreshSourceTables: (dsId) => refreshSourceTablesForDraft(dsId),
        refreshSourceSchema: (draft) => refreshSourceSchemaForDraft(draft),
        rebuildFromStructured: () => convertReportEditorMode("GRID", { forceConvert: true }),
        openCodeForReport: (draft) => appActions.openCodeForReport?.(draft),
        setStatus: (kind, msg) => setReportEditorStatus(kind, msg),
        isEditingSavedReport: () => Boolean(state.reportEditingId),
        renderCodeBehindTab: (host, draft) => renderReportCodeBehindTab(host, draft)
    });
    gridDesigner.wireEvents();
    return gridDesigner;
}

function syncReportEditorModeUi(mode) {
    const isGrid = mode === "GRID";
    state.reportEditorMode = isGrid ? "GRID" : "STRUCTURED";
    els.reportEditorModeStructuredBtn?.classList.toggle("active", !isGrid);
    els.reportEditorModeGridBtn?.classList.toggle("active", isGrid);
    els.reportEditorTabs?.classList.toggle("hidden", isGrid);
    els.reportEditorTabBody?.classList.toggle("hidden", isGrid);
    if (els.reportEditorSubtitleHint) {
        els.reportEditorSubtitleHint.textContent = isGrid
            ? "Design banded grid layouts for headers, break sections, body rows, and footers. All settings live in slide-out drawers."
            : "Configure datasources, header/footer bands, formatted & computed columns, multi-level breakpoints, sections, and 2D/3D charts.";
    }
    const gd = ensureGridDesigner();
    gd.setVisible(isGrid);
    if (isGrid) {
        if (state.reportEditorDraft) {
            state.reportEditorDraft.definitionMode = "GRID";
            ensureGridLayout(state.reportEditorDraft);
        }
        gd.render();
    } else {
        if (state.reportEditorDraft) {
            state.reportEditorDraft.definitionMode = "STRUCTURED";
        }
        renderReportEditorTabContent();
    }
}

async function convertReportEditorMode(targetMode, { forceConvert = false } = {}) {
    const draft = state.reportEditorDraft;
    if (!draft) return;
    if (!forceConvert && state.reportEditorMode === targetMode) return;

    if (targetMode === "GRID") {
        if (draft.gridLayout && !forceConvert) {
            draft.definitionMode = "GRID";
            syncReportEditorModeUi("GRID");
            return;
        }
        setReportEditorStatus("info", "Converting report definition to banded grid layout…");
        const res = await apiJson("/api/v1/reports/convert-mode", {
            method: "POST",
            body: JSON.stringify({ targetMode: "GRID", report: draft }),
            actionLabel: "Convert report to Grid mode",
            isMutation: false
        });
        if (!res.ok) {
            setReportEditorStatus("error", formatApiErrorMessage(res.data, "Failed converting report to Grid mode"));
            return;
        }
        state.reportEditorDraft = normalizeDraftFromReport(res.data.report);
        state.reportEditorDraft.definitionMode = "GRID";
        setReportEditorStatus("ok", "Converted to banded Grid Layout mode.");
        syncReportEditorModeUi("GRID");
        ensureGridDesigner().open();
        return;
    }

    setReportEditorStatus("info", "Converting banded grid layout back to structured mode…");
    const res = await apiJson("/api/v1/reports/convert-mode", {
        method: "POST",
        body: JSON.stringify({ targetMode: "STRUCTURED", report: draft }),
        actionLabel: "Convert report to Structured mode",
        isMutation: false
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Failed converting report to Structured mode"));
        return;
    }
    state.reportEditorDraft = normalizeDraftFromReport(res.data.report);
    state.reportEditorDraft.definitionMode = "STRUCTURED";
    const warnings = Array.isArray(res.data.warnings) ? res.data.warnings : [];
    setReportEditorStatus(
        warnings.length > 0 ? "warn" : "ok",
        warnings.length > 0 ? `Converted with notes: ${warnings.join(" · ")}` : "Converted to Structured mode."
    );
    syncReportEditorModeUi("STRUCTURED");
}

function setReportEditorStatus(kind, msg) {
    if (!els.reportEditorStatus) return;
    if (!msg) {
        els.reportEditorStatus.textContent = "";
        els.reportEditorStatus.className = "inline-status hidden";
        return;
    }
    els.reportEditorStatus.textContent = msg;
    els.reportEditorStatus.className = `inline-status ${kind || "info"}`;
}

export async function renderReportViewer(reportSummary, options = {}) {
    if (!els.reportViewerBody || !reportSummary) return false;
    startReportChartThemeObserver();
    purgeMountedReportCharts(els.reportViewerBody);

    const filter = options.filter != null ? String(options.filter) : (state.reportRuntimeFilter || "");
    if (options.resetFilterUi) {
        reportFilterController?.resetForReport(reportSummary.id, filter);
    }
    const payload = {
        filter: filter.trim() || null,
        viewParams: options.viewParams || {},
        darkThemeCharts: isDarkThemeActive()
    };
    if (els.reportViewerMeta) {
        els.reportViewerMeta.textContent = "Executing report…";
    }
    const res = await apiJson(`/api/v1/reports/${encodeURIComponent(reportSummary.id)}/preview`, {
        method: "POST",
        body: JSON.stringify(payload),
        actionLabel: `Execute report '${reportSummary.id}'`,
        isMutation: false
    });
    if (!res.ok) {
        if (!res.networkError) {
            const msg = formatApiErrorMessage(res.data, `Failed executing report (${res.status})`);
            els.reportViewerBody.innerHTML = `<div class="inline-status error">${escapeHtml(msg)}</div>`;
            showBanner("error", msg);
        }
        return false;
    }

    const evaluated = res.data;
    state.activeReportEvaluated = evaluated;
    reportFilterController?.setFields(evaluated.filterFields, {
        reportId: reportSummary.id,
        fallbackColumns: evaluated.columns
    });
    if (els.reportViewerMeta) {
        const src = evaluated.report?.datasourceId
            ? `${evaluated.report.datasourceId}.${evaluated.report.tableName}`
            : "Unbound";
        els.reportViewerMeta.textContent = `${evaluated.totalRowCount ?? 0} rows · ${(evaluated.charts ? Object.keys(evaluated.charts).length : 0)} charts · ${src}`;
    }
    const chartCollector = [];
    renderEvaluatedReportIntoElement(els.reportViewerBody, evaluated, chartCollector);
    await mountChartsIntoContainer(els.reportViewerBody, chartCollector, reportSummary.id, { authToken: state.authToken });
    return true;
}

async function downloadReportExportFormat(format) {
    if (state.activeView?.kind !== "report") return;
    const viewParams = state.activeReportEvaluated?.report?.viewParameters || state.activeView?.meta?.viewParameters || null;
    await downloadReportFile({
        reportId: state.activeView.id,
        format,
        filter: reportFilterController ? reportFilterController.getValue() : (els.reportFilterInput?.value || "").trim(),
        viewParams,
        authToken: state.authToken,
        formatApiErrorMessage,
        showBanner
    });
}

function collectAvailableDatasources() {
    return collectAllDatasources(state.cellInfo, {
        includeGit: false,
        includeSystemChildren: false,
        includeCountsInViewsLabel: true
    });
}

function createEmptyReportDraft(seedTarget = null) {
    const defaultId = seedTarget?.tableName
        ? `${seedTarget.tableName.toLowerCase().replace(/[^a-z0-9._-]+/g, "-")}-report`
        : "new-summary-report";
    return {
        id: defaultId,
        title: seedTarget?.tableName ? `${seedTarget.tableName} Summary Report` : "New Summary Report",
        subtitle: "",
        group: null,
        description: "",
        codeBehind: null,
        datasourceId: seedTarget?.datasourceId || "",
        tableName: seedTarget?.tableName || "",
        viewParameters: {},
        filter: "",
        pageSetup: {
            pageSize: "A4",
            orientation: "PORTRAIT",
            marginTopMm: 16,
            marginRightMm: 14,
            marginBottomMm: 16,
            marginLeftMm: 14,
            theme: "EXECUTIVE",
            accentColor: "#1d4ed8",
            fontFamily: "SANS"
        },
        header: {
            visible: true,
            title: "{{report.title}}",
            subtitle: "{{report.subtitle}}",
            leftText: "{{datasource}} / {{table}}",
            centerText: "",
            rightText: "Generated {{date}}",
            richContent: "",
            showGeneratedDate: true,
            showPageNumber: false,
            showPageCount: false,
            showLogo: true
        },
        footer: {
            visible: true,
            leftText: "Cell Summary Report",
            centerText: "Rows: {{rowCount}}",
            rightText: "Page {{page}} of {{pages}}",
            richContent: "",
            showGeneratedDate: true,
            showPageNumber: true,
            showPageCount: true,
            showLogo: false
        },
        columns: [],
        breakpoints: [],
        sections: [],
        charts: [],
        summaryBar: {
            enabled: true,
            label: "Grand Totals",
            position: "BOTH",
            showRowCount: true,
            metrics: []
        },
        properties: {}
    };
}

function normalizeDraftFromReport(r) {
    const copy = structuredClone(r || {});
    delete copy.uri;
    delete copy.reportDatasourceId;
    delete copy.columnCount;
    delete copy.breakpointCount;
    delete copy.sectionCount;
    delete copy.chartCount;
    return {
        ...createEmptyReportDraft(),
        ...copy,
        pageSetup: { ...createEmptyReportDraft().pageSetup, ...(copy.pageSetup || {}) },
        header: { ...createEmptyReportDraft().header, ...(copy.header || {}) },
        footer: { ...createEmptyReportDraft().footer, ...(copy.footer || {}) },
        columns: Array.isArray(copy.columns) ? copy.columns : [],
        breakpoints: Array.isArray(copy.breakpoints) ? copy.breakpoints : [],
        sections: Array.isArray(copy.sections) ? copy.sections : [],
        charts: Array.isArray(copy.charts) ? copy.charts : [],
        summaryBar: {
            ...createEmptyReportDraft().summaryBar,
            ...(copy.summaryBar || {}),
            metrics: Array.isArray(copy.summaryBar?.metrics) ? copy.summaryBar.metrics : []
        }
    };
}

async function refreshSourceTablesForDraft(dsId) {
    if (!dsId) {
        availableSourceTablesCache = [];
        return [];
    }
    try {
        availableSourceTablesCache = await fetchTablesForDatasource(dsId);
    } catch {
        availableSourceTablesCache = [];
    }
    return availableSourceTablesCache;
}

function buildFallbackReportFields(draft) {
    const cols = Array.isArray(draft?.columns) ? draft.columns : [];
    return cols
        .filter(c => c && !c.expression && c.fieldName)
        .map(c => {
            const fmt = String(c.format || "AUTO").toUpperCase();
            const dataType = fmt === "INTEGER" ? "INTEGER"
                : (fmt === "DECIMAL" || fmt === "CURRENCY" || fmt === "PERCENT") ? "DECIMAL"
                    : fmt === "BOOLEAN" ? "BOOLEAN"
                        : fmt === "DATE" ? "DATE"
                            : fmt === "TIMESTAMP" ? "TIMESTAMP"
                                : "STRING";
            return {
                name: String(c.fieldName),
                label: c.label ? String(c.label) : String(c.fieldName),
                dataType,
                sampleValues: []
            };
        });
}

async function refreshSourceSchemaForDraft(draft) {
    if (!draft?.datasourceId || !draft?.tableName) {
        availableSourceFieldsCache = buildFallbackReportFields(draft);
        return availableSourceFieldsCache;
    }
    try {
        const fetched = await fetchSchemaColumnsForDatasourceTable(draft.datasourceId, draft.tableName);
        availableSourceFieldsCache = fetched.length > 0 ? fetched : buildFallbackReportFields(draft);
    } catch {
        availableSourceFieldsCache = buildFallbackReportFields(draft);
    }
    return availableSourceFieldsCache;
}

function renderReportEditorTabContent() {
    const container = els.reportEditorTabBody;
    const draft = state.reportEditorDraft;
    if (!container || !draft) return;

    document.querySelectorAll('[data-report-tab]').forEach(btn => {
        btn.classList.toggle("active", btn.dataset.reportTab === state.reportEditorTab);
    });

    const tab = state.reportEditorTab || "general";
    if (tab !== "general") {
        activeReportGeneralFilterBuilder = null;
    }
    if (tab === "general") {
        const dsOptions = collectAvailableDatasources();
        const hasCurrentDs = draft.datasourceId && dsOptions.some(d => d.id.toLowerCase() === draft.datasourceId.toLowerCase());
        const tableList = availableSourceTablesCache || [];
        container.innerHTML = `
            <div class="rpt-editor-grid">
                <label class="form-field"><span>Report ID</span>
                    <input id="rpt-ed-id" type="text" value="${escapeHtml(draft.id || "")}" placeholder="sales-executive-summary">
                </label>
                <label class="form-field"><span>Title</span>
                    <input id="rpt-ed-title" type="text" value="${escapeHtml(draft.title || "")}" placeholder="Sales Executive Summary">
                </label>
                <label class="form-field"><span>Subtitle</span>
                    <input id="rpt-ed-subtitle" type="text" value="${escapeHtml(draft.subtitle || "")}" placeholder="Optional subtitle">
                </label>
                <label class="form-field"><span>Group (optional)</span>
                    <input id="rpt-ed-group" type="text" list="reports-group-datalist" value="${escapeHtml(draft.group || "")}" placeholder="e.g. Sales/Invoicing">
                    <datalist id="reports-group-datalist">
                        ${collectUniqueGroups(state.cellInfo?.reports || []).map(g => `<option value="${escapeHtml(g)}"></option>`).join("")}
                    </datalist>
                </label>
                <label class="form-field"><span>Primary Datasource</span>
                    <select id="rpt-ed-ds">
                        <option value="">-- Unbound / Sections Only --</option>
                        ${!hasCurrentDs && draft.datasourceId ? `<option value="${escapeHtml(draft.datasourceId)}" selected>${escapeHtml(draft.datasourceId)}</option>` : ""}
                        ${dsOptions.map(d => `<option value="${escapeHtml(d.id)}" ${d.id.toLowerCase() === (draft.datasourceId || "").toLowerCase() ? "selected" : ""}>${escapeHtml(d.label)}</option>`).join("")}
                    </select>
                </label>
                <label class="form-field"><span>Table or View Name</span>
                    <input id="rpt-ed-table" type="text" list="rpt-ed-table-list" value="${escapeHtml(draft.tableName || "")}" placeholder="Inventory">
                    <datalist id="rpt-ed-table-list">
                        ${tableList.map(t => `<option value="${escapeHtml(t)}">`).join("")}
                    </datalist>
                </label>
                <label class="form-field"><span>Page Size</span>
                    <select id="rpt-ed-pagesize">
                        ${["A4", "LETTER", "LEGAL"].map(p => `<option value="${p}" ${(draft.pageSetup?.pageSize || "A4") === p ? "selected" : ""}>${p}</option>`).join("")}
                    </select>
                </label>
                <label class="form-field"><span>Orientation</span>
                    <select id="rpt-ed-orient">
                        ${["PORTRAIT", "LANDSCAPE"].map(o => `<option value="${o}" ${(draft.pageSetup?.orientation || "PORTRAIT") === o ? "selected" : ""}>${o}</option>`).join("")}
                    </select>
                </label>
                <label class="form-field"><span>Document Theme</span>
                    <select id="rpt-ed-theme">
                        ${["EXECUTIVE", "MODERN", "CORPORATE", "MINIMAL"].map(t => `<option value="${t}" ${(draft.pageSetup?.theme || "EXECUTIVE") === t ? "selected" : ""}>${t}</option>`).join("")}
                    </select>
                </label>
                <label class="form-field"><span>Accent Color</span>
                    <input id="rpt-ed-accent" type="color" value="${escapeHtml(draft.pageSetup?.accentColor || "#1d4ed8")}">
                </label>
                <label class="form-field"><span>Font Family</span>
                    <select id="rpt-ed-font">
                        ${["SANS", "SERIF", "MONO"].map(f => `<option value="${f}" ${(draft.pageSetup?.fontFamily || "SANS") === f ? "selected" : ""}>${f}</option>`).join("")}
                    </select>
                </label>
            </div>
            <div class="form-field rpt-editor-filter-field">
                <div class="fb-field-header">
                    <label for="rpt-ed-filter">Default Filter Expression</label>
                    <div id="rpt-ed-filter-toggle"></div>
                </div>
                <input id="rpt-ed-filter" type="text" value="${escapeHtml(draft.filter || "")}" placeholder="status == 'ACTIVE' and stock > 0">
                <div id="rpt-ed-filter-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
            </div>
            <label class="form-field"><span>Description</span>
                <textarea id="rpt-ed-desc" rows="2" placeholder="Optional report description…">${escapeHtml(draft.description || "")}</textarea>
            </label>
        `;
        const filterInputEl = container.querySelector("#rpt-ed-filter");
        activeReportGeneralFilterBuilder = createInlineFilterFieldBuilder({
            idPrefix: "rpt-ed-filter",
            toggleHostEl: container.querySelector("#rpt-ed-filter-toggle"),
            builderHostEl: container.querySelector("#rpt-ed-filter-builder"),
            dialect: "predicate",
            fields: availableSourceFieldsCache,
            getValue: () => draft.filter || "",
            setValue: (expr) => {
                draft.filter = expr;
                if (filterInputEl) filterInputEl.value = expr;
            },
            setLiteralVisible: (vis) => filterInputEl?.classList.toggle("hidden", !vis),
            onChange: (expr) => { draft.filter = expr; },
            focusLiteral: () => filterInputEl?.focus()
        });
        container.querySelector("#rpt-ed-id").addEventListener("input", e => { draft.id = e.target.value; });
        container.querySelector("#rpt-ed-title").addEventListener("input", e => { draft.title = e.target.value; });
        container.querySelector("#rpt-ed-subtitle").addEventListener("input", e => { draft.subtitle = e.target.value; });
        container.querySelector("#rpt-ed-group").addEventListener("input", e => { draft.group = e.target.value.trim() || null; });
        container.querySelector("#rpt-ed-desc").addEventListener("input", e => { draft.description = e.target.value; });
        filterInputEl.addEventListener("input", e => { draft.filter = e.target.value; });
        container.querySelector("#rpt-ed-pagesize").addEventListener("change", e => { draft.pageSetup.pageSize = e.target.value; });
        container.querySelector("#rpt-ed-orient").addEventListener("change", e => { draft.pageSetup.orientation = e.target.value; });
        container.querySelector("#rpt-ed-theme").addEventListener("change", e => { draft.pageSetup.theme = e.target.value; });
        container.querySelector("#rpt-ed-accent").addEventListener("input", e => { draft.pageSetup.accentColor = e.target.value; });
        container.querySelector("#rpt-ed-font").addEventListener("change", e => { draft.pageSetup.fontFamily = e.target.value; });
        const tableInputEl = container.querySelector("#rpt-ed-table");
        tableInputEl.addEventListener("input", e => { draft.tableName = e.target.value; });
        tableInputEl.addEventListener("change", async () => {
            const fields = await refreshSourceSchemaForDraft(draft);
            activeReportGeneralFilterBuilder?.setFields(fields);
        });
        container.querySelector("#rpt-ed-ds").addEventListener("change", async e => {
            draft.datasourceId = e.target.value;
            const tables = await refreshSourceTablesForDraft(draft.datasourceId);
            if (tables.length > 0 && !tables.includes(draft.tableName)) {
                draft.tableName = tables[0];
            }
            await refreshSourceSchemaForDraft(draft);
            renderReportEditorTabContent();
        });
        return;
    }

    if (tab === "bands") {
        const hdr = draft.header || {};
        const ftr = draft.footer || {};
        const sb = draft.summaryBar || {};
        container.innerHTML = `
            <div class="rpt-list-card">
                <div class="rpt-list-card-head">
                    <strong>Header Band</strong>
                    <label><input id="rpt-hdr-vis" type="checkbox" ${hdr.visible !== false ? "checked" : ""}> Visible</label>
                </div>
                <div class="rpt-editor-grid">
                    <label class="form-field"><span>Left Text</span><input id="rpt-hdr-left" type="text" value="${escapeHtml(hdr.leftText || "")}"></label>
                    <label class="form-field"><span>Center Text</span><input id="rpt-hdr-center" type="text" value="${escapeHtml(hdr.centerText || "")}"></label>
                    <label class="form-field"><span>Right Text</span><input id="rpt-hdr-right" type="text" value="${escapeHtml(hdr.rightText || "")}"></label>
                </div>
                <label class="form-field"><span>Header Rich Narrative (Markdown)</span><textarea id="rpt-hdr-rich" rows="2">${escapeHtml(hdr.richContent || "")}</textarea></label>
            </div>
            <div class="rpt-list-card">
                <div class="rpt-list-card-head">
                    <strong>Footer Band</strong>
                    <label><input id="rpt-ftr-vis" type="checkbox" ${ftr.visible !== false ? "checked" : ""}> Visible</label>
                </div>
                <div class="rpt-editor-grid">
                    <label class="form-field"><span>Left Text</span><input id="rpt-ftr-left" type="text" value="${escapeHtml(ftr.leftText || "")}"></label>
                    <label class="form-field"><span>Center Text</span><input id="rpt-ftr-center" type="text" value="${escapeHtml(ftr.centerText || "")}"></label>
                    <label class="form-field"><span>Right Text</span><input id="rpt-ftr-right" type="text" value="${escapeHtml(ftr.rightText || "")}"></label>
                </div>
            </div>
            <div class="rpt-list-card">
                <div class="rpt-list-card-head">
                    <strong>Grand Summary Bar</strong>
                    <div class="rpt-list-card-actions">
                        <label><input id="rpt-sb-en" type="checkbox" ${sb.enabled !== false ? "checked" : ""}> Enabled</label>
                        <button id="rpt-sb-add-metric" class="btn btn-mini btn-secondary" type="button">+ KPI Metric</button>
                    </div>
                </div>
                <div class="rpt-editor-grid">
                    <label class="form-field"><span>Label</span><input id="rpt-sb-label" type="text" value="${escapeHtml(sb.label || "Grand Totals")}"></label>
                    <label class="form-field"><span>Placement</span>
                        <select id="rpt-sb-pos">
                            ${["TOP", "BOTTOM", "BOTH"].map(p => `<option value="${p}" ${(sb.position || "BOTH") === p ? "selected" : ""}>${p}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field"><span>Row Count</span>
                        <select id="rpt-sb-rows">
                            <option value="true" ${sb.showRowCount !== false ? "selected" : ""}>Show Row Count</option>
                            <option value="false" ${sb.showRowCount === false ? "selected" : ""}>Hide Row Count</option>
                        </select>
                    </label>
                </div>
                <div id="rpt-sb-metrics-list" class="rpt-list-stack"></div>
            </div>
        `;
        container.querySelector("#rpt-hdr-vis").addEventListener("change", e => { hdr.visible = e.target.checked; });
        container.querySelector("#rpt-hdr-left").addEventListener("input", e => { hdr.leftText = e.target.value; });
        container.querySelector("#rpt-hdr-center").addEventListener("input", e => { hdr.centerText = e.target.value; });
        container.querySelector("#rpt-hdr-right").addEventListener("input", e => { hdr.rightText = e.target.value; });
        container.querySelector("#rpt-hdr-rich").addEventListener("input", e => { hdr.richContent = e.target.value; });
        container.querySelector("#rpt-ftr-vis").addEventListener("change", e => { ftr.visible = e.target.checked; });
        container.querySelector("#rpt-ftr-left").addEventListener("input", e => { ftr.leftText = e.target.value; });
        container.querySelector("#rpt-ftr-center").addEventListener("input", e => { ftr.centerText = e.target.value; });
        container.querySelector("#rpt-ftr-right").addEventListener("input", e => { ftr.rightText = e.target.value; });
        container.querySelector("#rpt-sb-en").addEventListener("change", e => { sb.enabled = e.target.checked; });
        container.querySelector("#rpt-sb-label").addEventListener("input", e => { sb.label = e.target.value; });
        container.querySelector("#rpt-sb-pos").addEventListener("change", e => { sb.position = e.target.value; });
        container.querySelector("#rpt-sb-rows").addEventListener("change", e => { sb.showRowCount = e.target.value === "true"; });

        const mHost = container.querySelector("#rpt-sb-metrics-list");
        (sb.metrics || []).forEach((m, idx) => {
            const row = document.createElement("div");
            row.className = "rpt-editor-grid";
            row.innerHTML = `
                <input data-k="label" type="text" value="${escapeHtml(m.label || "")}" placeholder="KPI Label">
                <input data-k="fieldName" type="text" value="${escapeHtml(m.fieldName || "")}" placeholder="Field Name">
                <select data-k="aggregate">${AGGREGATE_TYPES.filter(a => a !== "NONE").map(a => `<option value="${a}" ${m.aggregate === a ? "selected" : ""}>${a}</option>`).join("")}</select>
                <select data-k="format">${VALUE_FORMATS.map(f => `<option value="${f}" ${(m.format || "AUTO") === f ? "selected" : ""}>${f}</option>`).join("")}</select>
                <button data-remove-metric="${idx}" class="btn btn-mini btn-danger" type="button">Remove</button>
            `;
            row.querySelectorAll("[data-k]").forEach(inp => {
                inp.addEventListener("input", () => { m[inp.dataset.k] = inp.value; });
            });
            row.querySelector("[data-remove-metric]").addEventListener("click", () => {
                sb.metrics.splice(idx, 1);
                renderReportEditorTabContent();
            });
            mHost.appendChild(row);
        });
        container.querySelector("#rpt-sb-add-metric").addEventListener("click", () => {
            sb.metrics.push({ id: `kpi-${sb.metrics.length + 1}`, label: "Total", fieldName: "", aggregate: "SUM", format: "AUTO", currencySymbol: "$", decimals: 2 });
            renderReportEditorTabContent();
        });
        return;
    }

    if (tab === "columns") {
        renderColumnsTab(container, draft);
        return;
    }
    if (tab === "breakpoints") {
        renderBreakpointsTab(container, draft);
        return;
    }
    if (tab === "sections") {
        renderSectionsTab(container, draft);
        return;
    }
    if (tab === "charts") {
        renderChartsTab(container, draft);
        return;
    }
    if (tab === "codeBehind") {
        renderReportCodeBehindTab(container, draft);
    }
}

let reportPluginsCache = [];

async function renderReportCodeBehindTab(container, draft) {
    const cb = draft.codeBehind || {
        enabled: false,
        pluginName: "",
        runtime: "jvm-inprocess",
        gitRepo: "",
        gitCommitHash: "",
        sourcePath: "",
        subscribedEvents: [],
        config: {}
    };
    const ensureCb = () => {
        if (!draft.codeBehind) {
            draft.codeBehind = {
                enabled: false,
                pluginName: "",
                runtime: "jvm-inprocess",
                gitRepo: null,
                gitCommitHash: null,
                sourcePath: null,
                subscribedEvents: [],
                config: {}
            };
        }
        return draft.codeBehind;
    };
    const events = ["BEFORE_EXECUTE", "TRANSFORM_ROWS", "AFTER_EVALUATE", "CUSTOM"];
    const selectedSet = new Set(Array.isArray(cb.subscribedEvents) ? cb.subscribedEvents : []);
    container.innerHTML = `
        <div class="subpanel">
            <div class="subpanel-header-row">
                <span class="ds-section-label">Report Code-Behind Plugin</span>
                <div class="form-grid-toolbar">
                    <select id="rpt-cb-scaffold-lang" class="form-compact-select" aria-label="Scaffold language">
                        <option value="java">Java</option>
                        <option value="python">Python</option>
                        <option value="js">JavaScript</option>
                    </select>
                    <button id="rpt-cb-scaffold-btn" class="btn btn-mini btn-primary" type="button">Scaffold Starter Code</button>
                    <button id="rpt-cb-inspect-btn" class="btn btn-mini btn-secondary" type="button">Inspect</button>
                    <button id="rpt-cb-open-code-btn" class="btn btn-mini btn-secondary" type="button">&lt;/&gt; Open Code</button>
                </div>
            </div>
            <label class="form-check">
                <input id="rpt-cb-enabled" type="checkbox" ${cb.enabled && cb.pluginName ? "checked" : ""}>
                <span>Enable code-behind hooks during report preview and export</span>
            </label>
            <div class="rpt-editor-grid" style="margin-top:8px;">
                <label class="form-field"><span>Plugin Name</span>
                    <input id="rpt-cb-plugin" type="text" list="rpt-cb-plugin-list" value="${escapeHtml(cb.pluginName || "")}" placeholder="QuarterlyReportPlugin">
                    <datalist id="rpt-cb-plugin-list">
                        ${reportPluginsCache.map(p => `<option value="${escapeHtml(p.pluginName)}"></option>`).join("")}
                    </datalist>
                </label>
                <label class="form-field"><span>Runtime</span>
                    <select id="rpt-cb-runtime">
                        ${["jvm-inprocess", "jvm-container", "python", "js"].map(rt => `<option value="${rt}" ${(cb.runtime || "jvm-inprocess") === rt ? "selected" : ""}>${rt}</option>`).join("")}
                    </select>
                </label>
                <label class="form-field"><span>Git Repo (blank for live code/)</span>
                    <input id="rpt-cb-git-repo" type="text" value="${escapeHtml(cb.gitRepo || "")}" placeholder="code">
                </label>
                <label class="form-field"><span>Git Commit (optional)</span>
                    <input id="rpt-cb-git-commit" type="text" value="${escapeHtml(cb.gitCommitHash || "")}" placeholder="live">
                </label>
                <label class="form-field"><span>Source Path (auto-managed by group)</span>
                    <input id="rpt-cb-source-path" type="text" value="${escapeHtml(cb.sourcePath || "")}" readonly placeholder="Auto-populated on scaffold">
                </label>
            </div>
            <div class="form-field" style="margin-top:8px;">
                <span>Subscribed Events (leave all unchecked to receive every event)</span>
                <div id="rpt-cb-events" class="preset-row">
                    ${events.map(ev => `<label class="form-check"><input type="checkbox" data-rpt-cb-event="${ev}" ${selectedSet.has(ev) ? "checked" : ""}><span>${ev}</span></label>`).join("")}
                </div>
            </div>
            <div id="rpt-cb-info" class="inline-status hidden" style="margin-top:8px;"></div>
        </div>
    `;
    const infoBox = container.querySelector("#rpt-cb-info");
    const showInfo = (kind, msg) => {
        if (!infoBox) return;
        infoBox.textContent = msg;
        infoBox.className = `inline-status ${kind}`;
    };

    container.querySelector("#rpt-cb-enabled")?.addEventListener("change", e => {
        ensureCb().enabled = e.target.checked;
    });
    container.querySelector("#rpt-cb-plugin")?.addEventListener("input", e => {
        const val = e.target.value.trim();
        if (val) {
            const c = ensureCb();
            c.pluginName = val;
        } else if (draft.codeBehind) {
            draft.codeBehind.pluginName = null;
        }
    });
    container.querySelector("#rpt-cb-runtime")?.addEventListener("change", e => {
        ensureCb().runtime = e.target.value;
    });
    container.querySelector("#rpt-cb-git-repo")?.addEventListener("input", e => {
        ensureCb().gitRepo = e.target.value.trim() || null;
    });
    container.querySelector("#rpt-cb-git-commit")?.addEventListener("input", e => {
        ensureCb().gitCommitHash = e.target.value.trim() || null;
    });
    container.querySelectorAll("[data-rpt-cb-event]").forEach(box => {
        box.addEventListener("change", () => {
            ensureCb().subscribedEvents = Array.from(container.querySelectorAll("[data-rpt-cb-event]:checked"))
                .map(el => el.getAttribute("data-rpt-cb-event"))
                .filter(Boolean);
        });
    });

    container.querySelector("#rpt-cb-open-code-btn")?.addEventListener("click", () => {
        void appActions.openCodeForReport?.(draft);
    });
    container.querySelector("#rpt-cb-inspect-btn")?.addEventListener("click", async () => {
        const pluginName = draft.codeBehind?.pluginName;
        if (!pluginName) {
            showInfo("warn", "Enter or select a plugin name first.");
            return;
        }
        const reportId = state.reportEditingId || draft.id;
        if (!state.reportEditingId) {
            showInfo("warn", "Save the report before inspecting its code-behind binding.");
            return;
        }
        const res = await apiJson(`/api/v1/reports/${encodeURIComponent(reportId)}/code-behind/describe`, {
            method: "POST",
            body: JSON.stringify({
                pluginName,
                runtime: draft.codeBehind?.runtime || "jvm-inprocess",
                gitRepo: draft.codeBehind?.gitRepo || null,
                gitCommitHash: draft.codeBehind?.gitCommitHash || null
            }),
            isMutation: false
        });
        if (!res.ok) {
            showInfo("error", formatApiErrorMessage(res.data, "Inspect failed"));
            return;
        }
        const evs = (res.data?.supportedEvents || []).join(", ") || "none";
        const handlers = (res.data?.handlers || []).join(", ") || "none";
        showInfo("ok", `${res.data?.description || pluginName} · Events: ${evs} · Handlers: ${handlers}`);
    });
    container.querySelector("#rpt-cb-scaffold-btn")?.addEventListener("click", async () => {
        const reportId = state.reportEditingId;
        if (!reportId) {
            showInfo("warn", "Save the report first so code-behind can be scaffolded into its group package.");
            return;
        }
        const lang = container.querySelector("#rpt-cb-scaffold-lang")?.value || "java";
        const res = await apiJson(`/api/v1/reports/${encodeURIComponent(reportId)}/code-behind/scaffold`, {
            method: "POST",
            body: JSON.stringify({
                language: lang,
                pluginName: draft.codeBehind?.pluginName || null,
                gitRepo: draft.codeBehind?.gitRepo || null
            }),
            actionLabel: `Scaffold report code-behind (${lang})`,
            isMutation: true
        });
        if (!res.ok) {
            showInfo("error", formatApiErrorMessage(res.data, "Scaffold failed"));
            return;
        }
        draft.codeBehind = {
            enabled: true,
            pluginName: res.data.pluginName,
            runtime: res.data.runtime || "jvm-inprocess",
            gitRepo: res.data.gitRepo || null,
            gitCommitHash: res.data.gitCommitHash || null,
            sourcePath: res.data.filePath || null,
            subscribedEvents: draft.codeBehind?.subscribedEvents || [],
            config: draft.codeBehind?.config || {}
        };
        if (typeof appActions.refreshCodeWorkspaceState === "function") {
            await appActions.refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
        }
        renderReportEditorTabContent();
        showInfo("ok", `Scaffolded ${res.data.pluginName} at ${res.data.filePath}. Save the report to persist the binding.`);
    });

    // Refresh plugin list asynchronously
    const pluginsRes = await apiJson("/api/v1/reports/code-behind/plugins", { isMutation: false, skipDisconnectModal: true });
    if (pluginsRes.ok && Array.isArray(pluginsRes.data?.plugins)) {
        reportPluginsCache = pluginsRes.data.plugins;
        const dl = container.querySelector("#rpt-cb-plugin-list");
        if (dl) {
            dl.innerHTML = reportPluginsCache.map(p => `<option value="${escapeHtml(p.pluginName)}"></option>`).join("");
        }
    }
}

function renderListHeaderWithAdd(container, title, addBtnId, addLabel) {
    const bar = document.createElement("div");
    bar.className = "rpt-list-card-head";
    bar.innerHTML = `<strong>${escapeHtml(title)}</strong><button id="${addBtnId}" class="btn btn-mini btn-primary" type="button">${escapeHtml(addLabel)}</button>`;
    container.appendChild(bar);
}

function attachCardMoveAndRemove(cardHead, list, idx, rerender) {
    const actions = document.createElement("div");
    actions.className = "rpt-list-card-actions";
    if (idx > 0) {
        const upBtn = document.createElement("button");
        upBtn.type = "button";
        upBtn.className = "btn btn-mini btn-secondary";
        upBtn.textContent = "↑";
        upBtn.addEventListener("click", () => {
            [list[idx - 1], list[idx]] = [list[idx], list[idx - 1]];
            rerender();
        });
        actions.appendChild(upBtn);
    }
    if (idx < list.length - 1) {
        const dnBtn = document.createElement("button");
        dnBtn.type = "button";
        dnBtn.className = "btn btn-mini btn-secondary";
        dnBtn.textContent = "↓";
        dnBtn.addEventListener("click", () => {
            [list[idx + 1], list[idx]] = [list[idx], list[idx + 1]];
            rerender();
        });
        actions.appendChild(dnBtn);
    }
    const rmBtn = document.createElement("button");
    rmBtn.type = "button";
    rmBtn.className = "btn btn-mini btn-danger";
    rmBtn.textContent = "Remove";
    rmBtn.addEventListener("click", () => {
        list.splice(idx, 1);
        rerender();
    });
    actions.appendChild(rmBtn);
    cardHead.appendChild(actions);
}

function renderColumnsTab(container, draft) {
    container.innerHTML = "";
    renderListHeaderWithAdd(container, `Columns (${draft.columns.length})`, "rpt-add-col-btn", "+ Add Column");
    const stack = document.createElement("div");
    stack.className = "rpt-list-stack";
    draft.columns.forEach((c, idx) => {
        const card = document.createElement("div");
        card.className = "rpt-list-card";
        const head = document.createElement("div");
        head.className = "rpt-list-card-head";
        const lbl = document.createElement("strong");
        lbl.textContent = c.fieldName ? `${c.label || c.fieldName} (${c.fieldName})` : `Column #${idx + 1}`;
        head.appendChild(lbl);
        attachCardMoveAndRemove(head, draft.columns, idx, renderReportEditorTabContent);
        card.appendChild(head);

        const grid = document.createElement("div");
        grid.className = "rpt-editor-grid";
        grid.innerHTML = `
            <label class="form-field"><span>Field Name</span><input data-f="fieldName" type="text" value="${escapeHtml(c.fieldName || "")}"></label>
            <label class="form-field"><span>Label</span><input data-f="label" type="text" value="${escapeHtml(c.label || "")}"></label>
            <label class="form-field"><span>Formula Expression (optional)</span><input data-f="expression" type="text" value="${escapeHtml(c.expression || "")}" placeholder="price * stock"></label>
            <label class="form-field"><span>Format</span><select data-f="format">${VALUE_FORMATS.map(f => `<option value="${f}" ${(c.format || "AUTO") === f ? "selected" : ""}>${f}</option>`).join("")}</select></label>
            <label class="form-field"><span>Align</span><select data-f="align">${["LEFT", "CENTER", "RIGHT"].map(a => `<option value="${a}" ${(c.align || "LEFT") === a ? "selected" : ""}>${a}</option>`).join("")}</select></label>
            <label class="form-field"><span>Aggregate</span><select data-f="aggregate">${AGGREGATE_TYPES.map(a => `<option value="${a}" ${(c.aggregate || "NONE") === a ? "selected" : ""}>${a}</option>`).join("")}</select></label>
            <label class="form-field"><span>Sort</span><select data-f="sortDirection">${["NONE", "ASC", "DESC"].map(s => `<option value="${s}" ${(c.sortDirection || "NONE") === s ? "selected" : ""}>${s}</option>`).join("")}</select></label>
            <label class="form-field"><span>Visible</span><select data-f="visible"><option value="true" ${c.visible !== false ? "selected" : ""}>Yes</option><option value="false" ${c.visible === false ? "selected" : ""}>No</option></select></label>
        `;
        grid.querySelectorAll("[data-f]").forEach(el => {
            el.addEventListener("input", () => {
                const k = el.dataset.f;
                c[k] = k === "visible" ? el.value === "true" : el.value;
            });
        });
        card.appendChild(grid);
        stack.appendChild(card);
    });
    container.appendChild(stack);
    container.querySelector("#rpt-add-col-btn").addEventListener("click", () => {
        draft.columns.push({
            fieldName: `col_${draft.columns.length + 1}`,
            label: `Column ${draft.columns.length + 1}`,
            expression: "",
            format: "AUTO",
            currencySymbol: "$",
            align: "LEFT",
            visible: true,
            sortDirection: "NONE",
            aggregate: "NONE"
        });
        renderReportEditorTabContent();
    });
}

function renderBreakpointsTab(container, draft) {
    container.innerHTML = "";
    renderListHeaderWithAdd(container, `Grouping Breakpoints (${draft.breakpoints.length})`, "rpt-add-bp-btn", "+ Add Breakpoint");
    const stack = document.createElement("div");
    stack.className = "rpt-list-stack";
    draft.breakpoints.forEach((bp, idx) => {
        const card = document.createElement("div");
        card.className = "rpt-list-card";
        const head = document.createElement("div");
        head.className = "rpt-list-card-head";
        const lbl = document.createElement("strong");
        lbl.textContent = `Level ${idx + 1}: ${bp.label || bp.fieldName}`;
        head.appendChild(lbl);
        attachCardMoveAndRemove(head, draft.breakpoints, idx, renderReportEditorTabContent);
        card.appendChild(head);

        const grid = document.createElement("div");
        grid.className = "rpt-editor-grid";
        grid.innerHTML = `
            <label class="form-field"><span>Group Field</span><input data-f="fieldName" type="text" value="${escapeHtml(bp.fieldName || "")}"></label>
            <label class="form-field"><span>Label</span><input data-f="label" type="text" value="${escapeHtml(bp.label || "")}"></label>
            <label class="form-field"><span>Sort Direction</span><select data-f="sortDirection">${["ASC", "DESC"].map(s => `<option value="${s}" ${(bp.sortDirection || "ASC") === s ? "selected" : ""}>${s}</option>`).join("")}</select></label>
            <label class="form-field"><span>Header Template</span><input data-f="headerTemplate" type="text" value="${escapeHtml(bp.headerTemplate || "{{label}}: {{value}} ({{count}})")}"></label>
            <label class="form-field"><span>Subtotal Label</span><input data-f="subtotalLabel" type="text" value="${escapeHtml(bp.subtotalLabel || "Subtotal — {{value}}")}"></label>
            <label class="form-field"><span>Subtotal Bar</span><select data-f="showSubtotalBar"><option value="true" ${bp.showSubtotalBar !== false ? "selected" : ""}>Show</option><option value="false" ${bp.showSubtotalBar === false ? "selected" : ""}>Hide</option></select></label>
            <label class="form-field"><span>Hide Detail Rows</span><select data-f="hideDetailRows"><option value="false" ${bp.hideDetailRows !== true ? "selected" : ""}>Show Detail</option><option value="true" ${bp.hideDetailRows === true ? "selected" : ""}>Summary Only</option></select></label>
            <label class="form-field"><span>Page Break Before</span><select data-f="pageBreakBefore"><option value="false" ${bp.pageBreakBefore !== true ? "selected" : ""}>No</option><option value="true" ${bp.pageBreakBefore === true ? "selected" : ""}>Yes</option></select></label>
        `;
        grid.querySelectorAll("[data-f]").forEach(el => {
            el.addEventListener("input", () => {
                const k = el.dataset.f;
                bp[k] = (k === "showSubtotalBar" || k === "hideDetailRows" || k === "pageBreakBefore")
                    ? el.value === "true"
                    : el.value;
            });
        });
        card.appendChild(grid);
        stack.appendChild(card);
    });
    container.appendChild(stack);
    container.querySelector("#rpt-add-bp-btn").addEventListener("click", () => {
        draft.breakpoints.push({
            id: `bp-${draft.breakpoints.length + 1}`,
            fieldName: draft.columns[0]?.fieldName || "category",
            label: "Group",
            sortDirection: "ASC",
            showGroupHeader: true,
            headerTemplate: "{{label}}: {{value}} ({{count}})",
            showSubtotalBar: true,
            subtotalLabel: "Subtotal — {{value}}",
            pageBreakBefore: false,
            pageBreakAfter: false,
            keepTogether: true,
            hideDetailRows: false,
            summaryMetrics: []
        });
        renderReportEditorTabContent();
    });
}

function renderSectionsTab(container, draft) {
    container.innerHTML = "";
    renderListHeaderWithAdd(container, `Composable Sections (${draft.sections.length})`, "rpt-add-sec-btn", "+ Add Section");
    const stack = document.createElement("div");
    stack.className = "rpt-list-stack";
    draft.sections.forEach((sec, idx) => {
        const card = document.createElement("div");
        card.className = "rpt-list-card";
        const head = document.createElement("div");
        head.className = "rpt-list-card-head";
        const lbl = document.createElement("strong");
        lbl.textContent = `${sec.sectionType || "RICH_TEXT"} — ${sec.title || sec.id}`;
        head.appendChild(lbl);
        attachCardMoveAndRemove(head, draft.sections, idx, renderReportEditorTabContent);
        card.appendChild(head);

        const grid = document.createElement("div");
        grid.className = "rpt-editor-grid";
        grid.innerHTML = `
            <label class="form-field"><span>Section ID</span><input data-f="id" type="text" value="${escapeHtml(sec.id || "")}"></label>
            <label class="form-field"><span>Type</span><select data-f="sectionType">${SECTION_TYPES.map(t => `<option value="${t}" ${(sec.sectionType || "RICH_TEXT") === t ? "selected" : ""}>${t}</option>`).join("")}</select></label>
            <label class="form-field"><span>Placement</span><select data-f="placement">${SECTION_PLACEMENTS.map(p => `<option value="${p}" ${(sec.placement || "BODY") === p ? "selected" : ""}>${p}</option>`).join("")}</select></label>
            <label class="form-field"><span>Title</span><input data-f="title" type="text" value="${escapeHtml(sec.title || "")}"></label>
            <label class="form-field"><span>Subtitle</span><input data-f="subtitle" type="text" value="${escapeHtml(sec.subtitle || "")}"></label>
            <label class="form-field"><span>Chart IDs (comma-sep)</span><input data-f="chartIdsStr" type="text" value="${escapeHtml((sec.chartIds || []).join(", "))}" placeholder="chart-1, chart-2"></label>
            <label class="form-field"><span>Sub-Dataset Datasource</span><input data-f="datasourceId" type="text" value="${escapeHtml(sec.datasourceId || "")}" placeholder="Optional"></label>
            <label class="form-field"><span>Sub-Dataset Table</span><input data-f="tableName" type="text" value="${escapeHtml(sec.tableName || "")}" placeholder="Optional"></label>
        `;
        grid.querySelectorAll("[data-f]").forEach(el => {
            el.addEventListener("input", () => {
                const k = el.dataset.f;
                if (k === "chartIdsStr") {
                    sec.chartIds = el.value.split(",").map(s => s.trim()).filter(Boolean);
                } else {
                    sec[k] = el.value;
                }
            });
        });
        card.appendChild(grid);

        const secTypeUpper = String(sec.sectionType || "RICH_TEXT").toUpperCase();
        if (secTypeUpper !== "PAGE_BREAK" && secTypeUpper !== "DIVIDER") {
            const filterField = document.createElement("div");
            filterField.className = "form-field rpt-editor-filter-field";
            const filterHead = document.createElement("div");
            filterHead.className = "fb-field-header";
            const filterLbl = document.createElement("label");
            filterLbl.htmlFor = `rpt-sec-filter-${idx}`;
            filterLbl.textContent = "Filter Expression (optional)";
            const toggleHost = document.createElement("div");
            toggleHost.dataset.secFilterToggle = String(idx);
            filterHead.append(filterLbl, toggleHost);

            const filterInp = document.createElement("input");
            filterInp.id = `rpt-sec-filter-${idx}`;
            filterInp.type = "text";
            filterInp.dataset.f = "filter";
            filterInp.dataset.secFilterIdx = String(idx);
            filterInp.value = sec.filter || "";
            filterInp.placeholder = "Optional section filter, e.g. status = 'ACTIVE'";
            filterInp.addEventListener("input", () => { sec.filter = filterInp.value; });

            const builderHost = document.createElement("div");
            builderHost.className = "rpt-fb-panel rpt-fb-inline hidden";

            filterField.append(filterHead, filterInp, builderHost);
            card.appendChild(filterField);

            const secBuilder = createInlineFilterFieldBuilder({
                idPrefix: `rpt-sec-filter-${idx}`,
                toggleHostEl: toggleHost,
                builderHostEl: builderHost,
                dialect: "predicate",
                fields: availableSourceFieldsCache,
                getValue: () => sec.filter || "",
                setValue: (expr) => {
                    sec.filter = expr;
                    filterInp.value = expr;
                },
                setLiteralVisible: (vis) => filterInp.classList.toggle("hidden", !vis),
                onChange: (expr) => { sec.filter = expr; },
                focusLiteral: () => filterInp.focus()
            });

            const loadSecFields = () => {
                if (sec.datasourceId && sec.tableName) {
                    void fetchSchemaColumnsForDatasourceTable(sec.datasourceId, sec.tableName).then(cols => {
                        if (builderHost.isConnected) {
                            secBuilder.setFields(cols.length > 0 ? cols : availableSourceFieldsCache);
                        }
                    });
                } else {
                    secBuilder.setFields(availableSourceFieldsCache);
                }
            };
            if (sec.datasourceId && sec.tableName) {
                loadSecFields();
            }
            grid.querySelector('[data-f="datasourceId"]')?.addEventListener("change", loadSecFields);
            grid.querySelector('[data-f="tableName"]')?.addEventListener("change", loadSecFields);
        }

        const contentField = document.createElement("label");
        contentField.className = "form-field";
        contentField.innerHTML = `<span>Markdown Narrative Content (tokens: {{rowCount}}, {{agg:SUM(field)}})</span><textarea rows="2">${escapeHtml(sec.content || "")}</textarea>`;
        contentField.querySelector("textarea").addEventListener("input", e => {
            sec.content = e.target.value;
        });
        card.appendChild(contentField);
        stack.appendChild(card);
    });
    container.appendChild(stack);
    container.querySelector("#rpt-add-sec-btn").addEventListener("click", () => {
        draft.sections.push({
            id: `sec-${draft.sections.length + 1}`,
            sectionType: "RICH_TEXT",
            placement: "BODY",
            title: "Section",
            subtitle: "",
            content: "Summary over **{{rowCount}}** records.",
            chartIds: [],
            metrics: [],
            columns: [],
            visible: true
        });
        renderReportEditorTabContent();
    });
}

function renderChartsTab(container, draft) {
    container.innerHTML = "";
    renderListHeaderWithAdd(container, `2D & 3D Charts (${draft.charts.length})`, "rpt-add-chart-btn", "+ Add Chart");
    const stack = document.createElement("div");
    stack.className = "rpt-list-stack";
    draft.charts.forEach((ch, idx) => {
        const card = document.createElement("div");
        card.className = "rpt-list-card";
        const head = document.createElement("div");
        head.className = "rpt-list-card-head";
        const lbl = document.createElement("strong");
        lbl.textContent = `${ch.chartType || "BAR"} — ${ch.title || ch.id}`;
        head.appendChild(lbl);
        attachCardMoveAndRemove(head, draft.charts, idx, renderReportEditorTabContent);
        card.appendChild(head);

        const grid = document.createElement("div");
        grid.className = "rpt-editor-grid";
        grid.innerHTML = `
            <label class="form-field"><span>Chart ID</span><input data-f="id" type="text" value="${escapeHtml(ch.id || "")}"></label>
            <label class="form-field"><span>Title</span><input data-f="title" type="text" value="${escapeHtml(ch.title || "")}"></label>
            <label class="form-field"><span>Chart Type (2D &amp; 3D)</span>
                <select data-f="chartType">
                    <optgroup label="2D Charts">${CHART_TYPES_2D.map(t => `<option value="${t}" ${ch.chartType === t ? "selected" : ""}>${t}</option>`).join("")}</optgroup>
                    <optgroup label="3D Charts">${CHART_TYPES_3D.map(t => `<option value="${t}" ${ch.chartType === t ? "selected" : ""}>${t}</option>`).join("")}</optgroup>
                </select>
            </label>
            <label class="form-field"><span>Category / X Field</span><input data-f="categoryField" type="text" value="${escapeHtml(ch.categoryField || "")}"></label>
            <label class="form-field"><span>Series / Group Field</span><input data-f="seriesField" type="text" value="${escapeHtml(ch.seriesField || "")}"></label>
            <label class="form-field"><span>Value / Y Fields (comma-sep)</span><input data-f="valueFieldsStr" type="text" value="${escapeHtml((ch.valueFields || []).join(", "))}"></label>
            <label class="form-field"><span>Z Field (3D Scatter / Line)</span><input data-f="zField" type="text" value="${escapeHtml(ch.zField || "")}"></label>
            <label class="form-field"><span>Aggregate</span><select data-f="aggregate">${AGGREGATE_TYPES.map(a => `<option value="${a}" ${(ch.aggregate || "SUM") === a ? "selected" : ""}>${a}</option>`).join("")}</select></label>
            <label class="form-field"><span>X Axis Label</span><input data-f="xAxisLabel" type="text" value="${escapeHtml(ch.xAxisLabel || "")}"></label>
            <label class="form-field"><span>Y Axis Label</span><input data-f="yAxisLabel" type="text" value="${escapeHtml(ch.yAxisLabel || "")}"></label>
            <label class="form-field"><span>Z Axis Label (3D)</span><input data-f="zAxisLabel" type="text" value="${escapeHtml(ch.zAxisLabel || "")}"></label>
            <label class="form-field"><span>3D Camera Elev / Azim</span><input data-f="cameraPair" type="text" value="${escapeHtml(`${ch.cameraElevation ?? 28}, ${ch.cameraAzimuth ?? 42}`)}"></label>
        `;
        grid.querySelectorAll("[data-f]").forEach(el => {
            el.addEventListener("input", () => {
                const k = el.dataset.f;
                if (k === "valueFieldsStr") {
                    ch.valueFields = el.value.split(",").map(s => s.trim()).filter(Boolean);
                } else if (k === "cameraPair") {
                    const [elev, azim] = el.value.split(",").map(n => Number.parseFloat(n.trim()));
                    if (Number.isFinite(elev)) ch.cameraElevation = elev;
                    if (Number.isFinite(azim)) ch.cameraAzimuth = azim;
                } else {
                    ch[k] = el.value;
                }
            });
        });
        card.appendChild(grid);

        const chartFilterField = document.createElement("div");
        chartFilterField.className = "form-field rpt-editor-filter-field";
        const chartFilterHead = document.createElement("div");
        chartFilterHead.className = "fb-field-header";
        const chartFilterLbl = document.createElement("label");
        chartFilterLbl.htmlFor = `rpt-chart-filter-${idx}`;
        chartFilterLbl.textContent = "Filter Expression (optional)";
        const chartToggleHost = document.createElement("div");
        chartToggleHost.dataset.chartFilterToggle = String(idx);
        chartFilterHead.append(chartFilterLbl, chartToggleHost);

        const chartFilterInp = document.createElement("input");
        chartFilterInp.id = `rpt-chart-filter-${idx}`;
        chartFilterInp.type = "text";
        chartFilterInp.dataset.f = "filter";
        chartFilterInp.dataset.chartFilterIdx = String(idx);
        chartFilterInp.value = ch.filter || "";
        chartFilterInp.placeholder = "Optional chart filter, e.g. stock > 0";
        chartFilterInp.addEventListener("input", () => { ch.filter = chartFilterInp.value; });

        const chartBuilderHost = document.createElement("div");
        chartBuilderHost.className = "rpt-fb-panel rpt-fb-inline hidden";

        chartFilterField.append(chartFilterHead, chartFilterInp, chartBuilderHost);
        card.appendChild(chartFilterField);

        const chartBuilder = createInlineFilterFieldBuilder({
            idPrefix: `rpt-chart-filter-${idx}`,
            toggleHostEl: chartToggleHost,
            builderHostEl: chartBuilderHost,
            dialect: "predicate",
            fields: availableSourceFieldsCache,
            getValue: () => ch.filter || "",
            setValue: (expr) => {
                ch.filter = expr;
                chartFilterInp.value = expr;
            },
            setLiteralVisible: (vis) => chartFilterInp.classList.toggle("hidden", !vis),
            onChange: (expr) => { ch.filter = expr; },
            focusLiteral: () => chartFilterInp.focus()
        });
        if (ch.datasourceId && ch.tableName) {
            void fetchSchemaColumnsForDatasourceTable(ch.datasourceId, ch.tableName).then(cols => {
                if (chartBuilderHost.isConnected) {
                    chartBuilder.setFields(cols.length > 0 ? cols : availableSourceFieldsCache);
                }
            });
        }

        stack.appendChild(card);
    });
    container.appendChild(stack);
    container.querySelector("#rpt-add-chart-btn").addEventListener("click", () => {
        draft.charts.push({
            id: `chart-${draft.charts.length + 1}`,
            title: `Chart ${draft.charts.length + 1}`,
            chartType: ALL_CHART_TYPES[0],
            categoryField: draft.columns[0]?.fieldName || "",
            valueFields: draft.columns[1]?.fieldName ? [draft.columns[1].fieldName] : [],
            aggregate: "SUM",
            showLegend: true,
            showDataLabels: false,
            width: 680,
            height: 360
        });
        renderReportEditorTabContent();
    });
}

export async function openReportEditor(reportOrNull = null, options = {}) {
    if (!els.reportEditorPanel) return;
    setReportEditorStatus("", "");
    const isNew = !reportOrNull || !reportOrNull.id || options.forceNew === true;
    state.reportEditingId = isNew ? null : reportOrNull.id;
    state.reportEditorTab = "general";

    if (!isNew) {
        state.reportEditorDraft = normalizeDraftFromReport(reportOrNull);
    } else if (options.seedTarget) {
        state.reportEditorDraft = createEmptyReportDraft(options.seedTarget);
    } else {
        state.reportEditorDraft = createEmptyReportDraft();
    }

    if (els.reportEditorTitle) {
        els.reportEditorTitle.textContent = isNew
            ? "New Summary Report Designer"
            : `Edit Summary Report: ${state.reportEditorDraft.title || state.reportEditorDraft.id}`;
    }
    if (els.reportEditorDuplicateBtn) els.reportEditorDuplicateBtn.classList.toggle("hidden", isNew);
    if (els.reportEditorOpenDsBtn) els.reportEditorOpenDsBtn.classList.toggle("hidden", isNew);
    if (els.reportEditorDeleteBtn) els.reportEditorDeleteBtn.classList.toggle("hidden", isNew);

    await refreshSourceTablesForDraft(state.reportEditorDraft.datasourceId);
    await refreshSourceSchemaForDraft(state.reportEditorDraft);
    const startMode = (!isNew && String(state.reportEditorDraft.definitionMode || "").toUpperCase() === "GRID" && state.reportEditorDraft.gridLayout)
        ? "GRID"
        : "STRUCTURED";
    ensureGridDesigner().open();
    syncReportEditorModeUi(startMode);
    openWorkspacePanel(els.reportEditorPanel);
}

async function autoBuildReportFromCurrentSource() {
    const draft = state.reportEditorDraft;
    if (!draft) return;
    if (!draft.datasourceId || !draft.tableName) {
        setReportEditorStatus("error", "Select a primary Datasource and Table/View first.");
        if (state.reportEditorMode === "GRID") ensureGridDesigner().openSettingsForMissingId();
        return;
    }
    setReportEditorStatus("info", "Inspecting schema and auto-building summary report…");
    const res = await apiJson("/api/v1/reports/generate", {
        method: "POST",
        body: JSON.stringify({
            id: draft.id,
            title: draft.title,
            datasourceId: draft.datasourceId,
            tableName: draft.tableName,
            includeCharts: true,
            save: false
        }),
        actionLabel: "Auto-build report from table",
        isMutation: false
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Failed auto-building report"));
        return;
    }
    const prevGroup = draft.group;
    const prevCodeBehind = draft.codeBehind;
    state.reportEditorDraft = normalizeDraftFromReport(res.data.report);
    if (prevGroup && !state.reportEditorDraft.group) {
        state.reportEditorDraft.group = prevGroup;
    }
    if (prevCodeBehind && !state.reportEditorDraft.codeBehind) {
        state.reportEditorDraft.codeBehind = prevCodeBehind;
    }
    await refreshSourceSchemaForDraft(state.reportEditorDraft);
    if (state.reportEditorMode === "GRID") {
        await convertReportEditorMode("GRID", { forceConvert: true });
    } else {
        renderReportEditorTabContent();
    }
    setReportEditorStatus("ok", "Populated columns, breakpoint, KPI summary bar, and default charts from table schema.");
}

async function previewDraftInEditor() {
    const draft = state.reportEditorDraft;
    if (!draft) return;
    if (state.reportEditorMode === "GRID") {
        draft.definitionMode = "GRID";
        ensureGridLayout(draft);
    }
    setReportEditorStatus("info", "Executing draft preview…");
    const res = await apiJson("/api/v1/reports/preview", {
        method: "POST",
        body: JSON.stringify({
            report: draft,
            darkThemeCharts: isDarkThemeActive()
        }),
        actionLabel: "Preview report draft",
        isMutation: false
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Preview failed"));
        return;
    }
    setReportEditorStatus("ok", `Preview evaluated ${res.data.totalRowCount ?? 0} rows.`);
    if (state.reportEditorMode === "GRID") {
        await ensureGridDesigner().showPreview(res.data, state.reportEditingId || null);
        return;
    }
    if (!els.reportEditorTabBody) return;
    let previewWrap = els.reportEditorTabBody.querySelector(".rpt-preview-frame");
    if (!previewWrap) {
        previewWrap = document.createElement("div");
        previewWrap.className = "rpt-preview-frame";
        els.reportEditorTabBody.appendChild(previewWrap);
    } else {
        purgeMountedReportCharts(previewWrap);
    }
    startReportChartThemeObserver();
    const charts = [];
    renderEvaluatedReportIntoElement(previewWrap, res.data, charts);
    await mountChartsIntoContainer(previewWrap, charts, state.reportEditingId || null);
}

async function saveReportFromEditor() {
    const draft = state.reportEditorDraft;
    if (!draft) return;
    const cleanId = String(draft.id || "").trim();
    if (!cleanId) {
        setReportEditorStatus("error", "Report ID is required.");
        if (state.reportEditorMode === "GRID") ensureGridDesigner().openSettingsForMissingId();
        return;
    }
    const isEdit = Boolean(state.reportEditingId);
    const payload = { ...draft, definitionMode: state.reportEditorMode === "GRID" ? "GRID" : "STRUCTURED" };
    if (isEdit && cleanId.toLowerCase() !== state.reportEditingId.toLowerCase()) {
        payload.newId = cleanId;
    }
    const url = isEdit
        ? `/api/v1/reports/${encodeURIComponent(state.reportEditingId)}`
        : "/api/v1/reports";
    const method = isEdit ? "PUT" : "POST";
    const res = await apiJson(url, {
        method,
        body: JSON.stringify(payload),
        actionLabel: isEdit ? `Update report '${state.reportEditingId}'` : `Create report '${cleanId}'`,
        isMutation: true
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Failed saving report"));
        return;
    }
    const saved = res.data.report;
    try {
        if (typeof appActions.refreshCodeWorkspaceState === "function") {
            await appActions.refreshCodeWorkspaceState({ includeFiles: true, includeGit: false });
        }
        await loadCellInfo({ autoOpenDefault: false });
        await openReportView(saved);
    } finally {
        gridDesigner?.closeDrawers();
        gridDesigner?.hidePreview();
        closeWorkspacePanel(els.reportEditorPanel);
    }
    showBanner("ok", `Saved report '${saved.id}'.`);
}

async function deleteActiveOrEditingReport(targetId) {
    if (!targetId) return;
    if (!confirmDestructiveAction(`Delete summary report '${targetId}'?`)) {
        return;
    }
    const res = await apiJson(`/api/v1/reports/${encodeURIComponent(targetId)}`, {
        method: "DELETE",
        actionLabel: `Delete report '${targetId}'`,
        isMutation: true
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Delete failed"));
        showBanner("error", formatApiErrorMessage(res.data, "Delete failed"));
        return;
    }
    gridDesigner?.closeDrawers();
    gridDesigner?.hidePreview();
    closeWorkspacePanel(els.reportEditorPanel);
    if (state.activeView?.kind === "report" && state.activeView.id.toLowerCase() === targetId.toLowerCase()) {
        clearWorkspaceGrid({ clearLastDisplayed: true });
    }
    await loadCellInfo({ autoOpenDefault: false });
    showBanner("ok", `Deleted report '${targetId}'.`);
}

async function duplicateEditingReport() {
    if (!state.reportEditingId) return;
    const base = `${state.reportEditingId}-copy`;
    const newId = window.prompt("New Report ID for duplicate:", base);
    if (!newId || !newId.trim()) return;
    const res = await apiJson(`/api/v1/reports/${encodeURIComponent(state.reportEditingId)}/duplicate`, {
        method: "POST",
        body: JSON.stringify({ newId: newId.trim() }),
        actionLabel: `Duplicate report '${state.reportEditingId}'`,
        isMutation: true
    });
    if (!res.ok) {
        setReportEditorStatus("error", formatApiErrorMessage(res.data, "Duplicate failed"));
        return;
    }
    const dup = res.data.report;
    gridDesigner?.closeDrawers();
    gridDesigner?.hidePreview();
    closeWorkspacePanel(els.reportEditorPanel);
    await loadCellInfo({ autoOpenDefault: false });
    await openReportView(dup);
    showBanner("ok", `Created duplicate report '${dup.id}'.`);
}

export function wireReportsEvents() {
    startReportChartThemeObserver();

    els.newReportBtn?.addEventListener("click", () => void openReportEditor(null));
    els.createReportFromGridBtn?.addEventListener("click", () => {
        const target = getActiveBindableTarget();
        if (target) {
            void openReportEditor(null, { forceNew: true, seedTarget: target });
        }
    });
    els.editReportBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "report") return;
        const r = (state.cellInfo?.reports || []).find(
            x => String(x.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        ) || state.activeView.meta;
        if (r) void openReportEditor(r);
    });
    els.reportCodeBtn?.addEventListener("click", () => {
        if (state.activeView?.kind !== "report") return;
        const r = (state.cellInfo?.reports || []).find(
            x => String(x.id || "").toLowerCase() === String(state.activeView.id || "").toLowerCase()
        ) || state.activeView.meta;
        if (r) void appActions.openCodeForReport?.(r);
    });
    els.refreshReportBtn?.addEventListener("click", () => {
        if (state.activeView?.kind === "report") {
            void renderReportViewer(state.activeView.meta, { filter: state.reportRuntimeFilter || "" });
        }
    });
    els.exportReportPdfBtn?.addEventListener("click", () => void downloadReportExportFormat("pdf"));
    els.exportReportDocxBtn?.addEventListener("click", () => void downloadReportExportFormat("docx"));
    els.exportReportDocBtn?.addEventListener("click", () => void downloadReportExportFormat("doc"));
    els.exportReportHtmlBtn?.addEventListener("click", () => void downloadReportExportFormat("html"));
    els.openReportDsBtn?.addEventListener("click", () => {
        if (state.activeView?.kind === "report") {
            void openReportDatasourceTable(`report:${state.activeView.id}`, "Report");
        }
    });
    els.deleteReportBtn?.addEventListener("click", () => {
        if (state.activeView?.kind === "report") {
            void deleteActiveOrEditingReport(state.activeView.id);
        }
    });

    reportFilterController = createRuntimeFilterController({
        idPrefix: "report-filter",
        inputEl: els.reportFilterInput,
        applyBtn: els.reportFilterApplyBtn,
        clearBtn: els.reportFilterClearBtn,
        modeExprBtn: els.reportFilterModeExprBtn,
        modeBuilderBtn: els.reportFilterModeBuilderBtn,
        builderSummaryEl: els.reportFilterBuilderSummary,
        builderPanelEl: els.reportFilterBuilderPanel,
        onApply: (expr) => {
            if (state.activeView?.kind !== "report") return;
            state.reportRuntimeFilter = expr;
            void renderReportViewer(state.activeView.meta, { filter: expr });
        }
    });

    document.querySelectorAll('[data-report-tab]').forEach(btn => {
        btn.addEventListener("click", () => {
            state.reportEditorTab = btn.dataset.reportTab || "general";
            renderReportEditorTabContent();
        });
    });
    els.reportEditorModeStructuredBtn?.addEventListener("click", () => void convertReportEditorMode("STRUCTURED"));
    els.reportEditorModeGridBtn?.addEventListener("click", () => void convertReportEditorMode("GRID"));
    const closeReportEditor = () => {
        gridDesigner?.closeDrawers();
        gridDesigner?.hidePreview();
        closeWorkspacePanel(els.reportEditorPanel);
    };
    els.reportEditorClose?.addEventListener("click", closeReportEditor);
    els.reportEditorCancelBtn?.addEventListener("click", closeReportEditor);
    els.reportEditorGenerateBtn?.addEventListener("click", () => void autoBuildReportFromCurrentSource());
    els.reportEditorPreviewBtn?.addEventListener("click", () => void previewDraftInEditor());
    els.reportEditorSaveBtn?.addEventListener("click", () => void saveReportFromEditor());
    els.reportEditorDuplicateBtn?.addEventListener("click", () => void duplicateEditingReport());
    els.reportEditorDeleteBtn?.addEventListener("click", () => void deleteActiveOrEditingReport(state.reportEditingId));
    els.reportEditorOpenDsBtn?.addEventListener("click", () => {
        if (state.reportEditingId) {
            closeReportEditor();
            void openReportDatasourceTable(`report:${state.reportEditingId}`, "Report");
        }
    });
}
