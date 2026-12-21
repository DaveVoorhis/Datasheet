/**
 * Zloof-style Query-by-Example (QBE) Tabular Definition Editor
 * for Derived Datasources.
 */

import { createInlineFilterFieldBuilder } from "./shared/filter-expression-builder.js";

export class DerivedQbeEditor {
    constructor(opts) {
        this.rootEl = opts.rootEl;
        this.getDatasources = opts.getDatasources;
        this.fetchTables = opts.fetchTables;
        this.fetchColumns = opts.fetchColumns;
        this.fetchColumnMetas = opts.fetchColumnMetas || null;
        this.onChange = opts.onChange || (() => {});

        this.spec = {
            tables: [],
            computedColumns: [],
            conditionBox: [],
            distinct: false,
            limit: null
        };
        this.tableFieldMetas = new Map();
        this.nextTableSeq = 1;
    }

    async setSpec(qbeSpec) {
        const raw = qbeSpec || {};
        this.spec = {
            tables: (raw.tables || []).map((t, idx) => ({
                id: t.id || `t${idx + 1}`,
                alias: t.alias || sanitizeAlias(t.tableName || `t${idx + 1}`),
                datasourceId: t.datasourceId || "",
                tableName: t.tableName || "",
                columns: [...(t.columns || [])],
                outerJoin: Boolean(t.outerJoin),
                rows: (t.rows && t.rows.length > 0)
                    ? t.rows.map(r => ({ negated: Boolean(r.negated), cells: { ...(r.cells || {}) } }))
                    : [{ negated: false, cells: {} }]
            })),
            computedColumns: (raw.computedColumns || []).map(c => ({
                alias: c.alias || "",
                expression: c.expression || "",
                sort: c.sort || "",
                include: c.include !== false
            })),
            conditionBox: [...(raw.conditionBox || [])],
            distinct: Boolean(raw.distinct),
            limit: raw.limit || null
        };
        this.syncNextTableSeq();

        // Populate missing column lists and metadata from server schemas if needed
        for (const t of this.spec.tables) {
            if (t.columns.length === 0 && t.datasourceId && t.tableName) {
                t.columns = await this.fetchColumns(t.datasourceId, t.tableName);
            }
            if (this.fetchColumnMetas && t.datasourceId && t.tableName) {
                await this.loadTableFieldMetas(t.datasourceId, t.tableName);
            }
        }
        this.render();
    }

    async loadTableFieldMetas(datasourceId, tableName) {
        if (!this.fetchColumnMetas || !datasourceId || !tableName) return [];
        const key = `${datasourceId.toLowerCase()}::${tableName.toLowerCase()}`;
        if (this.tableFieldMetas.has(key)) return this.tableFieldMetas.get(key);
        try {
            const metas = await this.fetchColumnMetas(datasourceId, tableName);
            if (Array.isArray(metas) && metas.length > 0) {
                this.tableFieldMetas.set(key, metas);
                return metas;
            }
        } catch {
            // ignore schema metadata fetch errors
        }
        return [];
    }

