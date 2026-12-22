import { collectAllDatasources } from "../shared/datasource-meta.js";
import { createInlineFilterFieldBuilder } from "../shared/filter-expression-builder.js";
import {
    mountChartsIntoContainer,
    purgeMountedReportCharts,
    renderEvaluatedReportIntoElement,
    startReportChartThemeObserver
} from "./report-renderer.js";
import { escapeHtml } from "./utils.js";

const CELL_TYPES = [
    "EMPTY", "LABEL", "FIELD", "EXPRESSION", "AGGREGATE",
    "CHART", "IMAGE", "DIVIDER", "PAGE_NUMBER"
];

const TOOLBOX_ELEMENTS = [
    { type: "LABEL", label: "Label", icon: "T" },
    { type: "FIELD", label: "Field", icon: "𝑓" },
    { type: "EXPRESSION", label: "Formula", icon: "fx" },
    { type: "AGGREGATE", label: "Aggregate", icon: "Σ" },
    { type: "CHART", label: "Chart", icon: "📊" },
    { type: "IMAGE", label: "Image", icon: "🖼" },
    { type: "DIVIDER", label: "Divider", icon: "—" },
    { type: "PAGE_NUMBER", label: "Page #", icon: "#" }
];

const SIZE_UNITS = ["FR", "PX", "PERCENT", "AUTO"];
const VALUE_FORMATS = ["AUTO", "TEXT", "INTEGER", "DECIMAL", "CURRENCY", "PERCENT", "DATE", "TIMESTAMP", "BOOLEAN"];
const AGGREGATE_TYPES = ["NONE", "COUNT", "DISTINCT_COUNT", "SUM", "AVG", "MIN", "MAX", "MEDIAN", "STDDEV"];
const BORDER_STYLES = ["INHERIT", "NONE", "ALL", "BOX", "TOP", "BOTTOM", "TOP_BOTTOM"];
const CHART_TYPES_2D = [
    "BAR", "STACKED_BAR", "HORIZONTAL_BAR", "LINE", "AREA", "STACKED_AREA",
    "PIE", "DONUT", "SCATTER", "BUBBLE", "HISTOGRAM", "BOX",
    "WATERFALL", "HEATMAP", "RADAR", "GAUGE"
];
const CHART_TYPES_3D = [
    "BAR_3D", "STACKED_BAR_3D", "LINE_3D", "SCATTER_3D", "SURFACE_3D", "PIE_3D"
];
const TEXT_TOKENS = [
    "{{report.title}}", "{{report.subtitle}}", "{{date}}", "{{rowCount}}",
    "{{datasource}}", "{{table}}", "{{group.label}}", "{{group.value}}",
    "{{group.count}}", "{{page}}", "{{pages}}"
];

function columnLetters(index) {
    let n = index;
    let out = "";
    do {
        out = String.fromCharCode(65 + (n % 26)) + out;
        n = Math.floor(n / 26) - 1;
    } while (n >= 0);
    return out;
}

function formatCellRef(row, col) {
    return `${columnLetters(col)}${row + 1}`;
}

function makeDefaultColTrack() {
    return { label: null, size: 1, unit: "FR", minSize: null, maxSize: null, resizable: true };
}

function makeDefaultRowTrack() {
    return { label: null, size: null, unit: "AUTO", minSize: null, maxSize: null, resizable: true };
}

function makeEmptyBand(id, colCount = 4, rowCount = 1, showGridLines = false, repeatOnEveryPage = false) {
    return {
        id,
        visible: true,
        columns: Array.from({ length: Math.max(1, colCount) }, () => makeDefaultColTrack()),
        rows: Array.from({ length: Math.max(1, rowCount) }, () => makeDefaultRowTrack()),
        cells: [],
        backgroundColor: null,
        borderColor: null,
        showGridLines,
        alternateRowColor: null,
        pageBreakBefore: false,
        pageBreakAfter: false,
        keepTogether: true,
        repeatOnEveryPage,
        gapPx: 0,
        paddingPx: null
    };
}

export function ensureGridLayout(draft) {
    if (!draft.gridLayout || typeof draft.gridLayout !== "object") {
        draft.gridLayout = {
            reportHeader: makeEmptyBand("report-header", 4, 2, false, false),
            pageHeader: makeEmptyBand("page-header", 4, 1, false, true),
            breakSections: [],
            body: makeEmptyBand("body", 4, 1, true, false),
            pageFooter: makeEmptyBand("page-footer", 3, 1, false, true),
            reportFooter: makeEmptyBand("report-footer", 4, 1, false, false),
            syncColumnWidths: true
        };
    }
    const gl = draft.gridLayout;
    if (!gl.reportHeader) gl.reportHeader = makeEmptyBand("report-header", 4, 2, false, false);
    if (!gl.pageHeader) gl.pageHeader = makeEmptyBand("page-header", 4, 1, false, true);
    if (!Array.isArray(gl.breakSections)) gl.breakSections = [];
    if (!gl.body) gl.body = makeEmptyBand("body", 4, 1, true, false);
    if (!gl.pageFooter) gl.pageFooter = makeEmptyBand("page-footer", 3, 1, false, true);
    if (!gl.reportFooter) gl.reportFooter = makeEmptyBand("report-footer", 4, 1, false, false);
    for (const band of [gl.reportHeader, gl.pageHeader, gl.body, gl.pageFooter, gl.reportFooter]) {
        normalizeBandInPlace(band);
    }
    for (const bs of gl.breakSections) {
        if (!bs.id) bs.id = `brk-${Date.now().toString(36)}`;
        if (!bs.header) bs.header = makeEmptyBand(`${bs.id}-head`, gl.body.columns.length, 1, false, false);
        if (!bs.footer) bs.footer = makeEmptyBand(`${bs.id}-foot`, gl.body.columns.length, 1, false, false);
        normalizeBandInPlace(bs.header);
        normalizeBandInPlace(bs.footer);
    }
    return gl;
}

function normalizeBandInPlace(band) {
    if (!Array.isArray(band.columns) || band.columns.length === 0) {
        band.columns = [makeDefaultColTrack()];
    }
    if (!Array.isArray(band.rows) || band.rows.length === 0) {
        band.rows = [makeDefaultRowTrack()];
    }
    if (!Array.isArray(band.cells)) band.cells = [];
    if (band.visible === undefined) band.visible = true;
    if (band.keepTogether === undefined) band.keepTogether = true;
    if (band.gapPx === undefined) band.gapPx = 0;
}

function designerTrackCss(track, isCol) {
    const unit = String(track?.unit || (isCol ? "FR" : "AUTO")).toUpperCase();
    const size = track?.size;
    if (unit === "AUTO" || size == null || Number.isNaN(Number(size))) {
        return isCol ? "minmax(110px, 1fr)" : "minmax(46px, auto)";
    }
    if (unit === "PX") return `${Math.max(isCol ? 48 : 30, Number(size))}px`;
    if (unit === "PERCENT") return `minmax(${isCol ? "64px" : "30px"}, ${Math.max(1, Number(size))}fr)`;
    return `minmax(${isCol ? "100px" : "42px"}, ${Math.max(0.1, Number(size))}fr)`;
}

function formatTrackLabel(track, isCol) {
    const unit = String(track?.unit || (isCol ? "FR" : "AUTO")).toUpperCase();
    if (unit === "AUTO" || track?.size == null) return "auto";
    if (unit === "FR") return `${Number(track.size).toFixed(track.size % 1 === 0 ? 0 : 1)}fr`;
    if (unit === "PERCENT") return `${Math.round(Number(track.size))}%`;
    return `${Math.round(Number(track.size))}px`;
}

export class ReportGridDesigner {
    constructor(deps) {
        this.deps = deps;
        this.activeBandKey = "body";
        this.selectedRow = 0;
        this.selectedCol = 0;
        this.selection = { anchorRow: 0, anchorCol: 0, focusRow: 0, focusCol: 0 };
        this.activeTrack = null; // { bandKey, kind: "COL"|"ROW", index }
        this.activeDrawer = null; // null | "SETTINGS" | "TOOLBOX" | "INSPECTOR"
        this.settingsTab = "general"; // "general" | "page" | "breaks" | "charts" | "codeBehind"
        this.inspectorTab = "cell"; // "cell" | "band"
        this.undoStack = [];
        this.redoStack = [];
        this.clipboardCell = null;
        this.visible = false;
        this.settingsFilterBuilder = null;
        this._wired = false;
    }

    getEls() {
        return this.deps.els;
    }

    getDraft() {
        return this.deps.getDraft();
    }

    getGridLayout() {
        const draft = this.getDraft();
        if (!draft) return null;
        return ensureGridLayout(draft);
    }

    getBandDescriptors() {
        const gl = this.getGridLayout();
        if (!gl) return [];
        const list = [
            { key: "reportHeader", label: "Report Header", shortLabel: "Rpt Header", role: "Once at start", level: 0, band: gl.reportHeader, breakSection: null, breakSide: null },
            { key: "pageHeader", label: "Page Header", shortLabel: "Page Header", role: "Repeats per page", level: 0, band: gl.pageHeader, breakSection: null, breakSide: null }
        ];
        const breaks = gl.breakSections || [];
        breaks.forEach((bs, idx) => {
            list.push({
                key: `break:${bs.id}:header`,
                label: `Break Header · ${bs.label || bs.fieldName}`,
                shortLabel: `Brk ${idx + 1} Hdr`,
                role: `Group L${idx + 1}: ${bs.fieldName}`,
                level: idx + 1,
                band: bs.header,
                breakSection: bs,
                breakIndex: idx,
                breakSide: "header"
            });
        });
        list.push({
            key: "body",
            label: "Body (Detail Row)",
            shortLabel: "Body",
            role: "Repeats per row",
            level: breaks.length > 0 ? breaks.length + 1 : 0,
            band: gl.body,
            breakSection: null,
            breakSide: null
        });
        for (let i = breaks.length - 1; i >= 0; i--) {
            const bs = breaks[i];
            list.push({
                key: `break:${bs.id}:footer`,
                label: `Break Footer · ${bs.label || bs.fieldName}`,
                shortLabel: `Brk ${i + 1} Ftr`,
                role: `Subtotals L${i + 1}: ${bs.fieldName}`,
                level: i + 1,
                band: bs.footer,
                breakSection: bs,
                breakIndex: i,
                breakSide: "footer"
            });
        }
        list.push(
            { key: "reportFooter", label: "Report Footer", shortLabel: "Rpt Footer", role: "Grand totals / end", level: 0, band: gl.reportFooter, breakSection: null, breakSide: null },
            { key: "pageFooter", label: "Page Footer", shortLabel: "Page Footer", role: "Repeats per page", level: 0, band: gl.pageFooter, breakSection: null, breakSide: null }
        );
        return list;
    }

    findBandDescriptor(bandKey = this.activeBandKey) {
        const list = this.getBandDescriptors();
        return list.find(d => d.key === bandKey) || list.find(d => d.key === "body") || list[0] || null;
    }

    getActiveBand() {
        return this.findBandDescriptor(this.activeBandKey)?.band || null;
    }

    pushUndoSnapshot() {
        const gl = this.getGridLayout();
        if (!gl) return;
        this.undoStack.push(structuredClone(gl));
        if (this.undoStack.length > 50) this.undoStack.shift();
        this.redoStack = [];
        this.updateToolbarState();
    }

    undo() {
        if (this.undoStack.length === 0) return;
        const draft = this.getDraft();
        if (!draft) return;
        this.redoStack.push(structuredClone(ensureGridLayout(draft)));
        draft.gridLayout = this.undoStack.pop();
        ensureGridLayout(draft);
        this.activeTrack = null;
        this.render();
    }

    redo() {
        if (this.redoStack.length === 0) return;
        const draft = this.getDraft();
        if (!draft) return;
        this.undoStack.push(structuredClone(ensureGridLayout(draft)));
        draft.gridLayout = this.redoStack.pop();
        ensureGridLayout(draft);
        this.activeTrack = null;
        this.render();
    }

