/**
 * Icons-on-strings Relational Algebra Graph Editor
 * for Derived Datasources.
 */

import { createInlineFilterFieldBuilder } from "./shared/filter-expression-builder.js";

export const GRAPH_OPERATORS = [
    {
        op: "RELATION",
        category: "Source",
        title: "Relation",
        glyph: "⊞",
        color: "#0ea5e9",
        inputs: [],
        hasOut: true,
        hint: "Base relation (table from any datasource)"
    },
    {
        op: "RESTRICT",
        category: "Unary",
        title: "Restrict (σ)",
        glyph: "σ",
        color: "#f59e0b",
        inputs: ["in"],
        hasOut: true,
        hint: "Filter rows with a WHERE selection predicate"
    },
    {
        op: "PROJECT",
        category: "Unary",
        title: "Project (π)",
        glyph: "π",
        color: "#6366f1",
        inputs: ["in"],
        hasOut: true,
        hint: "Attribute projection { cols } or { ALL BUT cols }"
    },
    {
        op: "RENAME",
        category: "Unary",
        title: "Rename (ρ)",
        glyph: "ρ",
        color: "#ec4899",
        inputs: ["in"],
        hasOut: true,
        hint: "Attribute rename RENAME { old AS new }"
    },
    {
        op: "EXTEND",
        category: "Unary",
        title: "Extend (+)",
        glyph: "+",
        color: "#10b981",
        inputs: ["in"],
        hasOut: true,
        hint: "EXTEND R : { attr := expr }"
    },
    {
        op: "SUMMARIZE",
        category: "Unary",
        title: "Summarize (Σ)",
        glyph: "Σ",
        color: "#8b5cf6",
        inputs: ["in"],
        hasOut: true,
        hint: "SUMMARIZE BY { cols } : { agg := fn(col) }"
    },
    {
        op: "JOIN",
        category: "Binary",
        title: "Join (⋈)",
        glyph: "⋈",
        color: "#14b8a6",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Natural, Inner, Left, or Cross Join"
    },
    {
        op: "MATCHING",
        category: "Binary",
        title: "Matching (⋉)",
        glyph: "⋉",
        color: "#06b6d4",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Semijoin: R1 MATCHING R2"
    },
    {
        op: "NOT_MATCHING",
        category: "Binary",
        title: "Not Matching (▷)",
        glyph: "▷",
        color: "#f97316",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Antisemijoin: R1 NOT MATCHING R2"
    },
    {
        op: "UNION",
        category: "Set",
        title: "Union (∪)",
        glyph: "∪",
        color: "#3b82f6",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Relational set union: R1 UNION R2"
    },
    {
        op: "INTERSECT",
        category: "Set",
        title: "Intersect (∩)",
        glyph: "∩",
        color: "#0284c7",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Relational intersection: R1 INTERSECT R2"
    },
    {
        op: "MINUS",
        category: "Set",
        title: "Minus (∖)",
        glyph: "∖",
        color: "#ef4444",
        inputs: ["left", "right"],
        hasOut: true,
        hint: "Relational difference: R1 MINUS R2"
    },
    {
        op: "ORDER",
        category: "Presentation",
        title: "Order (⇅)",
        glyph: "⇅",
        color: "#64748b",
        inputs: ["in"],
        hasOut: true,
        hint: "Ordered presentation ORDER(ASC/DESC) & LIMIT"
    }
];

const OP_META = Object.fromEntries(GRAPH_OPERATORS.map(o => [o.op, o]));
const NODE_WIDTH = 176;
const NODE_HEIGHT = 76;

export class DerivedGraphEditor {
    constructor(opts) {
        this.paletteEl = opts.paletteEl;
        this.canvasWrapEl = opts.canvasWrapEl;
        this.canvasEl = opts.canvasEl;
        this.wiresSvgEl = opts.wiresSvgEl;
        this.nodesLayerEl = opts.nodesLayerEl;
        this.inspectorEl = opts.inspectorEl;
        this.tutorialDEl = opts.tutorialDEl;
        this.autoLayoutBtn = opts.autoLayoutBtn;

        this.getDatasources = opts.getDatasources;
        this.fetchTables = opts.fetchTables;
        this.fetchColumns = opts.fetchColumns;
        this.fetchColumnMetas = opts.fetchColumnMetas || null;
        this.onChange = opts.onChange || (() => {});
        this.onPreviewNode = opts.onPreviewNode || (() => {});
        this.onSelectNode = opts.onSelectNode || (() => {});

        this.spec = { nodes: [], edges: [], outputNodeId: null };
        this.nodeSchemas = {};
        this.relationFieldMetas = new Map();
        this.selectedNodeId = null;
        this.selectedEdgeId = null;
        this.previewNodeId = null;
        this.nodePreviewMeta = {};
        this.pendingWireFrom = null;
        this.dragWire = null;
        this.dragNode = null;
        this.nextIdSeq = 1;

        this.renderPalette();
        this.bindCanvasEvents();
    }

    setSpec(graphSpec, nodeSchemas = {}, tutorialD = "") {
        const raw = graphSpec || { nodes: [], edges: [], outputNodeId: null };
        this.spec = {
            nodes: (raw.nodes || []).map(n => ({
                id: String(n.id),
                op: n.op,
                label: n.label || null,
                x: Number.isFinite(n.x) ? n.x : 40,
                y: Number.isFinite(n.y) ? n.y : 40,
                params: structuredClone(n.params || {})
            })),
            edges: (raw.edges || []).map(e => ({
                id: e.id || `${e.fromNodeId}:${e.fromPort || "out"}->${e.toNodeId}:${e.toPort || "in"}`,
                fromNodeId: String(e.fromNodeId),
                fromPort: e.fromPort || "out",
                toNodeId: String(e.toNodeId),
                toPort: e.toPort || "in"
            })),
            outputNodeId: raw.outputNodeId || null
        };
        this.nodeSchemas = nodeSchemas || {};
        this.syncNextIdSeq();
        if (this.selectedNodeId && !this.spec.nodes.some(n => n.id === this.selectedNodeId)) {
            this.selectedNodeId = null;
        }
        if (!this.selectedNodeId && this.spec.nodes.length > 0) {
            this.selectedNodeId = this.spec.outputNodeId || this.spec.nodes[this.spec.nodes.length - 1].id;
        }
        this.selectedEdgeId = null;
        this.previewNodeId = null;
        this.nodePreviewMeta = {};
        this.pendingWireFrom = null;
        this.setTutorialD(tutorialD);
        this.renderAll();
    }

    getNodeMeta(op) {
        return OP_META[op] || null;
    }

    setPreviewState(nodeId, meta = null) {
        this.previewNodeId = nodeId || null;
        if (nodeId && meta) {
            this.nodePreviewMeta[nodeId] = meta;
        }
        this.renderNodes();
    }

    markPreviewsStale() {
        for (const id of Object.keys(this.nodePreviewMeta)) {
            if (this.nodePreviewMeta[id]) {
                this.nodePreviewMeta[id] = { ...this.nodePreviewMeta[id], stale: true };
            }
        }
        this.renderNodes();
    }

    clearPreviews() {
        this.previewNodeId = null;
        this.nodePreviewMeta = {};
        this.renderNodes();
    }

    getSpec() {
        return structuredClone(this.spec);
    }

    setNodeSchemas(nodeSchemas = {}) {
        const next = nodeSchemas || {};
        if (JSON.stringify(this.nodeSchemas) === JSON.stringify(next)) {
            return;
        }
        this.nodeSchemas = next;
        if (this.inspectorEl && this.inspectorEl.contains(document.activeElement)) {
            this.syncInspectorSchemaSuggestions();
            return;
        }
        void this.renderInspector();
    }

