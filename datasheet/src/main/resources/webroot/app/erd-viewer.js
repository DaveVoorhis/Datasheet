import { actions as appActions } from "./actions.js";
import { apiJson, dsUrl } from "./api.js";
import { closeAllWorkspacePanels, els, isWorkspacePanelOpen } from "./dom.js";
import {
    canEditErdModel,
    closeErdFkModal,
    dropErdForeignKey,
    getBaseTableEntities,
    getEditableTableEntities,
    openErdCreateTable,
    openErdFkModal
} from "./erd-editor.js";
import { closeLookupDropdown } from "./grid-lookups.js";
import { state } from "./state.js";
import { readStorage, writeStorage } from "./storage.js";
import { clearBanner, formatApiErrorMessage, isSameOriginUrl, showBanner } from "./utils.js";
import {
    resetPendingChanges,
    resetViewGridState,
    saveCurrentViewState,
    updateActiveSubtitle,
    updateContextualControls
} from "./view-state.js";

const SVG_NS = "http://www.w3.org/2000/svg";
const ERD_MODE_STORAGE_KEY = "datasheet.erdMode";
const MIN_ZOOM = 0.2;
const MAX_ZOOM = 3.0;
const ZOOM_STEP = 1.2;

const LIGHT_THEME = {
    canvasBg: "#F8FAFC",
    gridDot: "#CBD5E1",
    cardBg: "#FFFFFF",
    cardBorder: "#CBD5E1",
    headerTableBg: "#0F172A",
    headerViewBg: "#0F766E",
    headerTableText: "#FFFFFF",
    headerViewText: "#FFFFFF",
    headerViewBorder: "#115E59",
    rowStripe: "#F8FAFC",
    textPrimary: "#0F172A",
    textSecondary: "#334155",
    textMuted: "#64748B",
    pkBg: "#FEF3C7",
    pkFg: "#92400E",
    fkBg: "#E0F2FE",
    fkFg: "#075985",
    pfkBg: "#EDE9FE",
    pfkFg: "#5B21B6",
    uqBg: "#DCFCE7",
    uqFg: "#166534",
    nnFg: "#DC2626",
    edge: "#475569",
    edgeActive: "#0284C7",
    labelBg: "#FFFFFF",
    labelBorder: "#CBD5E1",
    labelText: "#334155",
    viewBadgeBg: "#CCFBF1",
    viewBadgeFg: "#115E59"
};

const DARK_THEME = {
    canvasBg: "#0B1220",
    gridDot: "#1E293B",
    cardBg: "#162033",
    cardBorder: "#334155",
    headerTableBg: "#1E3A5F",
    headerViewBg: "#115E59",
    headerTableText: "#F8FAFC",
    headerViewText: "#F0FDFA",
    headerViewBorder: "#0D9488",
    rowStripe: "#111A2B",
    textPrimary: "#E2E8F0",
    textSecondary: "#CBD5E1",
    textMuted: "#94A3B8",
    pkBg: "#451A03",
    pkFg: "#FCD34D",
    fkBg: "#082F49",
    fkFg: "#7DD3FC",
    pfkBg: "#2E1065",
    pfkFg: "#DDD6FE",
    uqBg: "#052E16",
    uqFg: "#86EFAC",
    nnFg: "#F87171",
    edge: "#94A3B8",
    edgeActive: "#38BDF8",
    labelBg: "#0F172A",
    labelBorder: "#334155",
    labelText: "#CBD5E1",
    viewBadgeBg: "#042F2E",
    viewBadgeFg: "#5EEAD4"
};

function isDarkThemeActive() {
    return document.documentElement.dataset.theme === "dark";
}

function activeTheme() {
    return isDarkThemeActive() ? DARK_THEME : LIGHT_THEME;
}

function loadSavedMode() {
    const raw = String(readStorage(ERD_MODE_STORAGE_KEY, "detailed") || "").trim().toLowerCase();
    return raw === "overview" ? "overview" : "detailed";
}

export const erdState = {
    datasourceId: null,
    model: null,
    mode: loadSavedMode(),
    zoom: 1,
    panX: 0,
    panY: 0,
    searchQuery: "",
    selectedEntity: null,
    selectedRelId: null,
    hoveredEntity: null,
    hoveredRelId: null,
    connectMode: false,
    pendingFkSource: null, // { table: string, column: string|null }
    hoveredFkTarget: null, // { table: string, column: string|null }
    customPositionsByDbMode: {}, // `${dbId}::${mode}` -> Record<entityName, {x, y}>
    activeBoxes: new Map(), // entityName -> { entityName, x, y, width, height, headerHeight, rowHeight }
    activeEdges: [],
    canvasWidth: 640,
    canvasHeight: 260,
    loading: false,
    fetchSeq: 0,
    themeObserver: null,
    drag: null // { type: 'pan'|'node', ... }
};

function posStorageKey(dbId = erdState.datasourceId, mode = erdState.mode) {
    return `${dbId || ""}::${mode || "detailed"}`;
}

function getCustomPositions(dbId = erdState.datasourceId, mode = erdState.mode) {
    return erdState.customPositionsByDbMode[posStorageKey(dbId, mode)] || null;
}

function ensureCustomPositionsMap(dbId = erdState.datasourceId, mode = erdState.mode) {
    const key = posStorageKey(dbId, mode);
    if (!erdState.customPositionsByDbMode[key]) {
        const next = {};
        for (const [name, box] of erdState.activeBoxes.entries()) {
            next[name] = { x: box.x, y: box.y };
        }
        erdState.customPositionsByDbMode[key] = next;
    }
    return erdState.customPositionsByDbMode[key];
}

function svgEl(tag, attrs = {}) {
    const el = document.createElementNS(SVG_NS, tag);
    for (const [k, v] of Object.entries(attrs)) {
        if (v !== null && v !== undefined) {
            el.setAttribute(k, String(v));
        }
    }
    return el;
}

function clamp(v, min, max) {
    return Math.max(min, Math.min(max, v));
}

function estimateLabelWidth(label) {
    if (!label) return 28;
    return Math.max(36, label.length * 6.3 + 16);
}

function truncateText(str, maxPx, avgCharPx) {
    const s = String(str ?? "");
    const maxChars = Math.max(4, Math.floor(maxPx / avgCharPx));
    if (s.length <= maxChars) return s;
    return s.slice(0, maxChars - 1) + "\u2026";
}

function formatEdgeLabel(rel, mode) {
    if (mode === "overview") {
        return rel.cardinalityLabel || "1 : N";
    }
    const fCols = Array.isArray(rel.fromColumns) ? rel.fromColumns : [];
    const tCols = Array.isArray(rel.toColumns) ? rel.toColumns : [];
    const fromPart = fCols.length === 1 ? fCols[0] : `(${fCols.join(", ")})`;
    const toPart = tCols.length === 1 ? tCols[0] : `(${tCols.join(", ")})`;
    return `${fromPart} \u2192 ${toPart}`;
}

function formatRelDescription(rel) {
    const fCols = (rel.fromColumns || []).join(", ");
    const tCols = (rel.toColumns || []).join(", ");
    const parts = [
        `${rel.fromTable}(${fCols}) \u2192 ${rel.toTable}(${tCols})`,
        rel.cardinalityLabel || "",
        rel.identifying ? "Identifying" : "Non-identifying",
        `ON DELETE ${rel.onDelete || "NO ACTION"}`,
        `ON UPDATE ${rel.onUpdate || "NO ACTION"}`
    ].filter(Boolean);
    if (rel.constraintName) {
        parts.push(rel.constraintName);
    }
    return parts.join(" \u00b7 ");
}

function startThemeObserver() {
    if (erdState.themeObserver || typeof MutationObserver === "undefined") return;
    erdState.themeObserver = new MutationObserver(() => {
        if (state.activeView?.kind === "erd" && erdState.model) {
            renderCurrentErdDiagram({ preserveTransform: true });
        }
    });
    erdState.themeObserver.observe(document.documentElement, {
        attributes: true,
        attributeFilter: ["data-theme"]
    });
}

function buildActiveLayoutFromModel() {
    const model = erdState.model;
    if (!model) {
        erdState.activeBoxes = new Map();
        erdState.activeEdges = [];
        erdState.canvasWidth = 640;
        erdState.canvasHeight = 260;
        return;
    }
    const baseLayout = erdState.mode === "overview" ? model.overviewLayout : model.detailedLayout;
    const baseBoxes = Array.isArray(baseLayout?.boxes) ? baseLayout.boxes : [];
    const custom = getCustomPositions(erdState.datasourceId, erdState.mode);

    erdState.activeBoxes = new Map();
    const presentNames = new Set(baseBoxes.map(b => b.entityName));
    if (custom) {
        for (const key of Object.keys(custom)) {
            if (!presentNames.has(key)) {
                delete custom[key];
            }
        }
    }
    const placedCustomBoxes = [];
    const missingBoxes = [];
    for (const b of baseBoxes) {
        const cp = custom?.[b.entityName];
        const hasCp = Boolean(cp && Number.isFinite(cp.x) && Number.isFinite(cp.y));
        const box = {
            entityName: b.entityName,
            x: hasCp ? cp.x : b.x,
            y: hasCp ? cp.y : b.y,
            width: b.width,
            height: b.height,
            headerHeight: b.headerHeight,
            rowHeight: b.rowHeight
        };
        erdState.activeBoxes.set(b.entityName, box);
        if (hasCp) {
            placedCustomBoxes.push(box);
        } else if (custom && Object.keys(custom).length > 0) {
            missingBoxes.push(box);
        }
    }
    if (missingBoxes.length > 0) {
        const overlapsAny = (cand, list) => list.some(o =>
            cand.x < o.x + o.width + 24 && cand.x + cand.width + 24 > o.x
            && cand.y < o.y + o.height + 24 && cand.y + cand.height + 24 > o.y
        );
        for (const box of missingBoxes) {
            let guard = 0;
            while (overlapsAny(box, placedCustomBoxes) && guard < 40) {
                box.x += 48;
                box.y += 32;
                guard++;
            }
            placedCustomBoxes.push(box);
        }
    }

    if (custom && Object.keys(custom).length > 0) {
        recomputeLiveEdgesAndBounds();
    } else {
        erdState.activeEdges = Array.isArray(baseLayout?.edges) ? baseLayout.edges.map(e => ({ ...e })) : [];
        erdState.canvasWidth = Math.max(480, Number(baseLayout?.width) || 640);
        erdState.canvasHeight = Math.max(240, Number(baseLayout?.height) || 260);
    }
}

function verticalSegHitsAny(x, yMin, yMax, obstacles) {
    const m = 12;
    for (const ob of obstacles) {
        if (x > ob.x - m && x < ob.x + ob.width + m && yMax > ob.y - m && yMin < ob.y + ob.height + m) {
            return true;
        }
    }
    return false;
}

function horizontalSegHitsAny(y, xMin, xMax, obstacles) {
    const m = 12;
    for (const ob of obstacles) {
        if (y > ob.y - m && y < ob.y + ob.height + m && xMax > ob.x - m && xMin < ob.x + ob.width + m) {
            return true;
        }
    }
    return false;
}

