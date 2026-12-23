/**
 * Standalone, workbench-independent Summary Report DOM renderer and interactive Plotly chart mounter.
 * Shared between the Workbench report viewer/designer (`reports-panel.js`) and the standalone / deployed
 * Application Player (`app-runner.js`).
 */

import { isSameOriginUrl } from "../shared/dom-utils.js";

function reportDsUrl(path) {
    const raw = String(path || "");
    if (!raw || raw.startsWith("/datasheets/")) return raw;
    const dsId = document.documentElement?.dataset?.pwaDatasheetId
        || (() => {
            const m = String(window.location.pathname || "").match(/^\/datasheets\/([^/?#]+)(?:\/|$)/i);
            return m && m[1] ? decodeURIComponent(m[1]) : null;
        })()
        || new URLSearchParams(window.location.search).get("datasheet")
        || "default";
    return `/datasheets/${encodeURIComponent(String(dsId).trim() || "default")}${raw.startsWith("/") ? raw : `/${raw}`}`;
}

let mountedReportCharts = [];
let plotlyLoadPromise = null;
let themeObserverStarted = false;
let lastReportAuthToken = "";

export function isDarkThemeActive() {
    return document.documentElement.dataset.theme === "dark";
}

function revokeChartBlobUrl(img) {
    const prev = img?.dataset?.blobUrl;
    if (prev) {
        try { URL.revokeObjectURL(prev); } catch { /* ignore */ }
        delete img.dataset.blobUrl;
    }
}

export function purgeMountedReportCharts(rootEl) {
    const remaining = [];
    for (const entry of mountedReportCharts) {
        if (!rootEl || rootEl.contains(entry.el) || !entry.el.isConnected) {
            const img = entry.el?.querySelector?.("img.rpt-chart-fallback-img");
            if (img) revokeChartBlobUrl(img);
            try {
                if (window.Plotly && typeof window.Plotly.purge === "function") {
                    window.Plotly.purge(entry.el);
                }
            } catch {
                // Ignore purge errors on detached nodes
            }
        } else {
            remaining.push(entry);
        }
    }
    mountedReportCharts = remaining;
}

export async function ensurePlotlyLoaded() {
    if (window.Plotly) {
        return window.Plotly;
    }
    if (plotlyLoadPromise) {
        return plotlyLoadPromise;
    }
    plotlyLoadPromise = new Promise((resolve, reject) => {
        const existing = document.querySelector('script[data-plotly-vendor="true"]');
        if (existing) {
            existing.addEventListener("load", () => resolve(window.Plotly), { once: true });
            existing.addEventListener("error", () => reject(new Error("Failed loading /vendor/plotly.min.js")), { once: true });
            return;
        }
        const script = document.createElement("script");
        script.src = "/vendor/plotly.min.js";
        script.async = true;
        script.dataset.plotlyVendor = "true";
        script.onload = () => resolve(window.Plotly);
        script.onerror = () => {
            plotlyLoadPromise = null;
            reject(new Error("Failed loading /vendor/plotly.min.js"));
        };
        document.head.appendChild(script);
    });
    return plotlyLoadPromise;
}

export function buildThemedPlotlyLayout(baseLayout, isDark) {
    const layout = baseLayout ? structuredClone(baseLayout) : {};
    const fg = isDark ? "#e2e8f0" : "#1e293b";
    const grid = isDark ? "rgba(148, 163, 184, 0.2)" : "rgba(15, 23, 42, 0.12)";
    layout.paper_bgcolor = "rgba(0,0,0,0)";
    layout.plot_bgcolor = isDark ? "rgba(15, 23, 42, 0.35)" : "rgba(248, 250, 252, 0.7)";
    layout.font = { ...(layout.font || {}), color: fg };
    if (layout.xaxis) {
        layout.xaxis = { ...layout.xaxis, gridcolor: grid, zerolinecolor: grid, color: fg };
    }
    if (layout.yaxis) {
        layout.yaxis = { ...layout.yaxis, gridcolor: grid, zerolinecolor: grid, color: fg };
    }
    if (layout.polar) {
        layout.polar = {
            ...layout.polar,
            bgcolor: isDark ? "rgba(15, 23, 42, 0.35)" : "rgba(248, 250, 252, 0.7)",
            angularaxis: { ...(layout.polar.angularaxis || {}), gridcolor: grid, color: fg },
            radialaxis: { ...(layout.polar.radialaxis || {}), gridcolor: grid, color: fg }
        };
    }
    if (layout.scene) {
        layout.scene = {
            ...layout.scene,
            bgcolor: isDark ? "rgba(15, 23, 42, 0.35)" : "rgba(248, 250, 252, 0.7)",
            xaxis: { ...(layout.scene.xaxis || {}), gridcolor: grid, backgroundcolor: "rgba(0,0,0,0)", color: fg },
            yaxis: { ...(layout.scene.yaxis || {}), gridcolor: grid, backgroundcolor: "rgba(0,0,0,0)", color: fg },
            zaxis: { ...(layout.scene.zaxis || {}), gridcolor: grid, backgroundcolor: "rgba(0,0,0,0)", color: fg }
        };
    }
    return layout;
}

function loadChartFallbackImage(img, reportId, chartId, authToken) {
    const url = reportDsUrl(`/api/v1/reports/${encodeURIComponent(reportId)}/charts/${encodeURIComponent(chartId)}.png?dark=${isDarkThemeActive()}`);
    revokeChartBlobUrl(img);
    if (!authToken || !isSameOriginUrl(url)) {
        img.src = url;
        return;
    }
    void fetch(url, { headers: { Authorization: `Bearer ${authToken}` } })
        .then(resp => (resp.ok ? resp.blob() : null))
        .then(blob => {
            if (!blob || !img.isConnected) return;
            const blobUrl = URL.createObjectURL(blob);
            img.dataset.blobUrl = blobUrl;
            img.src = blobUrl;
        })
        .catch(() => { /* ignore fallback fetch errors */ });
}

export function attachChartPngFallback(hostEl, reportId, chartId, title, authToken = lastReportAuthToken) {
    hostEl.innerHTML = "";
    if (!reportId) {
        const msg = document.createElement("div");
        msg.className = "form-hint";
        msg.textContent = "Interactive chart unavailable in this browser context; save report to view server PNG projection.";
        hostEl.appendChild(msg);
        return;
    }
    const img = document.createElement("img");
    img.className = "rpt-chart-fallback-img";
    img.alt = title || chartId;
    hostEl.appendChild(img);
    loadChartFallbackImage(img, reportId, chartId, authToken);
    mountedReportCharts.push({
        el: hostEl,
        spec: null,
        reportId,
        chartId: chartId || "",
        authToken: authToken || ""
    });
}

export async function mountChartsIntoContainer(_containerEl, chartEntries, reportId, options = {}) {
    if (options && typeof options.authToken === "string") {
        lastReportAuthToken = options.authToken;
    }
    const authToken = options?.authToken ?? lastReportAuthToken;
    if (!chartEntries || chartEntries.length === 0) {
        return;
    }
    let plotly = null;
    try {
        plotly = await ensurePlotlyLoaded();
    } catch {
        plotly = null;
    }
    const isDark = isDarkThemeActive();
    for (const item of chartEntries) {
        const { hostEl, evalChart } = item;
        const spec = evalChart?.plotlySpec;
        if (!hostEl.isConnected) continue;
        if (!plotly || !spec || !Array.isArray(spec.data)) {
            attachChartPngFallback(hostEl, reportId, evalChart?.chart?.id, evalChart?.resolvedTitle, authToken);
            continue;
        }
        try {
            const themedLayout = buildThemedPlotlyLayout(spec.layout, isDark);
            await plotly.newPlot(hostEl, spec.data, themedLayout, {
                responsive: true,
                displaylogo: false,
                modeBarButtonsToRemove: ["sendDataToCloud"]
            });
            mountedReportCharts.push({
                el: hostEl,
                spec,
                reportId,
                chartId: evalChart?.chart?.id || "",
                authToken: authToken || ""
            });
        } catch {
            attachChartPngFallback(hostEl, reportId, evalChart?.chart?.id, evalChart?.resolvedTitle, authToken);
        }
    }
}

export function startReportChartThemeObserver() {
    if (themeObserverStarted || typeof MutationObserver === "undefined") {
        return;
    }
    themeObserverStarted = true;
    const observer = new MutationObserver(() => {
        const isDark = isDarkThemeActive();
        for (const entry of mountedReportCharts) {
            if (!entry.el?.isConnected) continue;
            if (window.Plotly && entry.spec) {
                try {
                    const relayout = buildThemedPlotlyLayout(entry.spec.layout, isDark);
                    void window.Plotly.relayout(entry.el, relayout);
                } catch {
                    // Ignore theme relayout errors on non-Plotly fallbacks
                }
            } else if (entry.reportId && entry.chartId) {
                const img = entry.el.querySelector("img.rpt-chart-fallback-img");
                if (img) {
                    loadChartFallbackImage(img, entry.reportId, entry.chartId, entry.authToken || lastReportAuthToken);
                }
            }
        }
    });
    observer.observe(document.documentElement, {
        attributes: true,
        attributeFilter: ["data-theme"]
    });
}

function formatCellAlignClass(align) {
    const a = String(align || "LEFT").toUpperCase();
    if (a === "RIGHT") return "rpt-align-right";
    if (a === "CENTER") return "rpt-align-center";
    return "";
}

function stripPageTokensForHtml(raw) {
    if (raw == null) return "";
    const text = String(raw);
    if (!text.trim()) return "";
    if (!text.includes("{{page}}") && !text.includes("{{pages}}")) {
        return text.trim();
    }
    return text
        .replace(/(?:\b(?:page|p\.)\s*)?\{\{page}}(?:\s*(?:of|\/)\s*\{\{pages}})?|(?:\b(?:pages|total\s+pages)\s*:?\s*)?\{\{pages}}/gi, "")
        .replace(/\s*([·|—–/\-])\s*\1\s*/g, " $1 ")
        .replace(/^[\s·|—–\-/:,]+|[\s·|—–\-/:,]+$/g, "")
        .replace(/\s{2,}/g, " ")
        .trim();
}

function renderBandDom(band, kindClass) {
    if (!band || !band.visible) return null;
    const sides = ["leftText", "centerText", "rightText"].map(k => stripPageTokensForHtml(band[k]));
    if (sides.every(s => !s)) return null;
    const el = document.createElement("div");
    el.className = `rpt-band ${kindClass}`;
    for (const sideText of sides) {
        const span = document.createElement("span");
        span.className = "rpt-band-side";
        span.textContent = sideText;
        el.appendChild(span);
    }
    return el;
}

function renderSummaryBarDom(summaryBar) {
    if (!summaryBar || !summaryBar.enabled) return null;
    const frag = document.createDocumentFragment();
    const metrics = Array.isArray(summaryBar.metrics) ? summaryBar.metrics : [];
    if (metrics.length > 0) {
        const strip = document.createElement("div");
        strip.className = "rpt-kpi-strip";
        for (const m of metrics) {
            const card = document.createElement("div");
            card.className = "rpt-kpi-card";
            if (m.accentColor) {
                card.style.borderTopColor = m.accentColor;
            }
            const lbl = document.createElement("div");
            lbl.className = "rpt-kpi-label";
            lbl.textContent = m.label || m.fieldName || "";
            const val = document.createElement("div");
            val.className = "rpt-kpi-value";
            val.textContent = m.formattedValue != null ? String(m.formattedValue) : "";
            card.append(lbl, val);
            strip.appendChild(card);
        }
        frag.appendChild(strip);
    }

    const colAggs = summaryBar.formattedColumnAggregates || {};
    const aggEntries = Object.entries(colAggs);
    if (aggEntries.length > 0 || summaryBar.showRowCount) {
        const bar = document.createElement("div");
        bar.className = "rpt-grand-total-bar";
        const left = document.createElement("span");
        left.textContent = summaryBar.showRowCount
            ? `${summaryBar.label || "Grand Totals"} (${summaryBar.totalRowCount ?? 0} rows)`
            : (summaryBar.label || "Grand Totals");
        const right = document.createElement("div");
        right.className = "rpt-subtotal-metrics";
        for (const [k, v] of aggEntries) {
            const item = document.createElement("span");
            item.textContent = `${k}: ${v}`;
            right.appendChild(item);
        }
        bar.append(left, right);
        frag.appendChild(bar);
    }
    return frag;
}

function renderRowsTableDom(columns, rows, footerTotals = null, footerLabel = "Totals") {
    const visibleCols = (columns || []).filter(c => c && c.visible !== false);
    const wrap = document.createElement("div");
    wrap.className = "rpt-table-wrap";
    if (visibleCols.length === 0) {
        wrap.innerHTML = `<div class="nav-empty">No visible columns configured.</div>`;
        return wrap;
    }
    const table = document.createElement("table");
    table.className = "rpt-table";

    const thead = document.createElement("thead");
    const headTr = document.createElement("tr");
    for (const col of visibleCols) {
        const th = document.createElement("th");
        th.className = formatCellAlignClass(col.align);
        th.textContent = col.label || col.fieldName;
        headTr.appendChild(th);
    }
    thead.appendChild(headTr);
    table.appendChild(thead);

    const tbody = document.createElement("tbody");
    const safeRows = Array.isArray(rows) ? rows : [];
    if (safeRows.length === 0) {
        const emptyTr = document.createElement("tr");
        const td = document.createElement("td");
        td.colSpan = visibleCols.length;
        td.className = "nav-empty";
        td.textContent = "No matching rows.";
        emptyTr.appendChild(td);
        tbody.appendChild(emptyTr);
    } else {
        for (const r of safeRows) {
            const tr = document.createElement("tr");
            const formatted = r._formatted || {};
            for (const col of visibleCols) {
                const td = document.createElement("td");
                td.className = formatCellAlignClass(col.align);
                td.textContent = formatted[col.fieldName] !== undefined
                    ? formatted[col.fieldName]
                    : (r[col.fieldName] != null ? String(r[col.fieldName]) : "");
                tr.appendChild(td);
            }
            tbody.appendChild(tr);
        }
    }
    table.appendChild(tbody);

    if (footerTotals && Object.keys(footerTotals).length > 0) {
        const tfoot = document.createElement("tfoot");
        const tr = document.createElement("tr");
        tr.className = "rpt-subtotal-row";
        let usedLabel = false;
        for (const col of visibleCols) {
            const td = document.createElement("td");
            td.className = formatCellAlignClass(col.align);
            if (footerTotals[col.fieldName] !== undefined) {
                td.textContent = String(footerTotals[col.fieldName]);
            } else if (!usedLabel) {
                td.textContent = footerLabel;
                usedLabel = true;
            }
            tr.appendChild(td);
        }
        tfoot.appendChild(tr);
        table.appendChild(tfoot);
    }

    wrap.appendChild(table);
    return wrap;
}

function renderEvaluatedGroupDom(group, columns) {
    const block = document.createElement("div");
    block.className = `rpt-group-block level-${group.level || 1}`;
    const bp = group.breakpoint || {};

    if (bp.showGroupHeader !== false) {
        const header = document.createElement("div");
        header.className = "rpt-group-header";
        if (bp.backgroundColor) {
            header.style.backgroundColor = bp.backgroundColor;
        }
        const left = document.createElement("span");
        left.textContent = group.headerText || `${bp.label || bp.fieldName}: ${group.displayValue}`;
        const right = document.createElement("span");
        right.className = "ds-badge";
        right.textContent = `${group.rowCount ?? 0} rows`;
        header.append(left, right);
        block.appendChild(header);
    }

    const subgroups = Array.isArray(group.subgroups) ? group.subgroups : [];
    if (subgroups.length > 0) {
        for (const sub of subgroups) {
            block.appendChild(renderEvaluatedGroupDom(sub, columns));
        }
    } else if (bp.hideDetailRows !== true) {
        block.appendChild(renderRowsTableDom(columns, group.rows || []));
    }

    if (bp.showSubtotalBar !== false) {
        const subRow = document.createElement("div");
        subRow.className = "rpt-subtotal-row";
        const lbl = document.createElement("span");
        lbl.textContent = group.subtotalLabel || `Subtotal — ${group.displayValue}`;
        const metricsWrap = document.createElement("div");
        metricsWrap.className = "rpt-subtotal-metrics";
        for (const m of group.metrics || []) {
            const span = document.createElement("span");
            span.textContent = `${m.label}: ${m.formattedValue}`;
            metricsWrap.appendChild(span);
        }
        if ((group.metrics || []).length === 0) {
            for (const [k, v] of Object.entries(group.formattedColumnAggregates || {})) {
                const span = document.createElement("span");
                span.textContent = `${k}: ${v}`;
                metricsWrap.appendChild(span);
            }
        }
        subRow.append(lbl, metricsWrap);
        block.appendChild(subRow);
    }
    return block;
}

function sanitizeGridImageSrc(raw) {
    if (!raw) return "";
    const trimmed = String(raw).trim();
    if (!trimmed) return "";
    const lower = trimmed.toLowerCase();
    if (lower.startsWith("http://") || lower.startsWith("https://")
        || lower.startsWith("/") || lower.startsWith("./") || lower.startsWith("../")
        || lower.startsWith("data:image/")) {
        return trimmed;
    }
    return "";
}

function gridTrackToCss(track, isColumn) {
    const unit = String(track?.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const size = track?.size;
    if (unit === "AUTO" || size == null || Number.isNaN(Number(size))) {
        return isColumn ? "minmax(80px, 1fr)" : "auto";
    }
    if (unit === "PX") return `${Math.max(0, Number(size))}px`;
    if (unit === "PERCENT") return `${Math.max(0, Number(size))}%`;
    return `${Math.max(0.1, Number(size))}fr`;
}

function applyGridCellBorderStyle(el, borderStyle, borderColor, bandShowGrid, bandBorderColor) {
    const mode = String(borderStyle || "INHERIT").toUpperCase();
    const color = borderColor || bandBorderColor || "var(--border)";
    if (mode === "NONE") {
        el.style.border = "none";
        return;
    }
    if (mode === "ALL" || mode === "BOX") {
        el.style.border = `1px solid ${color}`;
        return;
    }
    if (mode === "TOP") {
        el.style.borderTop = `1px solid ${color}`;
        return;
    }
    if (mode === "BOTTOM") {
        el.style.borderBottom = `1px solid ${color}`;
        return;
    }
    if (mode === "TOP_BOTTOM") {
        el.style.borderTop = `1px solid ${color}`;
        el.style.borderBottom = `1px solid ${color}`;
        return;
    }
    if (bandShowGrid) {
        el.style.borderRight = `1px solid ${color}`;
        el.style.borderBottom = `1px solid ${color}`;
    }
}

function renderEvaluatedGridBandDom(band, bandKindClass, chartCollector, opts = {}) {
    if (!band || band.visible === false) return null;
    const cols = Array.isArray(band.columns) && band.columns.length > 0 ? band.columns : [{ unit: "FR", size: 1 }];
    const rows = Array.isArray(band.rows) && band.rows.length > 0 ? band.rows : [{ unit: "AUTO" }];

    const el = document.createElement("div");
    el.className = `rpt-grid-band ${bandKindClass}`;
    if (band.showGridLines) el.classList.add("has-grid-lines");
    if (band.pageBreakBefore) el.classList.add("has-page-break-before");
    if (band.pageBreakAfter) el.classList.add("has-page-break-after");

    el.style.gridTemplateColumns = cols.map(t => gridTrackToCss(t, true)).join(" ");
    el.style.gridTemplateRows = rows.map(t => gridTrackToCss(t, false)).join(" ");
    if (band.gapPx > 0) el.style.gap = `${band.gapPx}px`;
    if (band.paddingPx != null) el.style.padding = `${band.paddingPx}px`;
    if (opts.rowBg) {
        el.style.backgroundColor = opts.rowBg;
    } else if (band.backgroundColor) {
        el.style.backgroundColor = band.backgroundColor;
    }
    if (band.borderColor) {
        el.style.borderColor = band.borderColor;
    }

    for (const cell of band.cells || []) {
        const rs = Math.max(1, Number(cell.rowSpan || 1));
        const cs = Math.max(1, Number(cell.colSpan || 1));
        const type = String(cell.cellType || "EMPTY").toUpperCase();
        const cellEl = document.createElement("div");
        cellEl.className = `rpt-grid-cell rpt-grid-cell-${type.toLowerCase()}`;
        cellEl.style.gridRow = `${Number(cell.row || 0) + 1} / span ${rs}`;
        cellEl.style.gridColumn = `${Number(cell.column || 0) + 1} / span ${cs}`;

        const align = String(cell.align || "LEFT").toUpperCase();
        const vAlign = String(cell.verticalAlign || "MIDDLE").toUpperCase();
        cellEl.style.textAlign = align === "RIGHT" ? "right" : (align === "CENTER" ? "center" : "left");
        cellEl.style.justifyContent = vAlign === "TOP" ? "flex-start" : (vAlign === "BOTTOM" ? "flex-end" : "center");
        cellEl.style.alignItems = align === "RIGHT" ? "flex-end" : (align === "CENTER" ? "center" : "flex-start");

        if (cell.fontSizePt != null) cellEl.style.fontSize = `${cell.fontSizePt}pt`;
        if (cell.fontWeight === "BOLD") cellEl.style.fontWeight = "700";
        else if (cell.fontWeight === "SEMIBOLD") cellEl.style.fontWeight = "600";
        else if (cell.fontWeight === "NORMAL") cellEl.style.fontWeight = "400";
        if (cell.fontStyle === "ITALIC") cellEl.style.fontStyle = "italic";
        if (cell.textColor) cellEl.style.color = cell.textColor;
        if (cell.backgroundColor) cellEl.style.backgroundColor = cell.backgroundColor;
        if (cell.paddingPx != null) cellEl.style.padding = `${cell.paddingPx}px`;
        applyGridCellBorderStyle(cellEl, cell.borderStyle, cell.borderColor, band.showGridLines, band.borderColor);

        if (type === "DIVIDER") {
            const hr = document.createElement("hr");
            hr.className = "rpt-divider rpt-grid-divider";
            if (cell.borderColor) hr.style.borderTopColor = cell.borderColor;
            cellEl.appendChild(hr);
        } else if (type === "IMAGE") {
            const safeSrc = sanitizeGridImageSrc(cell.imageSrc);
            if (safeSrc) {
                const img = document.createElement("img");
                img.className = "rpt-grid-image";
                img.src = safeSrc;
                img.alt = cell.label || "Report image";
                cellEl.appendChild(img);
            } else if (cell.label) {
                cellEl.textContent = cell.label;
            }
        } else if (type === "CHART") {
            const evalChart = cell.chart;
            if (evalChart) {
                const chCard = document.createElement("div");
                chCard.className = "rpt-chart-card rpt-grid-chart-card";
                chCard.dataset.chartId = evalChart.chart?.id || cell.chartId || "";
                const chHead = document.createElement("div");
                chHead.className = "rpt-chart-head";
                const titleEl = document.createElement("span");
                titleEl.className = "rpt-chart-title";
                titleEl.textContent = evalChart.resolvedTitle || evalChart.chart?.title || cell.chartId || "Chart";
                const badge = document.createElement("span");
                badge.className = "ds-badge";
                badge.textContent = evalChart.chart?.chartType || "BAR";
                chHead.append(titleEl, badge);
                chCard.appendChild(chHead);
                const hostEl = document.createElement("div");
                hostEl.className = "rpt-chart-host";
                hostEl.id = `rpt-grid-chart-${Math.random().toString(36).slice(2, 9)}`;
                chCard.appendChild(hostEl);
                cellEl.appendChild(chCard);
                chartCollector.push({ hostEl, evalChart });
            } else if (cell.chartId) {
                const missing = document.createElement("div");
                missing.className = "form-hint";
                missing.textContent = `Chart '${cell.chartId}' not found.`;
                cellEl.appendChild(missing);
            }
        } else if (type === "PAGE_NUMBER") {
            const raw = cell.formattedValue ?? cell.rawText ?? cell.label ?? "";
            const cleaned = stripPageTokensForHtml(raw);
            if (cleaned) cellEl.textContent = cleaned;
        } else if (type === "LABEL") {
            const raw = cell.formattedValue ?? cell.rawText ?? cell.label ?? "";
            cellEl.textContent = stripPageTokensForHtml(raw);
        } else if (type !== "EMPTY") {
            const text = cell.formattedValue ?? cell.rawText ?? "";
            cellEl.textContent = String(text);
        }

        el.appendChild(cellEl);
    }

    return el;
}

function renderEvaluatedGridGroupDom(group, chartCollector) {
    const wrap = document.createElement("div");
    wrap.className = `rpt-grid-group level-${group.level || 1}`;
    if (group.breakSection?.pageBreakBefore) wrap.classList.add("has-page-break-before");
    if (group.breakSection?.pageBreakAfter) wrap.classList.add("has-page-break-after");

    if (group.header) {
        const hdr = renderEvaluatedGridBandDom(group.header, "rpt-grid-band-break-header", chartCollector);
        if (hdr) wrap.appendChild(hdr);
    }
    const subgroups = Array.isArray(group.subgroups) ? group.subgroups : [];
    if (subgroups.length > 0) {
        for (const sub of subgroups) {
            wrap.appendChild(renderEvaluatedGridGroupDom(sub, chartCollector));
        }
    } else if (group.breakSection?.hideDetailRows !== true) {
        (group.bodyRows || []).forEach((rowBand, idx) => {
            const rowBg = (idx % 2 === 1 && rowBand.alternateRowColor) ? rowBand.alternateRowColor : null;
            const b = renderEvaluatedGridBandDom(rowBand, "rpt-grid-band-body", chartCollector, { rowBg });
            if (b) wrap.appendChild(b);
        });
    }
    if (group.footer) {
        const ftr = renderEvaluatedGridBandDom(group.footer, "rpt-grid-band-break-footer", chartCollector);
        if (ftr) wrap.appendChild(ftr);
    }
    return wrap;
}

function renderEvaluatedGridReportDom(evaluatedGrid, chartCollector) {
    const wrap = document.createElement("div");
    wrap.className = "rpt-grid-doc";

    const rh = renderEvaluatedGridBandDom(evaluatedGrid.reportHeader, "rpt-grid-band-report-header", chartCollector);
    if (rh) wrap.appendChild(rh);

    const ph = renderEvaluatedGridBandDom(evaluatedGrid.pageHeader, "rpt-grid-band-page-header", chartCollector);
    if (ph) wrap.appendChild(ph);

    const groups = Array.isArray(evaluatedGrid.groups) ? evaluatedGrid.groups : [];
    if (groups.length > 0) {
        for (const g of groups) {
            wrap.appendChild(renderEvaluatedGridGroupDom(g, chartCollector));
        }
    } else {
        (evaluatedGrid.bodyRows || []).forEach((rowBand, idx) => {
            const rowBg = (idx % 2 === 1 && rowBand.alternateRowColor) ? rowBand.alternateRowColor : null;
            const b = renderEvaluatedGridBandDom(rowBand, "rpt-grid-band-body", chartCollector, { rowBg });
            if (b) wrap.appendChild(b);
        });
    }

    const rf = renderEvaluatedGridBandDom(evaluatedGrid.reportFooter, "rpt-grid-band-report-footer", chartCollector);
    if (rf) wrap.appendChild(rf);

    const pf = renderEvaluatedGridBandDom(evaluatedGrid.pageFooter, "rpt-grid-band-page-footer", chartCollector);
    if (pf) wrap.appendChild(pf);

    return wrap;
}

export function renderEvaluatedReportIntoElement(targetEl, evaluated, chartCollector) {
    targetEl.innerHTML = "";
    const doc = document.createElement("div");
    doc.className = "rpt-doc";

    if (evaluated?.evaluatedGrid) {
        doc.classList.add("rpt-doc-grid");
        doc.appendChild(renderEvaluatedGridReportDom(evaluated.evaluatedGrid, chartCollector));
        targetEl.appendChild(doc);
        return;
    }

    const headerBand = renderBandDom(evaluated.resolvedHeader, "rpt-band-header");
    if (headerBand) doc.appendChild(headerBand);

    const summaryBar = evaluated.summaryBar;
    const summaryPos = String(summaryBar?.position || "BOTTOM").toUpperCase();
    if (summaryBar?.enabled && (summaryPos === "TOP" || summaryPos === "BOTH")) {
        const topDom = renderSummaryBarDom(summaryBar);
        if (topDom) doc.appendChild(topDom);
    }

    const columns = evaluated.columns || [];
    const groups = evaluated.groups || [];
    const flatRows = evaluated.flatRows || [];
    const grandTotals = summaryBar?.formattedColumnAggregates || {};

    for (const evalSec of evaluated.sections || []) {
        const sec = evalSec.section || {};
        const type = String(sec.sectionType || "RICH_TEXT").toUpperCase();

        if (type === "PAGE_BREAK") {
            const br = document.createElement("div");
            br.className = "rpt-page-break";
            br.textContent = evalSec.resolvedTitle || "Page Break";
            doc.appendChild(br);
            continue;
        }
        if (type === "DIVIDER") {
            const hr = document.createElement("hr");
            hr.className = "rpt-divider";
            doc.appendChild(hr);
            continue;
        }
        if (type === "TITLE_BANNER") {
            const banner = document.createElement("div");
            banner.className = "rpt-title-banner";
            const accent = evaluated.report?.pageSetup?.accentColor;
            if (accent) banner.style.borderLeftColor = accent;
            const h1 = document.createElement("h1");
            h1.textContent = evalSec.resolvedTitle || evaluated.report?.title || "Report";
            banner.appendChild(h1);
            if (evalSec.resolvedSubtitle) {
                const p = document.createElement("p");
                p.textContent = evalSec.resolvedSubtitle;
                banner.appendChild(p);
            }
            doc.appendChild(banner);
            continue;
        }

        const card = document.createElement("section");
        card.className = "rpt-section-card";
        if (evalSec.resolvedTitle || evalSec.resolvedSubtitle) {
            const head = document.createElement("div");
            head.className = "rpt-section-header";
            if (evalSec.resolvedTitle) {
                const h3 = document.createElement("h3");
                h3.textContent = evalSec.resolvedTitle;
                head.appendChild(h3);
            }
            if (evalSec.resolvedSubtitle) {
                const p = document.createElement("p");
                p.textContent = evalSec.resolvedSubtitle;
                head.appendChild(p);
            }
            card.appendChild(head);
        }

        if (type === "KPI_SUMMARY_BAR") {
            const metricsStrip = renderSummaryBarDom({
                enabled: true,
                showRowCount: false,
                metrics: evalSec.metrics || [],
                formattedColumnAggregates: {}
            });
            if (metricsStrip) card.appendChild(metricsStrip);
        } else if (type === "RICH_TEXT") {
            const rich = document.createElement("div");
            rich.className = "rpt-rich-content";
            rich.innerHTML = evalSec.resolvedContentHtml || "";
            card.appendChild(rich);
        } else if (type === "DETAIL_TABLE") {
            if (groups.length > 0) {
                for (const g of groups) {
                    card.appendChild(renderEvaluatedGroupDom(g, columns));
                }
            } else {
                card.appendChild(renderRowsTableDom(columns, flatRows, grandTotals, "Grand Totals"));
            }
        } else if (type === "SUB_DATASET_TABLE" || type === "SUMMARY_TABLE") {
            card.appendChild(renderRowsTableDom(
                evalSec.columns || [],
                evalSec.rows || [],
                evalSec.formattedSummaryTotals || null,
                "Totals"
            ));
        } else if (type === "CHART") {
            const grid = document.createElement("div");
            grid.className = "rpt-charts-grid";
            const charts = evalSec.charts || [];
            if (charts.length === 0) {
                const empty = document.createElement("div");
                empty.className = "nav-empty";
                empty.textContent = "No charts matched for this section.";
                grid.appendChild(empty);
            } else {
                for (const ch of charts) {
                    const chCard = document.createElement("div");
                    chCard.className = "rpt-chart-card";
                    chCard.dataset.chartId = ch.chart?.id || "";

                    const chHead = document.createElement("div");
                    chHead.className = "rpt-chart-head";
                    const titleEl = document.createElement("span");
                    titleEl.className = "rpt-chart-title";
                    titleEl.textContent = ch.resolvedTitle || ch.chart?.title || ch.chart?.id;
                    const badge = document.createElement("span");
                    badge.className = "ds-badge";
                    badge.textContent = ch.chart?.chartType || "BAR";
                    chHead.append(titleEl, badge);
                    chCard.appendChild(chHead);

                    if (ch.resolvedSubtitle) {
                        const subEl = document.createElement("div");
                        subEl.className = "rpt-chart-sub";
                        subEl.textContent = ch.resolvedSubtitle;
                        chCard.appendChild(subEl);
                    }

                    const hostEl = document.createElement("div");
                    hostEl.className = "rpt-chart-host";
                    hostEl.id = `rpt-chart-${Math.random().toString(36).slice(2, 9)}`;
                    chCard.appendChild(hostEl);
                    grid.appendChild(chCard);

                    chartCollector.push({ hostEl, evalChart: ch });
                }
            }
            card.appendChild(grid);
        }

        doc.appendChild(card);
    }

    if (summaryBar?.enabled && (summaryPos === "BOTTOM" || summaryPos === "BOTH")) {
        const botDom = renderSummaryBarDom(summaryBar);
        if (botDom) doc.appendChild(botDom);
    }

    const footerBand = renderBandDom(evaluated.resolvedFooter, "rpt-band-footer");
    if (footerBand) doc.appendChild(footerBand);

    targetEl.appendChild(doc);
}

export async function downloadReportExport({
    reportId,
    format,
    filter = "",
    viewParams = null,
    authToken = "",
    formatApiErrorMessage = (_j, fallback) => fallback,
    showBanner = () => {}
}) {
    if (!reportId) return;
    const params = new URLSearchParams();
    params.set("format", format);
    params.set("download", "true");
    params.set("dark", String(isDarkThemeActive()));
    const cleanFilter = String(filter || "").trim();
    if (cleanFilter) params.set("filter", cleanFilter);
    if (viewParams && typeof viewParams === "object") {
        for (const [k, v] of Object.entries(viewParams)) {
            if (k && v != null && String(v).trim() !== "") {
                params.set(`param.${k}`, String(v));
            }
        }
    }

    const url = reportDsUrl(`/api/v1/reports/${encodeURIComponent(reportId)}/render?${params.toString()}`);
    const headers = {};
    if (authToken && isSameOriginUrl(url)) {
        headers.Authorization = `Bearer ${authToken}`;
    }
    try {
        const resp = await fetch(url, { headers });
        if (!resp.ok) {
            let errMsg = `Export failed (${resp.status})`;
            try {
                const j = await resp.json();
                errMsg = formatApiErrorMessage(j, errMsg);
            } catch {
                // Non-json error
            }
            showBanner("error", errMsg);
            return;
        }
        const blob = await resp.blob();
        const disp = resp.headers.get("Content-Disposition") || "";
        const match = /filename="([^"]+)"/i.exec(disp);
        const filename = match ? match[1] : `${reportId}.${format}`;
        const blobUrl = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = blobUrl;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(blobUrl), 1500);
        showBanner("ok", `Exported ${filename} (${String(format).toUpperCase()}).`);
    } catch (err) {
        showBanner("error", `Export failed: ${err?.message || err}`);
    }
}
