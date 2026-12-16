const FORM_WIDGET_TYPES = [
    "LABEL",
    "TEXT_INPUT",
    "TEXT_AREA",
    "NUMBER_INPUT",
    "CHECKBOX",
    "TOGGLE",
    "SELECT",
    "RADIO_GROUP",
    "DATE_PICKER",
    "DATETIME_PICKER",
    "UUID_INPUT",
    "JSON_EDITOR",
    "FILE_INPUT",
    "BUTTON",
    "IMAGE",
    "DIVIDER",
    "CUSTOM"
];

const SIZE_UNITS = ["FR", "PX", "PERCENT", "AUTO"];

function setElementClass(el, className, active) {
    if (el) {
        el.classList.toggle(className, Boolean(active));
    }
}

function escapeHtmlLocal(str) {
    return String(str ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

function trackCssSize(track, isColumn) {
    if (!track) return isColumn ? "minmax(100px, 1fr)" : "auto";
    const unit = String(track.unit || (isColumn ? "FR" : "AUTO")).toUpperCase();
    const val = isColumn ? track.width : track.height;
    if (unit === "PX" && val != null) return `${Number(val)}px`;
    if (unit === "PERCENT" && val != null) return `${Number(val)}%`;
    if (unit === "FR" && val != null) return `minmax(60px, ${Number(val)}fr)`;
    return isColumn ? "minmax(80px, auto)" : "auto";
}

function defaultColumnTrack() {
    return { label: null, width: 1, unit: "FR", minWidth: null, maxWidth: null, resizable: true };
}

function defaultRowTrack() {
    return { label: null, height: null, unit: "AUTO", minHeight: null, maxHeight: null, resizable: true };
}

function cloneFormDef(form) {
    return JSON.parse(JSON.stringify(form));
}

function createBlankFormDraft() {
    return {
        id: "",
        title: "",
        description: null,
        datasourceId: null,
        tableName: null,
        readOnly: false,
        columns: [defaultColumnTrack(), defaultColumnTrack()],
        rows: [defaultRowTrack(), defaultRowTrack()],
        cells: [],
        properties: {}
    };
}

function resolveDatasourceApiPaths(dsId, tableName) {
    if (!dsId || !tableName) return null;
    const raw = String(dsId).trim();
    const lower = raw.toLowerCase();
    const tbl = encodeURIComponent(tableName);
    if (lower === "views") {
        return {
            schemaUrl: `/api/v1/views/${tbl}/schema`,
            rowsUrl: `/api/v1/views/${tbl}/rows`,
            insertUrl: `/api/v1/views/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/views/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("rest:")) {
        const id = encodeURIComponent(raw.slice(5));
        return {
            schemaUrl: `/api/v1/rest/${id}/resources/${tbl}/schema`,
            rowsUrl: `/api/v1/rest/${id}/resources/${tbl}/rows`,
            insertUrl: `/api/v1/rest/${id}/resources/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/rest/${id}/resources/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("ds:")) {
        const id = encodeURIComponent(raw.slice(3));
        return {
            schemaUrl: `/api/v1/ds/${id}/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/ds/${id}/tables/${tbl}/rows`,
            insertUrl: `/api/v1/ds/${id}/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/ds/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("prog:")) {
        const id = encodeURIComponent(raw.slice(5));
        return {
            schemaUrl: `/api/v1/programmatic/${id}/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/programmatic/${id}/tables/${tbl}/rows`,
            insertUrl: `/api/v1/programmatic/${id}/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/programmatic/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("file:")) {
        const id = encodeURIComponent(raw.slice(5));
        return {
            schemaUrl: `/api/v1/files/${id}/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/files/${id}/tables/${tbl}/rows`,
            insertUrl: `/api/v1/files/${id}/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/files/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower === "cell:system") {
        return {
            schemaUrl: `/api/v1/system/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/system/tables/${tbl}/rows`,
            insertUrl: `/api/v1/system/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/system/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower === "forms") {
        return {
            schemaUrl: `/api/v1/forms/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/forms/tables/${tbl}/rows`,
            insertUrl: `/api/v1/forms/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/forms/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    if (lower.startsWith("form:")) {
        const id = encodeURIComponent(raw.slice(5));
        return {
            schemaUrl: `/api/v1/forms/${id}/tables/${tbl}/schema`,
            rowsUrl: `/api/v1/forms/${id}/tables/${tbl}/rows`,
            insertUrl: `/api/v1/forms/${id}/tables/${tbl}/rows`,
            rowUrl: (pk) => `/api/v1/forms/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
        };
    }
    const id = encodeURIComponent(raw);
    return {
        schemaUrl: `/api/v1/datasources/${id}/tables/${tbl}/schema`,
        rowsUrl: `/api/v1/datasources/${id}/tables/${tbl}/rows`,
        insertUrl: `/api/v1/datasources/${id}/tables/${tbl}/rows`,
        rowUrl: (pk) => `/api/v1/datasources/${id}/tables/${tbl}/rows/${encodeURIComponent(pk)}`
    };
}

function getAllDatasourceEntries(cellInfo) {
    const out = [];
    if (!cellInfo) return out;
    for (const ds of cellInfo.datasources || []) {
        out.push({ id: ds.id, label: `${ds.id} (SQL)`, tables: ds.tables || [] });
    }
    for (const rs of cellInfo.restDatasources || []) {
        out.push({
            id: `rest:${rs.id}`,
            label: `rest:${rs.id} (REST)`,
            tables: (rs.resources || []).map(r => r.name)
        });
    }
    for (const ds of cellInfo.dsDatasources || []) {
        out.push({ id: `ds:${ds.id}`, label: `ds:${ds.id} (Linked)`, tables: ds.tables || [] });
    }
    for (const prog of cellInfo.programmaticDatasources || []) {
        out.push({ id: `prog:${prog.id}`, label: `prog:${prog.id} (Programmatic)`, tables: prog.tables || [] });
    }
    for (const f of cellInfo.fileDatasources || []) {
        out.push({ id: `file:${f.id}`, label: `file:${f.id} (${f.format || "File"})`, tables: f.tables || [] });
    }
    if ((cellInfo.derivedDatasources || []).length > 0) {
        out.push({
            id: "views",
            label: "views (Derived Views)",
            tables: (cellInfo.derivedDatasources || []).map(v => v.id)
        });
    }
    return out;
}

function widgetTypeForColumn(col) {
    const dt = String(col?.datasheetType || "STRING").toUpperCase();
    switch (dt) {
        case "TEXT": return "TEXT_AREA";
        case "INTEGER":
        case "DECIMAL": return "NUMBER_INPUT";
        case "BOOLEAN": return "CHECKBOX";
        case "DATE": return "DATE_PICKER";
        case "TIMESTAMP": return "DATETIME_PICKER";
        case "UUID": return "UUID_INPUT";
        case "JSON": return "JSON_EDITOR";
        case "BINARY": return "FILE_INPUT";
        default: return "TEXT_INPUT";
    }
}

function generateUuidV4() {
    if (window.crypto && typeof window.crypto.randomUUID === "function") {
        return window.crypto.randomUUID();
    }
    return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, ch => {
        const r = (Math.random() * 16) | 0;
        const v = ch === "x" ? r : (r & 0x3) | 0x8;
        return v.toString(16);
    });
}

export class FormsController {
    constructor(deps) {
        this.deps = deps;
        this.runtimeState = {
            form: null,
            schema: null,
            rows: [],
            recordIndex: 0,
            isNewRecord: false,
            values: {}
        };
        this.editorState = {
            editingId: null,
            mode: "VISUAL", // 'VISUAL' | 'JSON'
            draft: createBlankFormDraft(),
            selectedRow: 0,
            selectedCol: 0,
            boundColumns: []
        };
        this.wireEditorEvents();
    }

    getEls() {
        return this.deps.els;
    }

    // ==================== Runtime Form View ====================

    async renderRuntimeView(form) {
        const container = this.getEls().formRuntimeView;
        if (!container || !form) return;

        this.runtimeState.form = cloneFormDef(form);
        this.runtimeState.schema = null;
        this.runtimeState.rows = [];
        this.runtimeState.recordIndex = 0;
        this.runtimeState.isNewRecord = false;
        this.runtimeState.values = this.collectDefaultValues(form);

        if (form.datasourceId && form.tableName) {
            await this.loadBoundDatasourceRecords(form);
        }

        this.drawRuntimeDom();
    }

    async loadBoundDatasourceRecords(form) {
        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (!paths) return;
        const [schemaRes, rowsRes] = await Promise.all([
            this.deps.apiJson(paths.schemaUrl, { actionLabel: `Load schema ${form.datasourceId}/${form.tableName}`, isMutation: false }),
            this.deps.apiJson(`${paths.rowsUrl}?limit=200`, { actionLabel: `Load rows ${form.datasourceId}/${form.tableName}`, isMutation: false })
        ]);
        if (schemaRes.ok) {
            this.runtimeState.schema = schemaRes.data;
        }
        if (rowsRes.ok && Array.isArray(rowsRes.data?.rows)) {
            this.runtimeState.rows = rowsRes.data.rows;
            if (this.runtimeState.rows.length > 0) {
                this.runtimeState.recordIndex = 0;
                this.runtimeState.isNewRecord = false;
                this.runtimeState.values = { ...this.collectDefaultValues(form), ...this.runtimeState.rows[0] };
            } else {
                this.runtimeState.isNewRecord = true;
                this.runtimeState.values = this.collectDefaultValues(form);
            }
        }
    }

    collectDefaultValues(form) {
        const vals = {};
        for (const cell of form.cells || []) {
            if (cell.contentKind === "WIDGET" && cell.widget?.fieldName) {
                if (cell.widget.defaultValue !== undefined && cell.widget.defaultValue !== null) {
                    vals[cell.widget.fieldName] = cell.widget.defaultValue;
                }
            }
        }
        return vals;
    }

    drawRuntimeDom() {
        const container = this.getEls().formRuntimeView;
        const form = this.runtimeState.form;
        if (!container || !form) return;

        container.innerHTML = "";

        if (form.datasourceId && form.tableName) {
            container.appendChild(this.buildBoundRecordToolbar(form));
        }

        const card = document.createElement("div");
        card.className = "form-runtime-card";
        const grid = this.buildFormGridElement(form, {
            values: this.runtimeState.values,
            readOnly: Boolean(form.readOnly),
            allowTrackResize: true,
            visitedForms: new Set([String(form.id).toLowerCase()]),
            onFieldChange: (field, val) => {
                this.runtimeState.values[field] = val;
            },
            onAction: (action) => void this.handleFormAction(action)
        });
        card.appendChild(grid);
        container.appendChild(card);

        const statusEl = document.createElement("div");
        statusEl.id = "form-runtime-status";
        statusEl.className = "inline-status hidden";
        container.appendChild(statusEl);
    }

    buildBoundRecordToolbar(form) {
        const bar = document.createElement("div");
        bar.className = "form-runtime-toolbar";

        const navGroup = document.createElement("div");
        navGroup.className = "form-runtime-nav-group";

        const rows = this.runtimeState.rows;
        const idx = this.runtimeState.recordIndex;
        const isNew = this.runtimeState.isNewRecord;

        const prevBtn = document.createElement("button");
        prevBtn.type = "button";
        prevBtn.className = "btn-mini";
        prevBtn.textContent = "◀ Prev";
        prevBtn.disabled = isNew || idx <= 0;
        prevBtn.addEventListener("click", () => {
            if (this.runtimeState.recordIndex > 0) {
                this.runtimeState.recordIndex -= 1;
                this.runtimeState.isNewRecord = false;
                this.runtimeState.values = { ...this.collectDefaultValues(form), ...rows[this.runtimeState.recordIndex] };
                this.drawRuntimeDom();
            }
        });

        const indicator = document.createElement("span");
        indicator.className = "form-hint";
        indicator.textContent = isNew
            ? `New Record (${rows.length} existing)`
            : `Record ${idx + 1} of ${rows.length}`;

        const nextBtn = document.createElement("button");
        nextBtn.type = "button";
        nextBtn.className = "btn-mini";
        nextBtn.textContent = "Next ▶";
        nextBtn.disabled = isNew || idx >= rows.length - 1;
        nextBtn.addEventListener("click", () => {
            if (this.runtimeState.recordIndex < rows.length - 1) {
                this.runtimeState.recordIndex += 1;
                this.runtimeState.isNewRecord = false;
                this.runtimeState.values = { ...this.collectDefaultValues(form), ...rows[this.runtimeState.recordIndex] };
                this.drawRuntimeDom();
            }
        });

        navGroup.appendChild(prevBtn);
        navGroup.appendChild(indicator);
        navGroup.appendChild(nextBtn);

        if (rows.length > 0) {
            const pkCol = this.runtimeState.schema?.primaryKeyColumns?.[0] || Object.keys(rows[0])[0];
            const select = document.createElement("select");
            select.setAttribute("aria-label", "Select record");
            rows.forEach((r, i) => {
                const opt = document.createElement("option");
                opt.value = String(i);
                const labelVal = pkCol ? r[pkCol] : i + 1;
                opt.textContent = `#${i + 1}: ${labelVal ?? "(blank)"}`;
                if (!isNew && i === idx) opt.selected = true;
                select.appendChild(opt);
            });
            select.addEventListener("change", () => {
                const nextIdx = Number(select.value);
                if (!Number.isNaN(nextIdx) && rows[nextIdx]) {
                    this.runtimeState.recordIndex = nextIdx;
                    this.runtimeState.isNewRecord = false;
                    this.runtimeState.values = { ...this.collectDefaultValues(form), ...rows[nextIdx] };
                    this.drawRuntimeDom();
                }
            });
            navGroup.appendChild(select);
        }

        const actionsGroup = document.createElement("div");
        actionsGroup.className = "form-runtime-nav-group";

        const isWritable = !form.readOnly && this.isBoundSchemaWritable();

        const newBtn = document.createElement("button");
        newBtn.type = "button";
        newBtn.className = "btn-mini";
        newBtn.textContent = "+ New Record";
        newBtn.disabled = !isWritable;
        newBtn.addEventListener("click", () => void this.handleFormAction("NEW"));

        const saveBtn = document.createElement("button");
        saveBtn.type = "button";
        saveBtn.className = "btn btn-primary";
        saveBtn.textContent = isNew ? "Insert Record" : "Save Record";
        saveBtn.disabled = !isWritable;
        saveBtn.addEventListener("click", () => void this.handleFormAction("SUBMIT"));

        const resetBtn = document.createElement("button");
        resetBtn.type = "button";
        resetBtn.className = "btn-mini";
        resetBtn.textContent = "Reset";
        resetBtn.addEventListener("click", () => void this.handleFormAction("RESET"));

        const delBtn = document.createElement("button");
        delBtn.type = "button";
        delBtn.className = "btn-danger-mini";
        delBtn.textContent = "Delete";
        delBtn.disabled = !isWritable || isNew || rows.length === 0;
        delBtn.addEventListener("click", () => void this.handleFormAction("DELETE"));

        actionsGroup.appendChild(newBtn);
        actionsGroup.appendChild(resetBtn);
        actionsGroup.appendChild(delBtn);
        actionsGroup.appendChild(saveBtn);

        bar.appendChild(navGroup);
        bar.appendChild(actionsGroup);
        return bar;
    }

    isBoundSchemaWritable() {
        const schema = this.runtimeState.schema;
        if (!schema) return true;
        return Array.isArray(schema.columns) && schema.columns.some(c => c.editable);
    }

    buildFormGridElement(form, ctx) {
        const gridEl = document.createElement("div");
        gridEl.className = "form-grid-surface";

        const cols = Array.isArray(form.columns) && form.columns.length > 0 ? form.columns : [defaultColumnTrack()];
        const rows = Array.isArray(form.rows) && form.rows.length > 0 ? form.rows : [defaultRowTrack()];

        gridEl.style.gridTemplateColumns = cols.map(c => trackCssSize(c, true)).join(" ");
        gridEl.style.gridTemplateRows = rows.map(r => trackCssSize(r, false)).join(" ");

        /** @type {Record<string, any>} */
        const formProps = form.properties || {};
        if (formProps["gapPx"] != null) {
            gridEl.style.gap = `${Number(formProps["gapPx"])}px`;
        }

        const occupied = new Map();
        for (const cell of form.cells || []) {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let r = cell.row; r < cell.row + rs; r++) {
                for (let c = cell.column; c < cell.column + cs; c++) {
                    occupied.set(`${r}:${c}`, cell);
                }
            }
        }

        for (let r = 0; r < rows.length; r++) {
            for (let c = 0; c < cols.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) {
                    continue;
                }
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));

                const cellEl = document.createElement("div");
                cellEl.className = "form-grid-cell";
                cellEl.style.gridRow = `${r + 1} / span ${rs}`;
                cellEl.style.gridColumn = `${c + 1} / span ${cs}`;
                cellEl.dataset.row = String(r);
                cellEl.dataset.col = String(c);

                if (cell.contentKind === "WIDGET" && cell.widget) {
                    cellEl.classList.add("is-widget");
                    cellEl.appendChild(this.renderWidgetControl(cell.widget, ctx));
                } else if (cell.contentKind === "SUBFORM" && cell.subform) {
                    cellEl.classList.add("is-subform");
                    cellEl.appendChild(this.renderSubformCell(cell.subform, ctx));
                } else {
                    cellEl.classList.add("is-empty");
                }

                if (ctx.allowTrackResize) {
                    const colTrack = cols[c + cs - 1];
                    if (r === 0 && c + cs - 1 < cols.length && colTrack && colTrack.resizable !== false) {
                        const colHandle = document.createElement("div");
                        colHandle.className = "form-track-col-resizer";
                        colHandle.title = `Drag to resize column ${c + cs - 1}`;
                        this.attachColumnResizer(colHandle, gridEl, form, c + cs - 1);
                        cellEl.appendChild(colHandle);
                    }
                    const rowTrack = rows[r + rs - 1];
                    if (c === 0 && r + rs - 1 < rows.length && rowTrack && rowTrack.resizable !== false) {
                        const rowHandle = document.createElement("div");
                        rowHandle.className = "form-track-row-resizer";
                        rowHandle.title = `Drag to resize row ${r + rs - 1}`;
                        this.attachRowResizer(rowHandle, gridEl, form, r + rs - 1);
                        cellEl.appendChild(rowHandle);
                    }
                }

                gridEl.appendChild(cellEl);
            }
        }
        return gridEl;
    }

    attachColumnResizer(handleEl, gridEl, form, colIdx) {
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const parentEl = handleEl.parentElement;
            if (!parentEl) return;
            const cellRect = parentEl.getBoundingClientRect();
            const startX = e.clientX;
            const startWidth = Math.max(40, cellRect.width);
            const track = form.columns[colIdx];
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientX - startX;
                let nextW = Math.max(40, Math.round(startWidth + delta));
                if (track.minWidth != null) nextW = Math.max(track.minWidth, nextW);
                if (track.maxWidth != null) nextW = Math.min(track.maxWidth, nextW);
                track.width = nextW;
                track.unit = "PX";
                gridEl.style.gridTemplateColumns = form.columns.map(c => trackCssSize(c, true)).join(" ");
            };

            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                void this.persistTrackResize(form);
            };

            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    attachRowResizer(handleEl, gridEl, form, rowIdx) {
        handleEl.addEventListener("mousedown", (e) => {
            e.preventDefault();
            e.stopPropagation();
            const parentEl = handleEl.parentElement;
            if (!parentEl) return;
            const cellRect = parentEl.getBoundingClientRect();
            const startY = e.clientY;
            const startHeight = Math.max(28, cellRect.height);
            const track = form.rows[rowIdx];
            handleEl.classList.add("is-resizing");

            const onMove = (moveEvt) => {
                const delta = moveEvt.clientY - startY;
                let nextH = Math.max(28, Math.round(startHeight + delta));
                if (track.minHeight != null) nextH = Math.max(track.minHeight, nextH);
                if (track.maxHeight != null) nextH = Math.min(track.maxHeight, nextH);
                track.height = nextH;
                track.unit = "PX";
                gridEl.style.gridTemplateRows = form.rows.map(r => trackCssSize(r, false)).join(" ");
            };

            const onUp = () => {
                document.removeEventListener("mousemove", onMove);
                document.removeEventListener("mouseup", onUp);
                handleEl.classList.remove("is-resizing");
                void this.persistTrackResize(form);
            };

            document.addEventListener("mousemove", onMove);
            document.addEventListener("mouseup", onUp);
        });
    }

    async persistTrackResize(form) {
        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(form.id)}`, {
            method: "PUT",
            body: JSON.stringify(form),
            actionLabel: `Resize tracks in form ${form.id}`,
            isMutation: true
        });
        if (res.ok) {
            await this.deps.loadCellInfo({ autoOpenDefault: false });
        }
    }

    /** @returns {HTMLElement} */
    renderWidgetControl(widget, ctx) {
        const wrap = document.createElement("div");
        wrap.className = "form-widget-wrap";
        if (widget.visible === false) {
            wrap.style.display = "none";
        }
        if (widget.tooltip) {
            wrap.title = widget.tooltip;
        }
        if (widget.alignment) {
            const hMap = { LEFT: "flex-start", CENTER: "center", RIGHT: "flex-end", STRETCH: "stretch" };
            wrap.style.alignItems = hMap[widget.alignment.horizontal] || "stretch";
        }

        const type = String(widget.type || "TEXT_INPUT").toUpperCase();
        const field = widget.fieldName;
        const currentVal = field ? ctx.values[field] : widget.defaultValue;
        const isReadOnly = Boolean(ctx.readOnly || widget.readOnly);
        const isDisabled = Boolean(widget.disabled);

        if (type === "LABEL") {
            const lbl = document.createElement("div");
            lbl.className = "form-widget-static-label";
            lbl.textContent = widget.properties?.text ?? widget.label ?? "";
            wrap.appendChild(lbl);
            return wrap;
        }
        if (type === "DIVIDER") {
            const hr = document.createElement("hr");
            hr.className = "form-widget-divider";
            wrap.appendChild(hr);
            return wrap;
        }
        if (type === "IMAGE") {
            if (widget.label) {
                wrap.appendChild(this.makeWidgetLabel(widget));
            }
            const img = document.createElement("img");
            img.className = "form-widget-image";
            img.src = widget.properties?.src || "";
            img.alt = widget.properties?.alt || widget.label || "Image";
            wrap.appendChild(img);
            return wrap;
        }
        /** @type {Record<string, any>} */
        const widgetProps = widget.properties || {};
        if (type === "BUTTON") {
            const btn = document.createElement("button");
            btn.type = "button";
            const variant = widgetProps["variant"];
            btn.className = variant === "danger"
                ? "btn btn-danger"
                : (variant === "secondary" ? "btn btn-secondary" : "btn btn-primary");
            btn.textContent = widget.label || widget.properties?.text || "Action";
            btn.disabled = isDisabled;
            btn.addEventListener("click", () => {
                ctx.onAction(widget.properties?.action || "SUBMIT");
            });
            wrap.appendChild(btn);
            return wrap;
        }
        if (type === "CHECKBOX" || type === "TOGGLE") {
            const row = document.createElement("label");
            row.className = "form-widget-check-row";
            const input = document.createElement("input");
            input.type = "checkbox";
            if (type === "TOGGLE") {
                input.className = "form-widget-toggle-switch";
            }
            input.checked = currentVal === true || String(currentVal).toLowerCase() === "true";
            input.disabled = isDisabled || isReadOnly;
            input.addEventListener("change", () => {
                if (field) ctx.onFieldChange(field, input.checked);
            });
            const span = document.createElement("span");
            span.textContent = widget.label || field || "";
            row.appendChild(input);
            row.appendChild(span);
            wrap.appendChild(row);
            return wrap;
        }

        if (widget.label || field) {
            wrap.appendChild(this.makeWidgetLabel(widget));
        }

        if (type === "TEXT_AREA") {
            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea";
            ta.rows = Number(widget.properties?.rows || 3);
            ta.value = currentVal == null ? "" : String(currentVal);
            if (widget.placeholder) ta.placeholder = widget.placeholder;
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.required = Boolean(widget.required);
            ta.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, ta.value);
            });
            wrap.appendChild(ta);
            return wrap;
        }

        if (type === "JSON_EDITOR") {
            const ta = document.createElement("textarea");
            ta.className = "form-widget-textarea is-json";
            ta.rows = Number(widget.properties?.rows || 4);
            ta.value = currentVal == null
                ? ""
                : (typeof currentVal === "string" ? currentVal : JSON.stringify(currentVal, null, 2));
            ta.placeholder = widget.placeholder || "{}";
            ta.readOnly = isReadOnly;
            ta.disabled = isDisabled;
            ta.addEventListener("input", () => {
                if (!field) return;
                const txt = ta.value.trim();
                if (!txt) {
                    ctx.onFieldChange(field, null);
                    return;
                }
                try {
                    ctx.onFieldChange(field, JSON.parse(txt));
                } catch {
                    ctx.onFieldChange(field, ta.value);
                }
            });
            wrap.appendChild(ta);
            return wrap;
        }

        if (type === "SELECT") {
            const sel = document.createElement("select");
            sel.className = "form-widget-select";
            sel.disabled = isDisabled || isReadOnly;
            sel.required = Boolean(widget.required);
            const blankOpt = document.createElement("option");
            blankOpt.value = "";
            blankOpt.textContent = widget.placeholder || "— Select —";
            sel.appendChild(blankOpt);
            for (const optDef of widget.options || []) {
                const opt = document.createElement("option");
                opt.value = optDef.value;
                opt.textContent = optDef.label || optDef.value;
                opt.disabled = Boolean(optDef.disabled);
                if (currentVal != null && String(currentVal) === String(optDef.value)) {
                    opt.selected = true;
                }
                sel.appendChild(opt);
            }
            sel.addEventListener("change", () => {
                if (field) ctx.onFieldChange(field, sel.value === "" ? null : sel.value);
            });
            wrap.appendChild(sel);
            return wrap;
        }

        if (type === "RADIO_GROUP") {
            const group = document.createElement("div");
            group.className = "form-widget-radio-group";
            const groupName = `radio-${widget.widgetId || field || Math.random().toString(36).slice(2)}`;
            for (const optDef of widget.options || []) {
                const item = document.createElement("label");
                item.className = "form-widget-radio-item";
                const radio = document.createElement("input");
                radio.type = "radio";
                radio.name = groupName;
                radio.value = optDef.value;
                radio.checked = currentVal != null && String(currentVal) === String(optDef.value);
                radio.disabled = isDisabled || isReadOnly || Boolean(optDef.disabled);
                radio.addEventListener("change", () => {
                    if (radio.checked && field) ctx.onFieldChange(field, optDef.value);
                });
                const lbl = document.createElement("span");
                lbl.textContent = optDef.label || optDef.value;
                item.appendChild(radio);
                item.appendChild(lbl);
                group.appendChild(item);
            }
            wrap.appendChild(group);
            return wrap;
        }

        if (type === "UUID_INPUT") {
            const row = document.createElement("div");
            row.className = "form-widget-uuid-row";
            const input = document.createElement("input");
            input.type = "text";
            input.className = "form-widget-input";
            input.value = currentVal == null ? "" : String(currentVal);
            input.placeholder = widget.placeholder || "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx";
            input.readOnly = isReadOnly;
            input.disabled = isDisabled;
            input.addEventListener("input", () => {
                if (field) ctx.onFieldChange(field, input.value);
            });
            row.appendChild(input);
            if (!isReadOnly && !isDisabled) {
                const genBtn = document.createElement("button");
                genBtn.type = "button";
                genBtn.className = "btn-mini";
                genBtn.textContent = "Gen";
                genBtn.title = "Generate UUID v4";
                genBtn.addEventListener("click", () => {
                    const uuid = generateUuidV4();
                    input.value = uuid;
                    if (field) ctx.onFieldChange(field, uuid);
                });
                row.appendChild(genBtn);
            }
            wrap.appendChild(row);
            return wrap;
        }

        if (type === "CUSTOM") {
            const box = document.createElement("div");
            box.className = "form-widget-custom-box";
            const title = document.createElement("span");
            title.className = "form-hint";
            title.textContent = `Custom widget: ${widgetProps["customWidgetType"] || "custom"}`;
            box.appendChild(title);
            if (field) {
                const input = document.createElement("input");
                input.type = "text";
                input.className = "form-widget-input";
                input.value = currentVal == null ? "" : String(currentVal);
                input.readOnly = isReadOnly;
                input.disabled = isDisabled;
                input.addEventListener("input", () => ctx.onFieldChange(field, input.value));
                box.appendChild(input);
            }
            wrap.appendChild(box);
            return wrap;
        }

        const input = document.createElement("input");
        input.className = "form-widget-input";
        if (type === "NUMBER_INPUT") {
            input.type = "number";
            if (widget.validation?.min != null) input.min = String(widget.validation.min);
            if (widget.validation?.max != null) input.max = String(widget.validation.max);
            if (widget.validation?.step != null) input.step = String(widget.validation.step);
        } else if (type === "DATE_PICKER") {
            input.type = "date";
        } else if (type === "DATETIME_PICKER") {
            input.type = "datetime-local";
        } else if (type === "FILE_INPUT") {
            input.type = "file";
            if (widget.properties?.accept) input.accept = String(widget.properties.accept);
        } else {
            input.type = widget.properties?.inputType || "text";
        }
        if (type !== "FILE_INPUT") {
            input.value = currentVal == null ? "" : String(currentVal);
        }
        if (widget.placeholder) input.placeholder = widget.placeholder;
        input.readOnly = isReadOnly;
        input.disabled = isDisabled;
        input.required = Boolean(widget.required);
        input.addEventListener("input", () => {
            if (!field) return;
            if (type === "NUMBER_INPUT") {
                ctx.onFieldChange(field, input.value === "" ? null : Number(input.value));
            } else if (type === "FILE_INPUT") {
                ctx.onFieldChange(field, input.files?.[0]?.name || null);
            } else {
                ctx.onFieldChange(field, input.value);
            }
        });
        wrap.appendChild(input);
        return wrap;
    }

    makeWidgetLabel(widget) {
        const lbl = document.createElement("label");
        lbl.className = "form-widget-label";
        lbl.textContent = widget.label || widget.fieldName || "";
        if (widget.required) {
            const star = document.createElement("span");
            star.className = "view-param-req-star";
            star.textContent = "*";
            lbl.appendChild(star);
        }
        return lbl;
    }

    renderSubformCell(subformRef, ctx) {
        const box = document.createElement("div");
        box.className = `form-subform-box${subformRef.scrollable !== false ? " is-scrollable" : ""}`;

        const forms = this.deps.getCellInfo()?.forms || [];
        const target = forms.find(f => String(f.id).toLowerCase() === String(subformRef.formId).toLowerCase());

        const header = document.createElement("div");
        header.className = "form-subform-header";
        header.innerHTML = `<span>${escapeHtmlLocal(subformRef.title || target?.title || subformRef.formId)}</span><span class="col-type">SUBFORM: ${escapeHtmlLocal(subformRef.formId)}</span>`;
        box.appendChild(header);

        if (!target) {
            const err = document.createElement("div");
            err.className = "form-hint";
            err.textContent = `Predefined form '${subformRef.formId}' not found.`;
            box.appendChild(err);
            return box;
        }

        const key = String(target.id).toLowerCase();
        if (ctx.visitedForms.has(key)) {
            const err = document.createElement("div");
            err.className = "form-hint";
            err.textContent = `Cyclic subform reference blocked: ${target.id}`;
            box.appendChild(err);
            return box;
        }

        const nextVisited = new Set(ctx.visitedForms);
        nextVisited.add(key);
        const childValues = this.collectDefaultValues(target);
        if (subformRef.fieldMappings) {
            for (const [parentField, childField] of Object.entries(subformRef.fieldMappings)) {
                if (ctx.values[parentField] !== undefined) {
                    childValues[childField] = ctx.values[parentField];
                }
            }
        }
        const subGrid = this.buildFormGridElement(target, {
            values: childValues,
            readOnly: Boolean(ctx.readOnly || subformRef.readOnly || target.readOnly),
            allowTrackResize: false,
            visitedForms: nextVisited,
            onFieldChange: (f, v) => {
                childValues[f] = v;
            },
            onAction: ctx.onAction
        });
        box.appendChild(subGrid);
        return box;
    }

    setRuntimeStatus(kind, msg) {
        const el = document.getElementById("form-runtime-status");
        if (!el) return;
        if (!msg) {
            el.classList.add("hidden");
            el.textContent = "";
            return;
        }
        el.className = `inline-status ${kind === "error" ? "error" : "ok"}`;
        el.textContent = msg;
        el.classList.remove("hidden");
    }

    validateRuntimeValues(form) {
        for (const cell of form.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget) continue;
            const w = cell.widget;
            if (!w.fieldName) continue;
            const val = this.runtimeState.values[w.fieldName];
            const label = w.label || w.fieldName;
            if (w.required && (val == null || String(val).trim() === "")) {
                return `Field '${label}' is required.`;
            }
            if (val != null && String(val) !== "" && w.validation) {
                const s = String(val);
                if (w.validation.minLength != null && s.length < w.validation.minLength) {
                    return w.validation.message || `'${label}' must be at least ${w.validation.minLength} characters.`;
                }
                if (w.validation.maxLength != null && s.length > w.validation.maxLength) {
                    return w.validation.message || `'${label}' must be at most ${w.validation.maxLength} characters.`;
                }
                if (w.validation.pattern) {
                    const re = new RegExp(w.validation.pattern);
                    if (!re.test(s)) {
                        return w.validation.message || `'${label}' does not match required pattern.`;
                    }
                }
            }
        }
        return null;
    }

    async handleFormAction(rawAction) {
        const action = String(rawAction || "SUBMIT").toUpperCase();
        const form = this.runtimeState.form;
        if (!form) return;

        if (action === "NEW") {
            this.runtimeState.isNewRecord = true;
            this.runtimeState.values = this.collectDefaultValues(form);
            this.drawRuntimeDom();
            return;
        }
        if (action === "RESET") {
            if (!this.runtimeState.isNewRecord && this.runtimeState.rows[this.runtimeState.recordIndex]) {
                this.runtimeState.values = {
                    ...this.collectDefaultValues(form),
                    ...this.runtimeState.rows[this.runtimeState.recordIndex]
                };
            } else {
                this.runtimeState.values = this.collectDefaultValues(form);
            }
            this.drawRuntimeDom();
            this.setRuntimeStatus("ok", "Form values reset.");
            return;
        }
        if (action === "REFRESH") {
            await this.renderRuntimeView(form);
            return;
        }

        const validationErr = this.validateRuntimeValues(form);
        if (validationErr && (action === "SUBMIT" || action === "SAVE")) {
            this.setRuntimeStatus("error", validationErr);
            return;
        }

        if (!form.datasourceId || !form.tableName) {
            this.setRuntimeStatus("ok", `Form '${form.title}' submitted (${JSON.stringify(this.runtimeState.values)})`);
            return;
        }

        const paths = resolveDatasourceApiPaths(form.datasourceId, form.tableName);
        if (!paths) return;

        if (action === "DELETE") {
            if (this.runtimeState.isNewRecord || this.runtimeState.rows.length === 0) return;
            const currentRow = this.runtimeState.rows[this.runtimeState.recordIndex];
            const pkCol = this.runtimeState.schema?.primaryKeyColumns?.[0];
            if (!pkCol || currentRow[pkCol] == null) {
                this.setRuntimeStatus("error", "Cannot delete: bound table has no primary key.");
                return;
            }
            const ok = window.confirm(`Delete record ${pkCol}=${currentRow[pkCol]} from ${form.datasourceId} / ${form.tableName}?`);
            if (!ok) return;
            const res = await this.deps.apiJson(paths.rowUrl(currentRow[pkCol]), {
                method: "DELETE",
                actionLabel: `Delete ${form.tableName} record`,
                isMutation: true
            });
            if (!res.ok) {
                this.setRuntimeStatus("error", this.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            await this.loadBoundDatasourceRecords(form);
            this.drawRuntimeDom();
            this.setRuntimeStatus("ok", "Record deleted.");
            return;
        }

        if (action === "SUBMIT" || action === "SAVE") {
            const payload = this.buildBoundWritePayload(form);
            let res;
            if (this.runtimeState.isNewRecord) {
                res = await this.deps.apiJson(paths.insertUrl, {
                    method: "POST",
                    body: JSON.stringify(payload),
                    actionLabel: `Insert ${form.tableName} record`,
                    isMutation: true
                });
            } else {
                const currentRow = this.runtimeState.rows[this.runtimeState.recordIndex] || {};
                const pkCol = this.runtimeState.schema?.primaryKeyColumns?.[0];
                if (!pkCol || currentRow[pkCol] == null) {
                    this.setRuntimeStatus("error", "Cannot update: bound table has no primary key.");
                    return;
                }
                res = await this.deps.apiJson(paths.rowUrl(currentRow[pkCol]), {
                    method: "PATCH",
                    body: JSON.stringify(payload),
                    actionLabel: `Update ${form.tableName} record`,
                    isMutation: true
                });
            }
            if (!res.ok) {
                this.setRuntimeStatus("error", res.data?.reason || this.deps.formatApiErrorMessage(res.data, res.status));
                return;
            }
            const savedIdx = this.runtimeState.isNewRecord ? this.runtimeState.rows.length : this.runtimeState.recordIndex;
            await this.loadBoundDatasourceRecords(form);
            if (this.runtimeState.rows.length > 0) {
                this.runtimeState.recordIndex = Math.min(savedIdx, this.runtimeState.rows.length - 1);
                this.runtimeState.isNewRecord = false;
                this.runtimeState.values = {
                    ...this.collectDefaultValues(form),
                    ...this.runtimeState.rows[this.runtimeState.recordIndex]
                };
            }
            this.drawRuntimeDom();
            this.setRuntimeStatus("ok", "Record saved.");
        }
    }

    buildBoundWritePayload(form) {
        const schema = this.runtimeState.schema;
        const payload = {};
        const editableSet = new Set(
            (schema?.columns || []).filter(c => c.editable).map(c => String(c.name).toLowerCase())
        );
        const pkSet = new Set((schema?.primaryKeyColumns || []).map(c => String(c).toLowerCase()));
        for (const cell of form.cells || []) {
            if (cell.contentKind !== "WIDGET" || !cell.widget?.fieldName) continue;
            const field = cell.widget.fieldName;
            const lower = field.toLowerCase();
            if (schema) {
                if (!this.runtimeState.isNewRecord && pkSet.has(lower)) continue;
                if (this.runtimeState.isNewRecord && pkSet.has(lower) && (this.runtimeState.values[field] == null || this.runtimeState.values[field] === "")) {
                    continue;
                }
                if (editableSet.size > 0 && !editableSet.has(lower) && !(this.runtimeState.isNewRecord && pkSet.has(lower))) {
                    continue;
                }
            }
            if (this.runtimeState.values[field] !== undefined) {
                payload[field] = this.runtimeState.values[field];
            }
        }
        return payload;
    }

    // ==================== Form Editor Panel ====================

    wireEditorEvents() {
        const e = this.getEls();
        if (!e.formEditorPanel) return;

        e.formEditorClose?.addEventListener("click", () => this.closeEditor());
        e.formEditorCancelBtn?.addEventListener("click", () => this.closeEditor());
        e.formEditorSubmitBtn?.addEventListener("click", () => void this.submitFormEditor());
        e.formEditorDeleteBtn?.addEventListener("click", () => void this.deleteEditingForm());
        e.formEditorRenameBtn?.addEventListener("click", () => void this.renameEditingForm());
        e.formEditorOpenDsBtn?.addEventListener("click", () => {
            if (this.editorState.editingId && this.deps.openFormDatasource) {
                this.closeEditor();
                void this.deps.openFormDatasource(this.editorState.editingId);
            }
        });

        e.formEditorModeVisualBtn?.addEventListener("click", () => this.switchEditorMode("VISUAL"));
        e.formEditorModeJsonBtn?.addEventListener("click", () => this.switchEditorMode("JSON"));

        e.formEditorDs?.addEventListener("change", () => {
            this.editorState.draft.datasourceId = e.formEditorDs.value || null;
            this.populateTableSelect(e.formEditorDs.value, null);
            this.editorState.draft.tableName = e.formEditorTable.value || null;
            void this.refreshBoundColumns();
        });
        e.formEditorTable?.addEventListener("change", () => {
            this.editorState.draft.tableName = e.formEditorTable.value || null;
            void this.refreshBoundColumns();
        });
        e.formEditorPopulateBtn?.addEventListener("click", () => void this.populateGridFromBoundTable());

        e.formEditorAddRowBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            this.editorState.draft.rows.push(defaultRowTrack());
            this.renderDesigner();
        });
        e.formEditorRemRowBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            const rows = this.editorState.draft.rows;
            if (rows.length <= 1) return;
            const lastIdx = rows.length - 1;
            const hasContent = (this.editorState.draft.cells || []).some(c =>
                c.contentKind !== "EMPTY" && (c.row + (c.rowSpan || 1) > lastIdx)
            );
            if (hasContent) {
                this.setEditorError(`Clear cells in row ${lastIdx} before removing it.`);
                return;
            }
            this.setEditorError(null);
            rows.pop();
            if (this.editorState.selectedRow >= rows.length) {
                this.editorState.selectedRow = rows.length - 1;
            }
            this.renderDesigner();
        });
        e.formEditorAddColBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            this.editorState.draft.columns.push(defaultColumnTrack());
            this.renderDesigner();
        });
        e.formEditorRemColBtn?.addEventListener("click", () => {
            this.syncDraftMetadataFromInputs();
            const cols = this.editorState.draft.columns;
            if (cols.length <= 1) return;
            const lastIdx = cols.length - 1;
            const hasContent = (this.editorState.draft.cells || []).some(c =>
                c.contentKind !== "EMPTY" && (c.column + (c.colSpan || 1) > lastIdx)
            );
            if (hasContent) {
                this.setEditorError(`Clear cells in column ${lastIdx} before removing it.`);
                return;
            }
            this.setEditorError(null);
            cols.pop();
            if (this.editorState.selectedCol >= cols.length) {
                this.editorState.selectedCol = cols.length - 1;
            }
            this.renderDesigner();
        });
    }

    openEditor(existingForm = null) {
        const e = this.getEls();
        if (!e.formEditorPanel) return;

        this.setEditorError(null);
        this.editorState.mode = "VISUAL";
        setElementClass(e.formEditorModeVisualBtn, "active", true);
        setElementClass(e.formEditorModeJsonBtn, "active", false);
        setElementClass(e.formEditorVisualPane, "hidden", false);
        setElementClass(e.formEditorJsonPane, "hidden", true);

        if (existingForm) {
            this.editorState.editingId = existingForm.id;
            this.editorState.draft = cloneFormDef(existingForm);
            e.formEditorTitle.textContent = `Edit Form: ${existingForm.id}`;
            e.formEditorId.value = existingForm.id;
            e.formEditorId.readOnly = true;
            setElementClass(e.formEditorRenameWrap, "hidden", false);
            e.formEditorRenameInput.value = existingForm.id;
            setElementClass(e.formEditorDeleteBtn, "hidden", false);
            setElementClass(e.formEditorOpenDsBtn, "hidden", false);
        } else {
            this.editorState.editingId = null;
            this.editorState.draft = createBlankFormDraft();
            e.formEditorTitle.textContent = "Create Form";
            e.formEditorId.value = "";
            e.formEditorId.readOnly = false;
            setElementClass(e.formEditorRenameWrap, "hidden", true);
            setElementClass(e.formEditorDeleteBtn, "hidden", true);
            setElementClass(e.formEditorOpenDsBtn, "hidden", true);
        }

        const d = this.editorState.draft;
        e.formEditorTitleInput.value = d.title || "";
        e.formEditorDesc.value = d.description || "";
        e.formEditorReadonly.checked = Boolean(d.readOnly);

        this.populateDatasourceSelect(d.datasourceId, d.tableName);
        this.editorState.selectedRow = 0;
        this.editorState.selectedCol = 0;
        void this.refreshBoundColumns();
        this.renderDesigner();
        this.deps.openWorkspacePanel(e.formEditorPanel);
    }

    closeEditor() {
        const e = this.getEls();
        if (e.formEditorPanel) {
            this.deps.closeWorkspacePanel(e.formEditorPanel);
        }
    }

    switchEditorMode(nextMode) {
        const e = this.getEls();
        this.setEditorError(null);
        if (nextMode === "JSON" && this.editorState.mode !== "JSON") {
            this.syncDraftMetadataFromInputs();
            e.formEditorJsonTextarea.value = JSON.stringify(this.editorState.draft, null, 2);
            this.editorState.mode = "JSON";
            setElementClass(e.formEditorModeVisualBtn, "active", false);
            setElementClass(e.formEditorModeJsonBtn, "active", true);
            setElementClass(e.formEditorVisualPane, "hidden", true);
            setElementClass(e.formEditorJsonPane, "hidden", false);
        } else if (nextMode === "VISUAL" && this.editorState.mode !== "VISUAL") {
            try {
                const parsed = JSON.parse(e.formEditorJsonTextarea.value || "{}");
                if (!Array.isArray(parsed.columns) || parsed.columns.length === 0) {
                    parsed.columns = [defaultColumnTrack()];
                }
                if (!Array.isArray(parsed.rows) || parsed.rows.length === 0) {
                    parsed.rows = [defaultRowTrack()];
                }
                if (!Array.isArray(parsed.cells)) {
                    parsed.cells = [];
                }
                this.editorState.draft = parsed;
                e.formEditorId.value = parsed.id || "";
                e.formEditorTitleInput.value = parsed.title || "";
                e.formEditorDesc.value = parsed.description || "";
                e.formEditorReadonly.checked = Boolean(parsed.readOnly);
                this.populateDatasourceSelect(parsed.datasourceId, parsed.tableName);
                this.editorState.selectedRow = 0;
                this.editorState.selectedCol = 0;
                this.renderDesigner();
            } catch (err) {
                this.setEditorError(`Invalid JSON: ${err.message}`);
                return;
            }
            this.editorState.mode = "VISUAL";
            setElementClass(e.formEditorModeVisualBtn, "active", true);
            setElementClass(e.formEditorModeJsonBtn, "active", false);
            setElementClass(e.formEditorVisualPane, "hidden", false);
            setElementClass(e.formEditorJsonPane, "hidden", true);
        }
    }

    populateDatasourceSelect(selectedDs, selectedTable) {
        const dsSel = this.getEls().formEditorDs;
        if (!dsSel) return;
        const entries = getAllDatasourceEntries(this.deps.getCellInfo());
        dsSel.innerHTML = `<option value="">— None (Unbound) —</option>`;
        for (const entry of entries) {
            const opt = document.createElement("option");
            opt.value = entry.id;
            opt.textContent = entry.label;
            if (selectedDs && selectedDs.toLowerCase() === entry.id.toLowerCase()) {
                opt.selected = true;
            }
            dsSel.appendChild(opt);
        }
        this.populateTableSelect(dsSel.value, selectedTable);
    }

    populateTableSelect(dsId, selectedTable) {
        const tblSel = this.getEls().formEditorTable;
        if (!tblSel) return;
        tblSel.innerHTML = `<option value="">— Select Table —</option>`;
        if (!dsId) return;
        const entry = getAllDatasourceEntries(this.deps.getCellInfo())
            .find(x => x.id.toLowerCase() === dsId.toLowerCase());
        for (const tbl of entry?.tables || []) {
            const opt = document.createElement("option");
            opt.value = tbl;
            opt.textContent = tbl;
            if (selectedTable && selectedTable.toLowerCase() === tbl.toLowerCase()) {
                opt.selected = true;
            }
            tblSel.appendChild(opt);
        }
    }

    async refreshBoundColumns() {
        const dsId = this.getEls().formEditorDs?.value;
        const tbl = this.getEls().formEditorTable?.value;
        if (!dsId || !tbl) {
            this.editorState.boundColumns = [];
            return;
        }
        const paths = resolveDatasourceApiPaths(dsId, tbl);
        if (!paths) return;
        const res = await this.deps.apiJson(paths.schemaUrl, { actionLabel: `Inspect ${dsId}/${tbl}`, isMutation: false });
        this.editorState.boundColumns = res.ok && Array.isArray(res.data?.columns) ? res.data.columns : [];
        if (this.editorState.mode === "VISUAL") {
            this.renderCellInspector();
        }
    }

    async populateGridFromBoundTable() {
        this.syncDraftMetadataFromInputs();
        const dsId = this.editorState.draft.datasourceId;
        const tbl = this.editorState.draft.tableName;
        if (!dsId || !tbl) {
            this.setEditorError("Select a Datasource and Table first.");
            return;
        }
        if (this.editorState.boundColumns.length === 0) {
            await this.refreshBoundColumns();
        }
        const cols = this.editorState.boundColumns;
        if (cols.length === 0) {
            this.setEditorError("Selected table has no columns.");
            return;
        }
        this.setEditorError(null);
        const draft = this.editorState.draft;
        if (!draft.id) {
            draft.id = `${tbl.toLowerCase()}-form`;
            this.getEls().formEditorId.value = draft.id;
        }
        if (!draft.title) {
            draft.title = `${tbl} Form`;
            this.getEls().formEditorTitleInput.value = draft.title;
        }
        draft.columns = [
            { label: "Field", width: 160, unit: "PX", minWidth: 100, maxWidth: 320, resizable: true },
            { label: "Value", width: 1, unit: "FR", minWidth: 160, maxWidth: null, resizable: true }
        ];
        draft.rows = [];
        draft.cells = [];

        cols.forEach((col, i) => {
            draft.rows.push(defaultRowTrack());
            draft.cells.push({
                row: i, column: 0, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: { type: "LABEL", label: col.name, properties: { text: col.name } }
            });
            const wt = widgetTypeForColumn(col);
            draft.cells.push({
                row: i, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
                widget: {
                    type: wt,
                    label: col.name,
                    fieldName: col.name,
                    required: !col.nullable && !col.primaryKey,
                    readOnly: Boolean(!col.editable),
                    properties: wt === "UUID_INPUT" ? { autoGenerate: Boolean(col.autoGenerated) } : {}
                }
            });
        });
        draft.rows.push(defaultRowTrack());
        draft.cells.push({
            row: cols.length, column: 1, rowSpan: 1, colSpan: 1, contentKind: "WIDGET",
            widget: { type: "BUTTON", label: "Save", properties: { action: "SUBMIT" } }
        });
        this.editorState.selectedRow = 0;
        this.editorState.selectedCol = 0;
        this.renderDesigner();
    }

    syncDraftMetadataFromInputs() {
        const e = this.getEls();
        const d = this.editorState.draft;
        d.id = (e.formEditorId.value || "").trim();
        d.title = (e.formEditorTitleInput.value || "").trim() || d.id;
        d.description = (e.formEditorDesc.value || "").trim() || null;
        d.datasourceId = (e.formEditorDs.value || "").trim() || null;
        d.tableName = (e.formEditorTable.value || "").trim() || null;
        d.readOnly = Boolean(e.formEditorReadonly.checked);
    }

    renderDesigner() {
        this.renderTrackControls();
        this.renderGridCanvas();
        this.renderCellInspector();
    }

    renderTrackControls() {
        const e = this.getEls();
        const d = this.editorState.draft;
        if (e.formEditorTracksCols) {
            e.formEditorTracksCols.innerHTML = "";
            d.columns.forEach((col, idx) => {
                e.formEditorTracksCols.appendChild(this.makeTrackChip("Col", idx, col, true));
            });
        }
        if (e.formEditorTracksRows) {
            e.formEditorTracksRows.innerHTML = "";
            d.rows.forEach((row, idx) => {
                e.formEditorTracksRows.appendChild(this.makeTrackChip("Row", idx, row, false));
            });
        }
    }

    makeTrackChip(prefix, idx, track, isCol) {
        const chip = document.createElement("div");
        chip.className = "form-track-chip";

        const lbl = document.createElement("span");
        lbl.textContent = `${prefix} ${idx}`;
        chip.appendChild(lbl);

        const sizeInput = document.createElement("input");
        sizeInput.type = "number";
        sizeInput.step = "any";
        sizeInput.min = "1";
        const val = isCol ? track.width : track.height;
        sizeInput.value = val == null ? "" : String(val);
        sizeInput.disabled = String(track.unit || "").toUpperCase() === "AUTO";
        sizeInput.title = isCol ? "Column width" : "Row height";
        sizeInput.addEventListener("change", () => {
            const num = sizeInput.value === "" ? null : Number(sizeInput.value);
            if (isCol) track.width = num;
            else track.height = num;
            this.renderGridCanvas();
        });
        chip.appendChild(sizeInput);

        const unitSel = document.createElement("select");
        unitSel.setAttribute("aria-label", `${prefix} ${idx} unit`);
        for (const u of SIZE_UNITS) {
            const opt = document.createElement("option");
            opt.value = u;
            opt.textContent = u;
            if (String(track.unit || (isCol ? "FR" : "AUTO")).toUpperCase() === u) {
                opt.selected = true;
            }
            unitSel.appendChild(opt);
        }
        unitSel.addEventListener("change", () => {
            track.unit = unitSel.value;
            if (track.unit === "AUTO") {
                if (isCol) track.width = null;
                else track.height = null;
                sizeInput.value = "";
                sizeInput.disabled = true;
            } else {
                const cur = isCol ? track.width : track.height;
                if (cur == null) {
                    const def = track.unit === "FR" ? 1 : 40;
                    if (isCol) track.width = def;
                    else track.height = def;
                    sizeInput.value = String(def);
                }
                sizeInput.disabled = false;
            }
            this.renderGridCanvas();
        });
        chip.appendChild(unitSel);

        const resLbl = document.createElement("label");
        resLbl.title = "Resizable";
        resLbl.style.display = "inline-flex";
        resLbl.style.alignItems = "center";
        resLbl.style.gap = "2px";
        const resChk = document.createElement("input");
        resChk.type = "checkbox";
        resChk.checked = track.resizable !== false;
        resChk.addEventListener("change", () => {
            track.resizable = resChk.checked;
        });
        const resTxt = document.createElement("span");
        resTxt.textContent = "↔";
        resLbl.appendChild(resChk);
        resLbl.appendChild(resTxt);
        chip.appendChild(resLbl);
        return chip;
    }

    renderGridCanvas() {
        const canvas = this.getEls().formEditorGridCanvas;
        const d = this.editorState.draft;
        if (!canvas) return;
        canvas.innerHTML = "";

        canvas.style.gridTemplateColumns = d.columns.map(c => trackCssSize(c, true)).join(" ");
        canvas.style.gridTemplateRows = d.rows.map(r => trackCssSize(r, false)).join(" ");

        const occupied = new Map();
        for (const cell of d.cells || []) {
            const rs = Math.max(1, Number(cell.rowSpan || 1));
            const cs = Math.max(1, Number(cell.colSpan || 1));
            for (let r = cell.row; r < cell.row + rs; r++) {
                for (let c = cell.column; c < cell.column + cs; c++) {
                    occupied.set(`${r}:${c}`, cell);
                }
            }
        }

        for (let r = 0; r < d.rows.length; r++) {
            for (let c = 0; c < d.columns.length; c++) {
                const occ = occupied.get(`${r}:${c}`);
                if (occ && (occ.row !== r || occ.column !== c)) {
                    continue;
                }
                const cell = occ || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };
                const rs = Math.max(1, Number(cell.rowSpan || 1));
                const cs = Math.max(1, Number(cell.colSpan || 1));

                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "form-design-cell";
                if (cell.contentKind === "WIDGET") btn.classList.add("is-widget");
                if (cell.contentKind === "SUBFORM") btn.classList.add("is-subform");
                if (this.editorState.selectedRow === r && this.editorState.selectedCol === c) {
                    btn.classList.add("is-selected");
                }
                btn.style.gridRow = `${r + 1} / span ${rs}`;
                btn.style.gridColumn = `${c + 1} / span ${cs}`;
                btn.dataset.row = String(r);
                btn.dataset.col = String(c);

                const spanNote = (rs > 1 || cs > 1) ? ` (${rs}×${cs})` : "";
                let kindLabel = `(${r},${c})${spanNote} · EMPTY`;
                let summary = "Empty cell";
                if (cell.contentKind === "WIDGET" && cell.widget) {
                    kindLabel = `(${r},${c})${spanNote} · ${cell.widget.type}`;
                    summary = cell.widget.label || cell.widget.fieldName || cell.widget.properties?.text || cell.widget.type;
                } else if (cell.contentKind === "SUBFORM" && cell.subform) {
                    kindLabel = `(${r},${c})${spanNote} · SUBFORM`;
                    summary = cell.subform.title || cell.subform.formId;
                }
                btn.innerHTML = `<span class="form-design-cell-kind">${escapeHtmlLocal(kindLabel)}</span><span class="form-design-cell-summary">${escapeHtmlLocal(summary)}</span>`;
                btn.addEventListener("click", () => {
                    this.editorState.selectedRow = r;
                    this.editorState.selectedCol = c;
                    this.renderGridCanvas();
                    this.renderCellInspector();
                });
                canvas.appendChild(btn);
            }
        }
    }

    renderCellInspector() {
        const inspector = this.getEls().formEditorCellInspector;
        const d = this.editorState.draft;
        if (!inspector) return;

        const r = this.editorState.selectedRow;
        const c = this.editorState.selectedCol;
        const existing = (d.cells || []).find(cell => cell.row === r && cell.column === c)
            || { row: r, column: c, rowSpan: 1, colSpan: 1, contentKind: "EMPTY" };

        const kind = existing.contentKind || "EMPTY";
        const w = existing.widget || { type: "TEXT_INPUT", properties: {}, options: [] };
        const sf = existing.subform || { formId: "", fieldMappings: {}, scrollable: true };
        const otherForms = (this.deps.getCellInfo()?.forms || [])
            .filter(f => !d.id || String(f.id).toLowerCase() !== String(d.id).toLowerCase());
        const colOptionsDatalist = this.editorState.boundColumns
            .map(col => `<option value="${escapeHtmlLocal(col.name)}"></option>`).join("");

        const optionsText = (w.options || [])
            .map(o => (o.label && o.label !== o.value) ? `${o.value}:${o.label}` : o.value)
            .join("\n");

        inspector.innerHTML = `
            <div class="subpanel-header-row" style="margin-bottom:0;">
                <span class="ds-section-label">Cell (${r}, ${c})</span>
                <button id="cell-insp-clear-btn" type="button" class="btn-mini">Clear Cell</button>
            </div>
            <div class="form-grid-3">
                <label class="form-field">
                    <span>Content</span>
                    <select id="cell-insp-kind">
                        <option value="EMPTY"${kind === "EMPTY" ? " selected" : ""}>EMPTY</option>
                        <option value="WIDGET"${kind === "WIDGET" ? " selected" : ""}>WIDGET</option>
                        <option value="SUBFORM"${kind === "SUBFORM" ? " selected" : ""}>SUBFORM</option>
                    </select>
                </label>
                <label class="form-field">
                    <span>Row Span</span>
                    <input id="cell-insp-rowspan" type="number" min="1" max="${Math.max(1, d.rows.length - r)}" value="${existing.rowSpan || 1}">
                </label>
                <label class="form-field">
                    <span>Col Span</span>
                    <input id="cell-insp-colspan" type="number" min="1" max="${Math.max(1, d.columns.length - c)}" value="${existing.colSpan || 1}">
                </label>
            </div>
            <div id="cell-insp-widget-fields" class="${kind === "WIDGET" ? "" : "hidden"}">
                <div class="form-grid">
                    <label class="form-field">
                        <span>Widget Type</span>
                        <select id="cell-insp-widget-type">
                            ${FORM_WIDGET_TYPES.map(t => `<option value="${t}"${String(w.type) === t ? " selected" : ""}>${t}</option>`).join("")}
                        </select>
                    </label>
                    <label class="form-field">
                        <span>Label / Text</span>
                        <input id="cell-insp-widget-label" type="text" value="${escapeHtmlLocal(w.label ?? w.properties?.text ?? "")}" placeholder="Field label or button text">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Field Name</span>
                        <input id="cell-insp-widget-field" list="cell-insp-field-datalist" type="text" value="${escapeHtmlLocal(w.fieldName || "")}" placeholder="column_name">
                        <datalist id="cell-insp-field-datalist">${colOptionsDatalist}</datalist>
                    </label>
                    <label class="form-field">
                        <span>Placeholder</span>
                        <input id="cell-insp-widget-placeholder" type="text" value="${escapeHtmlLocal(w.placeholder || "")}">
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Default Value</span>
                        <input id="cell-insp-widget-default" type="text" value="${escapeHtmlLocal(w.defaultValue == null ? "" : (typeof w.defaultValue === "string" ? w.defaultValue : JSON.stringify(w.defaultValue)))}">
                    </label>
                    <label class="form-field">
                        <span>Options (<code>val:label</code> per line)</span>
                        <textarea id="cell-insp-widget-options" rows="2" placeholder="DRAFT:Draft&#10;ACTIVE:Active">${escapeHtmlLocal(optionsText)}</textarea>
                    </label>
                </div>
                <div class="form-grid-3">
                    <label class="form-check"><input id="cell-insp-widget-req" type="checkbox"${w.required ? " checked" : ""}><span>Required</span></label>
                    <label class="form-check"><input id="cell-insp-widget-ro" type="checkbox"${w.readOnly ? " checked" : ""}><span>Read-only</span></label>
                    <label class="form-check"><input id="cell-insp-widget-dis" type="checkbox"${w.disabled ? " checked" : ""}><span>Disabled</span></label>
                </div>
                <label class="form-field">
                    <span>Properties JSON (e.g. <code>{"action":"SUBMIT"}</code>)</span>
                    <textarea id="cell-insp-widget-props" class="spec-textarea" rows="2" spellcheck="false">${escapeHtmlLocal(JSON.stringify(w.properties || {}))}</textarea>
                </label>
            </div>
            <div id="cell-insp-subform-fields" class="${kind === "SUBFORM" ? "" : "hidden"}">
                <label class="form-field">
                    <span>Predefined Subform</span>
                    <select id="cell-insp-subform-id">
                        <option value="">— Choose a predefined form —</option>
                        ${otherForms.map(f => `<option value="${escapeHtmlLocal(f.id)}"${String(sf.formId || "").toLowerCase() === String(f.id).toLowerCase() ? " selected" : ""}>${escapeHtmlLocal(f.title && f.title !== f.id ? `${f.title} (${f.id})` : f.id)}</option>`).join("")}
                    </select>
                </label>
                <div class="form-grid">
                    <label class="form-field">
                        <span>Title Override</span>
                        <input id="cell-insp-subform-title" type="text" value="${escapeHtmlLocal(sf.title || "")}">
                    </label>
                    <label class="form-field">
                        <span>Field Mappings JSON</span>
                        <input id="cell-insp-subform-map" type="text" value="${escapeHtmlLocal(JSON.stringify(sf.fieldMappings || {}))}" placeholder='{"id":"order_id"}'>
                    </label>
                </div>
                <div class="form-grid">
                    <label class="form-check"><input id="cell-insp-subform-ro" type="checkbox"${sf.readOnly ? " checked" : ""}><span>Read-only subform</span></label>
                    <label class="form-check"><input id="cell-insp-subform-scroll" type="checkbox"${sf.scrollable !== false ? " checked" : ""}><span>Scrollable</span></label>
                </div>
            </div>
            <div class="modal-inline-actions">
                <button id="cell-insp-apply-btn" type="button" class="btn btn-secondary">Apply Cell</button>
            </div>
        `;

        const kindSel = /** @type {HTMLSelectElement | null} */ (document.getElementById("cell-insp-kind"));
        kindSel?.addEventListener("change", () => {
            setElementClass(document.getElementById("cell-insp-widget-fields"), "hidden", kindSel.value !== "WIDGET");
            setElementClass(document.getElementById("cell-insp-subform-fields"), "hidden", kindSel.value !== "SUBFORM");
        });
        document.getElementById("cell-insp-clear-btn")?.addEventListener("click", () => {
            this.removeCellFromDraft(r, c);
            this.renderDesigner();
        });
        document.getElementById("cell-insp-apply-btn")?.addEventListener("click", () => this.applyInspectorToDraft(r, c));
    }

    removeCellFromDraft(r, c) {
        this.editorState.draft.cells = (this.editorState.draft.cells || [])
            .filter(cell => !(cell.row === r && cell.column === c));
    }

    applyInspectorToDraft(r, c) {
        this.setEditorError(null);
        const kind = document.getElementById("cell-insp-kind")?.value || "EMPTY";
        const rowSpan = Math.max(1, Number(document.getElementById("cell-insp-rowspan")?.value || 1));
        const colSpan = Math.max(1, Number(document.getElementById("cell-insp-colspan")?.value || 1));
        const d = this.editorState.draft;

        if (r + rowSpan > d.rows.length || c + colSpan > d.columns.length) {
            this.setEditorError("Cell span exceeds current grid dimensions.");
            return;
        }
        // Check overlap against other cells
        for (const other of d.cells || []) {
            if (other.row === r && other.column === c) continue;
            const ors = Math.max(1, Number(other.rowSpan || 1));
            const ocs = Math.max(1, Number(other.colSpan || 1));
            const overlapR = r < other.row + ors && r + rowSpan > other.row;
            const overlapC = c < other.column + ocs && c + colSpan > other.column;
            if (overlapR && overlapC) {
                this.setEditorError(`Cell span overlaps existing cell at (${other.row}, ${other.column}).`);
                return;
            }
        }

        if (kind === "EMPTY") {
            this.removeCellFromDraft(r, c);
            this.renderDesigner();
            return;
        }

        if (kind === "WIDGET") {
            const widgetType = document.getElementById("cell-insp-widget-type")?.value || "TEXT_INPUT";
            const label = (document.getElementById("cell-insp-widget-label")?.value || "").trim() || null;
            const fieldName = (document.getElementById("cell-insp-widget-field")?.value || "").trim() || null;
            const placeholder = document.getElementById("cell-insp-widget-placeholder")?.value || null;
            const defRaw = document.getElementById("cell-insp-widget-default")?.value ?? "";
            const defaultValue = defRaw === "" ? null : defRaw;
            const optLines = (document.getElementById("cell-insp-widget-options")?.value || "")
                .split(/\r?\n/)
                .map(l => l.trim())
                .filter(Boolean);
            const options = optLines.map(line => {
                const idx = line.indexOf(":");
                if (idx < 0) return { value: line, label: line };
                return { value: line.slice(0, idx).trim(), label: line.slice(idx + 1).trim() };
            });
            let properties = {};
            try {
                const rawProps = (document.getElementById("cell-insp-widget-props")?.value || "").trim();
                properties = rawProps ? JSON.parse(rawProps) : {};
            } catch (err) {
                this.setEditorError(`Invalid widget properties JSON: ${err.message}`);
                return;
            }
            if (widgetType === "LABEL" && label && properties.text == null) {
                properties.text = label;
            }
            const cell = {
                row: r, column: c, rowSpan, colSpan, contentKind: "WIDGET",
                widget: {
                    type: widgetType,
                    label,
                    fieldName,
                    placeholder,
                    defaultValue,
                    required: Boolean(document.getElementById("cell-insp-widget-req")?.checked),
                    readOnly: Boolean(document.getElementById("cell-insp-widget-ro")?.checked),
                    disabled: Boolean(document.getElementById("cell-insp-widget-dis")?.checked),
                    visible: true,
                    options,
                    properties
                }
            };
            this.removeCellFromDraft(r, c);
            d.cells.push(cell);
            this.renderDesigner();
            return;
        }

        const subformId = (document.getElementById("cell-insp-subform-id")?.value || "").trim();
        if (!subformId) {
            this.setEditorError("Select a predefined form for the subform cell.");
            return;
        }
        let fieldMappings = {};
        try {
            const rawMap = (document.getElementById("cell-insp-subform-map")?.value || "").trim();
            fieldMappings = rawMap ? JSON.parse(rawMap) : {};
        } catch (err) {
            this.setEditorError(`Invalid field mappings JSON: ${err.message}`);
            return;
        }
        const cell = {
            row: r, column: c, rowSpan, colSpan, contentKind: "SUBFORM",
            subform: {
                formId: subformId,
                title: (document.getElementById("cell-insp-subform-title")?.value || "").trim() || null,
                fieldMappings,
                readOnly: Boolean(document.getElementById("cell-insp-subform-ro")?.checked),
                scrollable: Boolean(document.getElementById("cell-insp-subform-scroll")?.checked)
            }
        };
        this.removeCellFromDraft(r, c);
        d.cells.push(cell);
        this.renderDesigner();
    }

    setEditorError(msg) {
        const el = this.getEls().formEditorError;
        if (!el) return;
        if (!msg) {
            el.classList.add("hidden");
            el.textContent = "";
        } else {
            el.textContent = msg;
            el.classList.remove("hidden");
        }
    }

    async submitFormEditor() {
        this.setEditorError(null);
        let payload;
        if (this.editorState.mode === "JSON") {
            try {
                payload = JSON.parse(this.getEls().formEditorJsonTextarea.value || "{}");
            } catch (err) {
                this.setEditorError(`Invalid JSON: ${err.message}`);
                return;
            }
        } else {
            this.syncDraftMetadataFromInputs();
            payload = cloneFormDef(this.editorState.draft);
        }

        if (!payload.id || !String(payload.id).trim()) {
            this.setEditorError("Form ID is required.");
            return;
        }

        const isEdit = Boolean(this.editorState.editingId);
        const url = isEdit ? `/api/v1/forms/${encodeURIComponent(this.editorState.editingId)}` : "/api/v1/forms";
        const method = isEdit ? "PUT" : "POST";

        const res = await this.deps.apiJson(url, {
            method,
            body: JSON.stringify(payload),
            actionLabel: isEdit ? `Update form ${this.editorState.editingId}` : `Create form ${payload.id}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const savedForm = res.data?.form || payload;
        this.closeEditor();
        await this.deps.loadCellInfo({ autoOpenDefault: false });
        await this.deps.openFormView(savedForm);
    }

    async renameEditingForm() {
        const oldId = this.editorState.editingId;
        const newId = (this.getEls().formEditorRenameInput?.value || "").trim();
        if (!oldId || !newId) {
            this.setEditorError("Enter a new form ID.");
            return;
        }
        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(oldId)}/rename`, {
            method: "POST",
            body: JSON.stringify({ newId }),
            actionLabel: `Rename form ${oldId} -> ${newId}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        const renamed = res.data?.form;
        if (!renamed) {
            this.setEditorError("Rename succeeded but returned no form definition.");
            return;
        }
        await this.deps.loadCellInfo({ autoOpenDefault: false });
        await this.deps.openFormView(renamed);
        this.openEditor(renamed);
    }

    async deleteEditingForm() {
        const id = this.editorState.editingId;
        if (!id) return;
        const ok = window.confirm(`Delete form '${id}' permanently?`);
        if (!ok) return;
        const res = await this.deps.apiJson(`/api/v1/forms/${encodeURIComponent(id)}`, {
            method: "DELETE",
            actionLabel: `Delete form ${id}`,
            isMutation: true
        });
        if (!res.ok) {
            this.setEditorError(this.deps.formatApiErrorMessage(res.data, res.status));
            return;
        }
        this.closeEditor();
        this.deps.clearWorkspaceGridIfActiveForm(id);
        await this.deps.loadCellInfo({ autoOpenDefault: false });
    }
}