    wireEvents() {
        if (this._wired) return;
        this._wired = true;
        const e = this.getEls();

        e.rptGridUndoBtn?.addEventListener("click", () => this.undo());
        e.rptGridRedoBtn?.addEventListener("click", () => this.redo());
        e.rptGridPropsBtn?.addEventListener("click", () => this.toggleDrawer("INSPECTOR"));
        e.reportGridSettingsBtn?.addEventListener("click", () => this.toggleDrawer("SETTINGS"));
        e.reportGridToolboxBtn?.addEventListener("click", () => this.toggleDrawer("TOOLBOX"));
        e.reportGridPropertiesBtn?.addEventListener("click", () => this.toggleDrawer("INSPECTOR"));

        e.reportGridSettingsEdgeTab?.addEventListener("click", () => this.openDrawer("SETTINGS"));
        e.reportGridToolboxEdgeTab?.addEventListener("click", () => this.openDrawer("TOOLBOX"));
        e.reportGridInspectorEdgeTab?.addEventListener("click", () => this.openDrawer("INSPECTOR"));

        e.reportGridSettingsCloseBtn?.addEventListener("click", () => this.closeDrawers());
        e.reportGridToolboxCloseBtn?.addEventListener("click", () => this.closeDrawers());
        e.reportGridInspectorCloseBtn?.addEventListener("click", () => this.closeDrawers());

        e.reportGridDrawerBackdrop?.addEventListener("click", () => {
            if (this.activeDrawer === "SETTINGS" || this.activeDrawer === "INSPECTOR") {
                this.closeDrawers();
            }
        });

        e.rptGridMergeBtn?.addEventListener("click", () => this.mergeSelectedCells());
        e.rptGridUnmergeBtn?.addEventListener("click", () => this.unmergeSelectedCell());
        e.rptGridAddRowBtn?.addEventListener("click", () => this.appendRowToActiveBand());
        e.rptGridRemRowBtn?.addEventListener("click", () => this.removeLastRowFromActiveBand());
        e.rptGridAddColBtn?.addEventListener("click", () => this.appendColToActiveBand());
        e.rptGridRemColBtn?.addEventListener("click", () => this.removeLastColFromActiveBand());
        e.rptGridAddBreakBtn?.addEventListener("click", () => this.addBreakSection());
        e.rptGridBackToDesignerBtn?.addEventListener("click", () => this.hidePreview());

        document.addEventListener("keydown", (evt) => {
            if (!this.visible || !e.reportEditorPanel || e.reportEditorPanel.classList.contains("hidden")) return;
            if (evt.key === "Escape") {
                if (this.isPreviewVisible()) {
                    evt.preventDefault();
                    evt.stopPropagation();
                    this.hidePreview();
                    return;
                }
                if (this.activeDrawer) {
                    evt.preventDefault();
                    evt.stopPropagation();
                    this.closeDrawers();
                    return;
                }
            }
            if (this.activeDrawer === "SETTINGS" || this.activeDrawer === "INSPECTOR" || this.isPreviewVisible()) return;
            const active = document.activeElement;
            const tag = active?.tagName || "";
            if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || active?.isContentEditable) return;

            if (evt.key === "Enter" && (!active || active === document.body || active.classList.contains("rpt-grid-design-cell"))) {
                evt.preventDefault();
                this.inspectorTab = "cell";
                this.openDrawer("INSPECTOR");
                return;
            }
            const mod = evt.metaKey || evt.ctrlKey;
            if (mod && evt.key.toLowerCase() === "z") {
                evt.preventDefault();
                if (evt.shiftKey) this.redo();
                else this.undo();
                return;
            }
            if (mod && evt.key.toLowerCase() === "y") {
                evt.preventDefault();
                this.redo();
                return;
            }
            if (mod && evt.key.toLowerCase() === "c") {
                evt.preventDefault();
                this.copySelectedCell();
                return;
            }
            if (mod && evt.key.toLowerCase() === "x") {
                evt.preventDefault();
                this.copySelectedCell();
                this.clearSelectedCell();
                return;
            }
            if (mod && evt.key.toLowerCase() === "v") {
                evt.preventDefault();
                this.pasteToSelectedCell();
                return;
            }
            if (evt.key === "Delete" || evt.key === "Backspace") {
                evt.preventDefault();
                this.clearSelectedCell();
                return;
            }
            if (["ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"].includes(evt.key)) {
                const band = this.getActiveBand();
                if (!band) return;
                evt.preventDefault();
                let fr = this.selection.focusRow;
                let fc = this.selection.focusCol;
                if (evt.key === "ArrowUp") fr = Math.max(0, fr - 1);
                if (evt.key === "ArrowDown") fr = Math.min(band.rows.length - 1, fr + 1);
                if (evt.key === "ArrowLeft") fc = Math.max(0, fc - 1);
                if (evt.key === "ArrowRight") fc = Math.min(band.columns.length - 1, fc + 1);
                if (evt.shiftKey) {
                    this.selection.focusRow = fr;
                    this.selection.focusCol = fc;
                    const norm = this.getNormalizedSelection(band);
                    this.selectedRow = norm.minRow;
                    this.selectedCol = norm.minCol;
                } else {
                    this.setSingleSelection(this.activeBandKey, fr, fc);
                }
                this.renderBandsCanvas();
                this.updateToolbarState();
            }
        });
    }

    open() {
        const draft = this.getDraft();
        if (draft) ensureGridLayout(draft);
        this.activeBandKey = "body";
        this.selectedRow = 0;
        this.selectedCol = 0;
        this.selection = { anchorRow: 0, anchorCol: 0, focusRow: 0, focusCol: 0 };
        this.activeTrack = null;
        this.activeDrawer = null;
        this.undoStack = [];
        this.redoStack = [];
        this.hidePreview();
        this.syncDrawerStates();
        if (this.visible) this.render();
    }

    setVisible(visible) {
        this.visible = Boolean(visible);
        const e = this.getEls();
        e.reportEditorGridPane?.classList.toggle("hidden", !this.visible);
        e.reportGridDrawerBtns?.classList.toggle("hidden", !this.visible);
        e.reportGridLeftEdgeTabs?.classList.toggle("hidden", !this.visible);
        e.reportGridInspectorEdgeTab?.classList.toggle("hidden", !this.visible || this.activeDrawer === "INSPECTOR");
        if (!this.visible) {
            this.hidePreview();
            this.closeDrawers();
        } else {
            this.syncDrawerStates();
        }
    }

    openDrawer(which) {
        if (!this.visible) return;
        this.activeDrawer = which;
        if (which === "SETTINGS") this.renderSettingsDrawer();
        else if (which === "TOOLBOX") this.renderToolboxDrawer();
        else if (which === "INSPECTOR") this.renderInspectorDrawer();
        this.syncDrawerStates();
    }

    toggleDrawer(which) {
        if (this.activeDrawer === which) {
            this.closeDrawers();
        } else {
            this.openDrawer(which);
        }
    }

    closeDrawers() {
        this.activeDrawer = null;
        this.settingsFilterBuilder = null;
        this.syncDrawerStates();
    }

    openSettingsForMissingId() {
        this.settingsTab = "general";
        this.openDrawer("SETTINGS");
        window.requestAnimationFrame(() => {
            document.getElementById("rpt-grid-set-id")?.focus();
        });
    }

    syncDrawerStates() {
        const e = this.getEls();
        const isGrid = this.visible;
        const sOpen = isGrid && this.activeDrawer === "SETTINGS";
        const tOpen = isGrid && this.activeDrawer === "TOOLBOX";
        const iOpen = isGrid && this.activeDrawer === "INSPECTOR";
        const modalOpen = sOpen || iOpen;

        const sync = (el, open) => {
            if (!el) return;
            el.classList.toggle("is-open", open);
            el.setAttribute("aria-hidden", open ? "false" : "true");
            el.inert = !open;
        };
        sync(e.reportGridSettingsDrawer, sOpen);
        sync(e.reportGridToolboxDrawer, tOpen);
        sync(e.reportGridInspectorDrawer, iOpen);

        if (e.reportGridDrawerBackdrop) {
            e.reportGridDrawerBackdrop.classList.toggle("is-open", modalOpen);
            e.reportGridDrawerBackdrop.setAttribute("aria-hidden", modalOpen ? "false" : "true");
        }
        e.reportGridLeftEdgeTabs?.classList.toggle("hidden", !isGrid);
        e.reportGridSettingsEdgeTab?.classList.toggle("hidden", !isGrid || sOpen);
        e.reportGridToolboxEdgeTab?.classList.toggle("hidden", !isGrid || tOpen);
        e.reportGridInspectorEdgeTab?.classList.toggle("hidden", !isGrid || iOpen);

        e.reportGridSettingsBtn?.classList.toggle("active", sOpen);
        e.reportGridSettingsBtn?.setAttribute("aria-expanded", String(sOpen));
        e.reportGridToolboxBtn?.classList.toggle("active", tOpen);
        e.reportGridToolboxBtn?.setAttribute("aria-expanded", String(tOpen));
        e.reportGridPropertiesBtn?.classList.toggle("active", iOpen);
        e.reportGridPropertiesBtn?.setAttribute("aria-expanded", String(iOpen));
        e.rptGridPropsBtn?.classList.toggle("active", iOpen);
        e.rptGridPropsBtn?.setAttribute("aria-expanded", String(iOpen));
    }

    isPreviewVisible() {
        return Boolean(this.getEls().rptGridPreviewPane && !this.getEls().rptGridPreviewPane.classList.contains("hidden"));
    }

    async showPreview(evaluated, reportId) {
        const e = this.getEls();
        if (!e.rptGridPreviewPane || !e.rptGridPreviewHost) return;
        this.closeDrawers();
        e.rptGridPreviewPane.classList.remove("hidden");
        if (e.rptGridPreviewMeta) {
            e.rptGridPreviewMeta.textContent = `Grid preview · ${evaluated?.totalRowCount ?? 0} rows evaluated`;
        }
        purgeMountedReportCharts(e.rptGridPreviewHost);
        startReportChartThemeObserver();
        const charts = [];
        renderEvaluatedReportIntoElement(e.rptGridPreviewHost, evaluated, charts);
        await mountChartsIntoContainer(e.rptGridPreviewHost, charts, reportId || null);
    }

    hidePreview() {
        const e = this.getEls();
        if (!e.rptGridPreviewPane) return;
        if (e.rptGridPreviewHost) purgeMountedReportCharts(e.rptGridPreviewHost);
        e.rptGridPreviewPane.classList.add("hidden");
    }

    setSingleSelection(bandKey, row, col) {
        const desc = this.findBandDescriptor(bandKey);
        if (!desc) return;
        this.activeBandKey = desc.key;
        const maxR = Math.max(0, desc.band.rows.length - 1);
        const maxC = Math.max(0, desc.band.columns.length - 1);
        const r = Math.min(Math.max(0, row), maxR);
        const c = Math.min(Math.max(0, col), maxC);
        this.selectedRow = r;
        this.selectedCol = c;
        this.selection = { anchorRow: r, anchorCol: c, focusRow: r, focusCol: c };
    }

    getNormalizedSelection(band = this.getActiveBand()) {
        if (!band) return { minRow: 0, maxRow: 0, minCol: 0, maxCol: 0 };
        const maxR = Math.max(0, band.rows.length - 1);
        const maxC = Math.max(0, band.columns.length - 1);
        let minRow = Math.max(0, Math.min(maxR, Math.min(this.selection.anchorRow, this.selection.focusRow)));
        let maxRow = Math.max(0, Math.min(maxR, Math.max(this.selection.anchorRow, this.selection.focusRow)));
        let minCol = Math.max(0, Math.min(maxC, Math.min(this.selection.anchorCol, this.selection.focusCol)));
        let maxCol = Math.max(0, Math.min(maxC, Math.max(this.selection.anchorCol, this.selection.focusCol)));

        let expanded = true;
        while (expanded) {
            expanded = false;
            for (const cell of band.cells || []) {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const endR = cell.row + rs - 1;
                const endC = cell.column + cs - 1;
                if (cell.row <= maxRow && endR >= minRow && cell.column <= maxCol && endC >= minCol) {
                    if (cell.row < minRow) { minRow = cell.row; expanded = true; }
                    if (endR > maxRow) { maxRow = endR; expanded = true; }
                    if (cell.column < minCol) { minCol = cell.column; expanded = true; }
                    if (endC > maxCol) { maxCol = endC; expanded = true; }
                }
            }
        }
        return { minRow, maxRow, minCol, maxCol };
    }

    render() {
        if (!this.getDraft()) return;
        ensureGridLayout(this.getDraft());
        if (!this.findBandDescriptor(this.activeBandKey)) {
            this.activeBandKey = "body";
        }
        this.clampSelection();
        this.renderBandToggles();
        this.renderTrackBar();
        this.renderBandsCanvas();
        this.updateToolbarState();
        if (this.activeDrawer === "TOOLBOX") this.renderToolboxDrawer();
        else if (this.activeDrawer === "INSPECTOR") this.renderInspectorDrawer();
        else if (this.activeDrawer === "SETTINGS") this.renderSettingsDrawer();
    }

    clampSelection() {
        const band = this.getActiveBand();
        if (!band) return;
        const maxR = Math.max(0, band.rows.length - 1);
        const maxC = Math.max(0, band.columns.length - 1);
        this.selection.anchorRow = Math.min(maxR, Math.max(0, this.selection.anchorRow));
        this.selection.anchorCol = Math.min(maxC, Math.max(0, this.selection.anchorCol));
        this.selection.focusRow = Math.min(maxR, Math.max(0, this.selection.focusRow));
        this.selection.focusCol = Math.min(maxC, Math.max(0, this.selection.focusCol));
        const norm = this.getNormalizedSelection(band);
        this.selectedRow = norm.minRow;
        this.selectedCol = norm.minCol;
        if (this.activeTrack) {
            const desc = this.findBandDescriptor(this.activeTrack.bandKey);
            if (!desc) {
                this.activeTrack = null;
            } else {
                const limit = this.activeTrack.kind === "COL" ? desc.band.columns.length : desc.band.rows.length;
                if (this.activeTrack.index < 0 || this.activeTrack.index >= limit) {
                    this.activeTrack = null;
                }
            }
        }
    }

    updateToolbarState() {
        const e = this.getEls();
        const desc = this.findBandDescriptor(this.activeBandKey);
        const band = desc?.band;
        const norm = this.getNormalizedSelection(band);
        const startRef = formatCellRef(norm.minRow, norm.minCol);
        const endRef = formatCellRef(norm.maxRow, norm.maxCol);
        const isMulti = norm.maxRow > norm.minRow || norm.maxCol > norm.minCol;
        if (e.rptGridUndoBtn) e.rptGridUndoBtn.disabled = this.undoStack.length === 0;
        if (e.rptGridRedoBtn) e.rptGridRedoBtn.disabled = this.redoStack.length === 0;
        if (e.rptGridSelBadge) {
            e.rptGridSelBadge.textContent = `${desc?.shortLabel || "Body"} · ${isMulti ? `${startRef}:${endRef}` : startRef}`;
        }
        if (e.reportGridInspectorEdgeCell) {
            e.reportGridInspectorEdgeCell.textContent = startRef;
        }
        if (e.rptGridMergeBtn) e.rptGridMergeBtn.disabled = !isMulti;
        if (e.rptGridUnmergeBtn) {
            const hasMerged = (band?.cells || []).some(cell => {
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                return (rs > 1 || cs > 1)
                    && cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
            });
            e.rptGridUnmergeBtn.disabled = !hasMerged;
        }
    }

    renderBandToggles() {
        const host = this.getEls().rptGridBandToggles;
        if (!host) return;
        host.innerHTML = "";
        for (const desc of this.getBandDescriptors()) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = `rpt-band-toggle-chip${desc.band.visible === false ? " is-hidden-band" : ""}${desc.key === this.activeBandKey ? " is-active" : ""}`;
            chip.textContent = desc.shortLabel;
            chip.title = `${desc.label} (${desc.band.visible === false ? "hidden" : "visible"}) — click to focus`;
            chip.addEventListener("click", () => {
                this.setSingleSelection(desc.key, 0, 0);
                this.renderBandsCanvas();
                this.renderBandToggles();
                this.updateToolbarState();
                const el = this.getEls().rptGridBandsCanvas?.querySelector(`[data-band-key="${CSS.escape(desc.key)}"]`);
                el?.scrollIntoView({ behavior: "smooth", block: "nearest" });
            });
            host.appendChild(chip);
        }
    }

    renderTrackBar() {
        const bar = this.getEls().rptGridTrackBar;
        if (!bar) return;
        bar.innerHTML = "";
        if (!this.activeTrack) {
            bar.classList.add("hidden");
            return;
        }
        const desc = this.findBandDescriptor(this.activeTrack.bandKey);
        if (!desc) {
            bar.classList.add("hidden");
            return;
        }
        const isCol = this.activeTrack.kind === "COL";
        const tracks = isCol ? desc.band.columns : desc.band.rows;
        const track = tracks[this.activeTrack.index];
        if (!track) {
            bar.classList.add("hidden");
            return;
        }
        bar.classList.remove("hidden");

        const controls = document.createElement("div");
        controls.className = "form-sheet-track-controls";

        const badge = document.createElement("strong");
        badge.textContent = `${desc.shortLabel} · ${isCol ? `Col ${columnLetters(this.activeTrack.index)}` : `Row ${this.activeTrack.index + 1}`}`;
        controls.appendChild(badge);

        const sizeInput = document.createElement("input");
        sizeInput.type = "number";
        sizeInput.step = "any";
        sizeInput.min = "1";
        sizeInput.value = track.size == null ? "" : String(track.size);
        sizeInput.disabled = String(track.unit || "").toUpperCase() === "AUTO";
        sizeInput.addEventListener("change", () => {
            this.pushUndoSnapshot();
            track.size = sizeInput.value === "" ? null : Number(sizeInput.value);
            this.renderBandsCanvas();
        });
        controls.appendChild(sizeInput);

        const unitSel = document.createElement("select");
        for (const u of SIZE_UNITS) {
            const opt = document.createElement("option");
            opt.value = u;
            opt.textContent = u;
            if (String(track.unit || (isCol ? "FR" : "AUTO")).toUpperCase() === u) opt.selected = true;
            unitSel.appendChild(opt);
        }
        unitSel.addEventListener("change", () => {
            this.pushUndoSnapshot();
            track.unit = unitSel.value;
            if (track.unit === "AUTO") {
                track.size = null;
                sizeInput.value = "";
                sizeInput.disabled = true;
            } else {
                if (track.size == null) {
                    track.size = track.unit === "FR" ? 1 : (track.unit === "PERCENT" ? 25 : (isCol ? 140 : 40));
                    sizeInput.value = String(track.size);
                }
                sizeInput.disabled = false;
            }
            this.renderBandsCanvas();
        });
        controls.appendChild(unitSel);

        const actions = document.createElement("div");
        actions.className = "form-grid-toolbar";
        const addBefore = document.createElement("button");
        addBefore.type = "button";
        addBefore.className = "btn-mini";
        addBefore.textContent = isCol ? "+ Before" : "+ Above";
        addBefore.addEventListener("click", () => this.insertTrackBefore(desc.band, this.activeTrack.kind, this.activeTrack.index));

        const addAfter = document.createElement("button");
        addAfter.type = "button";
        addAfter.className = "btn-mini";
        addAfter.textContent = isCol ? "+ After" : "+ Below";
        addAfter.addEventListener("click", () => this.insertTrackBefore(desc.band, this.activeTrack.kind, this.activeTrack.index + 1));

        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "btn-danger-mini";
        delBtn.textContent = isCol ? "Delete Col" : "Delete Row";
        delBtn.disabled = tracks.length <= 1;
        delBtn.addEventListener("click", () => this.removeTrackAt(desc.band, this.activeTrack.kind, this.activeTrack.index));

        const closeBtn = document.createElement("button");
        closeBtn.type = "button";
        closeBtn.className = "btn-mini form-insp-close-btn";
        closeBtn.textContent = "✕";
        closeBtn.title = "Dismiss track toolbar";
        closeBtn.addEventListener("click", () => {
            this.activeTrack = null;
            this.renderTrackBar();
            this.renderBandsCanvas();
        });
        actions.append(addBefore, addAfter, delBtn, closeBtn);
        bar.append(controls, actions);
    }

    renderBandsCanvas() {
        const host = this.getEls().rptGridBandsCanvas;
        if (!host) return;
        host.innerHTML = "";

        const descriptors = this.getBandDescriptors();
        for (const desc of descriptors) {
            const band = desc.band;
            const section = document.createElement("section");
            section.className = `rpt-grid-band-card${desc.key === this.activeBandKey ? " is-active-band" : ""}${band.visible === false ? " is-hidden-band" : ""}`;
            if (desc.level > 0) {
                section.classList.add(`is-break-level-${Math.min(desc.level, 4)}`);
                section.style.marginLeft = `${Math.min(desc.level, 4) * 16}px`;
            }
            section.dataset.bandKey = desc.key;

            const hdr = document.createElement("div");
            hdr.className = "rpt-grid-band-card-head";
            hdr.addEventListener("click", (evt) => {
                if (evt.target instanceof Element && evt.target.closest("button, select, input, label")) return;
                this.setSingleSelection(desc.key, 0, 0);
                this.renderBandsCanvas();
                this.renderBandToggles();
                this.updateToolbarState();
            });

            const left = document.createElement("div");
            left.className = "rpt-grid-band-title-group";
            const title = document.createElement("strong");
            title.textContent = desc.label;
            const rolePill = document.createElement("span");
            rolePill.className = "rpt-grid-role-pill";
            rolePill.textContent = desc.role;
            left.append(title, rolePill);

            if (desc.breakSection && desc.breakSide === "header") {
                const bs = desc.breakSection;
                const fldSel = document.createElement("select");
                fldSel.className = "form-compact-select";
                fldSel.title = "Grouping field for this break section";
                const fields = this.deps.getSourceFields() || [];
                const seen = new Set();
                const opts = [bs.fieldName, ...fields.map(f => f.name)].filter(Boolean);
                for (const name of opts) {
                    if (seen.has(name)) continue;
                    seen.add(name);
                    const opt = document.createElement("option");
                    opt.value = name;
                    opt.textContent = name;
                    if (name === bs.fieldName) opt.selected = true;
                    fldSel.appendChild(opt);
                }
                fldSel.addEventListener("change", () => {
                    this.pushUndoSnapshot();
                    bs.fieldName = fldSel.value;
                    if (!bs.label || bs.label === opts[0]) bs.label = fldSel.value;
                    this.render();
                });
                left.appendChild(fldSel);
            }

            const right = document.createElement("div");
            right.className = "form-grid-toolbar";

            const visBtn = document.createElement("button");
            visBtn.type = "button";
            visBtn.className = "btn-mini";
            visBtn.textContent = band.visible === false ? "Show" : "Hide";
            visBtn.title = band.visible === false ? "Show this band" : "Hide this band";
            visBtn.addEventListener("click", () => {
                this.pushUndoSnapshot();
                band.visible = band.visible === false;
                this.render();
            });
            right.appendChild(visBtn);

            const addRowBtn = document.createElement("button");
            addRowBtn.type = "button";
            addRowBtn.className = "btn-mini";
            addRowBtn.textContent = "+Row";
            addRowBtn.addEventListener("click", () => {
                this.pushUndoSnapshot();
                band.rows.push(makeDefaultRowTrack());
                this.render();
            });
            right.appendChild(addRowBtn);

            const addColBtn = document.createElement("button");
            addColBtn.type = "button";
            addColBtn.className = "btn-mini";
            addColBtn.textContent = "+Col";
            addColBtn.addEventListener("click", () => {
                this.pushUndoSnapshot();
                band.columns.push(makeDefaultColTrack());
                this.render();
            });
            right.appendChild(addColBtn);

            if (desc.breakSection && desc.breakSide === "header") {
                const gl = this.getGridLayout();
                const idx = desc.breakIndex;
                if (idx > 0) {
                    const upBtn = document.createElement("button");
                    upBtn.type = "button";
                    upBtn.className = "btn-mini";
                    upBtn.textContent = "↑";
                    upBtn.title = "Move break section outward";
                    upBtn.addEventListener("click", () => {
                        this.pushUndoSnapshot();
                        [gl.breakSections[idx - 1], gl.breakSections[idx]] = [gl.breakSections[idx], gl.breakSections[idx - 1]];
                        this.render();
                    });
                    right.appendChild(upBtn);
                }
                if (idx < gl.breakSections.length - 1) {
                    const dnBtn = document.createElement("button");
                    dnBtn.type = "button";
                    dnBtn.className = "btn-mini";
                    dnBtn.textContent = "↓";
                    dnBtn.title = "Move break section inward";
                    dnBtn.addEventListener("click", () => {
                        this.pushUndoSnapshot();
                        [gl.breakSections[idx + 1], gl.breakSections[idx]] = [gl.breakSections[idx], gl.breakSections[idx + 1]];
                        this.render();
                    });
                    right.appendChild(dnBtn);
                }
                const delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "btn-danger-mini";
                delBtn.textContent = "Delete Break";
                delBtn.addEventListener("click", () => {
                    this.pushUndoSnapshot();
                    gl.breakSections.splice(idx, 1);
                    if (this.activeBandKey.startsWith(`break:${desc.breakSection.id}:`)) {
                        this.activeBandKey = "body";
                    }
                    this.render();
                });
                right.appendChild(delBtn);
            }

            const bandSetBtn = document.createElement("button");
            bandSetBtn.type = "button";
            bandSetBtn.className = "btn-mini";
            bandSetBtn.textContent = "Band ⚙";
            bandSetBtn.title = "Configure band appearance and pagination";
            bandSetBtn.addEventListener("click", () => {
                this.activeBandKey = desc.key;
                this.inspectorTab = "band";
                this.openDrawer("INSPECTOR");
            });
            right.appendChild(bandSetBtn);

            hdr.append(left, right);
            section.appendChild(hdr);

            if (band.visible !== false) {
                section.appendChild(this.buildBandGridElement(desc));
            }
            host.appendChild(section);
        }
    }

    buildBandGridElement(desc) {
        const band = desc.band;
        const pane = document.createElement("div");
        pane.className = "rpt-grid-band-scroll";

        const grid = document.createElement("div");
        grid.className = "form-editor-grid-canvas form-sheet-grid rpt-grid-sheet";
        grid.style.gridTemplateColumns = `56px ${band.columns.map(c => designerTrackCss(c, true)).join(" ")}`;
        grid.style.gridTemplateRows = `26px ${band.rows.map(r => designerTrackCss(r, false)).join(" ")}`;
        if (band.backgroundColor) grid.style.backgroundColor = band.backgroundColor;

        const corner = document.createElement("div");
        corner.className = "form-sheet-corner";
        corner.textContent = `${band.rows.length}×${band.columns.length}`;
        corner.title = "Clear track selection";
        corner.addEventListener("click", () => {
            this.activeTrack = null;
            this.renderTrackBar();
            this.renderBandsCanvas();
        });
        grid.appendChild(corner);

        band.columns.forEach((col, cIdx) => {
            const ch = document.createElement("div");
            ch.className = "form-sheet-col-header";
            if (this.activeTrack?.bandKey === desc.key && this.activeTrack.kind === "COL" && this.activeTrack.index === cIdx) {
                ch.classList.add("is-active-track");
            }
            ch.style.gridRow = "1";
            ch.style.gridColumn = String(cIdx + 2);
            const title = document.createElement("span");
            title.className = "form-sheet-track-title";
            title.textContent = columnLetters(cIdx);
            const sz = document.createElement("span");
            sz.className = "form-sheet-track-size";
            sz.textContent = formatTrackLabel(col, true);
            ch.append(title, sz);
            ch.addEventListener("click", () => {
                this.activeBandKey = desc.key;
                this.activeTrack = { bandKey: desc.key, kind: "COL", index: cIdx };
                this.renderTrackBar();
                this.renderBandsCanvas();
                this.updateToolbarState();
            });
            const resizer = document.createElement("div");
            resizer.className = "form-sheet-col-resizer";
            resizer.dataset.rptColResizer = `${desc.key}:${cIdx}`;
            this.attachColResizer(resizer, ch, sz, grid, band, cIdx);
            ch.appendChild(resizer);
            grid.appendChild(ch);
        });

        band.rows.forEach((row, rIdx) => {
            const rh = document.createElement("div");
            rh.className = "form-sheet-row-header";
            if (this.activeTrack?.bandKey === desc.key && this.activeTrack.kind === "ROW" && this.activeTrack.index === rIdx) {
                rh.classList.add("is-active-track");
            }
            rh.style.gridRow = String(rIdx + 2);
            rh.style.gridColumn = "1";
            const title = document.createElement("span");
            title.className = "form-sheet-track-title";
            title.textContent = String(rIdx + 1);
            const sz = document.createElement("span");
            sz.className = "form-sheet-track-size";
            sz.textContent = formatTrackLabel(row, false);
            rh.append(title, sz);
            rh.addEventListener("click", () => {
                this.activeBandKey = desc.key;
                this.activeTrack = { bandKey: desc.key, kind: "ROW", index: rIdx };
                this.renderTrackBar();
                this.renderBandsCanvas();
                this.updateToolbarState();
            });
            const resizer = document.createElement("div");
            resizer.className = "form-sheet-row-resizer";
            resizer.dataset.rptRowResizer = `${desc.key}:${rIdx}`;
            this.attachRowResizer(resizer, rh, sz, grid, band, rIdx);
            rh.appendChild(resizer);
            grid.appendChild(rh);
        });

        const occupied = new Map();
        for (const cell of band.cells || []) {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let r = cell.row; r < cell.row + rs; r++) {
                for (let c = cell.column; c < cell.column + cs; c++) {
                    occupied.set(`${r}:${c}`, cell);
                }
            }
        }
        const isCurrentBand = desc.key === this.activeBandKey;
        const norm = isCurrentBand ? this.getNormalizedSelection(band) : null;

        for (let r = 0; r < band.rows.length; r++) {
            for (let c = 0; c < band.columns.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) continue;
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, cellType: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));
                const type = String(cell.cellType || "EMPTY").toUpperCase();
                const inSel = Boolean(norm && cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                    && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol);
                const isAnchor = isCurrentBand && this.selectedRow === r && this.selectedCol === c;

                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = `form-design-cell rpt-grid-design-cell rpt-gcell-${type.toLowerCase()}`;
                if (rs > 1 || cs > 1) btn.classList.add("is-merged");
                if (type !== "EMPTY") btn.classList.add("is-widget");
                if (inSel) btn.classList.add("is-in-selection");
                if (isAnchor) btn.classList.add("is-selected");

                btn.style.gridRow = `${r + 2} / span ${rs}`;
                btn.style.gridColumn = `${c + 2} / span ${cs}`;
                if (cell.backgroundColor) btn.style.backgroundColor = cell.backgroundColor;
                btn.dataset.bandKey = desc.key;
                btn.dataset.row = String(r);
                btn.dataset.col = String(c);
                btn.dataset.rowSpan = String(rs);
                btn.dataset.colSpan = String(cs);

                const refStart = formatCellRef(r, c);
                const refLabel = (rs > 1 || cs > 1)
                    ? `${refStart}:${formatCellRef(r + rs - 1, c + cs - 1)} (${rs}×${cs})`
                    : refStart;
                const editBtnHtml = `<span class="form-cell-edit-btn" role="button" tabindex="-1" title="Edit cell properties">✎</span>`;
                const dragHtml = type !== "EMPTY"
                    ? `<span class="form-cell-drag-handle" draggable="true" title="Drag to move or swap cell">⋮⋮</span>`
                    : "";
                btn.innerHTML = `<div class="form-design-cell-top"><span class="form-design-cell-kind">${escapeHtml(`${refLabel} · ${type}`)}</span><span class="form-design-cell-actions">${editBtnHtml}${dragHtml}</span></div><div class="rpt-grid-cell-preview">${this.buildCellPreviewHtml(cell)}</div>`;

                btn.querySelector(".form-cell-edit-btn")?.addEventListener("mousedown", (e) => e.stopPropagation());
                btn.querySelector(".form-cell-edit-btn")?.addEventListener("click", (e) => {
                    e.stopPropagation();
                    this.setSingleSelection(desc.key, r, c);
                    this.inspectorTab = "cell";
                    this.renderBandsCanvas();
                    this.renderBandToggles();
                    this.updateToolbarState();
                    this.openDrawer("INSPECTOR");
                });
                btn.addEventListener("dblclick", (e) => {
                    if (e.target instanceof Element && e.target.closest(".form-cell-drag-handle")) return;
                    e.preventDefault();
                    this.setSingleSelection(desc.key, r, c);
                    this.inspectorTab = "cell";
                    this.renderBandsCanvas();
                    this.renderBandToggles();
                    this.updateToolbarState();
                    this.openDrawer("INSPECTOR");
                });

                const dragHandle = btn.querySelector(".form-cell-drag-handle");
                if (dragHandle) {
                    dragHandle.addEventListener("mousedown", (e) => e.stopPropagation());
                    dragHandle.addEventListener("dragstart", (evt) => {
                        evt.stopPropagation();
                        evt.dataTransfer?.setData("application/x-datasheet-report-grid", JSON.stringify({
                            kind: "move-cell",
                            fromBandKey: desc.key,
                            fromRow: r,
                            fromCol: c
                        }));
                    });
                }

                btn.addEventListener("dragover", (evt) => {
                    if (evt.dataTransfer?.types?.includes("application/x-datasheet-report-grid")) {
                        evt.preventDefault();
                        btn.classList.add("is-drop-target");
                    }
                });
                btn.addEventListener("dragleave", () => btn.classList.remove("is-drop-target"));
                btn.addEventListener("drop", (evt) => {
                    btn.classList.remove("is-drop-target");
                    const raw = evt.dataTransfer?.getData("application/x-datasheet-report-grid");
                    if (!raw) return;
                    evt.preventDefault();
                    try {
                        const msg = JSON.parse(raw);
                        if (msg.kind === "toolbox-element") {
                            this.placeElementAt(desc.key, r, c, msg.cellType);
                        } else if (msg.kind === "toolbox-field") {
                            this.placeFieldAt(desc.key, r, c, msg.fieldName);
                        } else if (msg.kind === "toolbox-chart") {
                            this.placeChartAt(desc.key, r, c, msg.chartId);
                        } else if (msg.kind === "move-cell") {
                            this.moveOrSwapCell(msg.fromBandKey, msg.fromRow, msg.fromCol, desc.key, r, c);
                        }
                    } catch {
                        // ignore invalid payload
                    }
                });

                btn.addEventListener("mousedown", (e) => {
                    if (e.button !== 0) return;
                    if (e.shiftKey && this.activeBandKey === desc.key) {
                        this.selection.focusRow = r;
                        this.selection.focusCol = c;
                        const nextNorm = this.getNormalizedSelection(band);
                        this.selectedRow = nextNorm.minRow;
                        this.selectedCol = nextNorm.minCol;
                        this.renderBandsCanvas();
                        this.updateToolbarState();
                        return;
                    }
                    this.setSingleSelection(desc.key, r, c);
                    this.renderBandToggles();
                    this.updateToolbarState();
                    this.updateSelectionHighlights(grid, desc.key, band);

                    const onMove = (moveEvt) => {
                        const target = document.elementFromPoint(moveEvt.clientX, moveEvt.clientY)?.closest(".rpt-grid-design-cell");
                        if (!target || target.dataset.bandKey !== desc.key) return;
                        const tr = Number(target.dataset.row);
                        const tc = Number(target.dataset.col);
                        if (!Number.isNaN(tr) && !Number.isNaN(tc)) {
                            this.selection.focusRow = tr;
                            this.selection.focusCol = tc;
                            this.updateSelectionHighlights(grid, desc.key, band);
                            this.updateToolbarState();
                        }
                    };
                    const onUp = () => {
                        document.removeEventListener("mousemove", onMove);
                        document.removeEventListener("mouseup", onUp);
                        const finalNorm = this.getNormalizedSelection(band);
                        this.selectedRow = finalNorm.minRow;
                        this.selectedCol = finalNorm.minCol;
                        this.updateSelectionHighlights(grid, desc.key, band);
                        this.updateToolbarState();
                        if (this.activeDrawer === "INSPECTOR") this.renderInspectorDrawer();
                    };
                    document.addEventListener("mousemove", onMove);
                    document.addEventListener("mouseup", onUp);
                });

                grid.appendChild(btn);
            }
        }
        pane.appendChild(grid);
        return pane;
    }

    updateSelectionHighlights(grid, bandKey, band) {
        const norm = this.getNormalizedSelection(band);
        this.getEls().rptGridBandsCanvas?.querySelectorAll(".rpt-grid-design-cell").forEach(el => {
            if (el.dataset.bandKey !== bandKey) {
                el.classList.remove("is-in-selection", "is-selected");
                return;
            }
            const r = Number(el.dataset.row);
            const c = Number(el.dataset.col);
            const rs = Math.max(1, Number(el.dataset.rowSpan || 1));
            const cs = Math.max(1, Number(el.dataset.colSpan || 1));
            el.classList.toggle("is-in-selection", r <= norm.maxRow && (r + rs - 1) >= norm.minRow && c <= norm.maxCol && (c + cs - 1) >= norm.minCol);
            el.classList.toggle("is-selected", r === norm.minRow && c === norm.minCol);
        });
        this.getEls().rptGridBandsCanvas?.querySelectorAll(".rpt-grid-band-card").forEach(card => {
            card.classList.toggle("is-active-band", card.dataset.bandKey === bandKey);
        });
        void grid;
    }

    buildCellPreviewHtml(cell) {
        const type = String(cell.cellType || "EMPTY").toUpperCase();
        const align = String(cell.align || "LEFT").toLowerCase();
        const styleParts = [`text-align:${align}`];
        if (cell.textColor) styleParts.push(`color:${cell.textColor}`);
        if (cell.fontWeight === "BOLD") styleParts.push("font-weight:700");
        if (cell.fontStyle === "ITALIC") styleParts.push("font-style:italic");
        const styleAttr = `style="${escapeHtml(styleParts.join(";"))}"`;

        if (type === "EMPTY") return `<span class="form-design-empty-hint">Empty</span>`;
        if (type === "DIVIDER") return `<hr class="form-widget-divider">`;
        if (type === "LABEL") return `<div class="rpt-gcell-text" ${styleAttr}>${escapeHtml(cell.text || cell.label || "Label")}</div>`;
        if (type === "FIELD") return `<span class="rpt-gcell-pill is-field" ${styleAttr}>[ ${escapeHtml(cell.fieldName || "field")} ]</span>`;
        if (type === "EXPRESSION") return `<span class="rpt-gcell-pill is-expr" ${styleAttr}>fx ${escapeHtml(cell.expression || "0")}</span>`;
        if (type === "AGGREGATE") {
            const agg = cell.aggregate && cell.aggregate !== "NONE" ? cell.aggregate : "SUM";
            return `<span class="rpt-gcell-pill is-agg" ${styleAttr}>Σ ${escapeHtml(agg)}(${escapeHtml(cell.fieldName || cell.expression || "*")})</span>`;
        }
        if (type === "CHART") return `<div class="rpt-gcell-chart">📊 ${escapeHtml(cell.chartId || "Select chart")}</div>`;
        if (type === "IMAGE") return `<div class="rpt-gcell-chart">🖼 ${escapeHtml(cell.label || cell.imageSrc || "Image")}</div>`;
        if (type === "PAGE_NUMBER") return `<span class="rpt-gcell-pill is-page" ${styleAttr}>${escapeHtml(cell.text || "Page {{page}} of {{pages}}")}</span>`;
        return `<span class="rpt-gcell-text">${escapeHtml(cell.label || type)}</span>`;
    }

    attachColResizer(handleEl, hdrEl, szEl, gridEl, band, colIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            this.pushUndoSnapshot();
            band.columns[colIdx].size = 1;
            band.columns[colIdx].unit = "FR";
            this.renderBandsCanvas();
            this.renderTrackBar();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            this.pushUndoSnapshot();
            const startX = e.clientX;
            const startW = Math.max(48, Math.round(hdrEl.getBoundingClientRect().width));
            handleEl.classList.add("is-resizing");
            const onMove = (me) => {
                const nextW = Math.max(48, Math.round(startW + (me.clientX - startX)));
                band.columns[colIdx].size = nextW;
                band.columns[colIdx].unit = "PX";
                gridEl.style.gridTemplateColumns = `56px ${band.columns.map(c => designerTrackCss(c, true)).join(" ")}`;
                szEl.textContent = `${nextW}px`;
            };
            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                this.renderTrackBar();
            };
            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    attachRowResizer(handleEl, hdrEl, szEl, gridEl, band, rowIdx) {
        handleEl.addEventListener("dblclick", (e) => {
            e.preventDefault();
            e.stopPropagation();
            this.pushUndoSnapshot();
            band.rows[rowIdx].size = null;
            band.rows[rowIdx].unit = "AUTO";
            this.renderBandsCanvas();
            this.renderTrackBar();
        });
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            this.pushUndoSnapshot();
            const startY = e.clientY;
            const startH = Math.max(30, Math.round(hdrEl.getBoundingClientRect().height));
            handleEl.classList.add("is-resizing");
            const onMove = (me) => {
                const nextH = Math.max(30, Math.round(startH + (me.clientY - startY)));
                band.rows[rowIdx].size = nextH;
                band.rows[rowIdx].unit = "PX";
                gridEl.style.gridTemplateRows = `26px ${band.rows.map(r => designerTrackCss(r, false)).join(" ")}`;
                szEl.textContent = `${nextH}px`;
            };
            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                this.renderTrackBar();
            };
            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    setCellInBand(band, r, c, cellObj) {
        band.cells = (band.cells || []).filter(x => !(x.row === r && x.column === c));
        if (cellObj && cellObj.cellType && cellObj.cellType !== "EMPTY") {
            band.cells.push(cellObj);
        }
    }

    placeElementAt(bandKey, r, c, cellType) {
        const desc = this.findBandDescriptor(bandKey);
        if (!desc) return;
        const band = desc.band;
        const existing = (band.cells || []).find(x => x.row === r && x.column === c);
        const rs = existing?.rowSpan || 1;
        const cs = existing?.colSpan || 1;
        this.pushUndoSnapshot();
        const fields = this.deps.getSourceFields() || [];
        const charts = this.getDraft()?.charts || [];
        const next = {
            row: r,
            column: c,
            rowSpan: rs,
            colSpan: cs,
            cellType,
            label: cellType === "LABEL" ? "Label" : null,
            text: cellType === "LABEL" ? "Label Text" : (cellType === "PAGE_NUMBER" ? "Page {{page}} of {{pages}}" : null),
            fieldName: (cellType === "FIELD" || cellType === "AGGREGATE") ? (fields[0]?.name || "") : null,
            expression: cellType === "EXPRESSION" ? "0" : null,
            aggregate: cellType === "AGGREGATE" ? "SUM" : "NONE",
            format: "AUTO",
            chartId: cellType === "CHART" ? (charts[0]?.id || "") : null,
            imageSrc: null,
            align: cellType === "AGGREGATE" ? "RIGHT" : "LEFT",
            verticalAlign: "MIDDLE"
        };
        this.setCellInBand(band, r, c, next);
        this.setSingleSelection(desc.key, r, c);
        this.render();
    }

    placeFieldAt(bandKey, r, c, fieldName) {
        const desc = this.findBandDescriptor(bandKey);
        if (!desc) return;
        const band = desc.band;
        const existing = (band.cells || []).find(x => x.row === r && x.column === c);
        const isSummaryBand = desc.key === "reportFooter" || desc.breakSide === "footer";
        this.pushUndoSnapshot();
        this.setCellInBand(band, r, c, {
            row: r,
            column: c,
            rowSpan: existing?.rowSpan || 1,
            colSpan: existing?.colSpan || 1,
            cellType: isSummaryBand ? "AGGREGATE" : "FIELD",
            label: fieldName,
            fieldName,
            aggregate: isSummaryBand ? "SUM" : "NONE",
            format: "AUTO",
            align: isSummaryBand ? "RIGHT" : "LEFT",
            verticalAlign: "MIDDLE"
        });
        this.setSingleSelection(desc.key, r, c);
        this.render();
    }

    placeChartAt(bandKey, r, c, chartId) {
        const desc = this.findBandDescriptor(bandKey);
        if (!desc) return;
        const existing = (desc.band.cells || []).find(x => x.row === r && x.column === c);
        this.pushUndoSnapshot();
        this.setCellInBand(desc.band, r, c, {
            row: r,
            column: c,
            rowSpan: existing?.rowSpan || 1,
            colSpan: existing?.colSpan || Math.min(desc.band.columns.length - c, 2),
            cellType: "CHART",
            chartId,
            align: "CENTER",
            verticalAlign: "MIDDLE"
        });
        this.setSingleSelection(desc.key, r, c);
        this.render();
    }

    moveOrSwapCell(fromBandKey, fromR, fromC, toBandKey, toR, toC) {
        if (fromBandKey === toBandKey && fromR === toR && fromC === toC) return;
        const fromDesc = this.findBandDescriptor(fromBandKey);
        const toDesc = this.findBandDescriptor(toBandKey);
        if (!fromDesc || !toDesc) return;
        const src = (fromDesc.band.cells || []).find(x => x.row === fromR && x.column === fromC);
        if (!src || src.cellType === "EMPTY") return;
        const dst = (toDesc.band.cells || []).find(x => x.row === toR && x.column === toC);

        const sRs = Math.max(1, Number(src.rowSpan || 1));
        const sCs = Math.max(1, Number(src.colSpan || 1));
        if (!dst || dst.cellType === "EMPTY") {
            if (toR + sRs > toDesc.band.rows.length || toC + sCs > toDesc.band.columns.length) {
                this.deps.setStatus("error", "Moved cell span exceeds target band bounds.");
                return;
            }
            const collides = (toDesc.band.cells || []).some(other => {
                if (other === src) return false;
                const ors = Math.max(1, Number(other.rowSpan || 1));
                const ocs = Math.max(1, Number(other.colSpan || 1));
                return toR < other.row + ors && toR + sRs > other.row && toC < other.column + ocs && toC + sCs > other.column;
            });
            if (collides) {
                this.deps.setStatus("error", "Cannot move cell onto occupied cells.");
                return;
            }
            this.pushUndoSnapshot();
            fromDesc.band.cells = fromDesc.band.cells.filter(x => x !== src);
            src.row = toR;
            src.column = toC;
            toDesc.band.cells.push(src);
        } else {
            const dRs = Math.max(1, Number(dst.rowSpan || 1));
            const dCs = Math.max(1, Number(dst.colSpan || 1));
            if (sRs !== 1 || sCs !== 1 || dRs !== 1 || dCs !== 1) {
                this.deps.setStatus("error", "Only 1×1 cells can be swapped directly.");
                return;
            }
            this.pushUndoSnapshot();
            if (fromBandKey === toBandKey) {
                src.row = toR; src.column = toC;
                dst.row = fromR; dst.column = fromC;
            } else {
                fromDesc.band.cells = fromDesc.band.cells.filter(x => x !== src);
                toDesc.band.cells = toDesc.band.cells.filter(x => x !== dst);
                src.row = toR; src.column = toC;
                dst.row = fromR; dst.column = fromC;
                toDesc.band.cells.push(src);
                fromDesc.band.cells.push(dst);
            }
        }
        this.deps.setStatus("", "");
        this.setSingleSelection(toDesc.key, toR, toC);
        this.render();
    }

    mergeSelectedCells() {
        const band = this.getActiveBand();
        if (!band) return;
        const norm = this.getNormalizedSelection(band);
        const rowSpan = norm.maxRow - norm.minRow + 1;
        const colSpan = norm.maxCol - norm.minCol + 1;
        if (rowSpan <= 1 && colSpan <= 1) return;
        const overlapping = (band.cells || []).filter(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            return cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        const populated = overlapping.filter(c => c.cellType && c.cellType !== "EMPTY");
        if (populated.length > 1) {
            this.deps.setStatus("error", "Clear extra populated cells before merging.");
            return;
        }
        this.deps.setStatus("", "");
        this.pushUndoSnapshot();
        const dropSet = new Set(overlapping);
        band.cells = (band.cells || []).filter(c => !dropSet.has(c));
        const kept = populated[0]
            ? { ...populated[0], row: norm.minRow, column: norm.minCol, rowSpan, colSpan }
            : { row: norm.minRow, column: norm.minCol, rowSpan, colSpan, cellType: "LABEL", text: "" };
        band.cells.push(kept);
        this.setSingleSelection(this.activeBandKey, norm.minRow, norm.minCol);
        this.render();
    }

    unmergeSelectedCell() {
        const band = this.getActiveBand();
        if (!band) return;
        const norm = this.getNormalizedSelection(band);
        const merged = (band.cells || []).find(cell => {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            return (rs > 1 || cs > 1)
                && cell.row <= norm.maxRow && (cell.row + rs - 1) >= norm.minRow
                && cell.column <= norm.maxCol && (cell.column + cs - 1) >= norm.minCol;
        });
        if (!merged) return;
        this.pushUndoSnapshot();
        merged.rowSpan = 1;
        merged.colSpan = 1;
        this.setSingleSelection(this.activeBandKey, merged.row, merged.column);
        this.render();
    }

    appendRowToActiveBand() {
        const band = this.getActiveBand();
        if (!band || band.rows.length >= 100) return;
        this.pushUndoSnapshot();
        band.rows.push(makeDefaultRowTrack());
        this.render();
    }

    removeLastRowFromActiveBand() {
        const band = this.getActiveBand();
        if (!band || band.rows.length <= 1) return;
        const lastIdx = band.rows.length - 1;
        if ((band.cells || []).some(c => c.cellType !== "EMPTY" && (c.row + Math.max(1, Number(c.rowSpan || 1)) > lastIdx))) {
            this.deps.setStatus("error", `Clear cells in row ${lastIdx + 1} before removing it.`);
            return;
        }
        this.pushUndoSnapshot();
        band.rows.pop();
        band.cells = (band.cells || []).filter(c => c.row < band.rows.length);
        this.deps.setStatus("", "");
        this.render();
    }

    appendColToActiveBand() {
        const band = this.getActiveBand();
        if (!band || band.columns.length >= 50) return;
        this.pushUndoSnapshot();
        band.columns.push(makeDefaultColTrack());
        this.render();
    }

    removeLastColFromActiveBand() {
        const band = this.getActiveBand();
        if (!band || band.columns.length <= 1) return;
        const lastIdx = band.columns.length - 1;
        if ((band.cells || []).some(c => c.cellType !== "EMPTY" && (c.column + Math.max(1, Number(c.colSpan || 1)) > lastIdx))) {
            this.deps.setStatus("error", `Clear cells in column ${columnLetters(lastIdx)} before removing it.`);
            return;
        }
        this.pushUndoSnapshot();
        band.columns.pop();
        band.cells = (band.cells || []).filter(c => c.column < band.columns.length);
        this.deps.setStatus("", "");
        this.render();
    }

    insertTrackBefore(band, kind, idx) {
        this.pushUndoSnapshot();
        if (kind === "COL") {
            band.columns.splice(idx, 0, makeDefaultColTrack());
            for (const c of band.cells || []) {
                const cs = Math.max(1, Number(c.colSpan || 1));
                if (c.column >= idx) c.column += 1;
                else if (c.column + cs > idx) c.colSpan = cs + 1;
            }
            this.activeTrack = { bandKey: this.activeBandKey, kind: "COL", index: idx };
        } else {
            band.rows.splice(idx, 0, makeDefaultRowTrack());
            for (const c of band.cells || []) {
                const rs = Math.max(1, Number(c.rowSpan || 1));
                if (c.row >= idx) c.row += 1;
                else if (c.row + rs > idx) c.rowSpan = rs + 1;
            }
            this.activeTrack = { bandKey: this.activeBandKey, kind: "ROW", index: idx };
        }
        this.render();
    }

    removeTrackAt(band, kind, idx) {
        if (kind === "COL") {
            if (band.columns.length <= 1) return;
            if ((band.cells || []).some(c => c.cellType !== "EMPTY" && c.column === idx)) {
                this.deps.setStatus("error", `Clear cells in column ${columnLetters(idx)} before deleting it.`);
                return;
            }
            this.pushUndoSnapshot();
            band.columns.splice(idx, 1);
            for (const c of band.cells || []) {
                const cs = Math.max(1, Number(c.colSpan || 1));
                if (c.column > idx) c.column -= 1;
                else if (c.column < idx && c.column + cs > idx) c.colSpan = Math.max(1, cs - 1);
            }
            this.activeTrack = { bandKey: this.activeBandKey, kind: "COL", index: Math.min(idx, band.columns.length - 1) };
        } else {
            if (band.rows.length <= 1) return;
            if ((band.cells || []).some(c => c.cellType !== "EMPTY" && c.row === idx)) {
                this.deps.setStatus("error", `Clear cells in row ${idx + 1} before deleting it.`);
                return;
            }
            this.pushUndoSnapshot();
            band.rows.splice(idx, 1);
            for (const c of band.cells || []) {
                const rs = Math.max(1, Number(c.rowSpan || 1));
                if (c.row > idx) c.row -= 1;
                else if (c.row < idx && c.row + rs > idx) c.rowSpan = Math.max(1, rs - 1);
            }
            this.activeTrack = { bandKey: this.activeBandKey, kind: "ROW", index: Math.min(idx, band.rows.length - 1) };
        }
        this.deps.setStatus("", "");
        this.render();
    }

    copySelectedCell() {
        const band = this.getActiveBand();
        const found = (band?.cells || []).find(c => c.row === this.selectedRow && c.column === this.selectedCol);
        this.clipboardCell = found ? structuredClone(found) : null;
    }

    clearSelectedCell() {
        const band = this.getActiveBand();
        if (!band) return;
        this.pushUndoSnapshot();
        this.setCellInBand(band, this.selectedRow, this.selectedCol, null);
        this.render();
    }

    pasteToSelectedCell() {
        if (!this.clipboardCell) return;
        const band = this.getActiveBand();
        if (!band) return;
        const r = this.selectedRow;
        const c = this.selectedCol;
        const rs = Math.max(1, Number(this.clipboardCell.rowSpan || 1));
        const cs = Math.max(1, Number(this.clipboardCell.colSpan || 1));
        if (r + rs > band.rows.length || c + cs > band.columns.length) {
            this.deps.setStatus("error", "Pasted cell exceeds band bounds.");
            return;
        }
        this.pushUndoSnapshot();
        const cloned = structuredClone(this.clipboardCell);
        cloned.row = r;
        cloned.column = c;
        this.setCellInBand(band, r, c, cloned);
        this.render();
    }

    addBreakSection(fieldNameOverride = null) {
        const gl = this.getGridLayout();
        if (!gl) return;
        const fields = this.deps.getSourceFields() || [];
        const fieldName = fieldNameOverride || fields[0]?.name || "category";
        const cols = Math.max(2, gl.body.columns.length);
        const id = `brk-${Date.now().toString(36).slice(-5)}-${gl.breakSections.length + 1}`;
        this.pushUndoSnapshot();
        const headBand = makeEmptyBand(`${id}-head`, cols, 1, false, false);
        headBand.backgroundColor = "#eff6ff";
        headBand.cells.push({
            row: 0, column: 0, rowSpan: 1, colSpan: Math.min(cols, 2),
            cellType: "LABEL", text: `${fieldName}: {{group.value}} ({{group.count}})`,
            fontWeight: "BOLD", align: "LEFT", verticalAlign: "MIDDLE"
        });
        const footBand = makeEmptyBand(`${id}-foot`, cols, 1, false, false);
        footBand.backgroundColor = "#f1f5f9";
        footBand.cells.push({
            row: 0, column: 0, rowSpan: 1, colSpan: 1,
            cellType: "LABEL", text: "Subtotal — {{group.value}}",
            fontWeight: "SEMIBOLD", align: "LEFT", verticalAlign: "MIDDLE"
        });
        gl.breakSections.push({
            id,
            fieldName,
            label: fieldName,
            sortDirection: "ASC",
            hideDetailRows: false,
            pageBreakBefore: false,
            pageBreakAfter: false,
            keepTogether: true,
            header: headBand,
            footer: footBand
        });
        this.activeBandKey = `break:${id}:header`;
        this.render();
    }

    renderToolboxDrawer() {
        const body = this.getEls().reportGridToolboxBody;
        if (!body) return;
        body.innerHTML = "";
        const hint = document.createElement("div");
        hint.className = "form-hint";
        hint.textContent = "Click a chip to place in the selected cell, or drag directly into any band cell.";
        body.appendChild(hint);

        const elSec = document.createElement("div");
        elSec.className = "form-palette-section";
        elSec.innerHTML = `<span class="form-palette-label">Elements</span>`;
        const elGrid = document.createElement("div");
        elGrid.className = "form-palette-widget-grid";
        for (const item of TOOLBOX_ELEMENTS) {
            const chip = document.createElement("button");
            chip.type = "button";
            chip.className = "form-palette-chip";
            chip.draggable = true;
            chip.dataset.rptElement = item.type;
            chip.innerHTML = `<span class="form-palette-icon">${escapeHtml(item.icon)}</span><span>${escapeHtml(item.label)}</span>`;
            chip.addEventListener("dragstart", (evt) => {
                evt.dataTransfer?.setData("application/x-datasheet-report-grid", JSON.stringify({ kind: "toolbox-element", cellType: item.type }));
            });
            chip.addEventListener("click", () => {
                this.placeElementAt(this.activeBandKey, this.selectedRow, this.selectedCol, item.type);
            });
            elGrid.appendChild(chip);
        }
        elSec.appendChild(elGrid);
        body.appendChild(elSec);

        const fields = this.deps.getSourceFields() || [];
        if (fields.length > 0) {
            const fSec = document.createElement("div");
            fSec.className = "form-palette-section";
            fSec.innerHTML = `<span class="form-palette-label">Source Table Fields</span>`;
            const fRow = document.createElement("div");
            fRow.className = "form-palette-row";
            for (const f of fields) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip";
                chip.draggable = true;
                chip.dataset.rptField = f.name;
                chip.title = `Click or drag '${f.name}' (inserts Aggregate in footer bands)`;
                chip.textContent = f.name;
                chip.addEventListener("dragstart", (evt) => {
                    evt.dataTransfer?.setData("application/x-datasheet-report-grid", JSON.stringify({ kind: "toolbox-field", fieldName: f.name }));
                });
                chip.addEventListener("click", () => {
                    this.placeFieldAt(this.activeBandKey, this.selectedRow, this.selectedCol, f.name);
                });
                fRow.appendChild(chip);
            }
            fSec.appendChild(fRow);
            body.appendChild(fSec);
        }

        const charts = this.getDraft()?.charts || [];
        const cSec = document.createElement("div");
        cSec.className = "form-palette-section";
        cSec.innerHTML = `<span class="form-palette-label">Defined Charts</span>`;
        if (charts.length === 0) {
            const empty = document.createElement("div");
            empty.className = "form-hint";
            empty.textContent = "Add charts in Settings → Charts to drop them into a band.";
            cSec.appendChild(empty);
        } else {
            const cList = document.createElement("div");
            cList.className = "form-palette-list";
            for (const ch of charts) {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "form-palette-chip is-subform-suggest";
                chip.draggable = true;
                chip.dataset.rptChart = ch.id;
                chip.textContent = `📊 ${ch.title || ch.id} (${ch.chartType || "BAR"})`;
                chip.addEventListener("dragstart", (evt) => {
                    evt.dataTransfer?.setData("application/x-datasheet-report-grid", JSON.stringify({ kind: "toolbox-chart", chartId: ch.id }));
                });
                chip.addEventListener("click", () => {
                    this.placeChartAt(this.activeBandKey, this.selectedRow, this.selectedCol, ch.id);
                });
                cList.appendChild(chip);
            }
            cSec.appendChild(cList);
        }
        body.appendChild(cSec);
    }

    renderSettingsDrawer() {
        const body = this.getEls().reportGridSettingsBody;
        const draft = this.getDraft();
        if (!body || !draft) return;
        this.settingsFilterBuilder = null;

        const tabs = [
            ["general", "General"],
            ["page", "Page & Theme"],
            ["breaks", "Breaks"],
            ["charts", "Charts"],
            ["codeBehind", "Code-Behind"]
        ];
        body.innerHTML = `<div class="rpt-grid-drawer-tabs" role="tablist">${tabs.map(([k, lbl]) =>
            `<button type="button" class="mode-btn${this.settingsTab === k ? " active" : ""}" data-rpt-set-tab="${k}">${lbl}</button>`
        ).join("")}</div><div id="rpt-grid-set-content" class="form-insp-section-stack"></div>`;

        body.querySelectorAll("[data-rpt-set-tab]").forEach(btn => {
            btn.addEventListener("click", () => {
                this.settingsTab = btn.dataset.rptSetTab;
                this.renderSettingsDrawer();
            });
        });

        const content = body.querySelector("#rpt-grid-set-content");
        if (this.settingsTab === "general") {
            const dsOptions = collectAllDatasources(this.deps.getState().cellInfo, {
                includeGit: false, includeSystemChildren: false, includeCountsInViewsLabel: true
            });
            const hasDs = draft.datasourceId && dsOptions.some(d => d.id.toLowerCase() === draft.datasourceId.toLowerCase());
            const tables = this.deps.getSourceTables() || [];
            content.innerHTML = `
                <div class="form-grid">
                    <label class="form-field"><span>Report ID</span><input id="rpt-grid-set-id" type="text" value="${escapeHtml(draft.id || "")}"></label>
                    <label class="form-field"><span>Title</span><input id="rpt-grid-set-title" type="text" value="${escapeHtml(draft.title || "")}"></label>
                    <label class="form-field"><span>Subtitle</span><input id="rpt-grid-set-subtitle" type="text" value="${escapeHtml(draft.subtitle || "")}"></label>
                    <label class="form-field"><span>Group (optional)</span><input id="rpt-grid-set-group" type="text" value="${escapeHtml(draft.group || "")}"></label>
                    <label class="form-field"><span>Datasource</span>
                        <select id="rpt-grid-set-ds">
                            <option value="">-- Unbound --</option>
                            ${!hasDs && draft.datasourceId ? `<option value="${escapeHtml(draft.datasourceId)}" selected>${escapeHtml(draft.datasourceId)}</option>` : ""}
                            ${dsOptions.map(d => `<option value="${escapeHtml(d.id)}"${d.id.toLowerCase() === (draft.datasourceId || "").toLowerCase() ? " selected" : ""}>${escapeHtml(d.label)}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field"><span>Table or View</span>
                        <input id="rpt-grid-set-table" type="text" list="rpt-grid-set-table-list" value="${escapeHtml(draft.tableName || "")}">
                        <datalist id="rpt-grid-set-table-list">${tables.map(t => `<option value="${escapeHtml(t)}">`).join("")}</datalist>
                    </label>
                </div>
                <div class="form-field rpt-editor-filter-field">
                    <div class="fb-field-header">
                        <label for="rpt-grid-set-filter">Default Filter Expression</label>
                        <div id="rpt-grid-set-filter-toggle"></div>
                    </div>
                    <input id="rpt-grid-set-filter" type="text" value="${escapeHtml(draft.filter || "")}" placeholder="status == 'ACTIVE'">
                    <div id="rpt-grid-set-filter-builder" class="rpt-fb-panel rpt-fb-inline hidden"></div>
                </div>
                <label class="form-field"><span>Description</span><textarea id="rpt-grid-set-desc" rows="2">${escapeHtml(draft.description || "")}</textarea></label>
                <label class="form-check"><input id="rpt-grid-set-sync" type="checkbox"${draft.gridLayout?.syncColumnWidths !== false ? " checked" : ""}><span>Sync column widths across bands</span></label>
                <div class="form-grid-toolbar">
                    <button id="rpt-grid-rebuild-btn" type="button" class="btn btn-secondary btn-mini">Rebuild Grid from Structured</button>
                </div>
            `;
            const fInp = content.querySelector("#rpt-grid-set-filter");
            this.settingsFilterBuilder = createInlineFilterFieldBuilder({
                idPrefix: "rpt-grid-set-filter",
                toggleHostEl: content.querySelector("#rpt-grid-set-filter-toggle"),
                builderHostEl: content.querySelector("#rpt-grid-set-filter-builder"),
                dialect: "predicate",
                fields: this.deps.getSourceFields() || [],
                getValue: () => draft.filter || "",
                setValue: (expr) => { draft.filter = expr; if (fInp) fInp.value = expr; },
                setLiteralVisible: (vis) => fInp?.classList.toggle("hidden", !vis),
                onChange: (expr) => { draft.filter = expr; },
                focusLiteral: () => fInp?.focus()
            });
            content.querySelector("#rpt-grid-set-id").addEventListener("input", e => { draft.id = e.target.value; });
            content.querySelector("#rpt-grid-set-title").addEventListener("input", e => { draft.title = e.target.value; });
            content.querySelector("#rpt-grid-set-subtitle").addEventListener("input", e => { draft.subtitle = e.target.value; });
            content.querySelector("#rpt-grid-set-group").addEventListener("input", e => { draft.group = e.target.value.trim() || null; });
            content.querySelector("#rpt-grid-set-desc").addEventListener("input", e => { draft.description = e.target.value; });
            fInp.addEventListener("input", e => { draft.filter = e.target.value; });
            content.querySelector("#rpt-grid-set-sync").addEventListener("change", e => { ensureGridLayout(draft).syncColumnWidths = e.target.checked; });
            content.querySelector("#rpt-grid-set-ds").addEventListener("change", async e => {
                draft.datasourceId = e.target.value;
                const nextTables = await this.deps.refreshSourceTables(draft.datasourceId);
                if (nextTables.length > 0 && !nextTables.includes(draft.tableName)) draft.tableName = nextTables[0];
                await this.deps.refreshSourceSchema(draft);
                this.renderSettingsDrawer();
            });
            const tblEl = content.querySelector("#rpt-grid-set-table");
            tblEl.addEventListener("input", e => { draft.tableName = e.target.value; });
            tblEl.addEventListener("change", async () => {
                const nextFields = await this.deps.refreshSourceSchema(draft);
                this.settingsFilterBuilder?.setFields(nextFields);
            });
            content.querySelector("#rpt-grid-rebuild-btn").addEventListener("click", () => void this.deps.rebuildFromStructured());
            return;
        }

        if (this.settingsTab === "page") {
            const ps = draft.pageSetup || (draft.pageSetup = {});
            content.innerHTML = `
                <div class="form-grid">
                    <label class="form-field"><span>Page Size</span><select id="rpt-gp-size">${["A4", "LETTER", "LEGAL"].map(p => `<option value="${p}"${(ps.pageSize || "A4") === p ? " selected" : ""}>${p}</option>`).join("")}</select></label>
                    <label class="form-field"><span>Orientation</span><select id="rpt-gp-orient">${["PORTRAIT", "LANDSCAPE"].map(o => `<option value="${o}"${(ps.orientation || "PORTRAIT") === o ? " selected" : ""}>${o}</option>`).join("")}</select></label>
                    <label class="form-field"><span>Theme</span><select id="rpt-gp-theme">${["EXECUTIVE", "MODERN", "CORPORATE", "MINIMAL"].map(t => `<option value="${t}"${(ps.theme || "EXECUTIVE") === t ? " selected" : ""}>${t}</option>`).join("")}</select></label>
                    <label class="form-field"><span>Font Family</span><select id="rpt-gp-font">${["SANS", "SERIF", "MONO"].map(f => `<option value="${f}"${(ps.fontFamily || "SANS") === f ? " selected" : ""}>${f}</option>`).join("")}</select></label>
                    <label class="form-field"><span>Accent Color</span><input id="rpt-gp-accent" type="color" value="${escapeHtml(ps.accentColor || "#1d4ed8")}"></label>
                </div>
                <div class="form-grid">
                    <label class="form-field"><span>Top Margin (mm)</span><input id="rpt-gp-mt" type="number" min="0" max="60" value="${ps.marginTopMm ?? 16}"></label>
                    <label class="form-field"><span>Right Margin (mm)</span><input id="rpt-gp-mr" type="number" min="0" max="60" value="${ps.marginRightMm ?? 14}"></label>
                    <label class="form-field"><span>Bottom Margin (mm)</span><input id="rpt-gp-mb" type="number" min="0" max="60" value="${ps.marginBottomMm ?? 16}"></label>
                    <label class="form-field"><span>Left Margin (mm)</span><input id="rpt-gp-ml" type="number" min="0" max="60" value="${ps.marginLeftMm ?? 14}"></label>
                </div>
            `;
            content.querySelector("#rpt-gp-size").addEventListener("change", e => { ps.pageSize = e.target.value; });
            content.querySelector("#rpt-gp-orient").addEventListener("change", e => { ps.orientation = e.target.value; });
            content.querySelector("#rpt-gp-theme").addEventListener("change", e => { ps.theme = e.target.value; });
            content.querySelector("#rpt-gp-font").addEventListener("change", e => { ps.fontFamily = e.target.value; });
            content.querySelector("#rpt-gp-accent").addEventListener("input", e => { ps.accentColor = e.target.value; });
            content.querySelector("#rpt-gp-mt").addEventListener("change", e => { ps.marginTopMm = Number(e.target.value) || 0; });
            content.querySelector("#rpt-gp-mr").addEventListener("change", e => { ps.marginRightMm = Number(e.target.value) || 0; });
            content.querySelector("#rpt-gp-mb").addEventListener("change", e => { ps.marginBottomMm = Number(e.target.value) || 0; });
            content.querySelector("#rpt-gp-ml").addEventListener("change", e => { ps.marginLeftMm = Number(e.target.value) || 0; });
            return;
        }

        if (this.settingsTab === "breaks") {
            const gl = ensureGridLayout(draft);
            const hdr = document.createElement("div");
            hdr.className = "rpt-list-card-head";
            hdr.innerHTML = `<strong>Break Sections (${gl.breakSections.length})</strong><button id="rpt-gb-add" type="button" class="btn btn-mini btn-primary">+ Add Break</button>`;
            content.appendChild(hdr);
            hdr.querySelector("#rpt-gb-add").addEventListener("click", () => {
                this.addBreakSection();
                this.renderSettingsDrawer();
            });
            gl.breakSections.forEach((bs, idx) => {
                const card = document.createElement("div");
                card.className = "rpt-list-card";
                card.innerHTML = `
                    <div class="rpt-list-card-head"><strong>Level ${idx + 1}: ${escapeHtml(bs.label || bs.fieldName)}</strong><button type="button" class="btn-danger-mini" data-del="${idx}">Remove</button></div>
                    <div class="form-grid">
                        <label class="form-field"><span>Group Field</span><input data-k="fieldName" type="text" value="${escapeHtml(bs.fieldName || "")}"></label>
                        <label class="form-field"><span>Label</span><input data-k="label" type="text" value="${escapeHtml(bs.label || "")}"></label>
                        <label class="form-field"><span>Sort</span><select data-k="sortDirection"><option value="ASC"${bs.sortDirection !== "DESC" ? " selected" : ""}>ASC</option><option value="DESC"${bs.sortDirection === "DESC" ? " selected" : ""}>DESC</option></select></label>
                    </div>
                    <div class="form-grid">
                        <label class="form-check"><input data-k="hideDetailRows" type="checkbox"${bs.hideDetailRows ? " checked" : ""}><span>Hide Detail Rows</span></label>
                        <label class="form-check"><input data-k="pageBreakBefore" type="checkbox"${bs.pageBreakBefore ? " checked" : ""}><span>Page Break Before</span></label>
                        <label class="form-check"><input data-k="pageBreakAfter" type="checkbox"${bs.pageBreakAfter ? " checked" : ""}><span>Page Break After</span></label>
                        <label class="form-check"><input data-k="keepTogether" type="checkbox"${bs.keepTogether !== false ? " checked" : ""}><span>Keep Together</span></label>
                    </div>
                `;
                card.querySelectorAll("[data-k]").forEach(el => {
                    el.addEventListener("change", () => {
                        const k = el.dataset.k;
                        bs[k] = el.type === "checkbox" ? el.checked : el.value;
                        this.renderBandsCanvas();
                        this.renderBandToggles();
                    });
                });
                card.querySelector("[data-del]").addEventListener("click", () => {
                    this.pushUndoSnapshot();
                    gl.breakSections.splice(idx, 1);
                    this.render();
                });
                content.appendChild(card);
            });
            return;
        }

        if (this.settingsTab === "charts") {
            if (!Array.isArray(draft.charts)) draft.charts = [];
            const hdr = document.createElement("div");
            hdr.className = "rpt-list-card-head";
            hdr.innerHTML = `<strong>Charts (${draft.charts.length})</strong><button id="rpt-gc-add" type="button" class="btn btn-mini btn-primary">+ Add Chart</button>`;
            content.appendChild(hdr);
            hdr.querySelector("#rpt-gc-add").addEventListener("click", () => {
                const fields = this.deps.getSourceFields() || [];
                draft.charts.push({
                    id: `chart-${draft.charts.length + 1}`,
                    title: `Chart ${draft.charts.length + 1}`,
                    chartType: "BAR",
                    categoryField: fields[0]?.name || "",
                    valueFields: fields[1]?.name ? [fields[1].name] : [],
                    aggregate: "SUM",
                    showLegend: true,
                    width: 680,
                    height: 360
                });
                this.renderSettingsDrawer();
                if (this.activeDrawer === "TOOLBOX") this.renderToolboxDrawer();
            });
            draft.charts.forEach((ch, idx) => {
                const card = document.createElement("div");
                card.className = "rpt-list-card";
                card.innerHTML = `
                    <div class="rpt-list-card-head"><strong>${escapeHtml(ch.id)} (${escapeHtml(ch.chartType || "BAR")})</strong><button type="button" class="btn-danger-mini" data-del="${idx}">Remove</button></div>
                    <div class="form-grid">
                        <label class="form-field"><span>Chart ID</span><input data-k="id" type="text" value="${escapeHtml(ch.id || "")}"></label>
                        <label class="form-field"><span>Title</span><input data-k="title" type="text" value="${escapeHtml(ch.title || "")}"></label>
                        <label class="form-field"><span>Type</span><select data-k="chartType"><optgroup label="2D">${CHART_TYPES_2D.map(t => `<option value="${t}"${ch.chartType === t ? " selected" : ""}>${t}</option>`).join("")}</optgroup><optgroup label="3D">${CHART_TYPES_3D.map(t => `<option value="${t}"${ch.chartType === t ? " selected" : ""}>${t}</option>`).join("")}</optgroup></select></label>
                        <label class="form-field"><span>Category / X</span><input data-k="categoryField" type="text" value="${escapeHtml(ch.categoryField || "")}"></label>
                        <label class="form-field"><span>Value / Y Fields</span><input data-k="valueFieldsStr" type="text" value="${escapeHtml((ch.valueFields || []).join(", "))}"></label>
                        <label class="form-field"><span>Aggregate</span><select data-k="aggregate">${AGGREGATE_TYPES.map(a => `<option value="${a}"${(ch.aggregate || "SUM") === a ? " selected" : ""}>${a}</option>`).join("")}</select></label>
                    </div>
                `;
                card.querySelectorAll("[data-k]").forEach(el => {
                    el.addEventListener("input", () => {
                        const k = el.dataset.k;
                        if (k === "valueFieldsStr") ch.valueFields = el.value.split(",").map(s => s.trim()).filter(Boolean);
                        else ch[k] = el.value;
                    });
                });
                card.querySelector("[data-del]").addEventListener("click", () => {
                    draft.charts.splice(idx, 1);
                    this.renderSettingsDrawer();
                });
                content.appendChild(card);
            });
            return;
        }

        if (this.settingsTab === "codeBehind") {
            void this.deps.renderCodeBehindTab(content, draft);
        }
    }

    renderInspectorDrawer() {
        const body = this.getEls().reportGridInspectorBody;
        const e = this.getEls();
        const desc = this.findBandDescriptor(this.activeBandKey);
        if (!body || !desc) return;
        const band = desc.band;

        if (e.reportGridInspectorTitle) {
            e.reportGridInspectorTitle.textContent = this.inspectorTab === "band"
                ? desc.label
                : `${desc.shortLabel} · ${formatCellRef(this.selectedRow, this.selectedCol)}`;
        }
        if (e.reportGridInspectorPill) {
            e.reportGridInspectorPill.textContent = this.inspectorTab === "band" ? "Band" : "Cell";
        }

        body.innerHTML = `<div class="rpt-grid-drawer-tabs" role="tablist">
            <button type="button" class="mode-btn${this.inspectorTab === "cell" ? " active" : ""}" data-rpt-insp-tab="cell">Cell</button>
            <button type="button" class="mode-btn${this.inspectorTab === "band" ? " active" : ""}" data-rpt-insp-tab="band">Band</button>
        </div><div id="rpt-grid-insp-content" class="form-insp-section-stack"></div>`;

        body.querySelectorAll("[data-rpt-insp-tab]").forEach(btn => {
            btn.addEventListener("click", () => {
                this.inspectorTab = btn.dataset.rptInspTab;
                this.renderInspectorDrawer();
            });
        });

        const host = body.querySelector("#rpt-grid-insp-content");
        if (this.inspectorTab === "band") {
            host.innerHTML = `
                <label class="form-check"><input id="rpt-bi-vis" type="checkbox"${band.visible !== false ? " checked" : ""}><span>Visible</span></label>
                <label class="form-check"><input id="rpt-bi-lines" type="checkbox"${band.showGridLines ? " checked" : ""}><span>Show Grid Lines</span></label>
                <div class="form-grid">
                    <label class="form-field"><span>Background Color</span><input id="rpt-bi-bg" type="text" value="${escapeHtml(band.backgroundColor || "")}" placeholder="#f8fafc"></label>
                    <label class="form-field"><span>Border Color</span><input id="rpt-bi-border" type="text" value="${escapeHtml(band.borderColor || "")}" placeholder="#cbd5e1"></label>
                    ${desc.key === "body" ? `<label class="form-field"><span>Alternate Row Color</span><input id="rpt-bi-alt" type="text" value="${escapeHtml(band.alternateRowColor || "")}" placeholder="#f1f5f9"></label>` : ""}
                    <label class="form-field"><span>Gap (px)</span><input id="rpt-bi-gap" type="number" min="0" max="48" value="${band.gapPx ?? 0}"></label>
                    <label class="form-field"><span>Padding (px)</span><input id="rpt-bi-pad" type="number" min="0" max="64" value="${band.paddingPx ?? ""}"></label>
                </div>
                <div class="form-grid">
                    <label class="form-check"><input id="rpt-bi-pbb" type="checkbox"${band.pageBreakBefore ? " checked" : ""}><span>Page Break Before</span></label>
                    <label class="form-check"><input id="rpt-bi-pba" type="checkbox"${band.pageBreakAfter ? " checked" : ""}><span>Page Break After</span></label>
                    <label class="form-check"><input id="rpt-bi-keep" type="checkbox"${band.keepTogether !== false ? " checked" : ""}><span>Keep Together</span></label>
                    <label class="form-check"><input id="rpt-bi-rep" type="checkbox"${band.repeatOnEveryPage ? " checked" : ""}><span>Repeat Every Page</span></label>
                </div>
            `;
            const commit = () => {
                band.visible = host.querySelector("#rpt-bi-vis").checked;
                band.showGridLines = host.querySelector("#rpt-bi-lines").checked;
                band.backgroundColor = host.querySelector("#rpt-bi-bg").value.trim() || null;
                band.borderColor = host.querySelector("#rpt-bi-border").value.trim() || null;
                const altEl = host.querySelector("#rpt-bi-alt");
                if (altEl) band.alternateRowColor = altEl.value.trim() || null;
                band.gapPx = Math.max(0, Math.min(48, Number(host.querySelector("#rpt-bi-gap").value) || 0));
                const rawPad = host.querySelector("#rpt-bi-pad").value.trim();
                band.paddingPx = rawPad === "" ? null : Math.max(0, Math.min(64, Number(rawPad) || 0));
                band.pageBreakBefore = host.querySelector("#rpt-bi-pbb").checked;
                band.pageBreakAfter = host.querySelector("#rpt-bi-pba").checked;
                band.keepTogether = host.querySelector("#rpt-bi-keep").checked;
                band.repeatOnEveryPage = host.querySelector("#rpt-bi-rep").checked;
                this.renderBandsCanvas();
                this.renderBandToggles();
            };
            host.querySelectorAll("input").forEach(el => el.addEventListener("change", commit));
            return;
        }

        const existing = (band.cells || []).find(c => c.row === this.selectedRow && c.column === this.selectedCol)
            || { row: this.selectedRow, column: this.selectedCol, rowSpan: 1, colSpan: 1, cellType: "EMPTY", align: "LEFT", verticalAlign: "MIDDLE", format: "AUTO", aggregate: "NONE", borderStyle: "INHERIT" };
        const fields = this.deps.getSourceFields() || [];
        const charts = this.getDraft()?.charts || [];

        host.innerHTML = `
            <div class="form-grid">
                <label class="form-field"><span>Cell Type</span>
                    <select id="rpt-ci-type">${CELL_TYPES.map(t => `<option value="${t}"${(existing.cellType || "EMPTY") === t ? " selected" : ""}>${t}</option>`).join("")}</select>
                </label>
                <label class="form-field"><span>Span</span><input type="text" readonly value="${existing.rowSpan || 1} × ${existing.colSpan || 1}"></label>
            </div>
            <label class="form-field"><span>Label / Alt Text</span><input id="rpt-ci-label" type="text" value="${escapeHtml(existing.label || "")}"></label>
            <div id="rpt-ci-text-wrap" class="form-field">
                <span>Text / Token Template</span>
                <textarea id="rpt-ci-text" rows="2">${escapeHtml(existing.text || "")}</textarea>
                <div class="rpt-token-chips">${TEXT_TOKENS.map(tok => `<button type="button" class="btn-mini rpt-tok-chip" data-tok="${escapeHtml(tok)}">${escapeHtml(tok)}</button>`).join("")}</div>
            </div>
            <div id="rpt-ci-field-wrap" class="form-grid">
                <label class="form-field"><span>Field Name</span>
                    <input id="rpt-ci-field" type="text" list="rpt-ci-field-list" value="${escapeHtml(existing.fieldName || "")}">
                    <datalist id="rpt-ci-field-list">${fields.map(f => `<option value="${escapeHtml(f.name)}">`).join("")}</datalist>
                </label>
                <label class="form-field"><span>Aggregate</span>
                    <select id="rpt-ci-agg">${AGGREGATE_TYPES.map(a => `<option value="${a}"${(existing.aggregate || "NONE") === a ? " selected" : ""}>${a}</option>`).join("")}</select>
                </label>
            </div>
            <label id="rpt-ci-expr-wrap" class="form-field"><span>Expression</span><input id="rpt-ci-expr" type="text" value="${escapeHtml(existing.expression || "")}" placeholder="price * quantity"></label>
            <label id="rpt-ci-chart-wrap" class="form-field"><span>Chart</span>
                <select id="rpt-ci-chart"><option value="">— Select chart —</option>${charts.map(ch => `<option value="${escapeHtml(ch.id)}"${existing.chartId === ch.id ? " selected" : ""}>${escapeHtml(ch.title || ch.id)} (${escapeHtml(ch.chartType || "BAR")})</option>`).join("")}</select>
            </label>
            <label id="rpt-ci-img-wrap" class="form-field"><span>Image URL or Data URI</span><input id="rpt-ci-img" type="text" value="${escapeHtml(existing.imageSrc || "")}" placeholder="https://... or data:image/..."></label>
            <div class="form-grid">
                <label class="form-field"><span>Format</span><select id="rpt-ci-fmt">${VALUE_FORMATS.map(f => `<option value="${f}"${(existing.format || "AUTO") === f ? " selected" : ""}>${f}</option>`).join("")}</select></label>
                <label class="form-field"><span>Currency</span><input id="rpt-ci-curr" type="text" value="${escapeHtml(existing.currencySymbol || "")}" placeholder="$"></label>
                <label class="form-field"><span>Decimals</span><input id="rpt-ci-dec" type="number" min="0" max="12" value="${existing.decimals ?? ""}"></label>
                <label class="form-field"><span>Prefix / Suffix</span><div class="input-action-row"><input id="rpt-ci-pre" type="text" placeholder="Pre" value="${escapeHtml(existing.prefix || "")}"><input id="rpt-ci-suf" type="text" placeholder="Suf" value="${escapeHtml(existing.suffix || "")}"></div></label>
            </div>
            <div class="form-grid">
                <label class="form-field"><span>Align</span><select id="rpt-ci-align">${["LEFT", "CENTER", "RIGHT"].map(a => `<option value="${a}"${(existing.align || "LEFT") === a ? " selected" : ""}>${a}</option>`).join("")}</select></label>
                <label class="form-field"><span>Vertical Align</span><select id="rpt-ci-valign">${["TOP", "MIDDLE", "BOTTOM"].map(a => `<option value="${a}"${(existing.verticalAlign || "MIDDLE") === a ? " selected" : ""}>${a}</option>`).join("")}</select></label>
                <label class="form-field"><span>Font Size (pt)</span><input id="rpt-ci-fs" type="number" min="6" max="72" value="${existing.fontSizePt ?? ""}"></label>
                <label class="form-field"><span>Weight / Style</span><div class="input-action-row"><select id="rpt-ci-fw">${["NORMAL", "SEMIBOLD", "BOLD"].map(w => `<option value="${w}"${(existing.fontWeight || "NORMAL") === w ? " selected" : ""}>${w}</option>`).join("")}</select><select id="rpt-ci-fst"><option value="NORMAL"${existing.fontStyle !== "ITALIC" ? " selected" : ""}>Normal</option><option value="ITALIC"${existing.fontStyle === "ITALIC" ? " selected" : ""}>Italic</option></select></div></label>
                <label class="form-field"><span>Text Color</span><input id="rpt-ci-fg" type="text" value="${escapeHtml(existing.textColor || "")}" placeholder="#1e293b"></label>
                <label class="form-field"><span>Background</span><input id="rpt-ci-bg" type="text" value="${escapeHtml(existing.backgroundColor || "")}" placeholder="#ffffff"></label>
                <label class="form-field"><span>Border</span><select id="rpt-ci-bdr">${BORDER_STYLES.map(b => `<option value="${b}"${(existing.borderStyle || "INHERIT") === b ? " selected" : ""}>${b}</option>`).join("")}</select></label>
                <label class="form-field"><span>Border Color / Pad</span><div class="input-action-row"><input id="rpt-ci-bcol" type="text" value="${escapeHtml(existing.borderColor || "")}" placeholder="#cbd5e1"><input id="rpt-ci-pad" type="number" min="0" max="64" value="${existing.paddingPx ?? ""}" placeholder="px"></div></label>
            </div>
            <div class="form-grid-toolbar">
                <button id="rpt-ci-copy" type="button" class="btn-mini">Copy</button>
                <button id="rpt-ci-paste" type="button" class="btn-mini">Paste</button>
                <button id="rpt-ci-clear" type="button" class="btn-danger-mini">Clear</button>
                <button id="rpt-ci-apply" type="button" class="btn btn-primary btn-mini">Apply Cell</button>
            </div>
        `;

        const typeSel = host.querySelector("#rpt-ci-type");
        const syncVisibility = () => {
            const t = typeSel.value;
            host.querySelector("#rpt-ci-text-wrap")?.classList.toggle("hidden", t !== "LABEL" && t !== "PAGE_NUMBER");
            host.querySelector("#rpt-ci-field-wrap")?.classList.toggle("hidden", t !== "FIELD" && t !== "AGGREGATE");
            host.querySelector("#rpt-ci-expr-wrap")?.classList.toggle("hidden", t !== "EXPRESSION" && t !== "AGGREGATE");
            host.querySelector("#rpt-ci-chart-wrap")?.classList.toggle("hidden", t !== "CHART");
            host.querySelector("#rpt-ci-img-wrap")?.classList.toggle("hidden", t !== "IMAGE");
        };
        syncVisibility();
        typeSel.addEventListener("change", syncVisibility);

        host.querySelectorAll(".rpt-tok-chip").forEach(tokBtn => {
            tokBtn.addEventListener("click", () => {
                const ta = host.querySelector("#rpt-ci-text");
                if (ta) ta.value = `${ta.value}${ta.value ? " " : ""}${tokBtn.dataset.tok}`;
            });
        });
        host.querySelector("#rpt-ci-copy").addEventListener("click", () => this.copySelectedCell());
        host.querySelector("#rpt-ci-paste").addEventListener("click", () => this.pasteToSelectedCell());
        host.querySelector("#rpt-ci-clear").addEventListener("click", () => this.clearSelectedCell());
        host.querySelector("#rpt-ci-apply").addEventListener("click", () => {
            this.pushUndoSnapshot();
            const nextType = typeSel.value;
            if (nextType === "EMPTY") {
                this.setCellInBand(band, this.selectedRow, this.selectedCol, null);
            } else {
                const decRaw = host.querySelector("#rpt-ci-dec").value.trim();
                const fsRaw = host.querySelector("#rpt-ci-fs").value.trim();
                const padRaw = host.querySelector("#rpt-ci-pad").value.trim();
                this.setCellInBand(band, this.selectedRow, this.selectedCol, {
                    row: this.selectedRow,
                    column: this.selectedCol,
                    rowSpan: existing.rowSpan || 1,
                    colSpan: existing.colSpan || 1,
                    cellType: nextType,
                    label: host.querySelector("#rpt-ci-label").value.trim() || null,
                    text: host.querySelector("#rpt-ci-text").value || null,
                    fieldName: host.querySelector("#rpt-ci-field").value.trim() || null,
                    expression: host.querySelector("#rpt-ci-expr").value.trim() || null,
                    aggregate: host.querySelector("#rpt-ci-agg").value || "NONE",
                    format: host.querySelector("#rpt-ci-fmt").value || "AUTO",
                    currencySymbol: host.querySelector("#rpt-ci-curr").value.trim() || null,
                    decimals: decRaw === "" ? null : Number(decRaw),
                    prefix: host.querySelector("#rpt-ci-pre").value || null,
                    suffix: host.querySelector("#rpt-ci-suf").value || null,
                    chartId: host.querySelector("#rpt-ci-chart").value || null,
                    imageSrc: host.querySelector("#rpt-ci-img").value.trim() || null,
                    align: host.querySelector("#rpt-ci-align").value,
                    verticalAlign: host.querySelector("#rpt-ci-valign").value,
                    fontSizePt: fsRaw === "" ? null : Number(fsRaw),
                    fontWeight: host.querySelector("#rpt-ci-fw").value,
                    fontStyle: host.querySelector("#rpt-ci-fst").value,
                    textColor: host.querySelector("#rpt-ci-fg").value.trim() || null,
                    backgroundColor: host.querySelector("#rpt-ci-bg").value.trim() || null,
                    borderStyle: host.querySelector("#rpt-ci-bdr").value,
                    borderColor: host.querySelector("#rpt-ci-bcol").value.trim() || null,
                    paddingPx: padRaw === "" ? null : Number(padRaw)
                });
            }
            this.render();
        });
    }
}