function polylineHitsAny(pts, obstacles) {
    for (let i = 0; i < pts.length - 1; i++) {
        const a = pts[i];
        const b = pts[i + 1];
        if (Math.abs(a.x - b.x) < 0.5) {
            if (verticalSegHitsAny(a.x, Math.min(a.y, b.y), Math.max(a.y, b.y), obstacles)) return true;
        } else if (Math.abs(a.y - b.y) < 0.5) {
            if (horizontalSegHitsAny(a.y, Math.min(a.x, b.x), Math.max(a.x, b.x), obstacles)) return true;
        }
    }
    return false;
}

function distributePorts(minVal, maxVal, count, maxStep = 26) {
    if (count <= 1) return [(minVal + maxVal) / 2];
    const usable = Math.max(0, maxVal - minVal);
    const step = Math.min(maxStep, usable / (count - 1));
    const start = (minVal + maxVal - step * (count - 1)) / 2;
    const ports = [];
    for (let i = 0; i < count; i++) {
        ports.push(start + i * step);
    }
    return ports;
}

function assignVcgTracks(jogs) {
    const k = jogs.length;
    if (k === 0) return 0;
    const minX = jogs.map(h => Math.min(h.topX, h.botX));
    const maxX = jogs.map(h => Math.max(h.topX, h.botX));
    const outSets = Array.from({ length: k }, () => new Set());
    const inSets = Array.from({ length: k }, () => new Set());
    for (let a = 0; a < k; a++) {
        for (let b = 0; b < k; b++) {
            if (a === b) continue;
            if (jogs[b].topX >= minX[a] - 3 && jogs[b].topX <= maxX[a] + 3) {
                if (!outSets[b].has(a)) {
                    outSets[b].add(a);
                    inSets[a].add(b);
                }
            }
            if (jogs[b].botX >= minX[a] - 3 && jogs[b].botX <= maxX[a] + 3) {
                if (!outSets[a].has(b)) {
                    outSets[a].add(b);
                    inSets[b].add(a);
                }
            }
        }
    }
    const assigned = new Array(k).fill(false);
    const trackOf = new Array(k).fill(0);
    const intervalsByTrack = new Map();
    let maxTrack = -1;
    for (let step = 0; step < k; step++) {
        let pick = -1;
        let bestIn = Infinity;
        let bestSpan = Infinity;
        let bestId = "";
        for (let i = 0; i < k; i++) {
            if (assigned[i]) continue;
            let curIn = 0;
            for (const p of inSets[i]) {
                if (!assigned[p]) curIn++;
            }
            const span = maxX[i] - minX[i];
            const id = String(jogs[i].id || "");
            if (curIn < bestIn || (curIn === bestIn && span < bestSpan - 0.01)
                || (curIn === bestIn && Math.abs(span - bestSpan) <= 0.01 && id.localeCompare(bestId) < 0)) {
                bestIn = curIn;
                bestSpan = span;
                bestId = id;
                pick = i;
            }
        }
        let minTrack = 0;
        for (const p of inSets[pick]) {
            if (assigned[p]) minTrack = Math.max(minTrack, trackOf[p] + 1);
        }
        let t = minTrack;
        while ((intervalsByTrack.get(t) || []).some(iv => maxX[pick] + 6 >= iv[0] && minX[pick] - 6 <= iv[1])) {
            t++;
        }
        assigned[pick] = true;
        trackOf[pick] = t;
        jogs[pick].track = t;
        if (!intervalsByTrack.has(t)) intervalsByTrack.set(t, []);
        intervalsByTrack.get(t).push([minX[pick], maxX[pick]]);
        maxTrack = Math.max(maxTrack, t);
    }
    return maxTrack + 1;
}

function simplifyOrthogonalPolyline(raw) {
    if (raw.length <= 2) return raw;
    const dedup = [];
    for (const p of raw) {
        if (dedup.length === 0) {
            dedup.push(p);
        } else {
            const last = dedup[dedup.length - 1];
            if (Math.abs(last.x - p.x) > 0.2 || Math.abs(last.y - p.y) > 0.2) dedup.push(p);
        }
    }
    if (dedup.length <= 2) return dedup;
    const out = [dedup[0]];
    for (let i = 1; i < dedup.length - 1; i++) {
        const prev = out[out.length - 1];
        const cur = dedup[i];
        const next = dedup[i + 1];
        const sameX = Math.abs(prev.x - cur.x) < 0.5 && Math.abs(cur.x - next.x) < 0.5;
        const sameY = Math.abs(prev.y - cur.y) < 0.5 && Math.abs(cur.y - next.y) < 0.5;
        if (!sameX && !sameY) out.push(cur);
    }
    out.push(dedup[dedup.length - 1]);
    return out;
}