    collectConditionBoxFields() {
        const out = [];
        const seen = new Set();
        const multiTable = this.spec.tables.length > 1;
        const getColType = (tbl, colName) => {
            const key = `${String(tbl.datasourceId || "").toLowerCase()}::${String(tbl.tableName || "").toLowerCase()}`;
            const metas = this.tableFieldMetas.get(key) || [];
            const found = metas.find(m => m.name.toLowerCase() === String(colName).toLowerCase());
            return found?.dataType || "STRING";
        };

        // 1. Active _var example elements from table cells
        for (const t of this.spec.tables) {
            for (const r of (t.rows || [])) {
                for (const [col, val] of Object.entries(r.cells || {})) {
                    const matches = String(val || "").match(/(?<![A-Za-z0-9_'])_[A-Za-z][A-Za-z0-9_]*/g);
                    if (!matches) continue;
                    const dt = getColType(t, col);
                    for (const v of matches) {
                        const vk = v.toLowerCase();
                        if (seen.has(vk)) continue;
                        seen.add(vk);
                        out.push({
                            name: v,
                            label: `${v} (${t.alias}.${col})`,
                            dataType: dt,
                            group: "QBE Variables",
                            sampleValues: []
                        });
                    }
                }
            }
        }

        // 2. Table columns
        for (const t of this.spec.tables) {
            for (const col of (t.columns || [])) {
                const ref = multiTable ? `${t.alias}.${col}` : col;
                const rk = ref.toLowerCase();
                if (seen.has(rk)) continue;
                seen.add(rk);
                out.push({
                    name: ref,
                    label: ref,
                    dataType: getColType(t, col),
                    group: "Table Columns",
                    sampleValues: []
                });
            }
        }
        return out;
    }

    getSpec() {
        return structuredClone(this.spec);
    }

    syncNextTableSeq() {
        let maxT = 0;
        for (const t of this.spec.tables) {
            const m = /^t(\d+)$/.exec(t.id);
            if (m) maxT = Math.max(maxT, Number(m[1]));
        }
        this.nextTableSeq = maxT + 1;
    }

    async addTableSkeleton(datasourceId, tableName) {
        if (!datasourceId || !tableName) return;
        const cols = await this.fetchColumns(datasourceId, tableName);
        if (this.fetchColumnMetas) {
            await this.loadTableFieldMetas(datasourceId, tableName);
        }
        const baseAlias = sanitizeAlias(tableName);
        let alias = baseAlias;
        let idx = 2;
        const existingAliases = new Set(this.spec.tables.map(t => t.alias.toLowerCase()));
        while (existingAliases.has(alias.toLowerCase())) {
            alias = `${baseAlias}_${idx++}`;
        }
        const initialCells = {};
        if (this.spec.tables.length === 0) {
            for (const c of cols) initialCells[c] = "P.";
        }
        this.spec.tables.push({
            id: `t${this.nextTableSeq++}`,
            alias,
            datasourceId,
            tableName,
            columns: cols,
            outerJoin: false,
            rows: [{ negated: false, cells: initialCells }]
        });
        this.render();
        this.onChange();
    }

    render() {
        if (!this.rootEl) return;
        this.rootEl.innerHTML = "";

        // 1. Top Controls Bar
        const bar = document.createElement("div");
        bar.className = "qbe-top-bar";

        const addGroup = document.createElement("div");
        addGroup.className = "qbe-add-group";

        const dsSel = document.createElement("select");
        dsSel.id = "qbe-add-ds";
        for (const s of this.getDatasources()) {
            const opt = document.createElement("option");
            opt.value = s.id;
            opt.textContent = s.label;
            dsSel.appendChild(opt);
        }
        const tblSel = document.createElement("select");
        tblSel.id = "qbe-add-table";

        const loadTbls = async () => {
            const tables = dsSel.value ? await this.fetchTables(dsSel.value) : [];
            tblSel.innerHTML = "";
            for (const t of tables) {
                const opt = document.createElement("option");
                opt.value = t;
                opt.textContent = t;
                tblSel.appendChild(opt);
            }
        };
        dsSel.addEventListener("change", () => void loadTbls());
        void loadTbls();

        const addBtn = document.createElement("button");
        addBtn.type = "button";
        addBtn.id = "qbe-add-table-btn";
        addBtn.className = "btn-mini";
        addBtn.textContent = "+ Add Table Skeleton";
        addBtn.addEventListener("click", () => void this.addTableSkeleton(dsSel.value, tblSel.value));

        addGroup.append(dsSel, tblSel, addBtn);

        const optsGroup = document.createElement("div");
        optsGroup.className = "qbe-opts-group";

        const distLbl = document.createElement("label");
        distLbl.className = "form-check";
        const distChk = document.createElement("input");
        distChk.type = "checkbox";
        distChk.id = "qbe-distinct";
        distChk.checked = this.spec.distinct;
        distChk.addEventListener("change", () => {
            this.spec.distinct = distChk.checked;
            this.onChange();
        });
        distLbl.append(distChk, Object.assign(document.createElement("span"), { textContent: "DISTINCT" }));

        const limLbl = document.createElement("label");
        limLbl.className = "qbe-limit-label";
        limLbl.innerHTML = `<span>LIMIT</span>`;
        const limIn = document.createElement("input");
        limIn.type = "number";
        limIn.id = "qbe-limit";
        limIn.min = "1";
        limIn.placeholder = "none";
        limIn.value = this.spec.limit || "";
        limIn.addEventListener("input", () => {
            this.spec.limit = limIn.value ? Number(limIn.value) : null;
            this.onChange();
        });
        limLbl.appendChild(limIn);

        optsGroup.append(distLbl, limLbl);
        bar.append(addGroup, optsGroup);
        this.rootEl.appendChild(bar);

        // 2. Join Variable Links Indicator
        const linksStrip = document.createElement("div");
        linksStrip.className = "qbe-links-strip";
        this.renderJoinLinks(linksStrip);
        this.rootEl.appendChild(linksStrip);

        // 3. Table Skeletons
        const skeletonsWrap = document.createElement("div");
        skeletonsWrap.className = "qbe-skeletons-wrap";
        if (this.spec.tables.length === 0) {
            skeletonsWrap.innerHTML = `<div class="form-hint" style="padding:12px;">No table skeletons yet — select a datasource and table above to add a QBE skeleton.</div>`;
        } else {
            this.spec.tables.forEach((tbl, tIdx) => {
                skeletonsWrap.appendChild(this.buildTableSkeletonCard(tbl, tIdx, linksStrip));
            });
        }
        this.rootEl.appendChild(skeletonsWrap);

        // 4. Computed Columns & Condition Box
        const bottomGrid = document.createElement("div");
        bottomGrid.className = "qbe-bottom-grid";
        bottomGrid.appendChild(this.buildComputedColsPanel());
        bottomGrid.appendChild(this.buildConditionBoxPanel());
        this.rootEl.appendChild(bottomGrid);

        // 5. QBE Syntax Reference Strip
        const legend = document.createElement("div");
        legend.className = "qbe-legend";
        legend.innerHTML = `<strong>QBE Syntax:</strong> <code>P.</code> project · <code>P.AO.</code> / <code>P.DO.</code> sort · <code>_var</code> join variable across tables · <code>&lt; 100</code>, <code>= 'Text'</code>, <code>LIKE '%x%'</code> filter · <code>P.SUM.</code> / <code>P.COUNT.</code> / <code>G.</code> aggregate · <code>P. AS alias</code> rename · <code>¬</code> negated row`;
        this.rootEl.appendChild(legend);
    }

    buildTableSkeletonCard(tbl, tIdx, linksStrip) {
        const card = document.createElement("div");
        card.className = "qbe-table-card";
        card.dataset.qbeTableId = tbl.id;
        card.dataset.qbeAlias = tbl.alias;

        const header = document.createElement("div");
        header.className = "qbe-table-header";

        const titleWrap = document.createElement("div");
        titleWrap.className = "qbe-table-title";
        const nameSpan = document.createElement("span");
        nameSpan.innerHTML = `<strong>${escapeHtml(tbl.datasourceId)} / ${escapeHtml(tbl.tableName)}</strong> <span class="form-hint">as</span>`;
        const aliasIn = document.createElement("input");
        aliasIn.type = "text";
        aliasIn.className = "qbe-alias-input";
        aliasIn.value = tbl.alias;
        aliasIn.title = "SQL table alias";
        aliasIn.addEventListener("input", () => {
            tbl.alias = aliasIn.value.trim() || tbl.alias;
            card.dataset.qbeAlias = tbl.alias;
            this.renderJoinLinks(linksStrip);
            this.onChange();
        });
        titleWrap.append(nameSpan, aliasIn);

        const actions = document.createElement("div");
        actions.className = "qbe-table-actions";

        if (tIdx > 0) {
            const outerLbl = document.createElement("label");
            outerLbl.className = "form-check";
            const outerChk = document.createElement("input");
            outerChk.type = "checkbox";
            outerChk.checked = Boolean(tbl.outerJoin);
            outerChk.addEventListener("change", () => {
                tbl.outerJoin = outerChk.checked;
                this.onChange();
            });
            outerLbl.append(outerChk, Object.assign(document.createElement("span"), { textContent: "LEFT JOIN" }));
            actions.appendChild(outerLbl);
        }

        const addRowBtn = document.createElement("button");
        addRowBtn.type = "button";
        addRowBtn.className = "btn-mini";
        addRowBtn.textContent = "+ Row";
        addRowBtn.addEventListener("click", () => {
            tbl.rows.push({ negated: false, cells: {} });
            this.render();
            this.onChange();
        });

        const addNegBtn = document.createElement("button");
        addNegBtn.type = "button";
        addNegBtn.className = "btn-mini";
        addNegBtn.title = "Add negated (NOT EXISTS) condition row";
        addNegBtn.textContent = "+ ¬ Row";
        addNegBtn.addEventListener("click", () => {
            tbl.rows.push({ negated: true, cells: {} });
            this.render();
            this.onChange();
        });

        const remBtn = document.createElement("button");
        remBtn.type = "button";
        remBtn.className = "btn-danger-mini";
        remBtn.textContent = "×";
        remBtn.title = "Remove table skeleton";
        remBtn.addEventListener("click", () => {
            this.spec.tables.splice(tIdx, 1);
            this.render();
            this.onChange();
        });

        actions.append(addRowBtn, addNegBtn, remBtn);
        header.append(titleWrap, actions);
        card.appendChild(header);

        // Grid table
        const scroll = document.createElement("div");
        scroll.className = "qbe-table-scroll";
        const table = document.createElement("table");
        table.className = "qbe-grid";

        const cols = tbl.columns.length > 0 ? tbl.columns : Object.keys(tbl.rows[0]?.cells || {});
        const thead = document.createElement("thead");
        const headRow = document.createElement("tr");

        const prefixTh = document.createElement("th");
        prefixTh.className = "qbe-prefix-col";
        prefixTh.textContent = tbl.alias;
        headRow.appendChild(prefixTh);

        for (const col of cols) {
            const th = document.createElement("th");
            const thInner = document.createElement("div");
            thInner.className = "qbe-col-head";
            const colName = document.createElement("span");
            colName.textContent = col;
            const pBtn = document.createElement("button");
            pBtn.type = "button";
            pBtn.className = "qbe-p-toggle";
            pBtn.title = `Toggle P. (project ${col}) in row 1`;
            pBtn.textContent = "P.";
            pBtn.addEventListener("click", () => {
                const row0 = tbl.rows[0] || (tbl.rows[0] = { negated: false, cells: {} });
                const cur = (row0.cells[col] || "").trim();
                if (/^P\./i.test(cur)) {
                    row0.cells[col] = cur.replace(/^P\.\s*/i, "");
                } else {
                    row0.cells[col] = cur ? `P. ${cur}` : "P.";
                }
                this.render();
                this.onChange();
            });
            thInner.append(colName, pBtn);
            th.appendChild(thInner);
            headRow.appendChild(th);
        }
        thead.appendChild(headRow);
        table.appendChild(thead);

        const tbody = document.createElement("tbody");
        tbl.rows.forEach((row, rIdx) => {
            const tr = document.createElement("tr");
            if (row.negated) tr.classList.add("qbe-row-negated");

            const prefixTd = document.createElement("td");
            prefixTd.className = "qbe-prefix-col";
            const negBtn = document.createElement("button");
            negBtn.type = "button";
            negBtn.className = `qbe-neg-btn${row.negated ? " active" : ""}`;
            negBtn.textContent = row.negated ? "¬" : String(rIdx + 1);
            negBtn.title = row.negated ? "Negated (NOT EXISTS) — click to make positive" : "Click to toggle ¬ (NOT EXISTS)";
            negBtn.addEventListener("click", () => {
                row.negated = !row.negated;
                this.render();
                this.onChange();
            });
            prefixTd.appendChild(negBtn);

            if (tbl.rows.length > 1) {
                const delRowBtn = document.createElement("button");
                delRowBtn.type = "button";
                delRowBtn.className = "qbe-del-row-btn";
                delRowBtn.textContent = "×";
                delRowBtn.title = "Remove row";
                delRowBtn.addEventListener("click", () => {
                    tbl.rows.splice(rIdx, 1);
                    this.render();
                    this.onChange();
                });
                prefixTd.appendChild(delRowBtn);
            }
            tr.appendChild(prefixTd);

            for (const col of cols) {
                const td = document.createElement("td");
                const input = document.createElement("input");
                input.type = "text";
                input.className = "qbe-cell-input";
                input.dataset.qbeTable = tbl.id;
                input.dataset.qbeRow = String(rIdx);
                input.dataset.qbeCol = col;
                input.value = row.cells[col] || "";
                input.placeholder = "P. / _var / < 100";
                this.applyCellStyleClasses(input, input.value);

                input.addEventListener("input", () => {
                    const v = input.value;
                    if (v.trim()) row.cells[col] = v;
                    else delete row.cells[col];
                    this.applyCellStyleClasses(input, v);
                    this.renderJoinLinks(linksStrip);
                    this.onChange();
                });
                td.appendChild(input);
                tr.appendChild(td);
            }
            tbody.appendChild(tr);
        });

        table.appendChild(tbody);
        scroll.appendChild(table);
        card.appendChild(scroll);
        return card;
    }

    applyCellStyleClasses(input, val) {
        const v = (val || "").trim();
        input.classList.toggle("has-project", /\bP\./i.test(v));
        input.classList.toggle("has-var", /(?<![A-Za-z0-9_'])_[A-Za-z][A-Za-z0-9_]*/.test(v));
    }

    renderJoinLinks(linksStrip) {
        if (!linksStrip) return;
        const occurrences = new Map();
        for (const t of this.spec.tables) {
            for (const r of t.rows) {
                for (const [col, val] of Object.entries(r.cells || {})) {
                    const matches = String(val || "").match(/(?<![A-Za-z0-9_'])_[A-Za-z][A-Za-z0-9_]*/g);
                    if (!matches) continue;
                    for (const v of matches) {
                        if (!occurrences.has(v)) occurrences.set(v, []);
                        const label = `${t.alias}.${col}`;
                        if (!occurrences.get(v).includes(label)) occurrences.get(v).push(label);
                    }
                }
            }
        }
        const joins = [...occurrences.entries()].filter(([, refs]) => refs.length > 1);
        if (joins.length === 0) {
            linksStrip.innerHTML = `<span class="form-hint">Example-element joins: use matching <code>_var</code> names (e.g. <code>_sku</code>) across two tables to link them.</span>`;
        } else {
            linksStrip.innerHTML = `<span class="form-hint">Active QBE Joins:</span> ${joins.map(([v, refs]) =>
                `<span class="qbe-join-pill"><code>${escapeHtml(v)}</code>: ${refs.map(escapeHtml).join(" = ")}</span>`
            ).join("")}`;
        }
    }

    buildComputedColsPanel() {
        const panel = document.createElement("div");
        panel.className = "subpanel";
        const head = document.createElement("div");
        head.className = "nav-section-header";
        head.innerHTML = `<span class="ds-section-label">Computed Output Expressions</span>`;
        const addBtn = document.createElement("button");
        addBtn.type = "button";
        addBtn.id = "qbe-add-computed-btn";
        addBtn.className = "btn-mini";
        addBtn.textContent = "+ Add Expression";
        addBtn.addEventListener("click", () => {
            this.spec.computedColumns.push({ alias: "", expression: "", sort: "", include: true });
            this.render();
            this.onChange();
        });
        head.appendChild(addBtn);
        panel.appendChild(head);

        const list = document.createElement("div");
        list.className = "columns-editor";
        this.spec.computedColumns.forEach((cc, idx) => {
            const row = document.createElement("div");
            row.className = "qbe-computed-row";

            const aliasIn = document.createElement("input");
            aliasIn.type = "text";
            aliasIn.placeholder = "alias";
            aliasIn.value = cc.alias || "";
            aliasIn.addEventListener("input", () => { cc.alias = aliasIn.value.trim(); this.onChange(); });

            const exprIn = document.createElement("input");
            exprIn.type = "text";
            exprIn.placeholder = "e.g. price * stock or COUNT(*)";
            exprIn.value = cc.expression || "";
            exprIn.addEventListener("input", () => { cc.expression = exprIn.value; this.onChange(); });

            const sortSel = document.createElement("select");
            sortSel.innerHTML = `<option value="">Sort: —</option><option value="ASC">AO (ASC)</option><option value="DESC">DO (DESC)</option>`;
            sortSel.value = cc.sort || "";
            sortSel.addEventListener("change", () => { cc.sort = sortSel.value || null; this.onChange(); });

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini";
            delBtn.textContent = "×";
            delBtn.addEventListener("click", () => {
                this.spec.computedColumns.splice(idx, 1);
                this.render();
                this.onChange();
            });
            row.append(aliasIn, exprIn, sortSel, delBtn);
            list.appendChild(row);
        });
        panel.appendChild(list);
        return panel;
    }

    buildConditionBoxPanel() {
        const panel = document.createElement("div");
        panel.className = "subpanel";
        const head = document.createElement("div");
        head.className = "nav-section-header";
        head.innerHTML = `<span class="ds-section-label">Condition Box (Cross-Column Predicates)</span>`;
        const addBtn = document.createElement("button");
        addBtn.type = "button";
        addBtn.id = "qbe-add-cond-btn";
        addBtn.className = "btn-mini";
        addBtn.textContent = "+ Add Condition";
        addBtn.addEventListener("click", () => {
            this.spec.conditionBox.push("");
            this.render();
            this.onChange();
        });
        head.appendChild(addBtn);
        panel.appendChild(head);

        const list = document.createElement("div");
        list.className = "columns-editor";
        const condFields = this.collectConditionBoxFields();
        this.spec.conditionBox.forEach((cond, idx) => {
            const item = document.createElement("div");
            item.className = "qbe-cond-item";

            const row = document.createElement("div");
            row.className = "qbe-cond-row";
            const condIn = document.createElement("input");
            condIn.type = "text";
            condIn.dataset.qbeCondIdx = String(idx);
            condIn.placeholder = "e.g. _price * _stock > 500";
            condIn.value = cond || "";
            condIn.addEventListener("input", () => {
                this.spec.conditionBox[idx] = condIn.value;
                this.onChange();
            });

            const toggleHost = document.createElement("div");
            toggleHost.dataset.qbeCondToggle = String(idx);

            const delBtn = document.createElement("button");
            delBtn.type = "button";
            delBtn.className = "btn-danger-mini";
            delBtn.textContent = "×";
            delBtn.addEventListener("click", () => {
                this.spec.conditionBox.splice(idx, 1);
                this.render();
                this.onChange();
            });
            row.append(condIn, toggleHost, delBtn);

            const builderHost = document.createElement("div");
            builderHost.className = "rpt-fb-panel rpt-fb-inline hidden";

            createInlineFilterFieldBuilder({
                idPrefix: `qbe-cond-${idx}`,
                toggleHostEl: toggleHost,
                builderHostEl: builderHost,
                dialect: "sql",
                fields: condFields,
                getValue: () => this.spec.conditionBox[idx] || "",
                setValue: (expr) => {
                    this.spec.conditionBox[idx] = expr;
                    condIn.value = expr;
                },
                setLiteralVisible: (vis) => condIn.classList.toggle("hidden", !vis),
                onChange: (expr) => {
                    this.spec.conditionBox[idx] = expr;
                    this.onChange();
                },
                focusLiteral: () => condIn.focus()
            });

            item.append(row, builderHost);
            list.appendChild(item);
        });
        panel.appendChild(list);
        return panel;
    }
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