    syncInspectorSchemaSuggestions() {
        const node = this.spec.nodes.find(n => n.id === this.selectedNodeId);
        if (!node || !this.inspectorEl) return;
        const body = this.inspectorEl.querySelector(".dgraph-insp-body");
        if (!body) return;
        const upstreamCols = this.getUpstreamColumns(node.id);
        const leftCols = this.getUpstreamColumns(node.id, "left");
        const rightCols = this.getUpstreamColumns(node.id, "right");

        if (node.op === "PROJECT") {
            const chipsWrap = body.querySelector(".dgraph-col-chips");
            const colsIn = body.querySelector('input[data-inspector-field="columns"]');
            if (chipsWrap && colsIn && !chipsWrap.contains(document.activeElement)) {
                this.renderInspectorColumnChips(chipsWrap, upstreamCols, node.params || {}, colsIn);
            }
        } else if (node.op === "RENAME") {
            this.syncDatalistInBody(body, `dg-cols-${node.id}`, upstreamCols,
                body.querySelectorAll('input[data-inspector-field="rename-from"]'));
        } else if (node.op === "JOIN" || node.op === "MATCHING" || node.op === "NOT_MATCHING") {
            this.syncDatalistInBody(body, `dg-l-${node.id}`, leftCols,
                body.querySelectorAll('input[data-inspector-field="join-left"]'));
            this.syncDatalistInBody(body, `dg-r-${node.id}`, rightCols,
                body.querySelectorAll('input[data-inspector-field="join-right"]'));
        } else if (node.op === "ORDER") {
            this.syncDatalistInBody(body, `dg-ord-${node.id}`, upstreamCols,
                body.querySelectorAll('input[data-inspector-field="order-column"]'));
        }
    }

    syncDatalistInBody(body, listId, options, inputs) {
        let dl = body.querySelector(`#${CSS.escape(listId)}`);
        if (!options || options.length === 0) {
            if (dl) dl.remove();
            inputs.forEach(inp => inp.removeAttribute("list"));
            return;
        }
        if (!dl) {
            dl = document.createElement("datalist");
            dl.id = listId;
            body.appendChild(dl);
        }
        dl.innerHTML = "";
        for (const o of options) {
            const opt = document.createElement("option");
            opt.value = o;
            dl.appendChild(opt);
        }
        inputs.forEach(inp => inp.setAttribute("list", listId));
    }

    setTutorialD(expr = "") {
        if (this.tutorialDEl) {
            this.tutorialDEl.textContent = expr || "—";
        }
    }

    syncNextIdSeq() {
        let maxN = 0;
        for (const n of this.spec.nodes) {
            const m = /^n(\d+)$/.exec(n.id);
            if (m) maxN = Math.max(maxN, Number(m[1]));
        }
        this.nextIdSeq = maxN + 1;
    }

    renderPalette() {
        if (!this.paletteEl) return;
        this.paletteEl.innerHTML = "";
        const groups = ["Source", "Unary", "Binary", "Set", "Presentation"];
        for (const cat of groups) {
            const ops = GRAPH_OPERATORS.filter(o => o.category === cat);
            const grp = document.createElement("div");
            grp.className = "dgraph-palette-group";
            const lbl = document.createElement("span");
            lbl.className = "dgraph-palette-cat";
            lbl.textContent = cat;
            grp.appendChild(lbl);
            for (const opDef of ops) {
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "dgraph-palette-btn";
                btn.dataset.graphAddOp = opDef.op;
                btn.title = opDef.hint;
                btn.innerHTML = `<span class="dgraph-op-badge" style="--op-color:${opDef.color}">${opDef.glyph}</span><span>${opDef.title}</span>`;
                btn.addEventListener("click", () => void this.addNode(opDef.op));
                grp.appendChild(btn);
            }
            this.paletteEl.appendChild(grp);
        }
    }

    async addNode(op) {
        const meta = OP_META[op];
        if (!meta) return;
        const id = `n${this.nextIdSeq++}`;
        const prevSelected = this.spec.nodes.find(n => n.id === this.selectedNodeId)
            || this.spec.nodes[this.spec.nodes.length - 1]
            || null;

        let x = 40;
        let y = 40 + (this.spec.nodes.length % 4) * 108;
        if (prevSelected) {
            x = Math.round(prevSelected.x + 220);
            y = Math.round(prevSelected.y);
            // Offset vertically if overlapping another node
            while (this.spec.nodes.some(n => Math.abs(n.x - x) < 80 && Math.abs(n.y - y) < 60)) {
                y += 108;
            }
        }

        const params = this.defaultParamsForOp(op);
        if (op === "RELATION") {
            const sources = this.getDatasources();
            if (sources.length > 0) {
                const firstDs = sources[0].id;
                const tables = await this.fetchTables(firstDs);
                const firstTbl = tables[0] || "";
                params.datasourceId = firstDs;
                params.tableName = firstTbl;
                params.alias = sanitizeAlias(firstTbl || "src");
            }
        }

        const node = { id, op, label: null, x, y, params };
        this.spec.nodes.push(node);

        // Auto-wire from selected upstream node if applicable
        if (prevSelected && meta.inputs.length > 0) {
            const targetPort = meta.inputs[0];
            this.connectNodes(prevSelected.id, "out", node.id, targetPort);
            // Make newly added downstream node the output if old output was prevSelected
            if (!this.spec.outputNodeId || this.spec.outputNodeId === prevSelected.id) {
                this.spec.outputNodeId = node.id;
            }
        } else if (!this.spec.outputNodeId) {
            this.spec.outputNodeId = node.id;
        }

        this.selectedNodeId = node.id;
        this.selectedEdgeId = null;
        this.renderAll();
        this.onChange();
    }

    defaultParamsForOp(op) {
        switch (op) {
            case "RELATION": return { datasourceId: "", tableName: "", alias: "src" };
            case "RESTRICT": return { predicate: "", conditions: [] };
            case "PROJECT": return { mode: "INCLUDE", columns: [], distinct: false };
            case "RENAME": return { renames: [] };
            case "EXTEND": return { extensions: [] };
            case "SUMMARIZE": return { groupBy: [], summaries: [], having: "" };
            case "JOIN": return { joinType: "INNER", conditions: [], conditionExpr: "" };
            case "MATCHING":
            case "NOT_MATCHING": return { conditions: [], conditionExpr: "" };
            case "UNION": return { distinct: true };
            case "ORDER": return { orderBy: [], limit: null, offset: null };
            default: return {};
        }
    }

    connectNodes(fromId, fromPort, toId, toPort) {
        if (fromId === toId) return;
        // Replace existing edge on the same target input port
        this.spec.edges = this.spec.edges.filter(
            e => !(e.toNodeId === toId && (e.toPort || "in") === (toPort || "in"))
        );
        const edgeId = `${fromId}:${fromPort || "out"}->${toId}:${toPort || "in"}`;
        this.spec.edges.push({
            id: edgeId,
            fromNodeId: fromId,
            fromPort: fromPort || "out",
            toNodeId: toId,
            toPort: toPort || "in"
        });
    }

    deleteNode(nodeId) {
        this.spec.nodes = this.spec.nodes.filter(n => n.id !== nodeId);
        this.spec.edges = this.spec.edges.filter(e => e.fromNodeId !== nodeId && e.toNodeId !== nodeId);
        delete this.nodePreviewMeta[nodeId];
        if (this.previewNodeId === nodeId) {
            this.previewNodeId = null;
        }
        if (this.spec.outputNodeId === nodeId) {
            this.spec.outputNodeId = this.spec.nodes.length > 0
                ? this.spec.nodes[this.spec.nodes.length - 1].id
                : null;
        }
        if (this.selectedNodeId === nodeId) {
            this.selectedNodeId = this.spec.nodes.length > 0 ? this.spec.nodes[0].id : null;
        }
        this.renderAll();
        this.onChange();
    }

    deleteEdge(edgeId) {
        this.spec.edges = this.spec.edges.filter(e => e.id !== edgeId);
        if (this.selectedEdgeId === edgeId) this.selectedEdgeId = null;
        this.renderAll();
        this.onChange();
    }