function recomputeLiveEdgesAndBounds() {
    const rels = erdState.model?.relationships || [];
    const boxes = Array.from(erdState.activeBoxes.values());
    const byLower = new Map();
    for (const b of boxes) {
        byLower.set(b.entityName.toLowerCase(), b);
    }

    const pairGroups = new Map();
    for (const r of rels) {
        const a = byLower.get(String(r.fromTable || "").toLowerCase())?.entityName;
        const b = byLower.get(String(r.toTable || "").toLowerCase())?.entityName;
        if (!a || !b) continue;
        const key = a.toLowerCase() <= b.toLowerCase() ? `${a}||${b}` : `${b}||${a}`;
        if (!pairGroups.has(key)) pairGroups.set(key, []);
        pairGroups.get(key).push(r);
    }

    const routes = [];
    const verticalSlots = [];
    const horizontalSlots = [];
    const portsBySide = new Map();

    const addSideSlot = (box, side, slotObj) => {
        const key = `${box.entityName}:${side}`;
        if (!portsBySide.has(key)) portsBySide.set(key, { box, side, items: [] });
        portsBySide.get(key).items.push(slotObj);
    };

    for (const group of pairGroups.values()) {
        group.sort((a, b) => String(a.id).localeCompare(String(b.id)));
        const total = group.length;
        for (let slot = 0; slot < total; slot++) {
            const r = group[slot];
            const from = byLower.get(String(r.fromTable || "").toLowerCase());
            const to = byLower.get(String(r.toTable || "").toLowerCase());
            if (!from || !to) continue;
            const label = formatEdgeLabel(r, erdState.mode);
            if (from.entityName === to.entityName) {
                let y1 = clamp(from.y + from.headerHeight * 0.45 + slot * 16, from.y + 14, from.y + from.height - 18);
                let y2 = clamp(y1 + Math.min(26, Math.max(16, from.height * 0.35)), y1 + 14, from.y + from.height - 10);
                if (Math.abs(y2 - y1) < 12) {
                    y1 = from.y + 12;
                    y2 = from.y + from.height - 12;
                }
                const loopX = from.x + from.width + 42 + slot * 24;
                const sx = from.x + from.width;
                routes.push({
                    relationshipId: r.id,
                    points: [{ x: sx, y: y1 }, { x: loopX, y: y1 }, { x: loopX, y: y2 }, { x: sx, y: y2 }],
                    fromSide: "right",
                    toSide: "right",
                    fromAngleDeg: 0,
                    toAngleDeg: 0,
                    labelX: loopX + 10 + estimateLabelWidth(label) * 0.35,
                    labelY: (y1 + y2) / 2,
                    label
                });
                continue;
            }
            const verticalGap = (from.y >= to.y + to.height - 4) || (to.y >= from.y + from.height - 4);
            if (verticalGap) {
                const fromBelow = (from.y + from.height / 2) >= (to.y + to.height / 2);
                const sObj = {
                    r, from, to, label, slot, total, fromBelow,
                    fy: fromBelow ? from.y : from.y + from.height,
                    ty: fromBelow ? to.y + to.height : to.y,
                    fx: from.x + from.width / 2,
                    tx: to.x + to.width / 2,
                    midY: 0,
                    fromSide: fromBelow ? "top" : "bottom",
                    toSide: fromBelow ? "bottom" : "top"
                };
                verticalSlots.push(sObj);
                addSideSlot(from, sObj.fromSide, sObj);
                addSideSlot(to, sObj.toSide, sObj);
            } else {
                const fromRight = (from.x + from.width / 2) >= (to.x + to.width / 2);
                const sObj = {
                    r, from, to, label, slot, total, fromRight,
                    fx: fromRight ? from.x : from.x + from.width,
                    tx: fromRight ? to.x + to.width : to.x,
                    fy: clamp(from.y + Math.min(from.headerHeight * 0.65, from.height * 0.5), from.y + 16, from.y + from.height - 16),
                    ty: clamp(to.y + Math.min(to.headerHeight * 0.65, to.height * 0.5), to.y + 16, to.y + to.height - 16),
                    fromSide: fromRight ? "left" : "right",
                    toSide: fromRight ? "right" : "left"
                };
                horizontalSlots.push(sObj);
                addSideSlot(from, sObj.fromSide, sObj);
                addSideSlot(to, sObj.toSide, sObj);
            }
        }
    }

    // Ordered port allocation along every side of every box
    for (const { box, side, items } of portsBySide.values()) {
        if (side === "top" || side === "bottom") {
            items.sort((a, b) => {
                const otherA = a.from.entityName === box.entityName ? a.to : a.from;
                const otherB = b.from.entityName === box.entityName ? b.to : b.from;
                const diff = (otherA.x + otherA.width / 2) - (otherB.x + otherB.width / 2);
                return Math.abs(diff) > 0.01 ? diff : String(a.r.id).localeCompare(String(b.r.id));
            });
            const ports = distributePorts(box.x + 24, box.x + box.width - 24, items.length, 26);
            items.forEach((sObj, idx) => {
                if (sObj.from.entityName === box.entityName && sObj.fromSide === side) sObj.fx = ports[idx];
                else sObj.tx = ports[idx];
            });
        } else {
            items.sort((a, b) => {
                const otherA = a.from.entityName === box.entityName ? a.to : a.from;
                const otherB = b.from.entityName === box.entityName ? b.to : b.from;
                const diff = (otherA.y + otherA.height / 2) - (otherB.y + otherB.height / 2);
                return Math.abs(diff) > 0.01 ? diff : String(a.r.id).localeCompare(String(b.r.id));
            });
            const ports = distributePorts(box.y + 18, box.y + box.height - 18, items.length, 22);
            items.forEach((sObj, idx) => {
                if (sObj.from.entityName === box.entityName && sObj.fromSide === side) sObj.fy = ports[idx];
                else sObj.ty = ports[idx];
            });
        }
    }

    const routeObstructedVertical = (s, obstacles) => {
        const yExit = s.fromBelow ? s.fy - 22 - s.slot * 8 : s.fy + 22 + s.slot * 8;
        const yEnter = s.fromBelow ? s.ty + 22 + s.slot * 8 : s.ty - 22 - s.slot * 8;
        const cands = [
            Math.min(...boxes.map(b => b.x)) - 30 - s.slot * 14,
            Math.max(...boxes.map(b => b.x + b.width)) + 30 + s.slot * 14
        ];
        for (const ob of obstacles) {
            cands.push(ob.x - 24 - s.slot * 10, ob.x + ob.width + 24 + s.slot * 10);
        }
        let corridorX = cands[1];
        let bestCost = Infinity;
        for (const cx of cands) {
            if (!verticalSegHitsAny(cx, Math.min(yExit, yEnter), Math.max(yExit, yEnter), obstacles)) {
                const cost = Math.abs(cx - s.fx) + Math.abs(cx - s.tx);
                if (cost < bestCost) {
                    bestCost = cost;
                    corridorX = cx;
                }
            }
        }
        return {
            relationshipId: s.r.id,
            points: [
                { x: s.fx, y: s.fy },
                { x: s.fx, y: yExit },
                { x: corridorX, y: yExit },
                { x: corridorX, y: yEnter },
                { x: s.tx, y: yEnter },
                { x: s.tx, y: s.ty }
            ],
            fromSide: s.fromSide,
            toSide: s.toSide,
            fromAngleDeg: s.fromBelow ? -90 : 90,
            toAngleDeg: s.fromBelow ? 90 : -90,
            labelX: corridorX,
            labelY: (yExit + yEnter) / 2,
            label: s.label
        };
    };

    // Separate non-obstructed vertical-gap edges via VCG channel tracks
    const directVerticals = [];
    for (const s of verticalSlots) {
        const minY = Math.min(s.fy, s.ty);
        const maxY = Math.max(s.fy, s.ty);
        s.midY = clamp((s.fy + s.ty) / 2, minY + 18, maxY - 18);
        const obstacles = boxes.filter(b => b.entityName !== s.from.entityName && b.entityName !== s.to.entityName);
        const direct = [{ x: s.fx, y: s.fy }, { x: s.fx, y: s.midY }, { x: s.tx, y: s.midY }, { x: s.tx, y: s.ty }];
        if (!polylineHitsAny(direct, obstacles)) {
            directVerticals.push(s);
        } else {
            routes.push(routeObstructedVertical(s, obstacles));
        }
    }

    directVerticals.sort((a, b) => Math.min(a.fy, a.ty) - Math.min(b.fy, b.ty));
    const clusters = [];
    for (const s of directVerticals) {
        const sMin = Math.min(s.fy, s.ty) + 18;
        const sMax = Math.max(s.fy, s.ty) - 18;
        let target = null;
        for (const cl of clusters) {
            const cMin = Math.min(...cl.map(o => Math.min(o.fy, o.ty) + 18));
            const cMax = Math.max(...cl.map(o => Math.max(o.fy, o.ty) - 18));
            if (sMin <= cMax && sMax >= cMin) {
                target = cl;
                break;
            }
        }
        if (!target) {
            target = [];
            clusters.push(target);
        }
        target.push(s);
    }

    for (const cl of clusters) {
        const jogs = [];
        const jogSlots = [];
        for (const s of cl) {
            const topX = s.fromBelow ? s.tx : s.fx;
            const botX = s.fromBelow ? s.fx : s.tx;
            if (Math.abs(topX - botX) >= 1.5) {
                jogs.push({ id: s.r.id, topX, botX, track: 0 });
                jogSlots.push(s);
            }
        }
        const numTracks = assignVcgTracks(jogs);
        if (numTracks > 1) {
            const bandMin = Math.max(...jogSlots.map(s => Math.min(s.fy, s.ty) + 16));
            const bandMax = Math.min(...jogSlots.map(s => Math.max(s.fy, s.ty) - 16));
            if (bandMax > bandMin) {
                const step = Math.min(18, (bandMax - bandMin) / Math.max(1, numTracks - 1));
                const startY = (bandMin + bandMax - step * (numTracks - 1)) / 2;
                jogSlots.forEach((s, i) => {
                    s.midY = clamp(startY + jogs[i].track * step, Math.min(s.fy, s.ty) + 14, Math.max(s.fy, s.ty) - 14);
                });
            }
        }
        for (const s of cl) {
            const obstacles = boxes.filter(b => b.entityName !== s.from.entityName && b.entityName !== s.to.entityName);
            const pts = simplifyOrthogonalPolyline([
                { x: s.fx, y: s.fy },
                { x: s.fx, y: s.midY },
                { x: s.tx, y: s.midY },
                { x: s.tx, y: s.ty }
            ]);
            if (!polylineHitsAny(pts, obstacles)) {
                let bestLen = -1;
                let lx = (s.fx + s.tx) / 2;
                let ly = s.midY;
                for (let i = 0; i < pts.length - 1; i++) {
                    const len = Math.hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y);
                    if (len > bestLen) {
                        bestLen = len;
                        lx = (pts[i].x + pts[i + 1].x) / 2;
                        ly = (pts[i].y + pts[i + 1].y) / 2;
                    }
                }
                routes.push({
                    relationshipId: s.r.id,
                    points: pts,
                    fromSide: s.fromSide,
                    toSide: s.toSide,
                    fromAngleDeg: s.fromBelow ? -90 : 90,
                    toAngleDeg: s.fromBelow ? 90 : -90,
                    labelX: lx,
                    labelY: ly,
                    label: s.label
                });
            } else {
                routes.push(routeObstructedVertical(s, obstacles));
            }
        }
    }

    for (const s of horizontalSlots) {
        const midX = (s.fx + s.tx) / 2 + (s.slot - (s.total - 1) / 2) * 14;
        const obstacles = boxes.filter(b => b.entityName !== s.from.entityName && b.entityName !== s.to.entityName);
        const direct = [{ x: s.fx, y: s.fy }, { x: midX, y: s.fy }, { x: midX, y: s.ty }, { x: s.tx, y: s.ty }];
        if (!polylineHitsAny(direct, obstacles)) {
            routes.push({
                relationshipId: s.r.id,
                points: direct,
                fromSide: s.fromSide,
                toSide: s.toSide,
                fromAngleDeg: s.fromRight ? 180 : 0,
                toAngleDeg: s.fromRight ? 0 : 180,
                labelX: midX,
                labelY: (s.fy + s.ty) / 2,
                label: s.label
            });
        } else {
            const spread = (s.slot - (s.total - 1) / 2) * 20;
            const fromTopX = clamp(s.from.x + s.from.width / 2 + spread, s.from.x + 24, s.from.x + s.from.width - 24);
            const toTopX = clamp(s.to.x + s.to.width / 2 + spread, s.to.x + 24, s.to.x + s.to.width - 24);
            let minBoxY = Math.min(s.from.y, s.to.y);
            for (const ob of obstacles) {
                if (ob.x + ob.width >= Math.min(fromTopX, toTopX) && ob.x <= Math.max(fromTopX, toTopX)) {
                    minBoxY = Math.min(minBoxY, ob.y);
                }
            }
            const laneY = minBoxY - 30 - s.slot * 18;
            routes.push({
                relationshipId: s.r.id,
                points: [{ x: fromTopX, y: s.from.y }, { x: fromTopX, y: laneY }, { x: toTopX, y: laneY }, { x: toTopX, y: s.to.y }],
                fromSide: "top",
                toSide: "top",
                fromAngleDeg: -90,
                toAngleDeg: -90,
                labelX: (fromTopX + toTopX) / 2,
                labelY: laneY,
                label: s.label
            });
        }
    }

    erdState.activeEdges = routes;

    let maxX = 480;
    let maxY = 240;
    for (const b of boxes) {
        maxX = Math.max(maxX, b.x + b.width + 64);
        maxY = Math.max(maxY, b.y + b.height + 64);
    }
    for (const e of routes) {
        for (const p of e.points) {
            maxX = Math.max(maxX, p.x + 64);
            maxY = Math.max(maxY, p.y + 64);
        }
    }
    erdState.canvasWidth = maxX;
    erdState.canvasHeight = maxY;
}

function appendCrowsFootMarker(parent, x, y, angleDeg, kind, color, canvasBg) {
    const g = svgEl("g", { transform: `translate(${x},${y}) rotate(${angleDeg})` });
    if (kind === "ONE_ONLY") {
        g.appendChild(svgEl("line", { x1: 6, y1: -5.5, x2: 6, y2: 5.5, stroke: color, "stroke-width": 1.6 }));
        g.appendChild(svgEl("line", { x1: 11, y1: -5.5, x2: 11, y2: 5.5, stroke: color, "stroke-width": 1.6 }));
    } else if (kind === "ZERO_ONE") {
        g.appendChild(svgEl("line", { x1: 6, y1: -5.5, x2: 6, y2: 5.5, stroke: color, "stroke-width": 1.6 }));
        g.appendChild(svgEl("circle", { cx: 13, cy: 0, r: 3.8, fill: canvasBg, stroke: color, "stroke-width": 1.5 }));
    } else {
        g.appendChild(svgEl("line", { x1: 10, y1: 0, x2: 0.5, y2: -5.5, stroke: color, "stroke-width": 1.6 }));
        g.appendChild(svgEl("line", { x1: 10, y1: 0, x2: 0.5, y2: 5.5, stroke: color, "stroke-width": 1.6 }));
        g.appendChild(svgEl("circle", { cx: 14.5, cy: 0, r: 3.6, fill: canvasBg, stroke: color, "stroke-width": 1.5 }));
    }
    parent.appendChild(g);
}

function applyTransform() {
    const svg = els.erdSvg;
    if (!svg) return;
    erdState.zoom = clamp(erdState.zoom, MIN_ZOOM, MAX_ZOOM);
    svg.dataset.zoom = erdState.zoom.toFixed(3);
    const vp = svg.querySelector("#erd-viewport-group");
    if (vp) {
        vp.setAttribute("transform", `translate(${erdState.panX.toFixed(1)},${erdState.panY.toFixed(1)}) scale(${erdState.zoom.toFixed(4)})`);
    }
    if (els.erdZoomLabel) {
        els.erdZoomLabel.textContent = `${Math.round(erdState.zoom * 100)}%`;
    }
}

export function setErdZoom(nextZoom, anchorX = null, anchorY = null) {
    const host = els.erdCanvasHost;
    const oldZoom = erdState.zoom;
    const clamped = clamp(nextZoom, MIN_ZOOM, MAX_ZOOM);
    if (anchorX !== null && anchorY !== null) {
        const k = clamped / oldZoom;
        erdState.panX = anchorX - (anchorX - erdState.panX) * k;
        erdState.panY = anchorY - (anchorY - erdState.panY) * k;
    } else if (host) {
        const cx = host.clientWidth / 2;
        const cy = host.clientHeight / 2;
        const k = clamped / oldZoom;
        erdState.panX = cx - (cx - erdState.panX) * k;
        erdState.panY = cy - (cy - erdState.panY) * k;
    }
    erdState.zoom = clamped;
    applyTransform();
}

export function fitErdToViewport() {
    const host = els.erdCanvasHost;
    if (!host) return;
    const boxes = Array.from(erdState.activeBoxes.values());
    if (boxes.length === 0) {
        erdState.zoom = 1;
        erdState.panX = 0;
        erdState.panY = 0;
        applyTransform();
        return;
    }
    let minX = Infinity;
    let minY = Infinity;
    let maxX = -Infinity;
    let maxY = -Infinity;
    for (const b of boxes) {
        minX = Math.min(minX, b.x);
        minY = Math.min(minY, b.y);
        maxX = Math.max(maxX, b.x + b.width);
        maxY = Math.max(maxY, b.y + b.height);
    }
    for (const e of erdState.activeEdges) {
        for (const p of e.points || []) {
            minX = Math.min(minX, p.x - 18);
            minY = Math.min(minY, p.y - 18);
            maxX = Math.max(maxX, p.x + 18);
            maxY = Math.max(maxY, p.y + 18);
        }
    }
    const contentW = Math.max(100, maxX - minX + 64);
    const contentH = Math.max(100, maxY - minY + 64);
    const vw = Math.max(160, host.clientWidth - 28);
    const vh = Math.max(160, host.clientHeight - 28);
    erdState.zoom = clamp(Math.min(vw / contentW, vh / contentH), MIN_ZOOM, 1.35);
    const centerX = (minX + maxX) / 2;
    const centerY = (minY + maxY) / 2;
    erdState.panX = host.clientWidth / 2 - centerX * erdState.zoom;
    erdState.panY = host.clientHeight / 2 - centerY * erdState.zoom;
    applyTransform();
}

function updateModeButtons() {
    const isDetailed = erdState.mode === "detailed";
    if (els.erdModeDetailedBtn) {
        els.erdModeDetailedBtn.classList.toggle("active", isDetailed);
        els.erdModeDetailedBtn.setAttribute("aria-pressed", String(isDetailed));
    }
    if (els.erdModeOverviewBtn) {
        els.erdModeOverviewBtn.classList.toggle("active", !isDetailed);
        els.erdModeOverviewBtn.setAttribute("aria-pressed", String(!isDetailed));
    }
}

function canEditErd() {
    return canEditErdModel(erdState.model);
}

function findErdEntity(name) {
    if (!erdState.model || !name) return null;
    const target = String(name).toLowerCase();
    return (erdState.model.entities || []).find(e => String(e?.name || "").toLowerCase() === target) || null;
}

function isViewEntity(entity) {
    return String(entity?.tableType || "").toUpperCase() === "VIEW";
}

function clientToErdWorld(clientX, clientY) {
    const host = els.erdCanvasHost;
    if (!host) return { x: 0, y: 0 };
    const rect = host.getBoundingClientRect();
    return {
        x: (clientX - rect.left - erdState.panX) / erdState.zoom,
        y: (clientY - rect.top - erdState.panY) / erdState.zoom
    };
}

function findErdTargetAtWorld(wx, wy) {
    const boxes = Array.from(erdState.activeBoxes.values()).reverse();
    for (const box of boxes) {
        if (wx < box.x || wx > box.x + box.width || wy < box.y || wy > box.y + box.height) {
            continue;
        }
        const ent = findErdEntity(box.entityName);
        if (!ent || isViewEntity(ent)) {
            return null;
        }
        let column = null;
        if (erdState.mode === "detailed" && wy >= box.y + box.headerHeight + 5) {
            const idx = Math.floor((wy - (box.y + box.headerHeight + 5)) / box.rowHeight);
            const cols = ent.columns || [];
            if (idx >= 0 && idx < cols.length) {
                column = cols[idx].name;
            }
        }
        return { table: ent.name, column };
    }
    return null;
}

function getEntityAnchorPoint(tableName, colName = null) {
    const box = erdState.activeBoxes.get(tableName);
    if (!box) return { x: 0, y: 0 };
    if (colName && erdState.mode === "detailed") {
        const ent = findErdEntity(tableName);
        const idx = (ent?.columns || []).findIndex(c => String(c.name).toLowerCase() === String(colName).toLowerCase());
        if (idx >= 0) {
            return {
                x: box.x + box.width / 2,
                y: box.y + box.headerHeight + 5 + idx * box.rowHeight + box.rowHeight / 2
            };
        }
    }
    return { x: box.x + box.width / 2, y: box.y + box.headerHeight / 2 };
}

function renderConnectPreviewWire(fromPt, toPt) {
    const layer = els.erdSvg?.querySelector("#erd-connect-layer");
    if (!layer) return;
    layer.innerHTML = "";
    if (!fromPt || !toPt) return;
    layer.appendChild(svgEl("line", {
        x1: fromPt.x.toFixed(1),
        y1: fromPt.y.toFixed(1),
        x2: toPt.x.toFixed(1),
        y2: toPt.y.toFixed(1),
        class: "erd-connect-wire"
    }));
}

function updateErdEditToolbarState() {
    const editable = canEditErd();
    const editableCount = editable ? getEditableTableEntities(erdState.model).length : 0;
    if (els.erdEditTools) {
        els.erdEditTools.classList.toggle("hidden", !editable);
    }
    if (els.erdAddFkBtn) {
        els.erdAddFkBtn.disabled = editableCount === 0;
    }
    if (els.erdConnectFkBtn) {
        els.erdConnectFkBtn.disabled = editableCount === 0;
        els.erdConnectFkBtn.classList.toggle("active", erdState.connectMode);
        els.erdConnectFkBtn.setAttribute("aria-pressed", String(erdState.connectMode));
    }
    if (els.erdCanvasHost) {
        els.erdCanvasHost.classList.toggle("is-connect-mode", erdState.connectMode);
    }
}

export function setErdConnectMode(enabled, { keepPending = false } = {}) {
    const canTurnOn = canEditErd() && getEditableTableEntities(erdState.model).length > 0;
    const next = Boolean(enabled) && canTurnOn;
    erdState.connectMode = next;
    if (!next || !keepPending) {
        erdState.pendingFkSource = null;
    }
    erdState.hoveredFkTarget = null;
    renderConnectPreviewWire(null, null);
    updateErdEditToolbarState();
    renderErdContextBar();
    updateHighlights();
}

function createCtxBtn(id, label, className, onClick, title = "") {
    const btn = document.createElement("button");
    btn.type = "button";
    if (id) btn.id = id;
    btn.className = className || "btn-mini";
    btn.textContent = label;
    if (title) btn.title = title;
    btn.addEventListener("click", onClick);
    return btn;
}

function renderErdContextBar() {
    const bar = els.erdContextBar;
    const summaryEl = els.erdContextSummary;
    const actionsEl = els.erdContextActions;
    if (!bar || !summaryEl || !actionsEl) return;

    actionsEl.innerHTML = "";
    bar.classList.remove("is-connect-mode");

    if (!erdState.model) {
        bar.classList.add("hidden");
        summaryEl.textContent = "";
        return;
    }

    const editable = canEditErd();
    if (erdState.connectMode) {
        bar.classList.remove("hidden");
        bar.classList.add("is-connect-mode");
        if (erdState.pendingFkSource) {
            const src = erdState.pendingFkSource;
            summaryEl.textContent = `Connect FK from ${src.table}${src.column ? "." + src.column : ""} → click target parent table/column (Esc to cancel)`;
        } else {
            summaryEl.textContent = "Connect FK mode: drag or click from a child table/column to a parent table/column (Esc to exit)";
        }
        actionsEl.appendChild(createCtxBtn(
            "erd-ctx-cancel-connect-btn",
            "Cancel",
            "btn-mini",
            () => setErdConnectMode(false),
            "Exit Connect FK mode"
        ));
        return;
    }

    if (erdState.selectedRelId) {
        const rel = (erdState.model.relationships || []).find(r => r.id === erdState.selectedRelId);
        if (rel) {
            bar.classList.remove("hidden");
            summaryEl.textContent = formatRelDescription(rel);
            actionsEl.appendChild(createCtxBtn(
                "erd-ctx-open-child-btn",
                `Open ${rel.fromTable}`,
                "btn-mini",
                () => void appActions.openSqlTable?.(erdState.datasourceId, rel.fromTable)
            ));
            if (rel.toTable !== rel.fromTable) {
                actionsEl.appendChild(createCtxBtn(
                    "erd-ctx-open-parent-btn",
                    `Open ${rel.toTable}`,
                    "btn-mini",
                    () => void appActions.openSqlTable?.(erdState.datasourceId, rel.toTable)
                ));
            }
            const childEnt = findErdEntity(rel.fromTable);
            if (editable && rel.constraintName && childEnt && childEnt.canAlter !== false) {
                actionsEl.appendChild(createCtxBtn(
                    "erd-ctx-drop-fk-btn",
                    "Drop FK",
                    "btn-danger-mini",
                    () => void dropErdForeignKey(erdState.datasourceId, rel),
                    `Drop foreign key constraint ${rel.constraintName}`
                ));
            }
            return;
        }
    }

    if (erdState.selectedEntity) {
        const ent = findErdEntity(erdState.selectedEntity);
        if (ent) {
            bar.classList.remove("hidden");
            const colsCount = (ent.columns || []).length;
            summaryEl.textContent = `${ent.name} (${ent.tableType || "TABLE"}) · ${colsCount} column${colsCount === 1 ? "" : "s"}`;
            actionsEl.appendChild(createCtxBtn(
                "erd-ctx-open-table-btn",
                "Open Table",
                "btn-mini",
                () => void appActions.openSqlTable?.(erdState.datasourceId, ent.name),
                `Open ${ent.name} in the data grid`
            ));
            if (editable && !isViewEntity(ent)) {
                actionsEl.appendChild(createCtxBtn(
                    "erd-ctx-new-child-table-btn",
                    "+ Child Table",
                    "btn-mini",
                    () => openErdCreateTable(erdState.datasourceId, { parentEntity: ent }),
                    `Create a new table referencing ${ent.name}`
                ));
                if (ent.canAlter !== false) {
                    actionsEl.appendChild(createCtxBtn(
                        "erd-ctx-add-col-btn",
                        "+ Column",
                        "btn-mini",
                        () => appActions.openAddColumnModal?.({
                            kind: "sql",
                            id: erdState.datasourceId,
                            table: ent.name,
                            fromErd: true,
                            refTables: getBaseTableEntities(erdState.model).map(e => e.name)
                        }),
                        `Add a column to ${ent.name}`
                    ));
                    actionsEl.appendChild(createCtxBtn(
                        "erd-ctx-add-fk-btn",
                        "+ FK",
                        "btn-mini",
                        () => openErdFkModal({
                            datasourceId: erdState.datasourceId,
                            model: erdState.model,
                            fromTable: ent.name
                        }),
                        `Add a foreign key constraint on ${ent.name}`
                    ));
                    actionsEl.appendChild(createCtxBtn(
                        "erd-ctx-edit-schema-btn",
                        "Schema",
                        "btn-mini",
                        () => void appActions.openSchemaModalForTable?.(erdState.datasourceId, ent.name, "structure"),
                        `Manage columns, foreign keys, lookups, and migrations for ${ent.name}`
                    ));
                }
            }
            return;
        }
    }

    bar.classList.add("hidden");
    summaryEl.textContent = "";
}