    autoLayout() {
        if (this.spec.nodes.length === 0) return;
        const inMap = new Map();
        for (const n of this.spec.nodes) inMap.set(n.id, []);
        for (const e of this.spec.edges) {
            if (inMap.has(e.toNodeId)) inMap.get(e.toNodeId).push(e.fromNodeId);
        }
        const memo = new Map();
        const visit = (id, stack = new Set()) => {
            if (memo.has(id)) return memo.get(id);
            if (stack.has(id)) return 0;
            stack.add(id);
            let maxP = -1;
            for (const p of (inMap.get(id) || [])) {
                maxP = Math.max(maxP, visit(p, stack));
            }
            stack.delete(id);
            const l = maxP + 1;
            memo.set(id, l);
            return l;
        };
        const byLayer = new Map();
        for (const n of this.spec.nodes) {
            const l = visit(n.id);
            if (!byLayer.has(l)) byLayer.set(l, []);
            byLayer.get(l).push(n);
        }
        for (const [l, group] of [...byLayer.entries()].sort((a, b) => a[0] - b[0])) {
            group.forEach((n, idx) => {
                n.x = 36 + l * 220;
                n.y = 36 + idx * 116;
            });
        }
        this.renderAll();
    }

    bindCanvasEvents() {
        if (this.autoLayoutBtn) {
            this.autoLayoutBtn.addEventListener("click", () => this.autoLayout());
        }
        if (!this.canvasEl) return;

        this.canvasEl.addEventListener("mousedown", (e) => {
            if (e.target === this.canvasEl || e.target === this.wiresSvgEl) {
                this.selectedEdgeId = null;
                this.pendingWireFrom = null;
                this.renderWires();
                this.renderNodes();
            }
        });

        let dragRafId = null;
        const flushDragFrame = () => {
            dragRafId = null;
            if (this.dragNode) {
                const el = this.nodesLayerEl.querySelector(`[data-node-id="${CSS.escape(this.dragNode.node.id)}"]`);
                if (el) {
                    el.style.left = `${this.dragNode.node.x}px`;
                    el.style.top = `${this.dragNode.node.y}px`;
                }
                this.updateCanvasSize();
                this.renderWires();
            } else if (this.dragWire) {
                this.renderWires();
            }
        };

        window.addEventListener("mousemove", (e) => {
            if (this.dragNode) {
                const rect = this.canvasEl.getBoundingClientRect();
                this.dragNode.node.x = Math.max(12, Math.round(e.clientX - rect.left - this.dragNode.offsetX));
                this.dragNode.node.y = Math.max(12, Math.round(e.clientY - rect.top - this.dragNode.offsetY));
                if (dragRafId === null) {
                    dragRafId = window.requestAnimationFrame(flushDragFrame);
                }
            } else if (this.dragWire) {
                const rect = this.canvasEl.getBoundingClientRect();
                this.dragWire.curX = e.clientX - rect.left;
                this.dragWire.curY = e.clientY - rect.top;
                if (dragRafId === null) {
                    dragRafId = window.requestAnimationFrame(flushDragFrame);
                }
            }
        });

        window.addEventListener("mouseup", (e) => {
            if (dragRafId !== null) {
                window.cancelAnimationFrame(dragRafId);
                dragRafId = null;
            }
            if (this.dragNode) {
                this.dragNode = null;
            }
            if (this.dragWire) {
                const targetPortEl = e.target?.closest?.(".dgraph-port-in");
                if (targetPortEl) {
                    const toNodeId = targetPortEl.dataset.nodeId;
                    const toPort = targetPortEl.dataset.portName;
                    if (toNodeId && toNodeId !== this.dragWire.fromNodeId) {
                        this.connectNodes(this.dragWire.fromNodeId, "out", toNodeId, toPort);
                        this.pendingWireFrom = null;
                        this.onChange();
                    }
                }
                this.dragWire = null;
                this.renderAll();
            }
        });
    }

    renderAll() {
        this.updateCanvasSize();
        this.renderNodes();
        this.renderWires();
        void this.renderInspector();
    }

    updateCanvasSize() {
        if (!this.canvasEl) return;
        let maxX = 680;
        let maxY = 360;
        for (const n of this.spec.nodes) {
            maxX = Math.max(maxX, (n.x || 0) + NODE_WIDTH + 60);
            maxY = Math.max(maxY, (n.y || 0) + NODE_HEIGHT + 60);
        }
        this.canvasEl.style.width = `${maxX}px`;
        this.canvasEl.style.height = `${maxY}px`;
        if (this.wiresSvgEl) {
            this.wiresSvgEl.setAttribute("width", String(maxX));
            this.wiresSvgEl.setAttribute("height", String(maxY));
        }
    }

    isNodeConfigured(node) {
        const inEdges = this.spec.edges.filter(e => e.toNodeId === node.id);
        const meta = OP_META[node.op];
        if (!meta) return false;
        if (node.op === "RELATION") {
            return Boolean(node.params?.datasourceId && node.params?.tableName);
        }
        return inEdges.length >= meta.inputs.length;
    }

    nodeSummaryText(node) {
        const p = node.params || {};
        switch (node.op) {
            case "RELATION":
                return p.tableName ? `${p.datasourceId || "?"} / ${p.tableName}` : "Pick table…";
            case "RESTRICT":
                return p.predicate || (p.conditions?.length ? `${p.conditions.length} condition(s)` : "No filter");
            case "PROJECT":
                return p.columns?.length
                    ? `${p.mode === "EXCLUDE" ? "ALL BUT " : ""}${p.columns.join(", ")}`
                    : (p.distinct ? "DISTINCT *" : "All columns");
            case "RENAME":
                return p.renames?.length
                    ? p.renames.map(r => `${r.from}→${r.to}`).join(", ")
                    : "No renames";
            case "EXTEND":
                return p.extensions?.length
                    ? p.extensions.map(x => `${x.alias} := ${x.expression}`).join(", ")
                    : "No extensions";
            case "SUMMARIZE": {
                const g = (p.groupBy || []).join(", ");
                const s = (p.summaries || []).map(x => `${x.func}(${x.column || "*"})`).join(", ");
                return s ? `${g ? `BY {${g}} : ` : ""}${s}` : "Configure summary";
            }
            case "JOIN":
                return `${p.joinType || "INNER"}${p.conditions?.length ? ` (${p.conditions.map(c => `${c.leftColumn}=${c.rightColumn}`).join(", ")})` : ""}`;
            case "MATCHING":
                return p.conditions?.length ? p.conditions.map(c => `${c.leftColumn}=${c.rightColumn}`).join(", ") : "Common attributes";
            case "NOT_MATCHING":
                return p.conditions?.length ? p.conditions.map(c => `${c.leftColumn}=${c.rightColumn}`).join(", ") : "Common attributes";
            case "UNION":
                return p.distinct === false ? "UNION ALL" : "Set UNION";
            case "INTERSECT":
                return "Set INTERSECT";
            case "MINUS":
                return "Set MINUS";
            case "ORDER": {
                const o = (p.orderBy || []).map(x => `${x.column} ${x.direction || "ASC"}`).join(", ");
                return [o, p.limit ? `LIMIT ${p.limit}` : ""].filter(Boolean).join(" · ") || "Configure sort";
            }
            default:
                return "";
        }
    }