function updateSelectionInfo() {
    const infoEl = els.erdSelectionInfo;
    if (!infoEl) return;
    const model = erdState.model;
    if (!model) {
        infoEl.textContent = "";
        return;
    }
    const activeRelId = erdState.hoveredRelId || erdState.selectedRelId;
    if (activeRelId) {
        const rel = (model.relationships || []).find(r => r.id === activeRelId);
        if (rel) {
            infoEl.textContent = formatRelDescription(rel);
            return;
        }
    }
    const activeEntity = erdState.hoveredEntity || erdState.selectedEntity;
    if (activeEntity) {
        const ent = (model.entities || []).find(e => e.name === activeEntity);
        if (ent) {
            const pkText = (ent.primaryKeyColumns || []).length > 0 ? `PK: ${ent.primaryKeyColumns.join(", ")}` : "No PK";
            const relCount = (model.relationships || []).filter(r => r.fromTable === ent.name || r.toTable === ent.name).length;
            infoEl.textContent = `${ent.name} (${ent.tableType}) \u00b7 ${ent.columns.length} column(s) \u00b7 ${pkText} \u00b7 ${relCount} relationship(s) \u00b7 Double-click to open table`;
            return;
        }
    }
    infoEl.textContent = "Drag entities to rearrange \u00b7 Double-click an entity to open its table \u00b7 Scroll to zoom";
}

function updateHighlights() {
    const svg = els.erdSvg;
    if (!svg || !erdState.model) return;
    const q = erdState.searchQuery.trim().toLowerCase();
    const activeEntity = erdState.hoveredEntity || erdState.selectedEntity;
    const activeRelId = erdState.hoveredRelId || erdState.selectedRelId;
    const rels = erdState.model.relationships || [];

    const connectedEntities = new Set();
    const connectedRels = new Set();
    if (activeRelId) {
        connectedRels.add(activeRelId);
        const rel = rels.find(r => r.id === activeRelId);
        if (rel) {
            connectedEntities.add(rel.fromTable);
            connectedEntities.add(rel.toTable);
        }
    } else if (activeEntity) {
        connectedEntities.add(activeEntity);
        for (const r of rels) {
            if (r.fromTable === activeEntity || r.toTable === activeEntity) {
                connectedRels.add(r.id);
                connectedEntities.add(r.fromTable);
                connectedEntities.add(r.toTable);
            }
        }
    }

    const hasFocus = Boolean(activeEntity || activeRelId);
    const matchingEntities = new Set();
    if (q) {
        for (const ent of erdState.model.entities || []) {
            const nameMatch = ent.name.toLowerCase().includes(q);
            const colMatch = (ent.columns || []).some(c => c.name.toLowerCase().includes(q));
            if (nameMatch || colMatch) {
                matchingEntities.add(ent.name);
            }
        }
    }

    const fkSourceName = erdState.drag?.type === "fk-connect"
        ? erdState.drag.fromTable
        : (erdState.pendingFkSource?.table || null);
    const fkTarget = erdState.hoveredFkTarget || null;

    svg.querySelectorAll("[data-erd-entity]").forEach(node => {
        const name = node.getAttribute("data-erd-entity");
        const isSelected = name === erdState.selectedEntity;
        const isConnected = connectedEntities.has(name);
        const isMatch = q ? matchingEntities.has(name) : false;
        node.classList.toggle("is-selected", isSelected);
        node.classList.toggle("is-connected", hasFocus && isConnected && !isSelected);
        node.classList.toggle("is-dimmed", (hasFocus && !isConnected) || (Boolean(q) && !isMatch && !hasFocus));
        node.classList.toggle("is-search-match", isMatch);
        node.classList.toggle("is-fk-source", Boolean(fkSourceName && name === fkSourceName));
        node.classList.toggle("is-fk-target", Boolean(fkTarget && name === fkTarget.table));
    });

    svg.querySelectorAll("[data-erd-col-row]").forEach(rect => {
        const parentEnt = rect.closest("[data-erd-entity]")?.getAttribute("data-erd-entity") || "";
        const colName = rect.getAttribute("data-erd-col-row") || "";
        const isColTarget = Boolean(fkTarget && fkTarget.table === parentEnt && fkTarget.column === colName);
        rect.classList.toggle("is-fk-col-target", isColTarget);
    });

    svg.querySelectorAll("[data-erd-rel]").forEach(node => {
        const id = node.getAttribute("data-erd-rel");
        const isActive = connectedRels.has(id);
        node.classList.toggle("is-active", isActive);
        node.classList.toggle("is-dimmed", hasFocus && !isActive);
    });

    svg.querySelectorAll("[data-erd-label]").forEach(node => {
        const id = node.getAttribute("data-erd-label");
        const isActive = connectedRels.has(id);
        node.classList.toggle("is-active", isActive);
        node.classList.toggle("is-dimmed", hasFocus && !isActive);
    });

    updateSelectionInfo();
    renderErdContextBar();
}

function updateStatsReadout() {
    if (!els.erdStats) return;
    const st = erdState.model?.stats;
    if (!st) {
        els.erdStats.textContent = "";
        return;
    }
    const parts = [`${st.tableCount} table${st.tableCount === 1 ? "" : "s"}`];
    if (st.viewCount > 0) parts.push(`${st.viewCount} view${st.viewCount === 1 ? "" : "s"}`);
    parts.push(`${st.columnCount} col${st.columnCount === 1 ? "" : "s"}`);
    parts.push(`${st.relationshipCount} rel${st.relationshipCount === 1 ? "" : "s"}`);
    els.erdStats.textContent = parts.join(" \u00b7 ");
}

function renderEdgesIntoLayers(edgesLayer, labelsLayer) {
    edgesLayer.innerHTML = "";
    labelsLayer.innerHTML = "";
    const t = activeTheme();
    const relMap = new Map((erdState.model?.relationships || []).map(r => [r.id, r]));

    for (const edge of erdState.activeEdges) {
        const rel = relMap.get(edge.relationshipId);
        if (!rel || !Array.isArray(edge.points) || edge.points.length < 2) continue;

        const g = svgEl("g", {
            class: "erd-rel-group",
            "data-erd-rel": rel.id,
            "data-from": rel.fromTable,
            "data-to": rel.toTable
        });
        const title = svgEl("title");
        title.textContent = formatRelDescription(rel);
        g.appendChild(title);

        const ptsStr = edge.points.map(p => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ");
        // Wide transparent hit area for easier hover/click selection
        g.appendChild(svgEl("polyline", {
            points: ptsStr,
            fill: "none",
            stroke: "transparent",
            "stroke-width": 12,
            class: "erd-rel-hit"
        }));
        const lineAttrs = {
            points: ptsStr,
            fill: "none",
            stroke: t.edge,
            "stroke-width": 1.6,
            "stroke-linejoin": "round",
            "stroke-linecap": "round",
            class: "erd-rel-line"
        };
        if (!rel.identifying) {
            lineAttrs["stroke-dasharray"] = "6 4";
        }
        g.appendChild(svgEl("polyline", lineAttrs));

        const fromPt = edge.points[0];
        const toPt = edge.points[edge.points.length - 1];
        appendCrowsFootMarker(g, fromPt.x, fromPt.y, edge.fromAngleDeg, rel.oneToOne ? "ZERO_ONE" : "ZERO_MANY", t.edge, t.canvasBg);
        appendCrowsFootMarker(g, toPt.x, toPt.y, edge.toAngleDeg, rel.optionalParent ? "ZERO_ONE" : "ONE_ONLY", t.edge, t.canvasBg);

        g.addEventListener("pointerenter", () => {
            erdState.hoveredRelId = rel.id;
            updateHighlights();
        });
        g.addEventListener("pointerleave", () => {
            if (erdState.hoveredRelId === rel.id) erdState.hoveredRelId = null;
            updateHighlights();
        });
        g.addEventListener("click", (e) => {
            e.stopPropagation();
            if (erdState.connectMode) return;
            erdState.selectedRelId = erdState.selectedRelId === rel.id ? null : rel.id;
            erdState.selectedEntity = null;
            updateHighlights();
        });
        edgesLayer.appendChild(g);

        if (edge.label) {
            const lw = estimateLabelWidth(edge.label);
            const lh = 16;
            const lg = svgEl("g", { class: "erd-label-group", "data-erd-label": rel.id });
            lg.appendChild(svgEl("rect", {
                x: (edge.labelX - lw / 2).toFixed(1),
                y: (edge.labelY - lh / 2).toFixed(1),
                width: lw.toFixed(1),
                height: lh,
                rx: 4,
                fill: t.labelBg,
                stroke: t.labelBorder,
                "stroke-width": 0.9
            }));
            const lt = svgEl("text", {
                x: edge.labelX.toFixed(1),
                y: (edge.labelY + 3.5).toFixed(1),
                "text-anchor": "middle",
                "font-family": "ui-monospace,SFMono-Regular,Menlo,Courier New,monospace",
                "font-size": 9.5,
                fill: t.labelText
            });
            lt.textContent = edge.label;
            lg.appendChild(lt);
            lg.addEventListener("click", (e) => {
                e.stopPropagation();
                if (erdState.connectMode) return;
                erdState.selectedRelId = erdState.selectedRelId === rel.id ? null : rel.id;
                erdState.selectedEntity = null;
                updateHighlights();
            });
            labelsLayer.appendChild(lg);
        }
    }
}

const ERD_ROW_LEFT_PAD = 10;
const ERD_BADGE_GAP = 5;

function badgeWidth(text) {
    return text.length * 6 + 8;
}

function columnBadgeGutter(col) {
    let gutter = 0;
    if (col.primaryKey && col.foreignKey) {
        gutter += badgeWidth("PFK") + ERD_BADGE_GAP;
    } else if (col.primaryKey) {
        gutter += badgeWidth("PK") + ERD_BADGE_GAP;
    } else if (col.foreignKey) {
        gutter += badgeWidth("FK") + ERD_BADGE_GAP;
    }
    if (col.unique && !col.primaryKey) {
        gutter += badgeWidth("UQ") + ERD_BADGE_GAP;
    }
    return gutter;
}

function entityBadgeGutter(cols) {
    let maxGutter = 0;
    for (const col of cols) {
        maxGutter = Math.max(maxGutter, columnBadgeGutter(col));
    }
    return maxGutter;
}

function appendBadge(parent, x, y, text, bg, fg) {
    const bw = badgeWidth(text);
    parent.appendChild(svgEl("rect", { x: x.toFixed(1), y: y.toFixed(1), width: bw.toFixed(1), height: 15, rx: 3, fill: bg }));
    const tEl = svgEl("text", {
        x: (x + bw / 2).toFixed(1),
        y: (y + 10.7).toFixed(1),
        "text-anchor": "middle",
        "font-family": "-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif",
        "font-size": 8.5,
        "font-weight": 700,
        fill: fg
    });
    tEl.textContent = text;
    parent.appendChild(tEl);
    return bw;
}

export function renderCurrentErdDiagram({ preserveTransform = true } = {}) {
    const svg = els.erdSvg;
    if (!svg) return;
    const model = erdState.model;
    const entities = model?.entities || [];
    updateStatsReadout();
    updateModeButtons();
    updateErdEditToolbarState();

    if (els.erdEmptyState) {
        const isEmpty = Boolean(model) && entities.length === 0;
        els.erdEmptyState.classList.toggle("hidden", !isEmpty);
        if (isEmpty) {
            els.erdEmptyState.innerHTML = "";
            const msg = document.createElement("div");
            msg.textContent = `No tables or views found in '${erdState.datasourceId || ""}'. Create a table to generate an ERD.`;
            els.erdEmptyState.appendChild(msg);
            if (canEditErd()) {
                const createBtn = document.createElement("button");
                createBtn.type = "button";
                createBtn.id = "erd-empty-create-table-btn";
                createBtn.className = "btn btn-primary";
                createBtn.textContent = "+ Create Table";
                createBtn.addEventListener("click", () => openErdCreateTable(erdState.datasourceId));
                els.erdEmptyState.appendChild(createBtn);
            }
        }
    }
    svg.classList.toggle("hidden", !model || entities.length === 0);
    if (!model || entities.length === 0) {
        svg.innerHTML = "";
        updateSelectionInfo();
        renderErdContextBar();
        return;
    }

    const t = activeTheme();
    const isDetailed = erdState.mode === "detailed";
    const entityMap = new Map(entities.map(e => [e.name, e]));

    svg.innerHTML = "";
    const defs = svgEl("defs");
    let clipIdx = 0;
    const clipIds = new Map();
    for (const box of erdState.activeBoxes.values()) {
        const cid = `erd-ui-clip-${++clipIdx}`;
        clipIds.set(box.entityName, cid);
        const cp = svgEl("clipPath", { id: cid });
        cp.appendChild(svgEl("rect", {
            x: 0,
            y: 0,
            width: box.width.toFixed(1),
            height: box.height.toFixed(1),
            rx: 8,
            ry: 8
        }));
        defs.appendChild(cp);
    }
    svg.appendChild(defs);

    const vp = svgEl("g", { id: "erd-viewport-group" });
    const edgesLayer = svgEl("g", { id: "erd-edges-layer", class: "erd-edges" });
    const entitiesLayer = svgEl("g", { id: "erd-entities-layer", class: "erd-entities" });
    const labelsLayer = svgEl("g", { id: "erd-labels-layer", class: "erd-labels" });
    const connectLayer = svgEl("g", { id: "erd-connect-layer", class: "erd-connect-layer" });

    renderEdgesIntoLayers(edgesLayer, labelsLayer);

    for (const box of erdState.activeBoxes.values()) {
        const entity = entityMap.get(box.entityName);
        if (!entity) continue;
        const isView = String(entity.tableType || "").toUpperCase() === "VIEW";
        const hdrBg = isView ? t.headerViewBg : t.headerTableBg;
        const hdrFg = isView ? t.headerViewText : t.headerTableText;

        const g = svgEl("g", {
            class: "erd-entity-group",
            "data-erd-entity": entity.name,
            transform: `translate(${box.x.toFixed(1)},${box.y.toFixed(1)})`
        });

        g.appendChild(svgEl("rect", {
            x: 0,
            y: 0,
            width: box.width.toFixed(1),
            height: box.height.toFixed(1),
            rx: 8,
            ry: 8,
            fill: t.cardBg,
            stroke: t.cardBorder,
            "stroke-width": 1.2,
            class: "erd-entity-card"
        }));

        const inner = svgEl("g", { "clip-path": `url(#${clipIds.get(entity.name)})` });
        inner.appendChild(svgEl("rect", {
            x: 0,
            y: 0,
            width: box.width.toFixed(1),
            height: box.headerHeight.toFixed(1),
            fill: hdrBg,
            class: "erd-entity-hdr"
        }));

        if (isDetailed) {
            inner.appendChild(svgEl("line", {
                x1: 0,
                y1: box.headerHeight.toFixed(1),
                x2: box.width.toFixed(1),
                y2: box.headerHeight.toFixed(1),
                stroke: isView ? t.headerViewBorder : t.cardBorder,
                "stroke-width": 1
            }));
        }

        const titleY = box.headerHeight / 2 + 4.5;
        const maxTitleW = box.width - (isView ? 68 : 28);
        const titleEl = svgEl("text", {
            x: 14,
            y: titleY.toFixed(1),
            "font-family": "-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif",
            "font-size": 13,
            "font-weight": 700,
            fill: hdrFg
        });
        titleEl.textContent = truncateText(entity.name, maxTitleW, 7.6);
        inner.appendChild(titleEl);

        if (isView) {
            const bw = 38;
            const bx = box.width - bw - 10;
            const by = (box.headerHeight - 16) / 2;
            inner.appendChild(svgEl("rect", { x: bx.toFixed(1), y: by.toFixed(1), width: bw, height: 16, rx: 4, fill: t.viewBadgeBg }));
            const vb = svgEl("text", {
                x: (bx + bw / 2).toFixed(1),
                y: (by + 11.5).toFixed(1),
                "text-anchor": "middle",
                "font-family": "-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif",
                "font-size": 9,
                "font-weight": 700,
                fill: t.viewBadgeFg
            });
            vb.textContent = "VIEW";
            inner.appendChild(vb);
        }

        if (isDetailed) {
            const rowTop = box.headerHeight + 5;
            const cols = entity.columns || [];
            const nameX = ERD_ROW_LEFT_PAD + entityBadgeGutter(cols);
            for (let i = 0; i < cols.length; i++) {
                const col = cols[i];
                const ry = rowTop + i * box.rowHeight;
                if (i % 2 === 1) {
                    inner.appendChild(svgEl("rect", {
                        x: 1,
                        y: ry.toFixed(1),
                        width: (box.width - 2).toFixed(1),
                        height: box.rowHeight.toFixed(1),
                        fill: t.rowStripe
                    }));
                }
                const textY = ry + box.rowHeight / 2 + 4;
                let cursorX = ERD_ROW_LEFT_PAD;
                if (col.primaryKey && col.foreignKey) {
                    appendBadge(inner, cursorX, ry + 4, "PFK", t.pfkBg, t.pfkFg);
                } else if (col.primaryKey) {
                    appendBadge(inner, cursorX, ry + 4, "PK", t.pkBg, t.pkFg);
                } else {
                    if (col.foreignKey) {
                        cursorX += appendBadge(inner, cursorX, ry + 4, "FK", t.fkBg, t.fkFg) + ERD_BADGE_GAP;
                    }
                    if (col.unique) {
                        appendBadge(inner, cursorX, ry + 4, "UQ", t.uqBg, t.uqFg);
                    }
                }

                const typeLabel = col.dataType || "";
                const rightReserve = Math.min(box.width * 0.42, typeLabel.length * 6.2 + (!col.nullable ? 22 : 10));
                const maxNameW = Math.max(40, (box.width - rightReserve - 10) - nameX);
                const colText = svgEl("text", {
                    "data-erd-attr": col.name,
                    x: nameX.toFixed(1),
                    y: textY.toFixed(1),
                    "font-family": "-apple-system,BlinkMacSystemFont,Segoe UI,Arial,sans-serif",
                    "font-size": 11.5,
                    "font-weight": col.primaryKey ? 700 : 400,
                    fill: col.primaryKey ? t.textPrimary : t.textSecondary
                });
                colText.textContent = truncateText(col.name, maxNameW, 6.9);
                inner.appendChild(colText);

                const typeText = svgEl("text", {
                    x: (box.width - (!col.nullable ? 26 : 10)).toFixed(1),
                    y: textY.toFixed(1),
                    "text-anchor": "end",
                    "font-family": "ui-monospace,SFMono-Regular,Menlo,Courier New,monospace",
                    "font-size": 10,
                    fill: t.textMuted
                });
                typeText.textContent = truncateText(typeLabel, rightReserve, 6.0);
                inner.appendChild(typeText);

                if (!col.nullable) {
                    const nnText = svgEl("text", {
                        x: (box.width - 9).toFixed(1),
                        y: textY.toFixed(1),
                        "text-anchor": "end",
                        "font-family": "ui-monospace,SFMono-Regular,Menlo,Courier New,monospace",
                        "font-size": 8.5,
                        "font-weight": 700,
                        fill: t.nnFg
                    });
                    nnText.textContent = "NN";
                    inner.appendChild(nnText);
                }

                if (canEditErd() && !isView) {
                    inner.appendChild(svgEl("rect", {
                        class: "erd-col-hit",
                        "data-erd-col-row": col.name,
                        x: 1,
                        y: ry.toFixed(1),
                        width: (box.width - 2).toFixed(1),
                        height: box.rowHeight.toFixed(1),
                        fill: "transparent"
                    }));
                }
            }
        }
        g.appendChild(inner);

        // Crisp border stroke overlay above clipped interior
        g.appendChild(svgEl("rect", {
            x: 0,
            y: 0,
            width: box.width.toFixed(1),
            height: box.height.toFixed(1),
            rx: 8,
            ry: 8,
            fill: "none",
            stroke: t.cardBorder,
            "stroke-width": 1.2,
            class: "erd-entity-outline"
        }));

        if (canEditErd() && !isView && entity.canAlter !== false) {
            const handle = svgEl("g", {
                class: "erd-fk-handle",
                "data-erd-fk-handle": entity.name,
                transform: `translate(${(box.width - 14).toFixed(1)},${(box.headerHeight / 2).toFixed(1)})`
            });
            const hTitle = svgEl("title");
            hTitle.textContent = `Drag or click to add a foreign key from ${entity.name}`;
            handle.appendChild(hTitle);
            handle.appendChild(svgEl("circle", { r: 6, class: "erd-fk-handle-dot" }));
            handle.appendChild(svgEl("path", { d: "M-2.5 0H2.5M0 -2.5V2.5" }));
            handle.addEventListener("pointerdown", (e) => {
                if (e.button !== 0) return;
                e.stopPropagation();
                const startWorld = clientToErdWorld(e.clientX, e.clientY);
                erdState.drag = {
                    type: "fk-connect",
                    fromTable: entity.name,
                    fromColumn: null,
                    fromHandle: true,
                    pointerId: e.pointerId,
                    startClientX: e.clientX,
                    startClientY: e.clientY,
                    startWorldX: startWorld.x,
                    startWorldY: startWorld.y,
                    moved: false,
                    captured: false
                };
            });
            g.appendChild(handle);
        }

        g.addEventListener("pointerenter", () => {
            if (!erdState.drag) {
                erdState.hoveredEntity = entity.name;
                updateHighlights();
            }
        });
        g.addEventListener("pointerleave", () => {
            if (erdState.hoveredEntity === entity.name) {
                erdState.hoveredEntity = null;
                updateHighlights();
            }
        });
        g.addEventListener("pointerdown", (e) => {
            if (e.button !== 0) return;
            e.stopPropagation();
            if (erdState.connectMode) {
                if (isView) return;
                if (!erdState.pendingFkSource && entity.canAlter === false) return;
                const colTarget = e.target?.closest?.("[data-erd-col-row]");
                const fromColumn = colTarget ? colTarget.getAttribute("data-erd-col-row") : null;
                const startWorld = getEntityAnchorPoint(entity.name, fromColumn);
                erdState.drag = {
                    type: "fk-connect",
                    fromTable: entity.name,
                    fromColumn,
                    fromHandle: false,
                    pointerId: e.pointerId,
                    startClientX: e.clientX,
                    startClientY: e.clientY,
                    startWorldX: startWorld.x,
                    startWorldY: startWorld.y,
                    moved: false,
                    captured: false
                };
                return;
            }
            erdState.selectedEntity = entity.name;
            erdState.selectedRelId = null;
            updateHighlights();
            const cur = erdState.activeBoxes.get(entity.name);
            if (!cur) return;
            erdState.drag = {
                type: "node",
                entityName: entity.name,
                pointerId: e.pointerId,
                startClientX: e.clientX,
                startClientY: e.clientY,
                startBoxX: cur.x,
                startBoxY: cur.y,
                moved: false,
                captured: false
            };
        });
        g.addEventListener("dblclick", (e) => {
            e.stopPropagation();
            if (erdState.connectMode) return;
            if (erdState.datasourceId && typeof appActions.openSqlTable === "function") {
                void appActions.openSqlTable(erdState.datasourceId, entity.name);
            }
        });

        entitiesLayer.appendChild(g);
    }

    vp.append(edgesLayer, entitiesLayer, labelsLayer, connectLayer);
    svg.appendChild(vp);

    if (preserveTransform) {
        applyTransform();
    } else {
        fitErdToViewport();
    }
    updateHighlights();
}

export function setErdMode(nextMode) {
    const mode = nextMode === "overview" ? "overview" : "detailed";
    if (erdState.mode === mode && erdState.model) {
        updateModeButtons();
        return;
    }
    erdState.mode = mode;
    writeStorage(ERD_MODE_STORAGE_KEY, mode);
    updateModeButtons();
    if (erdState.model) {
        buildActiveLayoutFromModel();
        renderCurrentErdDiagram({ preserveTransform: false });
    }
}

export function syncErdDbSelectFromSiteInfo() {
    if (!els.erdDbSelect) return;
    const dbs = state.siteInfo?.datasources || [];
    els.erdDbSelect.innerHTML = "";
    for (const ds of dbs) {
        const opt = document.createElement("option");
        opt.value = ds.id;
        opt.textContent = `${ds.id} (${ds.databaseProduct})`;
        els.erdDbSelect.appendChild(opt);
    }
    if (erdState.datasourceId && dbs.some(d => d.id === erdState.datasourceId)) {
        els.erdDbSelect.value = erdState.datasourceId;
    }
}

/**
 * @param {{preserveView?: boolean, selectEntity?: string|null, selectRelMatch?: {fromTable?: string, toTable?: string, fromColumns?: string[]}|null}} [options]
 */
export async function refreshActiveErdView({ preserveView = true, selectEntity = null, selectRelMatch = null } = {}) {
    const dbId = state.activeView?.kind === "erd" ? state.activeView.id : erdState.datasourceId;
    if (!dbId) return false;
    const prevEntityCount = erdState.model?.entities?.length || 0;
    const seq = ++erdState.fetchSeq;
    erdState.loading = true;
    if (els.erdStats) {
        els.erdStats.textContent = "Loading schema\u2026";
    }
    const res = await apiJson(`/api/v1/datasources/${encodeURIComponent(dbId)}/erd`, {
        actionLabel: `Load ERD for ${dbId}`,
        retryFn: () => refreshActiveErdView({ preserveView, selectEntity, selectRelMatch }),
        isMutation: false
    });
    if (seq !== erdState.fetchSeq) return false;
    erdState.loading = false;
    if (!res.ok) {
        if (!res.networkError) {
            showBanner("error", `Failed to load ERD for '${dbId}': ${formatApiErrorMessage(res.data, res.status)}`);
        }
        if (els.erdStats) els.erdStats.textContent = "Failed to load";
        return false;
    }
    erdState.datasourceId = dbId;
    erdState.model = res.data;
    if (!canEditErd() || getEditableTableEntities(res.data).length === 0) {
        erdState.connectMode = false;
        erdState.pendingFkSource = null;
        erdState.hoveredFkTarget = null;
    }
    if (selectEntity) {
        const matchedEnt = (res.data.entities || []).find(
            e => String(e.name).toLowerCase() === String(selectEntity).toLowerCase()
        );
        if (matchedEnt) {
            erdState.selectedEntity = matchedEnt.name;
            erdState.selectedRelId = null;
        }
    } else if (selectRelMatch) {
        const fromLower = String(selectRelMatch.fromTable || "").toLowerCase();
        const toLower = String(selectRelMatch.toTable || "").toLowerCase();
        const wantCols = (selectRelMatch.fromColumns || []).map(c => String(c).toLowerCase()).join(",");
        const matchedRel = (res.data.relationships || []).find(r =>
            String(r.fromTable || "").toLowerCase() === fromLower
            && String(r.toTable || "").toLowerCase() === toLower
            && (!wantCols || (r.fromColumns || []).map(c => String(c).toLowerCase()).join(",") === wantCols)
        );
        if (matchedRel) {
            erdState.selectedRelId = matchedRel.id;
            erdState.selectedEntity = null;
        }
    }
    if (erdState.selectedEntity && !(res.data.entities || []).some(e => e.name === erdState.selectedEntity)) {
        erdState.selectedEntity = null;
    }
    if (erdState.selectedRelId && !(res.data.relationships || []).some(r => r.id === erdState.selectedRelId)) {
        erdState.selectedRelId = null;
    }
    const shouldFit = !preserveView || (prevEntityCount === 0 && (res.data.entities || []).length > 0);
    buildActiveLayoutFromModel();
    updateErdEditToolbarState();
    renderCurrentErdDiagram({ preserveTransform: !shouldFit });
    if (shouldFit) {
        window.requestAnimationFrame(() => fitErdToViewport());
    }
    return true;
}

export async function openErdView(datasourceId, options = {}) {
    if (!datasourceId) return false;
    startThemeObserver();
    closeAllWorkspacePanels();
    if (typeof closeLookupDropdown === "function") closeLookupDropdown();
    saveCurrentViewState();
    clearBanner();

    const dsSummary = (state.siteInfo?.datasources || []).find(
        d => String(d.id || "").toLowerCase() === String(datasourceId).toLowerCase()
    ) || { id: datasourceId, databaseProduct: "SQL" };
    const canonicalId = dsSummary.id || datasourceId;

    erdState.datasourceId = canonicalId;
    erdState.selectedEntity = null;
    erdState.selectedRelId = null;
    erdState.hoveredEntity = null;
    erdState.hoveredRelId = null;
    erdState.connectMode = false;
    erdState.pendingFkSource = null;
    erdState.hoveredFkTarget = null;
    closeErdFkModal();
    state.activeView = {
        kind: "erd",
        id: canonicalId,
        table: "ERD",
        meta: dsSummary,
        displayUri: options.displayUri || null
    };
    state.schema = null;
    state.rows = [];
    state.pageInfo = null;
    resetPendingChanges();
    resetViewGridState();

    appActions.highlightActiveNav?.(options.revealNav !== false);
    updateContextualControls();
    els.gridBar?.classList.add("hidden");
    els.paginationBar?.classList.add("hidden");
    els.pluginStrip?.classList.add("hidden");
    els.paramsBar?.classList.add("hidden");
    if (els.gridTitle) {
        els.gridTitle.textContent = `ERD: ${canonicalId}`;
    }
    syncErdDbSelectFromSiteInfo();
    updateModeButtons();
    updateErdEditToolbarState();
    renderErdContextBar();
    updateActiveSubtitle();

    return refreshActiveErdView({ preserveView: false });
}

export async function downloadErdExport(format) {
    const dbId = state.activeView?.kind === "erd" ? state.activeView.id : erdState.datasourceId;
    if (!dbId) return;
    const fmt = String(format || "html").toLowerCase();
    const customPositions = getCustomPositions(dbId, erdState.mode);
    const body = {
        format: fmt,
        mode: erdState.mode,
        dark: fmt === "html" && isDarkThemeActive(),
        download: true
    };
    if (customPositions && Object.keys(customPositions).length > 0) {
        body.positions = customPositions;
    }

    const url = dsUrl(`/api/v1/datasources/${encodeURIComponent(dbId)}/erd/export`);
    const headers = { "Content-Type": "application/json" };
    if (state.authToken && isSameOriginUrl(url)) {
        headers.Authorization = `Bearer ${state.authToken}`;
    }
    try {
        const resp = await fetch(url, {
            method: "POST",
            headers,
            body: JSON.stringify(body)
        });
        if (!resp.ok) {
            let errMsg = `Export failed (${resp.status})`;
            try {
                const j = await resp.json();
                errMsg = formatApiErrorMessage(j, errMsg);
            } catch {
                // Non-JSON error body
            }
            showBanner("error", errMsg);
            return;
        }
        const blob = await resp.blob();
        const disp = resp.headers.get("Content-Disposition") || "";
        const match = /filename="([^"]+)"/i.exec(disp);
        const filename = match ? match[1] : `${dbId}-erd-${erdState.mode}.${fmt}`;
        const blobUrl = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = blobUrl;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(blobUrl), 1500);
        showBanner("ok", `Exported ${filename} (${fmt.toUpperCase()}, ${erdState.mode}).`);
    } catch (err) {
        showBanner("error", `Export failed: ${err?.message || err}`);
    }
}