    renderNodes() {
        if (!this.nodesLayerEl) return;
        this.nodesLayerEl.innerHTML = "";
        for (const node of this.spec.nodes) {
            const meta = OP_META[node.op] || { title: node.op, glyph: "?", color: "#64748b", inputs: [], hasOut: true };
            const el = document.createElement("div");
            el.className = "dgraph-node";
            if (node.id === this.selectedNodeId) el.classList.add("selected");
            if (node.id === this.spec.outputNodeId) el.classList.add("is-output");
            if (node.id === this.previewNodeId) el.classList.add("is-previewing");
            el.dataset.nodeId = node.id;
            el.dataset.nodeOp = node.op;
            el.style.left = `${node.x || 0}px`;
            el.style.top = `${node.y || 0}px`;
            el.style.setProperty("--op-color", meta.color);

            // Input ports
            meta.inputs.forEach((portName, idx) => {
                const port = document.createElement("button");
                port.type = "button";
                port.className = "dgraph-port dgraph-port-in";
                port.dataset.nodeId = node.id;
                port.dataset.portDir = "in";
                port.dataset.portName = String(portName);
                const pct = meta.inputs.length === 1 ? 50 : (idx === 0 ? 32 : 68);
                port.style.top = `${pct}%`;
                port.title = `Input port: ${portName}`;
                if (meta.inputs.length > 1) {
                    port.textContent = portName === "left" ? "L" : "R";
                }
                port.addEventListener("click", (ev) => {
                    ev.stopPropagation();
                    if (this.pendingWireFrom && this.pendingWireFrom !== node.id) {
                        this.connectNodes(this.pendingWireFrom, "out", node.id, portName);
                        this.pendingWireFrom = null;
                        this.renderAll();
                        this.onChange();
                    }
                });
                el.appendChild(port);
            });

            // Header + Icon + Preview + Body
            const configured = this.isNodeConfigured(node);
            const isPreviewing = this.previewNodeId === node.id;
            const header = document.createElement("div");
            header.className = "dgraph-node-header";
            header.innerHTML = `
                <span class="dgraph-node-glyph">${meta.glyph}</span>
                <span class="dgraph-node-title">${escapeHtml(node.label || meta.title)}</span>
                <button type="button" class="dgraph-node-preview-btn${isPreviewing ? " active" : ""}" data-node-preview="${escapeHtml(node.id)}" title="Preview query results at this node" aria-label="Preview results at ${escapeHtml(node.id)}">
                    <svg viewBox="0 0 16 16" width="12" height="12" fill="none" aria-hidden="true">
                        <path d="M1.5 8s2.4-4.2 6.5-4.2S14.5 8 14.5 8s-2.4 4.2-6.5 4.2S1.5 8 1.5 8Z" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round"/>
                        <circle cx="8" cy="8" r="1.8" stroke="currentColor" stroke-width="1.4"/>
                    </svg>
                </button>
                <span class="dgraph-node-status ${configured ? "ok" : "warn"}" title="${configured ? "Ready" : "Needs input or configuration"}"></span>
            `;
            const prevBtn = header.querySelector(".dgraph-node-preview-btn");
            prevBtn.addEventListener("mousedown", (ev) => ev.stopPropagation());
            prevBtn.addEventListener("click", (ev) => {
                ev.stopPropagation();
                this.selectedNodeId = node.id;
                this.selectedEdgeId = null;
                this.previewNodeId = node.id;
                this.renderNodes();
                this.renderWires();
                void this.renderInspector();
                this.onPreviewNode(node.id);
            });
            el.appendChild(header);

            const body = document.createElement("div");
            body.className = "dgraph-node-body";
            body.textContent = this.nodeSummaryText(node);
            el.appendChild(body);

            const previewMeta = this.nodePreviewMeta[node.id];
            if (previewMeta && Number.isFinite(previewMeta.rowCount)) {
                const countTag = document.createElement("span");
                countTag.className = `dgraph-count-pill${previewMeta.stale ? " stale" : ""}`;
                countTag.textContent = `${previewMeta.rowCount} row${previewMeta.rowCount === 1 ? "" : "s"}`;
                countTag.title = previewMeta.stale ? "Results may be outdated after edits — click eye to refresh" : "Last previewed row count at this node";
                el.appendChild(countTag);
            }

            if (node.id === this.spec.outputNodeId) {
                const outTag = document.createElement("span");
                outTag.className = "dgraph-output-pill";
                outTag.textContent = "OUT";
                el.appendChild(outTag);
            }

            // Output port
            if (meta.hasOut) {
                const outPort = document.createElement("button");
                outPort.type = "button";
                outPort.className = `dgraph-port dgraph-port-out${this.pendingWireFrom === node.id ? " active" : ""}`;
                outPort.dataset.nodeId = node.id;
                outPort.dataset.portDir = "out";
                outPort.dataset.portName = "out";
                outPort.title = "Drag or click to connect output to another node's input port";
                outPort.addEventListener("mousedown", (ev) => {
                    ev.stopPropagation();
                    const pos = this.getPortCoords(node.id, "out", "out");
                    this.dragWire = {
                        fromNodeId: node.id,
                        startX: pos.x,
                        startY: pos.y,
                        curX: pos.x + 20,
                        curY: pos.y
                    };
                });
                outPort.addEventListener("click", (ev) => {
                    ev.stopPropagation();
                    this.pendingWireFrom = this.pendingWireFrom === node.id ? null : node.id;
                    this.renderNodes();
                });
                el.appendChild(outPort);
            }

            el.addEventListener("mousedown", (ev) => {
                if (ev.target.closest(".dgraph-port") || ev.target.closest(".dgraph-node-preview-btn")) return;
                ev.stopPropagation();
                const changedSelection = this.selectedNodeId !== node.id;
                this.selectedNodeId = node.id;
                this.selectedEdgeId = null;
                const rect = this.canvasEl.getBoundingClientRect();
                this.dragNode = {
                    node,
                    offsetX: ev.clientX - rect.left - (node.x || 0),
                    offsetY: ev.clientY - rect.top - (node.y || 0)
                };
                this.renderNodes();
                this.renderWires();
                void this.renderInspector();
                if (changedSelection) {
                    this.onSelectNode(node);
                }
            });

            this.nodesLayerEl.appendChild(el);
        }
    }

    getPortCoords(nodeId, dir, portName) {
        const node = this.spec.nodes.find(n => n.id === nodeId);
        if (!node) return { x: 0, y: 0 };
        const x = (node.x || 0) + (dir === "out" ? NODE_WIDTH : 0);
        const meta = OP_META[node.op] || { inputs: [] };
        let pct = 0.5;
        if (dir === "in" && meta.inputs.length > 1) {
            pct = portName === "right" ? 0.68 : 0.32;
        }
        const y = (node.y || 0) + NODE_HEIGHT * pct;
        return { x, y };
    }

    renderWires() {
        if (!this.wiresSvgEl) return;
        this.wiresSvgEl.innerHTML = "";

        const makeBezier = (x1, y1, x2, y2) => {
            const dx = Math.max(48, Math.abs(x2 - x1) * 0.5);
            return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
        };

        for (const edge of this.spec.edges) {
            const p1 = this.getPortCoords(edge.fromNodeId, "out", edge.fromPort);
            const p2 = this.getPortCoords(edge.toNodeId, "in", edge.toPort);
            const d = makeBezier(p1.x, p1.y, p2.x, p2.y);

            const hit = document.createElementNS("http://www.w3.org/2000/svg", "path");
            hit.setAttribute("d", d);
            hit.setAttribute("class", "dgraph-wire-hit");
            hit.addEventListener("click", (ev) => {
                ev.stopPropagation();
                this.selectedEdgeId = edge.id;
                this.selectedNodeId = null;
                this.renderAll();
            });

            const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
            path.setAttribute("d", d);
            path.setAttribute("class", `dgraph-wire${this.selectedEdgeId === edge.id ? " selected" : ""}`);
            path.dataset.edgeId = edge.id;

            this.wiresSvgEl.appendChild(path);
            this.wiresSvgEl.appendChild(hit);

            if (this.selectedEdgeId === edge.id) {
                const mx = (p1.x + p2.x) / 2;
                const my = (p1.y + p2.y) / 2;
                const g = document.createElementNS("http://www.w3.org/2000/svg", "g");
                g.setAttribute("class", "dgraph-wire-delete");
                g.setAttribute("transform", `translate(${mx},${my})`);
                g.style.cursor = "pointer";
                g.innerHTML = `<circle r="10" fill="#ef4444" stroke="var(--dgraph-canvas-bg, #0f172a)" stroke-width="2"></circle><text text-anchor="middle" dy="4" fill="#fff" font-size="12" font-weight="bold">×</text>`;
                g.addEventListener("click", (ev) => {
                    ev.stopPropagation();
                    this.deleteEdge(edge.id);
                });
                this.wiresSvgEl.appendChild(g);
            }
        }

        if (this.dragWire) {
            const preview = document.createElementNS("http://www.w3.org/2000/svg", "path");
            preview.setAttribute("d", makeBezier(this.dragWire.startX, this.dragWire.startY, this.dragWire.curX, this.dragWire.curY));
            preview.setAttribute("class", "dgraph-wire preview");
            this.wiresSvgEl.appendChild(preview);
        }
    }