function centerOnFirstSearchMatch() {
    const q = erdState.searchQuery.trim().toLowerCase();
    if (!q || !erdState.model || !els.erdCanvasHost) return;
    const match = (erdState.model.entities || []).find(
        ent => ent.name.toLowerCase().includes(q)
            || (ent.columns || []).some(c => c.name.toLowerCase().includes(q))
    );
    if (!match) return;
    const box = erdState.activeBoxes.get(match.name);
    if (!box) return;
    erdState.selectedEntity = match.name;
    erdState.selectedRelId = null;
    const cx = box.x + box.width / 2;
    const cy = box.y + box.height / 2;
    erdState.panX = els.erdCanvasHost.clientWidth / 2 - cx * erdState.zoom;
    erdState.panY = els.erdCanvasHost.clientHeight / 2 - cy * erdState.zoom;
    applyTransform();
    updateHighlights();
}

export function wireErdViewerEvents() {
    updateModeButtons();

    els.sqlErdBtn?.addEventListener("click", () => {
        if (state.activeView?.kind === "sql" && state.activeView.id) {
            void openErdView(state.activeView.id);
        }
    });
    els.refreshErdBtn?.addEventListener("click", () => {
        void refreshActiveErdView({ preserveView: true });
    });
    els.openErdSqlBtn?.addEventListener("click", () => {
        const dbId = state.activeView?.kind === "erd" ? state.activeView.id : erdState.datasourceId;
        if (dbId) {
            void appActions.openSqlSessionPanel?.(dbId);
        }
    });
    els.exportErdPdfBtn?.addEventListener("click", () => void downloadErdExport("pdf"));
    els.exportErdDocxBtn?.addEventListener("click", () => void downloadErdExport("docx"));
    els.exportErdDocBtn?.addEventListener("click", () => void downloadErdExport("doc"));
    els.exportErdHtmlBtn?.addEventListener("click", () => void downloadErdExport("html"));

    els.erdModeDetailedBtn?.addEventListener("click", () => setErdMode("detailed"));
    els.erdModeOverviewBtn?.addEventListener("click", () => setErdMode("overview"));
    els.erdNewTableBtn?.addEventListener("click", () => {
        if (canEditErd()) openErdCreateTable(erdState.datasourceId);
    });
    els.erdAddFkBtn?.addEventListener("click", () => {
        if (canEditErd()) {
            openErdFkModal({
                datasourceId: erdState.datasourceId,
                model: erdState.model,
                fromTable: erdState.selectedEntity
            });
        }
    });
    els.erdConnectFkBtn?.addEventListener("click", () => setErdConnectMode(!erdState.connectMode));
    els.erdMigrationsBtn?.addEventListener("click", () => {
        if (erdState.datasourceId) {
            appActions.openMigrationsModalForDatasource?.(erdState.datasourceId, { readOnly: !canEditErd() });
        }
    });

    els.erdZoomInBtn?.addEventListener("click", () => setErdZoom(erdState.zoom * ZOOM_STEP));
    els.erdZoomOutBtn?.addEventListener("click", () => setErdZoom(erdState.zoom / ZOOM_STEP));
    els.erdZoomLabel?.addEventListener("click", () => {
        const host = els.erdCanvasHost;
        if (!host) {
            setErdZoom(1);
            return;
        }
        erdState.zoom = 1;
        erdState.panX = 24;
        erdState.panY = 24;
        applyTransform();
    });
    els.erdZoomFitBtn?.addEventListener("click", () => fitErdToViewport());
    els.erdResetLayoutBtn?.addEventListener("click", () => {
        delete erdState.customPositionsByDbMode[posStorageKey(erdState.datasourceId, erdState.mode)];
        if (erdState.model) {
            buildActiveLayoutFromModel();
            renderCurrentErdDiagram({ preserveTransform: false });
        }
    });

    els.erdDbSelect?.addEventListener("change", () => {
        const nextDb = els.erdDbSelect.value;
        if (nextDb && nextDb !== erdState.datasourceId) {
            void openErdView(nextDb);
        }
    });

    els.erdSearchInput?.addEventListener("input", () => {
        erdState.searchQuery = els.erdSearchInput.value || "";
        updateHighlights();
    });
    els.erdSearchInput?.addEventListener("keydown", (e) => {
        if (e.key === "Enter") {
            e.preventDefault();
            centerOnFirstSearchMatch();
        } else if (e.key === "Escape") {
            erdState.searchQuery = "";
            els.erdSearchInput.value = "";
            updateHighlights();
        }
    });

    const host = els.erdCanvasHost;
    if (host) {
        host.addEventListener("wheel", (e) => {
            if (state.activeView?.kind !== "erd" || !erdState.model) return;
            e.preventDefault();
            const rect = host.getBoundingClientRect();
            const ax = e.clientX - rect.left;
            const ay = e.clientY - rect.top;
            const factor = e.deltaY < 0 ? 1.12 : 1 / 1.12;
            setErdZoom(erdState.zoom * factor, ax, ay);
        }, { passive: false });

        host.addEventListener("pointerdown", (e) => {
            if (e.button !== 0 || state.activeView?.kind !== "erd") return;
            if (e.target?.closest?.("button, a, input, select, textarea, [data-erd-rel], [data-erd-label]")) return;
            if (erdState.pendingFkSource) {
                erdState.pendingFkSource = null;
                erdState.hoveredFkTarget = null;
                renderConnectPreviewWire(null, null);
                updateHighlights();
                return;
            }
            erdState.selectedEntity = null;
            erdState.selectedRelId = null;
            updateHighlights();
            erdState.drag = {
                type: "pan",
                pointerId: e.pointerId,
                startClientX: e.clientX,
                startClientY: e.clientY,
                startPanX: erdState.panX,
                startPanY: erdState.panY
            };
            host.classList.add("is-panning");
            host.setPointerCapture?.(e.pointerId);
        });

        host.addEventListener("pointermove", (e) => {
            const drag = erdState.drag;
            if (!drag) {
                if (erdState.connectMode && erdState.pendingFkSource && state.activeView?.kind === "erd") {
                    const worldPt = clientToErdWorld(e.clientX, e.clientY);
                    erdState.hoveredFkTarget = findErdTargetAtWorld(worldPt.x, worldPt.y);
                    renderConnectPreviewWire(
                        getEntityAnchorPoint(erdState.pendingFkSource.table, erdState.pendingFkSource.column),
                        worldPt
                    );
                    updateHighlights();
                }
                return;
            }
            const dx = e.clientX - drag.startClientX;
            const dy = e.clientY - drag.startClientY;
            if (drag.type === "fk-connect") {
                if (Math.hypot(dx, dy) > 4) {
                    drag.moved = true;
                    if (!drag.captured) {
                        drag.captured = true;
                        host.setPointerCapture?.(drag.pointerId);
                    }
                }
                const worldPt = clientToErdWorld(e.clientX, e.clientY);
                if (drag.moved) {
                    erdState.hoveredFkTarget = findErdTargetAtWorld(worldPt.x, worldPt.y);
                    renderConnectPreviewWire({ x: drag.startWorldX, y: drag.startWorldY }, worldPt);
                    updateHighlights();
                }
                return;
            }
            if (drag.type === "pan") {
                erdState.panX = drag.startPanX + dx;
                erdState.panY = drag.startPanY + dy;
                applyTransform();
            } else if (drag.type === "node") {
                if (Math.abs(dx) > 2 || Math.abs(dy) > 2) {
                    drag.moved = true;
                    if (!drag.captured) {
                        drag.captured = true;
                        host.setPointerCapture?.(drag.pointerId);
                    }
                }
                if (!drag.moved) return;
                const box = erdState.activeBoxes.get(drag.entityName);
                if (!box) return;
                box.x = Math.round((drag.startBoxX + dx / erdState.zoom) * 10) / 10;
                box.y = Math.round((drag.startBoxY + dy / erdState.zoom) * 10) / 10;
                const customMap = ensureCustomPositionsMap(erdState.datasourceId, erdState.mode);
                customMap[drag.entityName] = { x: box.x, y: box.y };
                const nodeEl = els.erdSvg?.querySelector(`[data-erd-entity="${CSS.escape(drag.entityName)}"]`);
                if (nodeEl) {
                    nodeEl.setAttribute("transform", `translate(${box.x.toFixed(1)},${box.y.toFixed(1)})`);
                }
                recomputeLiveEdgesAndBounds();
                const edgesLayer = els.erdSvg?.querySelector("#erd-edges-layer");
                const labelsLayer = els.erdSvg?.querySelector("#erd-labels-layer");
                if (edgesLayer && labelsLayer) {
                    renderEdgesIntoLayers(edgesLayer, labelsLayer);
                    updateHighlights();
                }
            }
        });

        const endDrag = (e) => {
            const drag = erdState.drag;
            if (!drag) return;
            erdState.drag = null;
            host.classList.remove("is-panning");
            if (drag.type === "fk-connect") {
                const worldPt = e && Number.isFinite(e.clientX)
                    ? clientToErdWorld(e.clientX, e.clientY)
                    : null;
                const target = (drag.moved && worldPt) ? findErdTargetAtWorld(worldPt.x, worldPt.y) : null;
                erdState.hoveredFkTarget = null;
                renderConnectPreviewWire(null, null);
                if (e?.type === "pointercancel") {
                    updateHighlights();
                    return;
                }
                if (drag.moved) {
                    if (target) {
                        openErdFkModal({
                            datasourceId: erdState.datasourceId,
                            model: erdState.model,
                            fromTable: drag.fromTable,
                            fromColumn: drag.fromColumn,
                            toTable: target.table,
                            toColumn: target.column
                        });
                    }
                } else if (drag.fromHandle) {
                    erdState.pendingFkSource = { table: drag.fromTable, column: null };
                    setErdConnectMode(true, { keepPending: true });
                    return;
                } else if (erdState.pendingFkSource) {
                    const src = erdState.pendingFkSource;
                    erdState.pendingFkSource = null;
                    openErdFkModal({
                        datasourceId: erdState.datasourceId,
                        model: erdState.model,
                        fromTable: src.table,
                        fromColumn: src.column,
                        toTable: drag.fromTable,
                        toColumn: drag.fromColumn
                    });
                } else {
                    const ent = findErdEntity(drag.fromTable);
                    if (ent && ent.canAlter !== false) {
                        erdState.pendingFkSource = { table: drag.fromTable, column: drag.fromColumn };
                    }
                }
                updateHighlights();
            }
        };
        host.addEventListener("pointerup", endDrag);
        host.addEventListener("pointercancel", endDrag);
    }

    document.addEventListener("keydown", (e) => {
        if (state.activeView?.kind !== "erd" || !erdState.model) return;
        if (isWorkspacePanelOpen()) return;
        const anyOverlayOpen = [
            els.erdFkModal, els.addColModal, els.authModal, els.connectionModal,
            els.textCellModal, els.viewParamsModal, els.fileBrowserModal
        ].some(m => m && !m.classList.contains("hidden"));
        if (anyOverlayOpen) return;
        const target = e.target;
        const tag = target && target.tagName ? target.tagName.toUpperCase() : "";
        if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || target?.isContentEditable) return;
        if (e.metaKey || e.ctrlKey || e.altKey) return;
        if (e.key === "Escape") {
            if (erdState.pendingFkSource) {
                e.preventDefault();
                erdState.pendingFkSource = null;
                erdState.hoveredFkTarget = null;
                renderConnectPreviewWire(null, null);
                updateHighlights();
            } else if (erdState.connectMode) {
                e.preventDefault();
                setErdConnectMode(false);
            } else if (erdState.selectedEntity || erdState.selectedRelId) {
                e.preventDefault();
                erdState.selectedEntity = null;
                erdState.selectedRelId = null;
                updateHighlights();
            }
        } else if (e.key.toLowerCase() === "c") {
            if (canEditErd() && getEditableTableEntities(erdState.model).length > 0) {
                e.preventDefault();
                setErdConnectMode(!erdState.connectMode);
            }
        } else if (e.key === "+" || e.key === "=") {
            e.preventDefault();
            setErdZoom(erdState.zoom * ZOOM_STEP);
        } else if (e.key === "-") {
            e.preventDefault();
            setErdZoom(erdState.zoom / ZOOM_STEP);
        } else if (e.key === "0") {
            e.preventDefault();
            erdState.zoom = 1;
            erdState.panX = 24;
            erdState.panY = 24;
            applyTransform();
        } else if (e.key.toLowerCase() === "f") {
            e.preventDefault();
            fitErdToViewport();
        }
    });
}