    getUpstreamColumns(nodeId, portName = null) {
        const inEdges = this.spec.edges.filter(e => e.toNodeId === nodeId);
        if (portName) {
            const e = inEdges.find(x => (x.toPort || "in") === portName);
            return e ? (this.nodeSchemas[e.fromNodeId] || []) : [];
        }
        if (inEdges.length === 0) return [];
        if (inEdges.length === 1) return this.nodeSchemas[inEdges[0].fromNodeId] || [];
        const merged = [];
        for (const e of inEdges) {
            for (const c of (this.nodeSchemas[e.fromNodeId] || [])) {
                if (!merged.includes(c)) merged.push(c);
            }
        }
        return merged;
    }

    async ensureUpstreamFieldMetas(nodeId, visited = new Set()) {
        if (!this.fetchColumnMetas || !nodeId || visited.has(nodeId)) return;
        visited.add(nodeId);
        const node = this.spec.nodes.find(n => n.id === nodeId);
        if (!node) return;
        if (node.op === "RELATION") {
            const ds = node.params?.datasourceId;
            const tbl = node.params?.tableName;
            if (ds && tbl) {
                const key = `${ds.toLowerCase()}::${tbl.toLowerCase()}`;
                if (!this.relationFieldMetas.has(key)) {
                    try {
                        const metas = await this.fetchColumnMetas(ds, tbl);
                        if (Array.isArray(metas) && metas.length > 0) {
                            this.relationFieldMetas.set(key, metas);
                        }
                    } catch {
                        // ignore schema fetch errors
                    }
                }
            }
            return;
        }
        const inEdges = this.spec.edges.filter(e => e.toNodeId === nodeId);
        for (const e of inEdges) {
            await this.ensureUpstreamFieldMetas(e.fromNodeId, visited);
        }
    }

    getUpstreamFieldMetas(nodeId, visited = new Set()) {
        const rawCols = this.getUpstreamColumns(nodeId);
        const typeMap = new Map();
        const collectTypes = (nid) => {
            if (!nid || visited.has(nid)) return;
            visited.add(nid);
            const node = this.spec.nodes.find(n => n.id === nid);
            if (!node) return;
            if (node.op === "RELATION") {
                const ds = node.params?.datasourceId;
                const tbl = node.params?.tableName;
                if (ds && tbl) {
                    const key = `${ds.toLowerCase()}::${tbl.toLowerCase()}`;
                    for (const m of (this.relationFieldMetas.get(key) || [])) {
                        typeMap.set(m.name.toLowerCase(), m);
                    }
                }
                return;
            }
            const inEdges = this.spec.edges.filter(e => e.toNodeId === nid);
            for (const e of inEdges) {
                collectTypes(e.fromNodeId);
            }
            if (node.op === "RENAME" && Array.isArray(node.params?.renames)) {
                for (const r of node.params.renames) {
                    if (r?.from && r?.to) {
                        const prev = typeMap.get(String(r.from).toLowerCase());
                        if (prev) typeMap.set(String(r.to).toLowerCase(), { ...prev, name: r.to, label: r.to });
                    }
                }
            }
        };
        collectTypes(nodeId);
        return rawCols.map(c => {
            const found = typeMap.get(String(c).toLowerCase());
            return found
                ? { name: c, label: c, dataType: found.dataType || "STRING", sampleValues: [] }
                : { name: c, label: c, dataType: "STRING", sampleValues: [] };
        });
    }

    async renderInspector() {
        if (!this.inspectorEl) return;
        const node = this.spec.nodes.find(n => n.id === this.selectedNodeId);
        if (!node) {
            this.inspectorEl.innerHTML = `<div class="form-hint" style="padding:10px;">Select a node on the canvas to configure its relational operator, or add nodes from the palette above.</div>`;
            return;
        }
        const meta = OP_META[node.op];
        const upstreamCols = this.getUpstreamColumns(node.id);
        const leftCols = this.getUpstreamColumns(node.id, "left");
        const rightCols = this.getUpstreamColumns(node.id, "right");

        this.inspectorEl.innerHTML = "";
        const head = document.createElement("div");
        head.className = "dgraph-insp-header";
        head.innerHTML = `
            <div>
                <span class="dgraph-op-badge" style="--op-color:${meta.color}">${meta.glyph}</span>
                <strong>${escapeHtml(meta.title)}</strong>
                <span class="form-hint">(${escapeHtml(node.id)})</span>
            </div>
            <div class="dgraph-insp-actions">
                <button type="button" class="btn-mini" data-insp-action="preview-node" title="Preview query results at this node">Preview</button>
                <button type="button" class="btn-mini" data-insp-action="set-output" ${this.spec.outputNodeId === node.id ? "disabled" : ""}>${this.spec.outputNodeId === node.id ? "Output Node" : "Set Output"}</button>
                <button type="button" class="btn-danger-mini" data-insp-action="delete-node">Delete</button>
            </div>
        `;
        head.querySelector('[data-insp-action="preview-node"]').addEventListener("click", () => {
            this.previewNodeId = node.id;
            this.renderNodes();
            this.onPreviewNode(node.id);
        });
        head.querySelector('[data-insp-action="set-output"]').addEventListener("click", () => {
            this.spec.outputNodeId = node.id;
            this.renderAll();
            this.onChange();
        });
        head.querySelector('[data-insp-action="delete-node"]').addEventListener("click", () => {
            this.deleteNode(node.id);
        });
        this.inspectorEl.appendChild(head);

        const body = document.createElement("div");
        body.className = "dgraph-insp-body";
        this.inspectorEl.appendChild(body);

        const p = node.params || (node.params = {});

        if (node.op === "RELATION") {
            const dsField = document.createElement("label");
            dsField.className = "form-field";
            dsField.innerHTML = `<span>Datasource</span>`;
            const dsSel = document.createElement("select");
            dsSel.dataset.inspectorField = "datasourceId";
            for (const s of this.getDatasources()) {
                const opt = document.createElement("option");
                opt.value = s.id;
                opt.textContent = s.label;
                dsSel.appendChild(opt);
            }
            if (p.datasourceId) dsSel.value = p.datasourceId;
            dsField.appendChild(dsSel);

            const tblField = document.createElement("label");
            tblField.className = "form-field";
            tblField.innerHTML = `<span>Table</span>`;
            const tblSel = document.createElement("select");
            tblSel.dataset.inspectorField = "tableName";
            tblField.appendChild(tblSel);

            const aliasField = document.createElement("label");
            aliasField.className = "form-field";
            aliasField.innerHTML = `<span>Alias</span>`;
            const aliasIn = document.createElement("input");
            aliasIn.type = "text";
            aliasIn.dataset.inspectorField = "alias";
            aliasIn.value = p.alias || "";
            aliasField.appendChild(aliasIn);

            const colsWrap = document.createElement("div");
            colsWrap.className = "dgraph-col-chips";

            const refreshTables = async (preferredTbl) => {
                const tables = await this.fetchTables(dsSel.value);
                tblSel.innerHTML = "";
                for (const t of tables) {
                    const opt = document.createElement("option");
                    opt.value = t;
                    opt.textContent = t;
                    tblSel.appendChild(opt);
                }
                if (preferredTbl && tables.includes(preferredTbl)) tblSel.value = preferredTbl;
                p.datasourceId = dsSel.value;
                p.tableName = tblSel.value || "";
                if (!p.alias || p._autoAlias === p.alias) {
                    const slug = sanitizeAlias(p.tableName || "src");
                    p.alias = slug;
                    p._autoAlias = slug;
                    aliasIn.value = slug;
                }
                await refreshCols();
            };

            const refreshCols = async () => {
                const cols = (p.datasourceId && p.tableName)
                    ? await this.fetchColumns(p.datasourceId, p.tableName)
                    : [];
                if (this.fetchColumnMetas && p.datasourceId && p.tableName) {
                    const key = `${p.datasourceId.toLowerCase()}::${p.tableName.toLowerCase()}`;
                    try {
                        const metas = await this.fetchColumnMetas(p.datasourceId, p.tableName);
                        if (Array.isArray(metas) && metas.length > 0) {
                            this.relationFieldMetas.set(key, metas);
                        }
                    } catch {
                        // ignore
                    }
                }
                this.nodeSchemas[node.id] = cols;
                colsWrap.innerHTML = cols.length
                    ? `<span class="form-hint">Attributes:</span> ${cols.map(c => `<span class="dgraph-chip">${escapeHtml(c)}</span>`).join("")}`
                    : "";
            };

            dsSel.addEventListener("change", async () => {
                await refreshTables(null);
                this.renderNodes();
                this.onChange();
            });
            tblSel.addEventListener("change", async () => {
                p.tableName = tblSel.value;
                if (!p.alias || p._autoAlias === p.alias) {
                    const slug = sanitizeAlias(p.tableName || "src");
                    p.alias = slug;
                    p._autoAlias = slug;
                    aliasIn.value = slug;
                }
                await refreshCols();
                this.renderNodes();
                this.onChange();
            });
            aliasIn.addEventListener("input", () => {
                p.alias = aliasIn.value.trim();
                this.renderNodes();
                this.onChange();
            });

            body.append(dsField, tblField, aliasField, colsWrap);
            await refreshTables(p.tableName);
        } else if (node.op === "RESTRICT") {
            const predField = document.createElement("div");
            predField.className = "form-field";
            const predHead = document.createElement("div");
            predHead.className = "fb-field-header";
            const predLbl = document.createElement("label");
            predLbl.htmlFor = `dg-restrict-pred-${node.id}`;
            predLbl.innerHTML = `Selection Predicate (<code>WHERE</code>)`;
            const toggleHost = document.createElement("div");
            predHead.append(predLbl, toggleHost);

            const predIn = document.createElement("input");
            predIn.id = `dg-restrict-pred-${node.id}`;
            predIn.type = "text";
            predIn.dataset.inspectorField = "predicate";
            predIn.placeholder = "e.g. stock < 100 AND category = 'Electronics'";
            predIn.value = p.predicate || "";
            predIn.addEventListener("input", () => {
                p.predicate = predIn.value;
                this.renderNodes();
                this.onChange();
            });

            const builderHost = document.createElement("div");
            builderHost.className = "rpt-fb-panel rpt-fb-inline hidden";

            predField.append(predHead, predIn, builderHost);
            body.appendChild(predField);

            const initialFields = this.getUpstreamFieldMetas(node.id);
            const predBuilder = createInlineFilterFieldBuilder({
                idPrefix: `dg-restrict-${node.id}`,
                toggleHostEl: toggleHost,
                builderHostEl: builderHost,
                dialect: "sql",
                fields: initialFields,
                getValue: () => p.predicate || "",
                setValue: (expr) => {
                    p.predicate = expr;
                    predIn.value = expr;
                },
                setLiteralVisible: (vis) => predIn.classList.toggle("hidden", !vis),
                onChange: () => {
                    this.renderNodes();
                    this.onChange();
                },
                focusLiteral: () => predIn.focus()
            });
            if (this.fetchColumnMetas) {
                void this.ensureUpstreamFieldMetas(node.id).then(() => {
                    if (builderHost.isConnected) {
                        predBuilder.setFields(this.getUpstreamFieldMetas(node.id));
                    }
                });
            }
        } else if (node.op === "PROJECT") {
            const modeField = document.createElement("label");
            modeField.className = "form-field";
            modeField.innerHTML = `<span>Projection Mode</span>`;
            const modeSel = document.createElement("select");
            modeSel.dataset.inspectorField = "mode";
            modeSel.innerHTML = `<option value="INCLUDE">INCLUDE { cols }</option><option value="EXCLUDE">ALL BUT { cols }</option>`;
            modeSel.value = p.mode || "INCLUDE";
            modeSel.addEventListener("change", () => {
                p.mode = modeSel.value;
                this.renderNodes();
                this.onChange();
            });
            modeField.appendChild(modeSel);

            const distLabel = document.createElement("label");
            distLabel.className = "form-check";
            const distChk = document.createElement("input");
            distChk.type = "checkbox";
            distChk.dataset.inspectorField = "distinct";
            distChk.checked = Boolean(p.distinct);
            distChk.addEventListener("change", () => {
                p.distinct = distChk.checked;
                this.renderNodes();
                this.onChange();
            });
            distLabel.append(distChk, Object.assign(document.createElement("span"), { textContent: "DISTINCT (eliminate duplicates)" }));

            const colsField = document.createElement("label");
            colsField.className = "form-field";
            colsField.innerHTML = `<span>Attributes (comma-separated)</span>`;
            const colsIn = document.createElement("input");
            colsIn.type = "text";
            colsIn.dataset.inspectorField = "columns";
            colsIn.placeholder = "id, sku, name, price, stock";
            colsIn.value = (p.columns || []).join(", ");
            colsIn.addEventListener("input", () => {
                p.columns = colsIn.value.split(",").map(s => s.trim()).filter(Boolean);
                this.renderNodes();
                this.renderInspectorColumnChips(chipsWrap, upstreamCols, p, colsIn);
                this.onChange();
            });
            colsField.appendChild(colsIn);

            const chipsWrap = document.createElement("div");
            chipsWrap.className = "dgraph-col-chips";
            this.renderInspectorColumnChips(chipsWrap, upstreamCols, p, colsIn);

            body.append(modeField, distLabel, colsField, chipsWrap);
        } else if (node.op === "RENAME") {
            p.renames = Array.isArray(p.renames) ? p.renames : [];
            const list = document.createElement("div");
            list.className = "columns-editor";
            const renderList = () => {
                list.innerHTML = "";
                p.renames.forEach((r, idx) => {
                    const row = document.createElement("div");
                    row.className = "dgraph-pair-row";
                    const fromIn = document.createElement("input");
                    fromIn.type = "text";
                    fromIn.dataset.inspectorField = "rename-from";
                    fromIn.placeholder = "old_col";
                    fromIn.value = r.from || "";
                    if (upstreamCols.length) fromIn.setAttribute("list", `dg-cols-${node.id}`);
                    fromIn.addEventListener("input", () => { r.from = fromIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const arrow = document.createElement("span");
                    arrow.textContent = "AS";
                    const toIn = document.createElement("input");
                    toIn.type = "text";
                    toIn.dataset.inspectorField = "rename-to";
                    toIn.placeholder = "new_col";
                    toIn.value = r.to || "";
                    toIn.addEventListener("input", () => { r.to = toIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const del = document.createElement("button");
                    del.type = "button";
                    del.className = "btn-danger-mini";
                    del.textContent = "×";
                    del.addEventListener("click", () => { p.renames.splice(idx, 1); renderList(); this.renderNodes(); this.onChange(); });
                    row.append(fromIn, arrow, toIn, del);
                    list.appendChild(row);
                });
            };
            const addBtn = document.createElement("button");
            addBtn.type = "button";
            addBtn.className = "btn-mini";
            addBtn.textContent = "+ Add Rename";
            addBtn.addEventListener("click", () => {
                p.renames.push({ from: upstreamCols[0] || "", to: "" });
                renderList();
            });
            renderList();
            body.append(list, addBtn);
            if (upstreamCols.length) body.appendChild(makeDatalist(`dg-cols-${node.id}`, upstreamCols));
        } else if (node.op === "EXTEND") {
            p.extensions = Array.isArray(p.extensions) ? p.extensions : [];
            const list = document.createElement("div");
            list.className = "columns-editor";
            const renderList = () => {
                list.innerHTML = "";
                p.extensions.forEach((ext, idx) => {
                    const row = document.createElement("div");
                    row.className = "dgraph-pair-row";
                    const aliasIn = document.createElement("input");
                    aliasIn.type = "text";
                    aliasIn.dataset.inspectorField = "extend-alias";
                    aliasIn.placeholder = "new_attr";
                    aliasIn.value = ext.alias || "";
                    aliasIn.addEventListener("input", () => { ext.alias = aliasIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const assign = document.createElement("span");
                    assign.textContent = ":=";
                    const exprIn = document.createElement("input");
                    exprIn.type = "text";
                    exprIn.dataset.inspectorField = "extend-expression";
                    exprIn.placeholder = "price * stock";
                    exprIn.value = ext.expression || "";
                    exprIn.addEventListener("input", () => { ext.expression = exprIn.value; this.renderNodes(); this.onChange(); });

                    const del = document.createElement("button");
                    del.type = "button";
                    del.className = "btn-danger-mini";
                    del.textContent = "×";
                    del.addEventListener("click", () => { p.extensions.splice(idx, 1); renderList(); this.renderNodes(); this.onChange(); });
                    row.append(aliasIn, assign, exprIn, del);
                    list.appendChild(row);
                });
            };
            const addBtn = document.createElement("button");
            addBtn.type = "button";
            addBtn.className = "btn-mini";
            addBtn.textContent = "+ Add Extension";
            addBtn.addEventListener("click", () => {
                p.extensions.push({ alias: "", expression: "" });
                renderList();
            });
            renderList();
            body.append(list, addBtn);
        } else if (node.op === "SUMMARIZE") {
            p.groupBy = Array.isArray(p.groupBy) ? p.groupBy : [];
            p.summaries = Array.isArray(p.summaries) ? p.summaries : [];

            const gbField = document.createElement("label");
            gbField.className = "form-field";
            gbField.innerHTML = `<span>Group By Attributes (comma-separated)</span>`;
            const gbIn = document.createElement("input");
            gbIn.type = "text";
            gbIn.dataset.inspectorField = "groupBy";
            gbIn.value = p.groupBy.join(", ");
            gbIn.addEventListener("input", () => {
                p.groupBy = gbIn.value.split(",").map(s => s.trim()).filter(Boolean);
                this.renderNodes();
                this.onChange();
            });
            gbField.appendChild(gbIn);

            const sumList = document.createElement("div");
            sumList.className = "columns-editor";
            const renderSums = () => {
                sumList.innerHTML = "";
                p.summaries.forEach((s, idx) => {
                    const row = document.createElement("div");
                    row.className = "dgraph-sum-row";
                    const aliasIn = document.createElement("input");
                    aliasIn.type = "text";
                    aliasIn.placeholder = "alias";
                    aliasIn.value = s.alias || "";
                    aliasIn.addEventListener("input", () => { s.alias = aliasIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const fnSel = makeSelect(["COUNT", "COUNT_DISTINCT", "SUM", "AVG", "MIN", "MAX"], s.func || "COUNT");
                    fnSel.addEventListener("change", () => { s.func = fnSel.value; this.renderNodes(); this.onChange(); });

                    const colIn = document.createElement("input");
                    colIn.type = "text";
                    colIn.placeholder = "* or col";
                    colIn.value = s.column || "*";
                    colIn.addEventListener("input", () => { s.column = colIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const del = document.createElement("button");
                    del.type = "button";
                    del.className = "btn-danger-mini";
                    del.textContent = "×";
                    del.addEventListener("click", () => { p.summaries.splice(idx, 1); renderSums(); this.renderNodes(); this.onChange(); });
                    row.append(aliasIn, fnSel, colIn, del);
                    sumList.appendChild(row);
                });
            };
            const addSumBtn = document.createElement("button");
            addSumBtn.type = "button";
            addSumBtn.className = "btn-mini";
            addSumBtn.textContent = "+ Add Summary";
            addSumBtn.addEventListener("click", () => {
                p.summaries.push({ alias: "total_count", func: "COUNT", column: "*" });
                renderSums();
                this.renderNodes();
                this.onChange();
            });
            const collectHavingFields = () => {
                const out = [];
                const seen = new Set();
                for (const g of (p.groupBy || [])) {
                    const clean = String(g || "").trim();
                    if (!clean || seen.has(clean.toLowerCase())) continue;
                    seen.add(clean.toLowerCase());
                    out.push({ name: clean, label: clean, dataType: "STRING", group: "Group By Columns", sampleValues: [] });
                }
                for (const s of (p.summaries || [])) {
                    const alias = String(s?.alias || "").trim();
                    if (!alias || seen.has(alias.toLowerCase())) continue;
                    seen.add(alias.toLowerCase());
                    const fn = String(s?.func || "").toUpperCase();
                    const dt = (fn === "COUNT" || fn === "COUNT_DISTINCT") ? "INTEGER" : "DECIMAL";
                    out.push({ name: alias, label: alias, dataType: dt, group: "Summary Aliases", sampleValues: [] });
                }
                return out;
            };

            const havingField = document.createElement("div");
            havingField.className = "form-field";
            const havingHead = document.createElement("div");
            havingHead.className = "fb-field-header";
            const havingLbl = document.createElement("label");
            havingLbl.htmlFor = `dg-summarize-having-${node.id}`;
            havingLbl.innerHTML = `Having Filter (<code>HAVING</code>, optional)`;
            const havingToggleHost = document.createElement("div");
            havingHead.append(havingLbl, havingToggleHost);

            const havingIn = document.createElement("input");
            havingIn.id = `dg-summarize-having-${node.id}`;
            havingIn.type = "text";
            havingIn.dataset.inspectorField = "having";
            havingIn.placeholder = "e.g. COUNT(*) > 1";
            havingIn.value = p.having || "";
            havingIn.addEventListener("input", () => {
                p.having = havingIn.value;
                this.renderNodes();
                this.onChange();
            });

            const havingBuilderHost = document.createElement("div");
            havingBuilderHost.className = "rpt-fb-panel rpt-fb-inline hidden";
            havingField.append(havingHead, havingIn, havingBuilderHost);

            const havingBuilder = createInlineFilterFieldBuilder({
                idPrefix: `dg-having-${node.id}`,
                toggleHostEl: havingToggleHost,
                builderHostEl: havingBuilderHost,
                dialect: "sql",
                fields: collectHavingFields(),
                getValue: () => p.having || "",
                setValue: (expr) => {
                    p.having = expr;
                    havingIn.value = expr;
                },
                setLiteralVisible: (vis) => havingIn.classList.toggle("hidden", !vis),
                onChange: () => {
                    this.renderNodes();
                    this.onChange();
                },
                focusLiteral: () => havingIn.focus()
            });

            gbIn.addEventListener("input", () => {
                havingBuilder.setFields(collectHavingFields());
            });
            const origRenderSums = renderSums;
            const refreshHavingOnSummaryEdit = () => {
                havingBuilder.setFields(collectHavingFields());
            };
            sumList.addEventListener("input", refreshHavingOnSummaryEdit);
            sumList.addEventListener("change", refreshHavingOnSummaryEdit);
            sumList.addEventListener("click", () => window.setTimeout(refreshHavingOnSummaryEdit, 0));
            addSumBtn.addEventListener("click", () => window.setTimeout(refreshHavingOnSummaryEdit, 0));
            void origRenderSums;

            renderSums();
            body.append(gbField, sumList, addSumBtn, havingField);
        } else if (node.op === "JOIN" || node.op === "MATCHING" || node.op === "NOT_MATCHING") {
            if (node.op === "JOIN") {
                const jtField = document.createElement("label");
                jtField.className = "form-field";
                jtField.innerHTML = `<span>Join Kind</span>`;
                const jtSel = makeSelect(["NATURAL", "INNER", "LEFT", "CROSS"], p.joinType || "INNER");
                jtSel.dataset.inspectorField = "joinType";
                jtSel.addEventListener("change", () => {
                    p.joinType = jtSel.value;
                    this.renderNodes();
                    this.onChange();
                });
                jtField.appendChild(jtSel);
                body.appendChild(jtField);
            }
            p.conditions = Array.isArray(p.conditions) ? p.conditions : [];
            const condList = document.createElement("div");
            condList.className = "columns-editor";
            const renderConds = () => {
                condList.innerHTML = "";
                p.conditions.forEach((c, idx) => {
                    const row = document.createElement("div");
                    row.className = "dgraph-join-row";
                    const lIn = document.createElement("input");
                    lIn.type = "text";
                    lIn.dataset.inspectorField = "join-left";
                    lIn.placeholder = "left_col";
                    lIn.value = c.leftColumn || "";
                    if (leftCols.length) lIn.setAttribute("list", `dg-l-${node.id}`);
                    lIn.addEventListener("input", () => { c.leftColumn = lIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const opSel = makeSelect(["=", "!=", "<", "<=", ">", ">="], c.op || "=");
                    opSel.addEventListener("change", () => { c.op = opSel.value; this.renderNodes(); this.onChange(); });

                    const rIn = document.createElement("input");
                    rIn.type = "text";
                    rIn.dataset.inspectorField = "join-right";
                    rIn.placeholder = "right_col";
                    rIn.value = c.rightColumn || "";
                    if (rightCols.length) rIn.setAttribute("list", `dg-r-${node.id}`);
                    rIn.addEventListener("input", () => { c.rightColumn = rIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const del = document.createElement("button");
                    del.type = "button";
                    del.className = "btn-danger-mini";
                    del.textContent = "×";
                    del.addEventListener("click", () => { p.conditions.splice(idx, 1); renderConds(); this.renderNodes(); this.onChange(); });
                    row.append(lIn, opSel, rIn, del);
                    condList.appendChild(row);
                });
            };
            const addCondBtn = document.createElement("button");
            addCondBtn.type = "button";
            addCondBtn.className = "btn-mini";
            addCondBtn.textContent = "+ Add Join Condition";
            addCondBtn.addEventListener("click", () => {
                const common = leftCols.find(c => rightCols.some(rc => rc.toLowerCase() === c.toLowerCase()));
                p.conditions.push({ leftColumn: common || leftCols[0] || "", op: "=", rightColumn: common || rightCols[0] || "" });
                renderConds();
                this.renderNodes();
                this.onChange();
            });
            renderConds();
            body.append(condList, addCondBtn);
            if (leftCols.length) body.appendChild(makeDatalist(`dg-l-${node.id}`, leftCols));
            if (rightCols.length) body.appendChild(makeDatalist(`dg-r-${node.id}`, rightCols));
        } else if (node.op === "UNION") {
            const distLabel = document.createElement("label");
            distLabel.className = "form-check";
            const distChk = document.createElement("input");
            distChk.type = "checkbox";
            distChk.checked = p.distinct !== false;
            distChk.addEventListener("change", () => { p.distinct = distChk.checked; this.renderNodes(); this.onChange(); });
            distLabel.append(distChk, Object.assign(document.createElement("span"), { textContent: "Set UNION (deduplicate tuples)" }));
            body.appendChild(distLabel);
        } else if (node.op === "INTERSECT" || node.op === "MINUS") {
            const hint = document.createElement("div");
            hint.className = "form-hint";
            hint.textContent = node.op === "INTERSECT"
                ? "Connect Left (L) and Right (R) inputs with compatible attributes to compute R1 INTERSECT R2."
                : "Connect Left (L) and Right (R) inputs with compatible attributes to compute R1 MINUS R2 (SQL EXCEPT).";
            body.appendChild(hint);
        } else if (node.op === "ORDER") {
            p.orderBy = Array.isArray(p.orderBy) ? p.orderBy : [];
            const list = document.createElement("div");
            list.className = "columns-editor";
            const renderOrders = () => {
                list.innerHTML = "";
                p.orderBy.forEach((o, idx) => {
                    const row = document.createElement("div");
                    row.className = "dgraph-pair-row";
                    const colIn = document.createElement("input");
                    colIn.type = "text";
                    colIn.dataset.inspectorField = "order-column";
                    colIn.placeholder = "column";
                    colIn.value = o.column || "";
                    if (upstreamCols.length) colIn.setAttribute("list", `dg-ord-${node.id}`);
                    colIn.addEventListener("input", () => { o.column = colIn.value.trim(); this.renderNodes(); this.onChange(); });

                    const dirSel = makeSelect(["ASC", "DESC"], o.direction || "ASC");
                    dirSel.addEventListener("change", () => { o.direction = dirSel.value; this.renderNodes(); this.onChange(); });

                    const del = document.createElement("button");
                    del.type = "button";
                    del.className = "btn-danger-mini";
                    del.textContent = "×";
                    del.addEventListener("click", () => { p.orderBy.splice(idx, 1); renderOrders(); this.renderNodes(); this.onChange(); });
                    row.append(colIn, dirSel, del);
                    list.appendChild(row);
                });
            };
            const addOrdBtn = document.createElement("button");
            addOrdBtn.type = "button";
            addOrdBtn.className = "btn-mini";
            addOrdBtn.textContent = "+ Add Sort Column";
            addOrdBtn.addEventListener("click", () => {
                p.orderBy.push({ column: upstreamCols[0] || "", direction: "ASC" });
                renderOrders();
                this.renderNodes();
                this.onChange();
            });
            const limField = document.createElement("label");
            limField.className = "form-field";
            limField.innerHTML = `<span>Limit (optional)</span>`;
            const limIn = document.createElement("input");
            limIn.type = "number";
            limIn.min = "1";
            limIn.value = p.limit || "";
            limIn.addEventListener("input", () => {
                p.limit = limIn.value ? Number(limIn.value) : null;
                this.renderNodes();
                this.onChange();
            });
            limField.appendChild(limIn);
            renderOrders();
            body.append(list, addOrdBtn, limField);
            if (upstreamCols.length) body.appendChild(makeDatalist(`dg-ord-${node.id}`, upstreamCols));
        }
    }

    renderInspectorColumnChips(wrap, upstreamCols, params, colsIn) {
        if (!upstreamCols || upstreamCols.length === 0) {
            wrap.innerHTML = "";
            return;
        }
        const selected = new Set((params.columns || []).map(c => c.toLowerCase()));
        wrap.innerHTML = "";
        for (const col of upstreamCols) {
            const btn = document.createElement("button");
            btn.type = "button";
            btn.className = `table-chip${selected.has(col.toLowerCase()) ? " active" : ""}`;
            btn.textContent = col;
            btn.addEventListener("click", () => {
                const list = [...(params.columns || [])];
                const idx = list.findIndex(c => c.toLowerCase() === col.toLowerCase());
                if (idx >= 0) list.splice(idx, 1);
                else list.push(col);
                params.columns = list;
                colsIn.value = list.join(", ");
                this.renderInspectorColumnChips(wrap, upstreamCols, params, colsIn);
                this.renderNodes();
                this.onChange();
            });
            wrap.appendChild(btn);
        }
    }
}

function makeSelect(options, selected = null) {
    const sel = document.createElement("select");
    for (const val of options) {
        const opt = document.createElement("option");
        opt.value = val;
        opt.textContent = val;
        sel.appendChild(opt);
    }
    if (selected && options.includes(selected)) sel.value = selected;
    return sel;
}

function makeDatalist(id, options) {
    const dl = document.createElement("datalist");
    dl.id = id;
    for (const o of options) {
        const opt = document.createElement("option");
        opt.value = o;
        dl.appendChild(opt);
    }
    return dl;
}

function sanitizeAlias(raw) {
    const s = (raw || "src").toLowerCase().replace(/[^a-z0-9_]+/g, "_");
    return /^[a-z_]/.test(s) ? s : `t_${s}`;
}

function escapeHtml(s) {
    return String(s ?? "")
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;");
}
